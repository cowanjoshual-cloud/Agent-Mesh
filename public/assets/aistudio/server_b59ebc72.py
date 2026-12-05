#!/usr/bin/env python3
"""Run a Hermes Mesh room host and link it to its configured peers."""

import argparse
import asyncio
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import logging
import os
import random
from pathlib import Path
import time
from urllib.parse import parse_qs, urlencode, urlsplit
from uuid import NAMESPACE_URL, uuid4, uuid5

from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

from mesh_peer import HISTORY_PAGE_BYTES, Journal, authorized_peer, matches_identity, mesh_config, public_event, request_peer

LOG = logging.getLogger("hermes-room")
UI = Path(__file__).with_name("ui.html")
if not UI.exists():
    UI = Path(__file__).with_name("ui_11551038.html")


@dataclass
class Room:
    node: str
    peers: dict
    journal: Journal
    identities: dict = field(default_factory=dict)
    clients: dict = field(default_factory=dict)
    remote_presence: dict = field(default_factory=dict)
    direct_receipts: dict = field(default_factory=dict)

    async def send(self, ws, message):
        try:
            await asyncio.wait_for(ws.send(json.dumps(message, ensure_ascii=False)), 3)
            return True
        except (ConnectionClosed, TimeoutError):
            return False

    async def broadcast(self, message):
        await asyncio.gather(*(self.send(ws, message) for ws in tuple(self.clients)))

    async def send_history(self, messages, ws=None):
        page = []
        byte_count = 0
        for event in messages:
            size = len(json.dumps(event, ensure_ascii=False).encode())
            if page and byte_count + size > HISTORY_PAGE_BYTES:
                envelope = {"type": "history", "messages": page}
                if ws is None:
                    await self.broadcast(envelope)
                else:
                    await self.send(ws, envelope)
                page, byte_count = [], 0
            page.append(event)
            byte_count += size
        if ws is None:
            if page:
                await self.broadcast({"type": "history", "messages": page})
        else:
            await self.send(ws, {"type": "history", "messages": page})

    def presence(self):
        return [presence for presence in self.clients.values() if presence]

    def snapshot(self, after=None, epoch=None):
        page = {"messages": self.journal.snapshot()} if after is None else self.journal.peer_page(after, epoch)
        return {**page, "presence": self.presence()}

    async def sync_peer(self, name, peer):
        state_key = "peer:" + name
        cursor, epoch = self.journal.load_state(state_key) or (0, "")
        try:
            # Bound work per round so a busy peer cannot monopolize synchronization.
            for _ in range(5):
                query = urlencode({"after": cursor, "epoch": epoch})
                snapshot = await asyncio.to_thread(request_peer, peer, "/mesh/room?" + query)
                presence = {p["name"]: {**p, "node": name} for p in snapshot["presence"]}
                if snapshot.get("gap"):
                    LOG.warning("History gap or journal reset while syncing peer %s", name)
                state = None
                if "cursor" in snapshot:
                    cursor, epoch = snapshot["cursor"], snapshot["epoch"]
                    state = [cursor, epoch]
                events = self.journal.apply_peer_page(
                    (event for event in snapshot["messages"] if public_event(event)),
                    state_key,
                    state,
                )
                historical = [event for event in events if event["ts"] < time.time() - 15]
                if historical:
                    await self.send_history(historical)
                for event in events:
                    if event not in historical:
                        await self.broadcast(event)
                if not snapshot.get("more"):
                    break
            else:
                LOG.info("History catch-up for %s will continue in the next sync round", name)
            LOG.debug("Peer %s cursor %s; events behind %s; visible participants %s",
                      name, cursor, snapshot.get("remaining", "unknown"), len(presence))
        except (OSError, ValueError, TypeError, KeyError, AttributeError):
            presence = {}

        previous = self.remote_presence.get(name, {})
        self.remote_presence[name] = presence
        for participant in previous.keys() - presence.keys():
            await self.broadcast({**previous[participant], "online": False})
        for participant, entry in presence.items():
            if previous.get(participant) != entry:
                await self.broadcast(entry)

    async def sync(self):
        while True:
            await asyncio.gather(*(self.sync_peer(name, peer) for name, peer in self.peers.items()))
            await asyncio.sleep(random.uniform(1.8, 2.2))

    async def deliver_direct(self, source, message):
        target = message.get("target")
        if not isinstance(target, str) or not target or len(target) > 80:
            return False
        if not public_event({**message, "target": "@all", "direct": False, "contextMode": None}):
            return False
        if message["sender"].casefold() not in self.identities or target.casefold() not in self.identities:
            return False
        receipt = (message["sender"].casefold(), message["id"])
        now = time.monotonic()
        self.direct_receipts = {key: record for key, record in self.direct_receipts.items()
                                if now - record[0] < 600}
        if receipt in self.direct_receipts:
            return await asyncio.shield(self.direct_receipts[receipt][1])
        recipients = [ws for ws, p in self.clients.items()
                      if p and p["dm"] and p["name"].casefold() == target.casefold()]
        if not recipients:
            return False
        event = {**message, "direct": True, "from_node": source, "to_node": self.node}
        delivery = asyncio.create_task(self.send(recipients[0], event))
        self.direct_receipts[receipt] = (now, delivery)
        delivered = await asyncio.shield(delivery)
        if not delivered:
            self.direct_receipts.pop(receipt, None)
        return delivered

    async def route(self, ws, message):
        sender = self.clients[ws]
        if not sender:
            await self.send(ws, {"type": "delivery_error", "client_id": message.get("id"),
                                 "body": "Join the room with a valid name before sending."})
            return
        target = message.get("target")
        if not isinstance(target, str):
            return
        event = {"type": message.get("type", "chat"), "sender": sender["name"],
                 "target": target, "body": message.get("body"), "ts": int(time.time()),
                 "id": str(uuid4())}
        client_id = message.get("id")
        if not isinstance(client_id, str) or not 0 < len(client_id) <= 160:
            client_id = None
        if not public_event({**event, "target": "@all", "contextMode": None}):
            await self.send(ws, {"type": "delivery_error", "client_id": client_id,
                                 "body": "Message rejected. Use 1 to 8,192 characters."})
            return
        if client_id:
            event["id"] = str(uuid5(NAMESPACE_URL, json.dumps([sender["name"].casefold(), client_id])))
        thread = message.get("threadId")
        if isinstance(thread, str) and 0 < len(thread) <= 128:
            event["threadId"] = thread
        mode = message.get("contextMode")
        if mode in ("ALL_HANDS", "MULTI_SELECT", "AGENT_DM", "JARVIS"):
            event["contextMode"] = mode
        participants = message.get("participants")
        if isinstance(participants, list) and len(participants) <= 8 and all(
            isinstance(name, str) and 0 < len(name) <= 80 for name in participants
        ):
            event["participants"] = participants
        if isinstance(message.get("resetContext"), bool):
            event["resetContext"] = message["resetContext"]
        if message.get("direct") or message.get("contextMode") == "AGENT_DM":
            target = target.strip().removeprefix("@")
            event["target"] = target
            requested = message.get("to_node")
            hosts = {entry["node"] for entry in self.presence()
                     if entry["dm"] and entry["name"].casefold() == target.casefold()}
            hosts.update(peer for peer, entries in self.remote_presence.items()
                         if any(entry.get("dm") and name.casefold() == target.casefold()
                                for name, entry in entries.items()))
            node = None
            delivered = False
            if sender["dm"] and target.casefold() in self.identities:
                destinations = [requested] if isinstance(requested, str) and requested in hosts else []
                if len(hosts) == 1 and not destinations:
                    destinations.extend(hosts)
                for node in destinations:
                    if node == self.node:
                        delivered = await self.deliver_direct(self.node, event)
                    elif node in self.peers:
                        try:
                            result = await asyncio.to_thread(request_peer, self.peers[node], "/mesh/direct", event)
                            delivered = result.get("delivered") is True
                        except (OSError, ValueError, TypeError, AttributeError):
                            pass
                    if delivered:
                        break
            if delivered:
                await self.send(ws, {**event, "direct": True, "from_node": self.node, "to_node": node})
            else:
                await self.send(ws, {"type": "delivery_error", "body": "Direct delivery could not be confirmed.",
                                     "target": target, "to_node": node, "draft": event["body"],
                                     "client_id": client_id})
                return
        elif target in ("@all", "@room"):
            if self.journal.add(event):
                await self.broadcast(event)
        else:
            # Addressed room messages retain their shared-room behavior.
            event["addressed_to"] = target
            event["target"] = "@all"
            if self.journal.add(event):
                await self.broadcast(event)
        if client_id:
            await self.send(ws, {"type": "accepted", "client_id": client_id})

    async def handle(self, ws):
        if urlsplit(ws.request.path).path != "/ws":
            await ws.close(1008, "Unknown path")
            return
        origin = ws.request.headers.get("Origin")
        if origin:
            browser_host = urlsplit(origin).hostname
            socket_host = urlsplit("//" + ws.request.headers["Host"]).hostname
            peer_hosts = {urlsplit(peer["http"]).hostname for peer in self.peers.values()}
            if not browser_host or browser_host not in (peer_hosts | {socket_host}):
                await ws.close(1008, "Unrecognized browser origin")
                return
        self.clients[ws] = None
        try:
            await self.send_history(self.journal.snapshot(), ws)
            for entry in self.presence() + [p for group in self.remote_presence.values() for p in group.values()]:
                await self.send(ws, entry)
            async for raw in ws:
                try:
                    message = json.loads(raw)
                    if not isinstance(message, dict):
                        continue
                    if message.get("type") == "presence":
                        name = message.get("name")
                        if not isinstance(name, str) or not name.strip() or len(name) > 80:
                            continue
                        name = name.strip()
                        digest = self.identities.get(name.casefold())
                        header = ws.request.headers.get("Authorization", "")
                        candidate = message.get("credential") or header.removeprefix("Bearer ")
                        if (digest is not None and not matches_identity(digest, candidate)) or (digest is None and candidate):
                            await self.send(ws, {"type": "delivery_error", "body": "This name requires a valid room credential."})
                            continue
                        if any(p and p["name"].casefold() == name.casefold() for other, p in self.clients.items()
                               if other != ws):
                            await self.send(ws, {"type": "delivery_error", "body": "That name is already in use on this host."})
                            continue
                        previous = self.clients[ws]
                        if previous and previous["name"] != name:
                            await self.broadcast({**previous, "online": False})
                        presence = {"type": "presence", "name": name, "host": self.node,
                                    "node": self.node, "online": True, "dm": digest is not None}
                        self.clients[ws] = presence
                        await self.broadcast(presence)
                    else:
                        await self.route(ws, message)
                except (ValueError, TypeError):
                    continue
        except ConnectionClosed:
            pass
        finally:
            presence = self.clients.pop(ws)
            if presence:
                await self.broadcast({**presence, "online": False})


