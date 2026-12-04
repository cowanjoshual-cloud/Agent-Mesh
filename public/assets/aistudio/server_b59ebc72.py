#!/usr/bin/env python3
"""Serve the private Hermes Mesh room and route requests to its bridges."""

import argparse
import asyncio
import json
import logging
import os
import shutil
import sqlite3
import threading
import time
from collections import deque
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit
from uuid import uuid4

from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

LOG = logging.getLogger("hermes-mesh")
ASSETS = Path(__file__).resolve().parent
HISTORY_LIMIT = 200
MESSAGE_LIMIT = 8000


class History:
    def __init__(self, path):
        self.lock = threading.Lock()
        self.db = None
        self.messages = deque(maxlen=HISTORY_LIMIT)
        if path:
            path.parent.mkdir(parents=True, exist_ok=True)
            self.db = sqlite3.connect(path)
            self.db.execute("CREATE TABLE IF NOT EXISTS messages (id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
            for (payload,) in self.db.execute("SELECT payload FROM messages ORDER BY rowid"):
                self.messages.append(json.loads(payload))
            for message in self.snapshot():
                for agent, status in message.get("delivery", {}).items():
                    if status == "waiting":
                        self.set_delivery(message["id"], agent, "interrupted")

    def snapshot(self):
        with self.lock:
            return list(self.messages)

    def save(self, *messages):
        with self.lock:
            if self.db is not None:
                with self.db:
                    self.db.executemany(
                        "INSERT INTO messages VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET payload=excluded.payload",
                        [(m["id"], json.dumps(m, ensure_ascii=False)) for m in messages],
                    )
                    self.db.execute(
                        "DELETE FROM messages WHERE rowid IN "
                        "(SELECT rowid FROM messages ORDER BY rowid DESC LIMIT -1 OFFSET ?)", (HISTORY_LIMIT,),
                    )
            for message in messages:
                for index, previous in enumerate(self.messages):
                    if previous["id"] == message["id"]:
                        self.messages[index] = message
                        break
                else:
                    self.messages.append(message)

    def with_delivery(self, message_id, agent, status):
        for message in reversed(self.snapshot()):
            if message["id"] == message_id and message.get("delivery", {}).get(agent) == "waiting":
                return {**message, "delivery": {**message["delivery"], agent: status}}
        return None

    def set_delivery(self, message_id, agent, status):
        updated = self.with_delivery(message_id, agent, status)
        if updated is not None:
            self.save(updated)
        return updated is not None

    def context_for(self, agent, sender):
        history = self.snapshot()
        ids = {m["id"] for m in history if m["sender"] == sender and agent in m.get("delivery", {})}
        messages = [m for m in history if m["id"] in ids or (m.get("reply_to") in ids and m["sender"] == agent)]
        return [{"sender": m["sender"], "body": m["body"][:1200]} for m in messages[-8:]]

    def close(self):
        if self.db is not None:
            self.db.close()


class Room:
    def __init__(self, history, names):
        self.history = history
        self.names = names
        self.browsers = set()
        self.agents = {}
        self.pending = {}

    def roster(self):
        return [
            {"name": name, "online": name in self.agents}
            for name in dict.fromkeys([*self.names, *self.agents])
        ]

    @staticmethod
    async def send(client, message):
        try:
            await client.send(json.dumps(message))
            return True
        except ConnectionClosed:
            return False

    async def broadcast(self, message):
        for client in tuple(self.browsers):
            await self.send(client, message)

    async def publish_delivery(self, message_id, agent, status):
        if self.history.set_delivery(message_id, agent, status):
            await self.broadcast({"type": "room_delivery", "id": message_id, "agent": agent, "status": status})

    async def browser_message(self, client, data):
        sender, target, body = (data.get(key) for key in ("sender", "target", "body"))
        if not all(isinstance(value, str) and value.strip() for value in (sender, target, body)):
            return
        body = body.strip()
        if len(body) > MESSAGE_LIMIT:
            await self.send(client, {"type": "room_error", "body": "This message is too long."})
            return
        if target in {"@all", "@room"}:
            recipients = []
        elif target == "@agents":
            recipients = list(self.agents)
        elif target in self.agents:
            recipients = [target]
        else:
            recipients = []

        message = {
            "id": uuid4().hex, "sender": sender.strip()[:24], "target": target[:64],
            "body": body, "ts": int(time.time()),
            "delivery": dict.fromkeys(recipients, "waiting"),
        }
        if not recipients and target not in {"@all", "@room", "@agents"}:
            message["delivery"][message["target"]] = "offline"
        if target == "@agents" and not recipients:
            await self.send(client, {"type": "room_error", "body": "No Hermes agents are online."})
            return

        bridges = {name: self.agents[name] for name in recipients}
        jobs = {
            name: {"type": "request", **message, "target": name,
                   "context": self.history.context_for(name, message["sender"])}
            for name in recipients
        }
        self.history.save(message)
        for name in recipients:
            self.pending[name].add(message["id"])
        await self.broadcast(message)
        for name, job in jobs.items():
            bridge = bridges[name]
            if self.agents.get(name) is not bridge or not await self.send(bridge, job):
                self.pending.get(name, set()).discard(message["id"])
                await self.publish_delivery(message["id"], name, "offline")

    async def browser(self, client):
        self.browsers.add(client)
        try:
            await self.send(client, {
                "type": "room_snapshot", "messages": self.history.snapshot(), "participants": self.roster(),
            })
            async for data in self.read_messages(client):
                await self.browser_message(client, data)
        finally:
            self.browsers.discard(client)

    async def bridge(self, client):
        name = None
        messages = self.read_messages(client)
        try:
            async with asyncio.timeout(10):
                hello = await anext(messages, {})
            requested = hello.get("name")
            if (
                hello.get("type") != "presence" or not isinstance(requested, str)
                or not requested.strip() or len(requested) > 64 or requested.startswith("@")
                or (self.names and requested not in self.names) or requested in self.agents
            ):
                await client.close(1008, "Bridge name unavailable")
                return

            name = requested
            self.agents[name] = client
            self.pending[name] = set()
            LOG.info("bridge online: %s", name)
            await self.broadcast({"type": "room_roster", "participants": self.roster()})
            async for data in messages:
                reply_to, body = data.get("reply_to"), data.get("body")
                if (
                    data.get("type") != "reply" or not isinstance(reply_to, str)
                    or reply_to not in self.pending[name] or not isinstance(body, str) or not body.strip()
                ):
                    continue
                self.pending[name].remove(reply_to)
                failed = data.get("failed") is True
                result = {
                    "id": uuid4().hex, "type": "reply", "sender": name, "target": "@all",
                    "body": body[:MESSAGE_LIMIT], "reply_to": reply_to, "ts": int(time.time()), "failed": failed,
                }
                status = "failed" if failed else "replied"
                updated = self.history.with_delivery(reply_to, name, status)
                if updated is None:
                    self.history.save(result)
                else:
                    self.history.save(updated, result)
                await self.broadcast(result)
                if updated is not None:
                    await self.broadcast({"type": "room_delivery", "id": reply_to, "agent": name, "status": status})
        except TimeoutError:
            await client.close(1008, "Bridge did not register")
        finally:
            if name is not None:
                del self.agents[name]
                pending = self.pending.pop(name)
                LOG.info("bridge offline: %s", name)
                for message_id in pending:
                    await self.publish_delivery(message_id, name, "interrupted")
                await self.broadcast({"type": "room_roster", "participants": self.roster()})

    @staticmethod
    async def read_messages(client):
        try:
            async for raw in client:
                try:
                    data = json.loads(raw)
                except (UnicodeError, ValueError, TypeError):
                    continue
                if isinstance(data, dict):
                    yield data
        except ConnectionClosed:
            pass

    async def connect(self, client):
        path = urlsplit(client.request.path).path
        if client.request.headers.get("Origin") or path == "/ws/android":
            await self.browser(client)
        else:
            await self.bridge(client)


class Web:
    def __init__(self, history, ui, ws_port):
        self.history = history
        self.ui = ui.replace(b"__HERMES_WS_PORT__", str(ws_port or "").encode("ascii"))

    def response(self, path):
        if path == "/":
            return HTTPStatus.OK, "text/html; charset=utf-8", self.ui
        if path == "/api/messages":
            messages = self.history.snapshot()
            body = json.dumps({"messages": messages, "count": len(messages)}).encode("utf-8")
            return HTTPStatus.OK, "application/json", body
        if path == "/health":
            return HTTPStatus.OK, "text/plain; charset=utf-8", b"ok\n"
        return HTTPStatus.NOT_FOUND, "text/plain; charset=utf-8", b"Not found\n"


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        status, content_type, body = self.server.web.response(urlsplit(self.path).path)
        self.send_response(status)
        for key, value in response_headers(content_type, body).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)


class DownloadHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_apk(include_body=True)

    def do_HEAD(self):
        self.send_apk(include_body=False)

    def send_apk(self, include_body):
        if self.headers.get_all("Tailscale-User-Login") != [self.server.owner]:
            self.send_error(HTTPStatus.FORBIDDEN)
            return
        url = urlsplit(self.path)
        if url.path not in {"/", "/download/hermes-mesh.apk"}:
            self.send_error(HTTPStatus.NOT_FOUND)
            return
        private_edition = parse_qs(url.query).get("edition") == ["private"]
        apk_path = self.server.private_apk_path if private_edition else self.server.apk_path
        if apk_path is None:
            self.send_error(HTTPStatus.NOT_FOUND)
            return
        filename = "Hermes-Mesh-Private.apk" if private_edition else "Hermes-Mesh.apk"
        try:
            apk = apk_path.open("rb")
        except OSError:
            self.send_error(HTTPStatus.NOT_FOUND)
            return
        with apk:
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "application/vnd.android.package-archive")
            self.send_header("Content-Length", str(os.fstat(apk.fileno()).st_size))
            self.send_header("Content-Disposition", "attachment; filename=" + filename)
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            if include_body:
                try:
                    shutil.copyfileobj(apk, self.wfile)
                except (BrokenPipeError, ConnectionResetError):
                    pass


