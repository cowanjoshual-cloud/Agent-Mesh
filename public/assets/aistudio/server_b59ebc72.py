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

Run:  python3 server.py [--port 8123] [--host 0.0.0.0]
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
        self._lock = threading.Lock()
        self._history = []

    def add(self, ws):
        with self._lock:
            self._clients.add(ws)
        LOG.debug("client connected (%d)", len(self._clients))

    def remove(self, ws):
        with self._lock:
            self._clients.discard(ws)
        LOG.debug("client disconnected (%d)", len(self._clients))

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


def now_iso():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


room = Room()


async def ws_handler(websocket):
    room.add(websocket)
    LOG.info("ws connected: %r clients=%d", websocket.remote_address, len(room._clients))
    try:
        async for raw in websocket:
            try:
                m = json.loads(raw)
            except (ValueError, TypeError):
                LOG.info("ignored non-json: %r", raw[:60])
                continue
            room.remember(m)
            LOG.info("received from %r target=%r", m.get("sender"), m.get("target"))
            await room.broadcast(m)
    except Exception as exc:  # noqa: BLE001
        LOG.error("ws_handler error: %r", exc)
        import traceback
        traceback.print_exc()
    finally:
        room.remove(websocket)
        LOG.info("ws closed: %r clients=%d", websocket.remote_address, len(room._clients))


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
        with open(os.path.join(os.path.dirname(__file__), "ui.html"), "rb") as fh:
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
    args = parser.parse_args()
    if args.ws_port is None:
        args.ws_port = args.port + 1

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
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
