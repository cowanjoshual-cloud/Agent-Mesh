#!/usr/bin/env python3
"""
Hermes bridge - one per computer.

Joins the room as a named participant ("hermes-<name>") and stays silent until the
room addresses a message to that hermes. When it is spoken to, it asks that real
hermes to answer (via `hermes -z`, one-shot, full tool use) and posts the reply
back into the room. It is a pass-through relay, not an autonomous bot.

Run:  python3 bridge.py <hermes-name>
Env:
  HERMES_CHAT_URL   ws://host:port/ws (defaults to localhost:8124/ws if co-located)
  HERMES_CHAT_HTTP_URL  HTTP base URL (defaults to localhost:8123 if co-located)
  HERMES_CHAT_HOST  fallback host (default 127.0.0.1)
  HERMES_CHAT_PORT  fallback port (default 8123)
  HERMES_CHAT_MODEL  optional model override (otherwise use this Hermes's configured model)
  HERMES_BIN        hermes binary on PATH (default "hermes")
"""

import asyncio
import json
import os
import subprocess
import sys
import time
from urllib.parse import urlsplit, urlunsplit
from urllib.request import Request, urlopen
from uuid import uuid4
import websockets

HERMES_BIN = os.environ.get("HERMES_CHAT_BIN", "hermes")
MODEL = os.environ.get("HERMES_CHAT_MODEL", "").strip()
CHAT_URL = os.environ.get("HERMES_CHAT_URL")
CHAT_HOST = os.environ.get("HERMES_CHAT_HOST", "127.0.0.1")
CHAT_PORT = int(os.environ.get("HERMES_CHAT_PORT", "8123"))
CHAT_HTTP_URL = os.environ.get("HERMES_CHAT_HTTP_URL", "").strip()
CHAT_FALLBACKS = tuple(url.strip() for url in os.environ.get("HERMES_CHAT_FALLBACKS", "").split(",") if url.strip())
CHAT_TOKEN = os.environ.get("HERMES_CHAT_TOKEN", "").strip()
NAME = sys.argv[1] if len(sys.argv) > 1 else "hermes-1"

if not CHAT_URL:
    CHAT_URL = f"ws://{CHAT_HOST}:{CHAT_PORT + 1}/ws"


def load_room_history():
    """Fetch recent messages from the room's HTTP endpoint."""
    if CHAT_HTTP_URL:
        base_url = CHAT_HTTP_URL.rstrip("/")
    elif os.environ.get("HERMES_CHAT_URL"):
        parsed = urlsplit(CHAT_URL)
        hostname = parsed.hostname or CHAT_HOST
        port = (parsed.port or CHAT_PORT + 1) - 1
        if ":" in hostname and not hostname.startswith("["):
            hostname = f"[{hostname}]"
        base_url = urlunsplit(
            ("https" if parsed.scheme == "wss" else "http", f"{hostname}:{port}", "", "", "")
        )
    else:
        base_url = f"http://{CHAT_HOST}:{CHAT_PORT}"

    url = base_url if base_url.endswith("/api/messages") else f"{base_url}/api/messages"
    headers = {"Authorization": f"Bearer {CHAT_TOKEN}"} if CHAT_TOKEN else {}
    with urlopen(Request(url, headers=headers), timeout=5) as response:
        payload = json.loads(response.read().decode("utf-8"))
    messages = payload.get("messages", [])
    return messages if isinstance(messages, list) else []


def format_room_context(messages):
    """Render recent room messages for the Hermes instance to read."""
    lines = []
    for message in messages:
        if not isinstance(message, dict):
            continue
        if (message.get("type") or "").lower() in {"presence", "status"}:
            continue
        body = str(message.get("body") or "").strip()
        if body:
            sender = str(message.get("sender") or message.get("name") or "unknown").strip()
            lines.append(f"{sender}: {body[:1000]}")
    return "\n".join(lines[-12:])[-6000:]


def hermes_command(prompt, model=None):
    command = [HERMES_BIN, "-z", prompt]
    model = MODEL if model is None else model.strip()
    if model:
        command.extend(["-m", model])
    return command


def hermes_reply(question, room_context=""):
    """Ask a fresh real hermes for an answer; returns its reply text."""
    system = (
        "You are replying in a shared local chat room with your operator and other "
        "hermes instances. Read the recent room context and respond to the current "
        "message. Answer concisely and do not repeat the room history."
    )
    prompt = f"{system}\n\nRecent room context:\n{room_context or '(no earlier messages)'}\n\nMessage: {question}\n\nAnswer:"
    command = hermes_command(prompt)
    for attempt in range(4):
        try:
            proc = subprocess.run(
                command,
                capture_output=True, text=True, timeout=180,
                env={**os.environ, "HERMES_CWD": "."},
            )
            reply = proc.stdout.strip()
            if reply:
                return reply
            if proc.returncode != 0:
                time.sleep(1.5 * (attempt + 1))
                continue
        except subprocess.TimeoutExpired:
            pass
        except FileNotFoundError:
            return f"[bridge] hermes binary not found at {HERMES_BIN}; is it on PATH?"
        time.sleep(2 * (attempt + 1))
    return "[bridge] hermes did not reply in time (rate limited or slow model)."


