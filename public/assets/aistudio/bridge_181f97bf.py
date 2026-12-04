#!/usr/bin/env python3
"""Connect a locally configured Hermes to a private Mesh room."""

import argparse
import asyncio
import json
import logging
import os
import subprocess
from logging.handlers import RotatingFileHandler
from pathlib import Path

from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed

LOG = logging.getLogger("hermes-mesh-bridge")


def hermes_reply(executable, body, context):
    model = os.environ.get("HERMES_CHAT_MODEL", "").strip()
    prompt = (
        "You are responding as yourself in your operator's private Hermes Mesh room. "
        "Reply to the current message. Use recent turns only as conversation context."
    )
    if context:
        prompt += "\n\nRecent turns: " + json.dumps(context, ensure_ascii=False)
    prompt += "\n\nCurrent message:\n" + body
    command = [executable, "-z", prompt]
    if model:
        command.extend(["-m", model])
    try:
        result = subprocess.run(
            command, cwd=Path.home(), capture_output=True, encoding="utf-8", errors="replace",
            timeout=180, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except subprocess.TimeoutExpired:
        LOG.warning("Hermes request timed out")
        return "Hermes took too long to reply. You can send a new message.", True
    except OSError as exc:
        LOG.warning("Could not start Hermes: %s", exc)
        return "The bridge could not start Hermes on this device.", True
    if result.returncode != 0 or not result.stdout.strip():
        LOG.warning("Hermes returned without a usable answer (exit %d)", result.returncode)
        return "Hermes could not answer on this device. Check its local model or sign-in.", True
    return result.stdout.strip(), False


async def relay(name, url, token, executable):
    headers = {"Authorization": f"Bearer {token}"} if token else None
    delay = 2
    while True:
        try:
            async with connect(url, additional_headers=headers, open_timeout=10) as socket:
                await socket.send(json.dumps({"type": "presence", "name": name}))
                LOG.info("%s connected to the room", name)
                async for raw in socket:
                    delay = 2
                    try:
                        data = json.loads(raw)
                    except (ValueError, TypeError):
                        continue
                    if (
                        not isinstance(data, dict) or data.get("type") != "request"
                        or data.get("target") != name or not isinstance(data.get("body"), str)
                        or not isinstance(data.get("id"), str)
                    ):
                        continue
                    LOG.info("answering room message %s", data["id"])
                    reply, failed = await asyncio.to_thread(
                        hermes_reply, executable, data["body"], data.get("context", []),
                    )
                    await socket.send(json.dumps({
                        "type": "reply", "reply_to": data["id"], "body": reply[:8000], "failed": failed,
                    }))
                    LOG.info("room message %s %s", data["id"], "failed" if failed else "answered")
        except (OSError, TimeoutError, ConnectionClosed) as exc:
            LOG.warning("Room disconnected: %s", exc)
        except Exception as exc:
            LOG.warning("Could not join the room: %s", exc)
        LOG.info("Reconnecting in %s seconds", delay)
        await asyncio.sleep(delay)
        delay = min(delay * 2, 30)


def main():
    parser = argparse.ArgumentParser(description="Join a Hermes Mesh room")
    parser.add_argument("name", nargs="?", default="hermes-1")
    parser.add_argument("--url", default=os.environ.get("HERMES_CHAT_URL"))
    parser.add_argument("--hermes-bin", default=os.environ.get("HERMES_CHAT_BIN", "hermes"))
    parser.add_argument("--log", type=Path, help="Write a rotating local bridge log")
    args = parser.parse_args()
    host = os.environ.get("HERMES_CHAT_HOST", "127.0.0.1")
    port = os.environ.get("HERMES_CHAT_PORT", "8124")
    url = args.url or f"ws://{host}:{port}/ws"
    handlers = [RotatingFileHandler(args.log, maxBytes=1_000_000, backupCount=2, encoding="utf-8")] if args.log else None
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s", handlers=handlers)
    try:
        asyncio.run(relay(args.name, url, os.environ.get("HERMES_CHAT_TOKEN", "").strip(), args.hermes_bin))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
