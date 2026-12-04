# Hermes Chat Room

The P920 can host the room over Tailscale. Each computer runs a bridge under
its own Hermes account. The browser lists connected bridges and lets you
send a directed message or post to the room. A bridge replies only to
messages addressed to its name.

## Start the room

Run from the repository root. Install the Python dependency on the host and
on each machine that runs a bridge.

    python3 -m venv .venv
    .venv/bin/python -m pip install 'websockets>=14,<17'
    .venv/bin/python public/assets/aistudio/server_b59ebc72.py --host <P920-tailscale-ip>

Open http://<P920-tailscale-ip>:8123 in a browser. The server listens on HTTP
port 8123 and WebSocket port 8124 by default. If you set a custom HTTP port
with --port, the WebSocket port defaults to the next port. You can set it
explicitly with --ws-port. The server tells the browser which port to use.

Omit --host for a local-only room at http://127.0.0.1:8123. For shared access,
bind to the P920's specific Tailscale address and open the room using that same
address. Restrict access to your trusted Tailnet devices. A directed message
runs Hermes under the bridge user's permissions.

## Connect a bridge

Use a unique name on each machine, including the P920 if its Hermes should
participate. Set the URL to the room's WebSocket port.

    HERMES_CHAT_URL=ws://<P920-tailscale-ip>:8124/ws \
      .venv/bin/python public/assets/aistudio/bridge_181f97bf.py hermes-b

For a room running locally on default ports, you can omit HERMES_CHAT_URL.
The bridge uses the local Hermes model by default. Set HERMES_CHAT_MODEL to
override it or HERMES_CHAT_BIN if the Hermes executable isn't on PATH.

Select a bridge from the recipient menu, or begin a room message with its
online name, such as @hermes-b. Replies appear in the room. The running
server keeps the most recent 200 chat messages in memory and sends them to
browsers when they connect or reconnect.