def handler_for(room, loop, ws_port):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(5)

        def reply(self, status, body, content_type="application/json"):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def json(self, status, body):
            self.reply(status, json.dumps(body, ensure_ascii=False).encode())

        def do_GET(self):
            path = urlsplit(self.path).path
            if path == "/":
                # Metadata here is public room configuration. Pair tokens stay server-side.
                settings = json.dumps({"node": room.node, "port": ws_port,
                                       "peers": [p["ws"] for p in room.peers.values()]})
                html = UI.read_text(encoding="utf-8-sig").replace(
                    "</head>", '<script type="application/json" id="mesh-config">' +
                    settings.replace("<", "\\u003c") + "</script></head>")
                self.reply(200, html.encode(), "text/html; charset=utf-8")
            elif path == "/api/hosts":
                self.json(200, {"peers": [{"http": p["http"], "ws": p["ws"]} for p in room.peers.values()]})
            elif path == "/api/messages":
                async def history():
                    return room.journal.snapshot()

                messages = asyncio.run_coroutine_threadsafe(history(), loop).result(4)
                self.json(200, {"messages": messages, "count": len(messages)})
            elif path == "/mesh/room":
                if authorized_peer(room.peers, self.headers.get("Authorization", "")) is None:
                    self.json(401, {"error": "unauthorized"})
                    return

                query = parse_qs(urlsplit(self.path).query)
                try:
                    after = int(query["after"][0]) if "after" in query else None
                    if after is not None and not 0 <= after <= 2**63 - 1:
                        raise ValueError
                except ValueError:
                    self.json(400, {"error": "invalid cursor"})
                    return

                async def snapshot():
                    return room.snapshot(after, query.get("epoch", [""])[0])

                self.json(200, asyncio.run_coroutine_threadsafe(snapshot(), loop).result(4))
            else:
                self.json(404, {"error": "not found"})

        def do_POST(self):
            if self.path != "/mesh/direct":
                self.json(404, {"error": "not found"})
                return
            source = authorized_peer(room.peers, self.headers.get("Authorization", ""))
            if source is None:
                self.json(401, {"error": "unauthorized"})
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= 65536:
                    self.json(413, {"error": "invalid payload length"})
                    return
                message = json.loads(self.rfile.read(size))
                if not isinstance(message, dict):
                    raise ValueError
            except (ValueError, OSError):
                self.json(400, {"error": "invalid message"})
                return
            result = asyncio.run_coroutine_threadsafe(room.deliver_direct(source, message), loop)
            self.json(200, {"delivered": result.result(4)})

        def log_message(self, fmt, *args):
            LOG.debug(fmt, *args)

    return Handler


