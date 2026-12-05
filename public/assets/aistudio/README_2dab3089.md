# Hermes Mesh room hosts

Run one room host and its Hermes bridge on each computer. The hosts exchange
public room messages over Tailscale. Every host can serve the browser UI and
accept messages while another host is offline. The P920 can still be the main
Hermes manager.

## Configure a host

Use Python 3.11 or newer with websockets 14 or newer. Keep the server, bridge,
mesh_peer.py, and UI from this directory together. Create a private JSON file
outside the repo with the local node name and a map of its peers. This is an
example for Home:

```json
{
  "node": "home",
  "peers": {
    "greenhouse": {
      "http": "http://greenhouse.example.ts.net:8123",
      "ws": "ws://greenhouse.example.ts.net:8124/ws",
      "token": "REPLACE_WITH_THE_HOME_GREENHOUSE_PAIR_TOKEN"
    },
    "p920": {
      "http": "http://p920.example.ts.net:8123",
      "ws": "ws://p920.example.ts.net:8124/ws",
      "token": "REPLACE_WITH_THE_HOME_P920_PAIR_TOKEN"
    }
  }
}
```

Use real MagicDNS names or Tailnet IPs in the URLs. For every pair, generate
a different token with the command below. Put that same token in the two
matching peer entries for that pair. Keep tokens out of source control.

```sh
python -c "import secrets; print(secrets.token_hex(32))"
```

On each host, substitute its own Tailnet IP and a persistent database path:

```sh
python server_b59ebc72.py --mesh-config peers.json --host <tailnet-ip> --port 8123 --ws-port 8124 --database room.sqlite
```

Run the server and bridge under the machine's existing service manager so they
restart after reboot. The room listener assumes its Tailnet users are trusted
to join and select participant names. Limit access to the room ports to those
users using Tailscale access controls.

Set HERMES_CHAT_URL on the bridge to its own host's WebSocket URL. Set
HERMES_CHAT_FALLBACKS to the other WebSocket URLs separated by commas. Use a
unique bridge name such as hermes-home. If HERMES_CHAT_HTTP_URL is set, it
should match the bridge's primary host. The bridge uses the computer's
configured Hermes model unless HERMES_CHAT_MODEL is set.

```sh
python bridge_181f97bf.py hermes-home
```

## Using the room

- Open any running host on its HTTP port. An open tab cycles through the known
  hosts if its WebSocket drops. If the original host is down when opening or
  reloading the page, open another host's URL.
- Choose a participant from the DM menu for a direct conversation. The current
  host sends the message only to the recipient's host, which delivers it to
  the recipient's active connection. Replies travel the same way. Direct
  messages never enter shared history. If delivery cannot be confirmed, the
  browser shows an error and preserves the draft when its composer is empty.
- Public messages are pulled from peers every two seconds while they are
  reachable. Each host persists its most recent 1,000 room messages and peers
  exchange the latest 200. A message that had no time to reach another host
  can become available again when its original host returns. DMs require both
  endpoints to be online and have no offline mailbox.
- To add another host, give it a unique name and configure its peer entries and
  the matching entries on the existing hosts. Restart the room processes to
  load the new configuration. There is no fixed node count. The number of
  peer connections and pair tokens grows with the number of hosts.
- The Android app's existing Phone Hub and Jarvis use a separate transport. The
  desktop host exposes its public peer directory at /api/hosts for that app to
  adopt when its transport is updated.

## Verification

```sh
python -m unittest discover -s . -v
```
