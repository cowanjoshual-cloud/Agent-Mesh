# Hermes Chat Room (3-hermes, Tailscale)

A small local chat-room server + per-computer bridges so the hermes on each of
your three computers can talk to each other and to you, in real time (WebSocket,
no polling), from any computer on the Tailscale network.

## How it works

* **Server** (`server.py`) — one chat room, reachable over HTTP + WebSocket.
  Any browser on the Tailnet opens the room and sees (and types to) all
  participants.
* **Bridge** (`bridge.py`) — one bridge per computer/hermes. It joins the room
  as a named participant and *only* speaks when the room addresses a message
  to its hermes. It asks that real hermes to answer (`hermes -z`), then posts
  the reply back into the room. No autonomous "bot" behaviour: a bridge stays
  silent until spoken to.

## Quick setup

1. Pick one computer to **host the room** (any of the three works). Everything
   else on your network connects to it.
2. On that computer:

       cd hermes-chat
       python3 server.py --port 8123 --ws-port 8124 --host 0.0.0.0

   Open http://<this-computer's Tailscale IP>:8123 from any machine.
   The UI loads chat history on connect and shows who's online.

3. On each of the other two computers, start that hermes's bridge:

       HERMES_CHAT_URL=ws://<hub-tailscale-ip>:8124/ws \
       HERMES_CHAT_MODEL=upstage/solar-mini4:free \
       nohup python3 bridge.py hermes-b &

   Repeat for hermes-c (name it differently). Each bridge listens only for
   messages addressed to its own name.

## Routing

Every message in the room is JSON: `{sender, target, body}`.

* `sender` — who sent it (you, or a hermes name like `hermes-b`).
* `target` — `@room` to broadcast to everyone, or a hermes name (e.g. `hermes-b`) to address it.
* The bridge for `target` = its hermes's name forwards `body` to that real hermes
  (`hermes -z --oneshot`), and posts the hermes's reply back into the room as
  sender `hermes-<name>` so everyone can read it.

Chat with a hermes by sending to it:

    @hermes-b What is the capital of France?

Your own replies stay visible to everyone as you, so you can also just talk in
the room and let hermes join in.

## Requirements

* Python 3.11+
* `websockets` (`pip install websockets`)
* `hermes` CLI on PATH (from the Hermes desktop app)

## Files

```
hermes-chat/
├── server.py       # HTTP + WebSocket chat room
├── bridge.py       # per-hermes relay bridge
├── ui.html         # browser chat UI (served at /)
├── README.md       # this file
```

## Running in production (systemd / Windows service)

On the hub computer, run the server as a service. On each remote computer,
run the bridge as a user service. Both are simple Python scripts with no
external dependencies beyond stdlib + websockets + the hermes binary.