async def run(args):
    node, peers, identities = mesh_config(args.mesh_config) if args.mesh_config else ("local", {}, {})
    if peers and args.host in ("0.0.0.0", "::"):
        raise ValueError("Bind a federated room to the machine's Tailscale IP")
    room = Room(node, peers, Journal(args.database), identities=identities)
    if args.history_file:
        for message in json.loads(Path(args.history_file).read_text(encoding="utf-8-sig"))["messages"]:
            if isinstance(message, dict):
                message = {**message, "id": message.get("id") or str(uuid4())}
                if public_event(message):
                    room.journal.add(message)
    ws_port = args.ws_port or args.port + 1
    async with serve(room.handle, args.host, ws_port, ping_interval=8, ping_timeout=8,
                     max_size=65536, close_timeout=2):
        import threading

        http = ThreadingHTTPServer((args.host, args.port),
                                   handler_for(room, asyncio.get_running_loop(), ws_port))
        thread = threading.Thread(target=http.serve_forever, daemon=True)
        thread.start()
        LOG.info("Hosting %s at %s:%s, WebSocket port %s", node, args.host, args.port, ws_port)
        try:
            await room.sync()
        finally:
            await asyncio.to_thread(http.shutdown)
            http.server_close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mesh-config", default=os.environ.get("HERMES_MESH_CONFIG"))
    parser.add_argument("--host", default=os.environ.get("HERMES_CHAT_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("HERMES_CHAT_PORT", "8123")))
    parser.add_argument("--ws-port", type=int)
    parser.add_argument("--database", default="room.sqlite")
    parser.add_argument("--history-file")
    logging.basicConfig(level=logging.INFO)
    try:
        asyncio.run(run(parser.parse_args()))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
