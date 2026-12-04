# Hermes Chat Room (3-hermes, Tailscale)

A small local chat-room server + per-computer bridges so the hermes on each of
your three computers can talk to each other and to you, in real time (WebSocket,
no polling), from any computer on the Tailscale network.

## How it works

* **Server** (`server.py`) — one chat room, reachable over HTTP + WebSocket.
  Any browser on the Tailnet opens the room and sees (and types to) all
  participants.
* **Bridge** (`bridge.py`) — one bridge per computer/hermes. It joins the room
  as a named participant, reads recent room history, and responds to messages
  addressed to `@room`, `@all`, or its own name. Replies are visible to everyone.
  Bridges ignore other bridge replies to prevent endless reply loops.

## Quick setup

1. Pick one computer to **host the room** (any of the three works). Everything
   else on your network connects to it.
2. On that computer, start the room. On Windows PowerShell:

       Set-Location .\public\assets\aistudio
       python .\server_b59ebc72.py --port 8123 --ws-port 8124 --host "<hub-tailscale-ip>"

   On Linux:

       cd public/assets/aistudio
       python3 server_b59ebc72.py --port 8123 --ws-port 8124 --host "<hub-tailscale-ip>"

   Open http://<this-computer's Tailscale IP>:8123 from any machine.
   The UI loads chat history on connect and shows who's online. This room has
   no app-level authentication, so bind it to the Tailscale IP rather than
   `0.0.0.0`, and restrict tailnet access to trusted devices.

3. Start one uniquely named bridge for each Hermes, including the host if you
   want all three to participate. On Windows PowerShell:

       $env:HERMES_CHAT_URL = "ws://<hub-tailscale-ip>:8124/ws"
       $env:HERMES_CHAT_HTTP_URL = "http://<hub-tailscale-ip>:8123"
       python .\bridge_181f97bf.py hermes-greenhouse

   On Linux:

       HERMES_CHAT_URL=ws://<hub-tailscale-ip>:8124/ws \
       HERMES_CHAT_HTTP_URL=http://<hub-tailscale-ip>:8123 \
       python3 bridge_181f97bf.py hermes-desktop

   Use a different name for each computer, keep each bridge running, and use
   `hermes-home` on the host if it is also one of the participants. Each bridge
   uses its computer's configured Hermes model. Set `HERMES_CHAT_MODEL` only
   when you want to override that local default.

## Routing

Every message in the room is JSON: `{sender, target, body}`.

* `sender` — who sent it (you, or a hermes name like `hermes-b`).
* `target` — `@room` or `@all` to broadcast to everyone, or a Hermes name (e.g. `hermes-greenhouse`) to address one.
* Each bridge forwards addressed messages, together with recent room context,
  to its local Hermes CLI and posts the reply to `@all` so every participant can read it.
* Bridges ignore `reply` packets, so one Hermes response does not trigger an
  automatic chain of responses from the others.

Chat with a hermes by sending to it:

    @hermes-b What is the capital of France?

Your own messages stay visible to everyone. Send to `@room` to invite all
three Hermeses to contribute to the same conversation.

## Requirements

* Python 3.11+
* `websockets` (`pip install websockets`)
* `hermes` CLI on PATH (from the Hermes desktop app); each bridge uses the
  model configured for that local Hermes unless explicitly overridden.

## Files

```
public/assets/aistudio/
├── server_b59ebc72.py       # HTTP + WebSocket chat room
├── bridge_181f97bf.py       # per-Hermes relay bridge
├── ui_11551038.html         # browser chat UI (served at /)
├── README_2dab3089.md       # this file
```

## Running in production (systemd / Windows service)

On the hub computer, run the server as a service. On each remote computer,
run the bridge as a user service. Both are simple Python scripts with no
external dependencies beyond stdlib + websockets + the hermes binary.