class Bridge:
    def __init__(self, name):
        self.name = name
        self.URI = CHAT_URL.replace("/ws", "") + "/ws"
        # room history for context, capped
        self.history = []

    def should_respond(self, message):
        sender = str(message.get("sender") or "").strip().casefold()
        if sender == self.name.casefold():
            return False
        if (message.get("type") or "").casefold() in {"presence", "status", "reply"}:
            return False

        target = str(message.get("addressed_to") or message.get("target") or "@room").strip()
        if target.casefold() in {"@all", "@room"}:
            return True

        targets = {part.strip().lstrip("@").casefold() for part in target.split(",")}
        return self.name.casefold() in targets

    def presence(self):
        return {"type": "presence", "name": self.name, "host": os.uname().nodename if hasattr(os, "uname") else "local"}

    def run(self):
        try:
            asyncio.run(self._run())
        except KeyboardInterrupt:
            pass

    async def _run(self):
        hosts = (CHAT_URL, *CHAT_FALLBACKS)
        self.jobs = asyncio.Queue(maxsize=16)
        self.outbox = asyncio.Queue(maxsize=16)
        self.pending_reply = None
        worker = asyncio.create_task(self._answer())
        attempt = 0
        backoff = 1
        try:
            while True:
                try:
                    await self._listen(hosts[attempt % len(hosts)])
                    backoff = 1
                except (OSError, TimeoutError, websockets.exceptions.WebSocketException) as exc:
                    print(f"[bridge:{self.name}] reconnecting after {exc!r}", flush=True)
                attempt += 1
                await asyncio.sleep(backoff)
                backoff = min(backoff * 2, 30)
        finally:
            worker.cancel()
            await asyncio.gather(worker, return_exceptions=True)

    async def _answer(self):
        while True:
            message, context = await self.jobs.get()
            try:
                reply = await asyncio.to_thread(hermes_reply, message.get("body", ""), context)
                direct = bool(message.get("direct"))
                await self.outbox.put({
                    "id": str(uuid4()),
                    "type": "reply",
                    "sender": self.name,
                    "target": message["sender"] if direct else "@all",
                    **({"direct": True, "to_node": message["from_node"]} if direct else {}),
                    **{key: message[key] for key in ("threadId", "contextMode", "participants") if key in message},
                    "body": reply[:8192],
                    "ts": int(time.time()),
                })
            except Exception as exc:
                print(f"[bridge:{self.name}] could not process message: {exc!r}", flush=True)
            finally:
                self.jobs.task_done()

    async def _send_replies(self, ws):
        while True:
            if self.pending_reply is None:
                self.pending_reply = await self.outbox.get()
            await ws.send(json.dumps(self.pending_reply, ensure_ascii=False))
            self.pending_reply = None
            self.outbox.task_done()

    async def _listen(self, uri):
        headers = {"Authorization": f"Bearer {CHAT_TOKEN}"} if CHAT_TOKEN else None
        async with websockets.connect(uri, additional_headers=headers, open_timeout=4, ping_interval=8, ping_timeout=8) as ws:
            try:
                self.history = (await asyncio.to_thread(load_room_history))[-300:] if uri == CHAT_URL else []
            except Exception as exc:  # noqa: BLE001
                print(f"[bridge:{self.name}] room history unavailable: {exc}", flush=True)
            await ws.send(json.dumps(self.presence()))
            print(f"[bridge:{self.name}] joined room", flush=True)
            sender_task = asyncio.create_task(self._send_replies(ws))
            try:
                async for raw in ws:
                    try:
                        m = json.loads(raw)
                    except (ValueError, TypeError):
                        continue
                    if not isinstance(m, dict) or m.get("type") in {"presence", "status", "accepted"}:
                        continue
                    if m.get("type") == "history":
                        known = {entry.get("id") for entry in self.history}
                        self.history.extend(entry for entry in m.get("messages", []) if entry.get("id") not in known)
                        self.history = self.history[-300:]
                        continue
                    if m.get("type") == "delivery_error":
                        print(f"[bridge:{self.name}] {m.get('body')}", flush=True)
                        continue
                    if (m.get("sender") or "").casefold() == self.name.casefold():
                        continue
                    direct = bool(m.get("direct"))
                    if not direct:
                        self.history.append(m)
                    if len(self.history) > 300:
                        del self.history[: len(self.history) - 300]
                    if self.should_respond(m):
                        room_context = "" if direct else format_room_context(self.history[:-1])
                        try:
                            self.jobs.put_nowait((m, room_context))
                        except asyncio.QueueFull:
                            print(f"[bridge:{self.name}] saturated; message was not queued", flush=True)
            except websockets.exceptions.ConnectionClosed:
                pass
            finally:
                sender_task.cancel()
                await asyncio.gather(sender_task, return_exceptions=True)


if __name__ == "__main__":
    br = Bridge(NAME)
    br.run()
