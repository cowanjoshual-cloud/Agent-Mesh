#!/usr/bin/env python3
"""
Hermes bridge — one per computer.

Joins the room as a named participant ("hermes-<name>") and stays silent until the
room addresses a message to that hermes. When it is spoken to, it asks that real
hermes to answer (via `hermes -z`, one-shot, full tool use) and posts the reply
back into the room. It is a pass-through relay, not an autonomous bot.

Run:  python3 bridge.py <hermes-name>
Env:
  HERMES_CHAT_URL   ws://host:port (defaults to localhost:8123 if server is co-located)
  HERMES_CHAT_HOST  fallback host (default 127.0.0.1)
  HERMES_CHAT_PORT  fallback port (default 8123)
  HERMES_MODEL      hermes model to ask (default upstage/solar-mini4:free)
  HERMES_BIN        hermes binary on PATH (default "hermes")
"""

import asyncio
import json
import os
import subprocess
import sys
import time
import websockets

NAME = sys.argv[1] if len(sys.argv) > 1 else "hermes-1"

HERMES_BIN = os.environ.get("HERMES_CHAT_BIN", "hermes")
MODEL = os.environ.get("HERMES_CHAT_MODEL", "upstage/solar-mini4:free")
CHAT_URL = os.environ.get("HERMES_CHAT_URL")
CHAT_HOST = os.environ.get("HERMES_CHAT_HOST", "127.0.0.1")
CHAT_PORT = int(os.environ.get("HERMES_CHAT_PORT", "8123"))
CHAT_TOKEN = os.environ.get("HERMES_CHAT_TOKEN", "").strip()
NAME = sys.argv[1] if len(sys.argv) > 1 else "hermes-1"

if not CHAT_URL:
    CHAT_URL = f"ws://{CHAT_HOST}:{CHAT_PORT}/ws"


def hermes_reply(question):
    """Ask a fresh real hermes for an answer; returns its reply text."""
    system = (
        "You are replying in a shared local chat room with your operator and other "
        "hermes instances. Answer concisely. If asked a direct question, answer it. "
        "Do not repeat the room history; continue the conversation naturally."
    )
    prompt = f"{system}\n\nQuestion: {question}\n\nAnswer:"
    for attempt in range(4):
        try:
            proc = subprocess.run(
                [HERMES_BIN, "-z", prompt, "-m", MODEL],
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

    def presence(self):
        return {"type": "presence", "name": self.name, "host": os.uname().nodename if hasattr(os, "uname") else "local"}

    def run(self):
        uri = CHAT_URL
        backoff = 3
        while True:
            try:
                asyncio.run(self._listen(uri))
                backoff = 3
            except KeyboardInterrupt:
                break
            except Exception as exc:  # noqa: BLE001
                import traceback
                traceback.print_exc()
                print(f"[bridge:{self.name}] connection error: {exc!r}; reconnecting in {backoff}s", flush=True)
                time.sleep(backoff)
                backoff = min(backoff * 2, 30)

    async def _listen(self, uri):
        headers = {"Authorization": f"Bearer {CHAT_TOKEN}"} if CHAT_TOKEN else None
        async with websockets.connect(uri, additional_headers=headers, ping_interval=20, ping_timeout=30) as ws:
            await ws.send(json.dumps(self.presence()))
            print(f"[bridge:{self.name}] joined room", flush=True)
            try:
                async for raw in ws:
                    try:
                        m = json.loads(raw)
                    except (ValueError, TypeError):
                        continue
                    self.history.append(m)
                    if len(self.history) > 300:
                        del self.history[: len(self.history) - 300]
                    target = m.get("target", "@room")
                    if target == self.name:
                        reply = await asyncio.to_thread(hermes_reply, m.get("body", ""))
                        await ws.send(json.dumps({
                            "type": "reply",
                            "sender": self.name,
                            "target": "@all",
                            "body": reply,
                            "ts": int(time.time()),
                        }))
                        print(f"[bridge:{self.name}] replied -> {reply[:90]}", flush=True)
            except websockets.exceptions.ConnectionClosed:
                pass


if __name__ == "__main__":
    br = Bridge(NAME)
    br.run()
