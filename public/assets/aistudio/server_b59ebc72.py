#!/usr/bin/env python3
"""Serve the Hermes Chat Room and relay messages between browsers and bridges."""

import argparse
import asyncio
import json
import logging
import os
import threading
import time
from collections import deque
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

LOG = logging.getLogger("chat-room")
ASSETS = Path(__file__).resolve().parent


class Room:
    """Track live participants and the most recent chat messages."""

    def __init__(self):
        self.clients = set()
        self.browsers = set()
        self.presence = {}
        self.history = deque(maxlen=200)
        self.history_lock = threading.Lock()

    def snapshot(self):
        with self.history_lock:
            return list(self.history)

    def roster(self):
        return list(self.presence.values())

    async def broadcast(self, message, clients):
        payload = json.dumps(message)
        for client in tuple(clients):
            try:
                await client.send(payload)
            except ConnectionClosed:
                continue

    async def update_roster(self):
        await self.broadcast({"type": "room_roster", "participants": self.roster()}, self.browsers)

    async def connect(self, websocket):
        self.clients.add(websocket)
        try:
            if urlsplit(websocket.request.path).query == "history=1":
                self.browsers.add(websocket)
                await websocket.send(json.dumps({
                    "type": "room_snapshot",
                    "messages": self.snapshot(),
                    "participants": self.roster(),
                }))
            async for raw in websocket:
                try:
                    message = json.loads(raw)
                except (ValueError, TypeError):
                    continue
                if not isinstance(message, dict):
                    continue
                if message.get("type") == "presence":
                    name = message.get("name")
                    host = message.get("host")
                    if isinstance(name, str) and name.strip():
                        self.presence[websocket] = {
                            "name": name,
                            "host": host if isinstance(host, str) else "",
                        }
                        await self.broadcast(message, self.clients - self.browsers)
                        await self.update_roster()
                elif (
                    message.get("type") not in ("room_snapshot", "room_roster")
                    and all(isinstance(message.get(key), str) for key in ("sender", "target", "body"))
                ):
                    message.setdefault("ts", int(time.time()))
                    with self.history_lock:
                        self.history.append(message)
                    await self.broadcast(message, self.clients)
        except ConnectionClosed:
            pass
        finally:
            self.clients.discard(websocket)
            self.browsers.discard(websocket)
            if self.presence.pop(websocket, None) is not None:
                await self.update_roster()


class RoomHTTPServer(ThreadingHTTPServer):
    def __init__(self, address, room, ws_port, ui):
        self.room = room
        self.ui = ui.replace(b"__HERMES_WS_PORT__", str(ws_port).encode("ascii"))
        super().__init__(address, Handler)


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        path = urlsplit(self.path).path
        if path == "/":
            body = self.server.ui
            content_type = "text/html; charset=utf-8"
        elif path == "/api/messages":
            messages = self.server.room.snapshot()
            body = json.dumps({"messages": messages, "count": len(messages)}).encode("utf-8")
            content_type = "application/json"
        else:
            self.send_error(HTTPStatus.NOT_FOUND)
            return

        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        LOG.debug("%s - %s", self.address_string(), fmt % args)


def check_browser_origin(host, http_port):
    allowed_hosts = {host.lower()}
    if host == "127.0.0.1":
        allowed_hosts.add("localhost")

    def process_request(connection, request):
        origins = request.headers.get_all("Origin")
        if not origins:
            return None  # The Python bridge is a native WebSocket client.
        hosts = request.headers.get_all("Host")
        if len(origins) == len(hosts) == 1:
            try:
                origin = urlsplit(origins[0])
                websocket_host = urlsplit("//" + hosts[0]).hostname
                default_port = 443 if origin.scheme == "https" else 80
                if (
                    origin.scheme in {"http", "https"}
                    and origin.hostname == websocket_host
                    and origin.hostname in allowed_hosts
                    and (origin.port or default_port) == http_port
                ):
                    return None
            except ValueError:
                pass
        return connection.respond(HTTPStatus.FORBIDDEN, "Unexpected browser origin\n")

    return process_request


async def run(host, http_port, ws_port, ui):
    room = Room()
    httpd = RoomHTTPServer((host, http_port), room, ws_port, ui)
    with httpd:
        async with serve(
            room.connect, host, ws_port, process_request=check_browser_origin(host, http_port),
            ping_interval=20, ping_timeout=30,
        ):
            http_worker = threading.Thread(target=httpd.serve_forever, daemon=True)
            http_worker.start()
            LOG.info("chat room on %s (HTTP %d, WebSocket %d)", host, http_port, ws_port)
            try:
                await asyncio.get_running_loop().create_future()
            finally:
                httpd.shutdown()
                http_worker.join()


def main():
    parser = argparse.ArgumentParser(description="Hermes Chat Room server")
    parser.add_argument("--port", type=int, default=int(os.environ.get("HERMES_CHAT_PORT", "8123")))
    parser.add_argument("--ws-port", type=int, default=None, help="WebSocket port (default: --port + 1)")
    parser.add_argument("--host", default=os.environ.get("HERMES_CHAT_HOST", "127.0.0.1"))
    args = parser.parse_args()
    ws_port = args.ws_port if args.ws_port is not None else args.port + 1
    if not (1 <= args.port <= 65535 and 1 <= ws_port <= 65535 and args.port != ws_port):
        parser.error("HTTP and WebSocket ports must be distinct and between 1 and 65535")

    ui_path = ASSETS / "ui_11551038.html"
    if not ui_path.is_file():
        ui_path = ASSETS / "ui.html"

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    try:
        asyncio.run(run(args.host, args.port, ws_port, ui_path.read_bytes()))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
