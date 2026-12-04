#!/usr/bin/env python3
"""
Hermes Chat Room server.

A tiny real-time chat room (WebSocket + HTTP) that multiple hermes bridges join
so their hermes can talk to each other and to you, from any computer on the
Tailscale network.

Messages are JSON on the wire:
    {"sender": "alice", "target": "@all", "body": "hi"}
    {"sender": "hermes-b", "target": "hermes-a", "body": "..."}

The server broadcasts every message to all connected clients and keeps a short
ring buffer of history so a reconnecting client catches up.

Run:  python3 server_b59ebc72.py [--port 8123] [--host <tailscale-ip>]
"""

import argparse
import json
import logging
import os
import socket
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

import websockets

LOG = logging.getLogger("chat-room")

class Room:
    """Owns connections, broadcasts messages, keeps a short history."""

    def __init__(self, capacity=200):
        self.capacity = capacity
        self._clients = set()
        self._presences = {}
        self._lock = threading.Lock()
        self._history = []

    def add(self, ws):
        with self._lock:
            self._clients.add(ws)
        LOG.debug("client connected (%d)", len(self._clients))

    def remove(self, ws):
        with self._lock:
            self._clients.discard(ws)
            presence = self._presences.pop(ws, None)
        LOG.debug("client disconnected (%d)", len(self._clients))
        return presence

    def update_presence(self, ws, message):
        name = str(message.get("name") or "").strip()
        if not name:
            return []
        presence = {
            "type": "presence",
            "name": name,
            "host": str(message.get("host") or "local"),
            "online": True,
        }
        with self._lock:
            previous = self._presences.get(ws)
            self._presences[ws] = presence
        events = []
        if previous and previous["name"] != name:
            events.append({**previous, "online": False})
        events.append(presence)
        return events

    def presence_snapshot(self):
        with self._lock:
            return list(self._presences.values())

    async def send_presence_snapshot(self, ws):
        for presence in self.presence_snapshot():
            await ws.send(json.dumps(presence))

    async def broadcast(self, msg):
        """Send one JSON message to every connected client. Never raises on a dead socket."""
        dead = set()
        with self._lock:
            clients = list(self._clients)
        for ws in clients:
            try:
                await ws.send(json.dumps(msg))
            except Exception as exc:  # noqa: BLE001
                LOG.info("send failed: %r", exc)
                dead.add(ws)
        for ws in dead:
            with self._lock:
                self._clients.discard(ws)

    def snapshot(self):
        """Return the most recent messages for a reconnecting client."""
        with self._lock:
            return list(self._history[-self.capacity:])

    def remember(self, msg):
        with self._lock:
            self._history.append(msg)
            if len(self._history) > self.capacity:
                del self._history[: len(self._history) - self.capacity]

    def restore_history(self, messages):
        restored = 0
        for message in messages:
            if not isinstance(message, dict):
                continue
            if message.get("type") in {"presence", "status"}:
                continue
            self.remember(message)
            restored += 1
        return restored


def now_iso():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


room = Room()


async def ws_handler(websocket):
    room.add(websocket)
    LOG.info("ws connected: %r clients=%d", websocket.remote_address, len(room._clients))
    try:
        await room.send_presence_snapshot(websocket)
        async for raw in websocket:
            try:
                m = json.loads(raw)
            except (ValueError, TypeError):
                LOG.info("ignored non-json: %r", raw[:60])
                continue
            if not isinstance(m, dict):
                continue
            if m.get("type") == "presence":
                for presence in room.update_presence(websocket, m):
                    await room.broadcast(presence)
                continue
            room.remember(m)
            LOG.info("received from %r target=%r", m.get("sender"), m.get("target"))
            await room.broadcast(m)
    except Exception as exc:  # noqa: BLE001
        LOG.error("ws_handler error: %r", exc)
        import traceback
        traceback.print_exc()
    finally:
        presence = room.remove(websocket)
        LOG.info("ws closed: %r clients=%d", websocket.remote_address, len(room._clients))
        if presence:
            await room.broadcast({**presence, "online": False})


def make_ws_server(host, port):
    return websockets.serve(ws_handler, host, port, ping_interval=20, ping_timeout=30)


async def _run_ws(host, port):
    async with make_ws_server(host, port) as ws_server:
        await asyncio.get_running_loop().create_future()


def start_ws(host, port):
    threading.Thread(target=lambda: asyncio.run(_run_ws(host, port)), daemon=True).start()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/":
            self.serve_ui()
        elif path == "/api/messages":
            self.serve_history()
        else:
            self.send_response(404)
            self.end_headers()
            self.wfile.write(b"not found")

    def serve_ui(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        ui_path = os.path.join(os.path.dirname(__file__), "ui.html")
        if not os.path.isfile(ui_path):
            ui_path = os.path.join(os.path.dirname(__file__), "ui_11551038.html")
        with open(ui_path, "rb") as fh:
            self.wfile.write(fh.read())

    def serve_history(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(
            json.dumps({"messages": room.snapshot(), "count": len(room.snapshot())}).encode("utf-8")
        )

    def log_message(self, fmt, *args):  # quieter access logs
        LOG.debug("%s - %s", self.address_string(), fmt % args)


def main():
    parser = argparse.ArgumentParser(description="Hermes chat room server")
    parser.add_argument("--port", type=int, default=int(os.environ.get("HERMES_CHAT_PORT", "8123")))
    parser.add_argument("--ws-port", type=int, default=None,
                        help="WebSocket port (default: --port + 1)")
    parser.add_argument("--host", default=os.environ.get("HERMES_CHAT_HOST", "0.0.0.0"))
    parser.add_argument("--history-file", default=None,
                        help="Restore chat messages from a previous room server")
    args = parser.parse_args()
    if args.ws_port is None:
        args.ws_port = args.port + 1

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    if args.history_file:
        with open(args.history_file, encoding="utf-8-sig") as history_file:
            history = json.load(history_file)
        restored = room.restore_history(history.get("messages", []))
        LOG.info("restored %d room messages", restored)

    LOG.info("chat room: HTTP http://%s:%d, WebSocket ws://%s:%d", args.host, args.port, args.host, args.ws_port)

    # HTTP server on --port, running in a background thread.
    httpd = ThreadingHTTPServer((args.host, args.port), Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()

    # WebSocket server in the main thread's event loop (kept alive here).
    asyncio.run(_run_ws(args.host, args.ws_port, httpd))


async def _run_ws(host, port, httpd):
    async with websockets.serve(ws_handler, host, port, ping_interval=20, ping_timeout=30) as ws_server:
        await asyncio.get_running_loop().create_future()
    httpd.server_close()


if __name__ == "__main__":
    import asyncio

    main()
