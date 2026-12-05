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
  "participants": {
    "operator": "REPLACE_WITH_OPERATOR_CREDENTIAL_SHA256",
    "hermes-home": "REPLACE_WITH_HERMES_HOME_CREDENTIAL_SHA256"
  },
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

For DMs, generate a random credential per participant and put its lowercase
SHA-256 hex digest in the participants map on every room host. For example:

    python -c "import hashlib,secrets; key=secrets.token_hex(32); print(key); print(hashlib.sha256(key.encode()).hexdigest())"

Give each participant their own credential out of band. Enter it in the browser's
DM credential field, supply it as HERMES_CHAT_TOKEN for a bridge, or enter it as
the room access token when joining on Android. Keep the key local to its owner.
Configure the same digest map on all hosts so an identity survives host changes.
Removing a digest from every host and restarting revokes that credential. Guests
can use public chat under unreserved names. DMs are only available to enrolled
names on the updated desktop hosts.

Run the server and bridge under the machine's existing service manager. Limit
access to room ports with Tailscale access controls. Peer-to-peer room delivery
trusts room hosts authenticated by the separately configured pair tokens.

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
  browser keeps the draft until the room acknowledges it. A DM acknowledgment
  confirms the recipient socket accepted the send, not that a person read it.
  DMs require both endpoints to be online and have no offline mailbox.
- Public messages are pulled from peers about every two seconds. Hosts retain
  the latest 1,000 received room events and exchange up to 200 events per page.
  Each host saves its cursor for each peer across restarts. The room server logs
  a warning if retention or a rebuilt peer database breaks continuity. Upgrade
  all hosts for paged catch-up; older hosts still serve their latest 200.
- The bridge processes one Hermes request at a time with a bounded in-memory
  queue. A reconnect does not cancel the current inference. Queued replies are
  lost if the bridge process exits, and a full queue drops new requests with a
  log message.
- To add another host, give it a unique name and configure its peer entries and
  the matching entries on the existing hosts. Restart the room processes to
  load the new configuration. There is no fixed node count. The number of
  peer connections and pair tokens grows with the number of hosts.
- On Android, use **Join Computer** and enter the primary host followed by
  fallback hostnames separated by commas. Use the same HTTP and WebSocket port
  configuration on each listed host. Android rotates through the list after a
  disconnect. Desktop room hosting and the Android Phone Hub remain separate
  services. Android keeps a local copy of recent room messages for an existing
  signed-in session during a Firestore outage; the two hosting services do not
  replicate their databases into one another.
- To host on Android, set a private room access token of at least 32 characters
  in the Tailnet settings, and provide the same token to the clients you trust.
  The Python bridge takes the token from HERMES_CHAT_TOKEN. Keep it out of URLs,
  installer scripts, logs, and source control.

## Verification

```sh
python -m unittest discover -s . -v
```