def response_headers(content_type, body):
    return {
        "Content-Type": content_type, "Content-Length": str(len(body)),
        "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
        "Referrer-Policy": "no-referrer", "X-Frame-Options": "DENY",
    }


def handshake(host, port, web=None, proxy_origin=None, tailscale_user=None):
    def process_request(connection, request):
        if tailscale_user and request.headers.get_all("Tailscale-User-Login") != [tailscale_user]:
            return connection.respond(HTTPStatus.FORBIDDEN, "This room is private\n")

        path = urlsplit(request.path).path
        if path not in {"/ws", "/ws/android", "/"} or not request.headers.get("Upgrade"):
            if web is None:
                return connection.respond(HTTPStatus.NOT_FOUND, "WebSocket endpoint: /ws\n")
            status, content_type, body = web.response(path)
            response = connection.respond(status, "")
            response.body = body
            for key, value in response_headers(content_type, body).items():
                if key in response.headers:
                    del response.headers[key]
                response.headers[key] = value
            return response

        origins = request.headers.get_all("Origin")
        if not origins:
            return None
        if proxy_origin:
            allowed = origins == [proxy_origin]
        else:
            hosts = {host.lower()}
            if host == "127.0.0.1":
                hosts.add("localhost")
            allowed = len(origins) == 1 and origins[0] in {
                f"http://{name}{':' + str(port) if port != 80 else ''}" for name in hosts
            }
        if not allowed:
            return connection.respond(HTTPStatus.FORBIDDEN, "Unexpected browser origin\n")
        return None

    return process_request


