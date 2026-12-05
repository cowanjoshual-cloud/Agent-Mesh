"""Peer configuration and durable public-room history for Hermes Mesh."""

import hmac
import json
import sqlite3
import time
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def mesh_config(path):
    config = json.loads(Path(path).read_text(encoding="utf-8-sig"))
    node = config["node"]
    peers = config["peers"]
    tokens = set()
    if not isinstance(node, str) or not node or node in peers:
        raise ValueError("Configure a unique local node name")
    for peer in peers.values():
        token = peer["token"]
        if len(token) < 32 or token in tokens or not token.isascii():
            raise ValueError("Use a distinct random token of at least 32 ASCII characters per peer")
        tokens.add(token)
        for field, schemes in (("http", ("http", "https")), ("ws", ("ws", "wss"))):
            parts = urlsplit(peer[field])
            if parts.scheme not in schemes or not parts.hostname or parts.username or parts.password:
                raise ValueError(f"Invalid peer {field} URL")
    return node, peers


def request_peer(peer, path, payload=None):
    data = None if payload is None else json.dumps(payload).encode()
    request = Request(peer["http"].rstrip("/") + path, data, {
        "Authorization": "Bearer " + peer["token"],
        "Content-Type": "application/json",
    })
    with build_opener(NoRedirect).open(request, timeout=3) as response:
        return json.loads(response.read(8_000_000))


def authorized_peer(peers, authorization):
    return next((name for name, peer in peers.items()
                 if hmac.compare_digest(("Bearer " + peer["token"]).encode(),
                                        authorization.encode())), None)


class Journal:
    def __init__(self, path, capacity=1000):
        self.path = path
        self.capacity = capacity
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("CREATE TABLE IF NOT EXISTS room "
                        "(id TEXT PRIMARY KEY, ts INTEGER NOT NULL, payload TEXT NOT NULL)")
        self.db.commit()

    def add(self, message):
        with self.db:
            result = self.db.execute("INSERT OR IGNORE INTO room VALUES (?, ?, ?)",
                                     (message["id"], message["ts"], json.dumps(message)))
            self.db.execute("DELETE FROM room WHERE id IN (SELECT id FROM room "
                            "ORDER BY ts DESC, id DESC LIMIT -1 OFFSET ?)", (self.capacity,))
            return result.rowcount == 1

    def snapshot(self, limit=200):
        rows = self.db.execute("SELECT payload FROM room ORDER BY ts DESC, id DESC LIMIT ?", (limit,))
        return [json.loads(row[0]) for row in reversed(rows.fetchall())]


def public_event(message):
    return (isinstance(message, dict) and message.get("target") in ("@all", "@room")
            and not message.get("direct") and message.get("contextMode") != "AGENT_DM"
            and message.get("type") in ("chat", "reply")
            and isinstance(message.get("id"), str) and 0 < len(message["id"]) <= 160
            and isinstance(message.get("body"), str) and 0 < len(message["body"]) <= 8192
            and isinstance(message.get("sender"), str) and 0 < len(message["sender"]) <= 80
            and type(message.get("ts")) is int and 0 < message["ts"] <= time.time() + 300)