async def run(args, ui, history):
    room = Room(history, args.agent)
    proxy_mode = args.proxy_origin is not None
    ws_port = args.port if proxy_mode else (args.ws_port or args.port + 1)
    web = Web(history, ui, None if proxy_mode else ws_port)
    process_request = handshake(
        args.host, args.port, web if proxy_mode else None, args.proxy_origin, args.tailscale_user,
    )
    async with serve(room.connect, args.host, ws_port, process_request=process_request, max_size=128_000):
        if proxy_mode:
            LOG.info("room on %s:%d behind %s", args.host, args.port, args.proxy_origin)
            if args.android_apk is None:
                await asyncio.get_running_loop().create_future()
            else:
                with ThreadingHTTPServer(("127.0.0.1", args.android_download_port), DownloadHandler) as downloads:
                    downloads.owner = args.tailscale_user
                    downloads.apk_path = args.android_apk
                    downloads.private_apk_path = args.android_private_apk
                    worker = threading.Thread(target=downloads.serve_forever, daemon=True)
                    worker.start()
                    try:
                        await asyncio.get_running_loop().create_future()
                    finally:
                        downloads.shutdown()
                        worker.join()
            return
        with ThreadingHTTPServer((args.host, args.port), Handler) as httpd:
            httpd.web = web
            worker = threading.Thread(target=httpd.serve_forever, daemon=True)
            worker.start()
            LOG.info("room on %s (HTTP %d, WebSocket %d)", args.host, args.port, ws_port)
            try:
                await asyncio.get_running_loop().create_future()
            finally:
                httpd.shutdown()
                worker.join()


def main():
    parser = argparse.ArgumentParser(description="Hermes Mesh room")
    parser.add_argument("--port", type=int, default=int(os.environ.get("HERMES_CHAT_PORT", "8123")))
    parser.add_argument("--ws-port", type=int, help="WebSocket port (standalone default: --port + 1)")
    parser.add_argument("--host", default=os.environ.get("HERMES_CHAT_HOST", "127.0.0.1"))
    parser.add_argument("--history", type=Path, help="Save the latest 200 room messages in this SQLite file")
    parser.add_argument("--agent", action="append", default=[], help="Known bridge name. Repeat per agent.")
    parser.add_argument("--proxy-origin", help="Serve HTTP and WebSockets on one loopback port behind this origin")
    parser.add_argument("--tailscale-user", default=os.environ.get("HERMES_CHAT_TAILSCALE_USER"))
    parser.add_argument("--android-apk", type=Path, help="Serve this APK to the authorized Tailscale account")
    parser.add_argument("--android-private-apk", type=Path, help="Optional side-by-side Android APK")
    parser.add_argument("--android-download-port", type=int, default=18125)
    args = parser.parse_args()
    if args.android_private_apk is not None and args.android_apk is None:
        parser.error("--android-private-apk requires --android-apk")
    if args.android_apk is not None and not args.proxy_origin:
        parser.error("Android downloads require private proxy mode")
    if args.proxy_origin:
        if args.host != "127.0.0.1" or args.ws_port is not None or not args.tailscale_user:
            parser.error("proxy mode requires loopback, one port, and an allowed Tailscale user")
        args.proxy_origin = args.proxy_origin.rstrip("/")
    elif args.tailscale_user:
        parser.error("Tailscale identity requires proxy mode")
    elif not 1 <= (args.ws_port or args.port + 1) <= 65535 or args.ws_port == args.port:
        parser.error("HTTP and WebSocket ports must be distinct and between 1 and 65535")
    if not 1 <= args.port <= 65535:
        parser.error("invalid HTTP port")

    ui_path = ASSETS / "ui_11551038.html"
    if not ui_path.is_file():
        ui_path = ASSETS / "ui.html"
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    history = History(args.history)
    try:
        asyncio.run(run(args, ui_path.read_bytes(), history))
    except KeyboardInterrupt:
        pass
    finally:
        history.close()


if __name__ == "__main__":
    main()
