# Security policy

## Current security posture

Hermes Mesh is an active prototype. **Do not expose the Phone Hub to an untrusted network or treat a connected node as trusted merely because it can reach the Tailscale network.** The current transport is not yet an authenticated application protocol.

The following findings were confirmed by static source inspection on 2026-12-03. This is not a penetration test or a runtime audit.

| Severity | Finding | Current evidence | Required remediation |
|---|---|---|---|
| Critical | Phone Hub accepts unauthenticated WebSocket peers and broadcasts packets | `PhoneHubServer.kt`: WebSocket server binds to `0.0.0.0`; `onOpen` does not authenticate; `onMessage` accepts a parsed `WirePacket`, updates names from presence packets, invokes the packet callback and relays the message | Add authenticated device enrollment, per-device keys, challenge/response, signed packets, authorization and replay protection before accepting any packet |
| Critical | Phone Hub HTTP endpoints expose message history and executable installer scripts without authentication | `PhoneHubServer.kt`: `/api/messages`, `/install.sh`, `/install.ps1` and `/bridge.py` are served without caller authentication | Require an authenticated, authorized client; remove public installer endpoints or replace them with short-lived, signed, device-scoped enrollment downloads |
| High | Remote messages can change local app behavior | `MeshViewModel.kt` extracts remote Hermes patches and applies blueprint/rule changes during incoming-message processing | Change remote changes to proposals; require explicit local approval and per-device permissions before applying |
| High | Cleartext HTTP/WebSocket transport is enabled | `AndroidManifest.xml` sets `usesCleartextTraffic="true"`; the hub advertises `http://` and `ws://` endpoints | Move to authenticated TLS/WSS or a carefully scoped secure transport. Do not simply disable cleartext until all clients and endpoints have migrated |
| High | Secrets may be stored in ordinary preferences and included in backups | Tailnet credential persistence and Android backup configuration need a focused review; manifest currently allows backup | Store secrets using Android Keystore-backed encryption; exclude secrets from backup and verify migration/rotation behavior |
| High | Model-generated actions execute through app orchestration | Jarvis action execution and remote-triggered automation need a central authorization policy | Add an action policy layer between model output and side effects; classify actions by risk and enforce approval/capability checks |
| Medium | Automation schema advertises triggers/actions not all handled by the evaluator | Dynamic rule schema includes online/manual triggers and action types beyond the current message evaluator | Implement each combination or reject/mark unsupported combinations at creation time; never silently no-op |
| Medium | Duplicate/replayed events are not consistently rejected before side effects | Wire messages need stable event identity and durable deduplication | Require event IDs, origin device IDs, monotonic sequence numbers, acknowledgements and bounded replay windows |
| Medium | VPN detection can confuse any Android VPN with Tailscale connectivity | Tailscale monitor uses Android VPN state as part of its link-state decision | Report VPN active, Tailscale installed, Tailscale connected, peer reachable and authenticated bridge as separate facts |
| Medium | Firestore parent deletion may leave message subcollections | Thread deletion is not a recursive Firestore delete | Delete child messages in bounded batches, then delete the parent; make the operation resumable and test large threads |

## Immediate operating rules

Until the protocol is hardened:

1. Keep the Phone Hub limited to a private, trusted network. Do not port-forward its HTTP or WebSocket ports.
2. Do not assume Tailscale reachability is application authorization. Tailnet membership is a network boundary, not a Hermes device identity.
3. Do not distribute installer URLs to untrusted users. The current scripts download and execute bridge code.
4. Do not grant unattended nodes authority to change rules, blueprints, credentials, or execute arbitrary actions.
5. Treat presence names and device labels as display metadata, never as identity.
6. Rotate any long-lived credentials that may have been exposed in logs, backups, or shared files.

## Target device identity and authorization model

Each installation should have a persistent device identity generated locally. Private key material must remain on that device and be protected by the platform keystore where available.

Enrollment should be explicit:

1. An operator creates a short-lived, single-use enrollment challenge.
2. The joining device proves possession of its private key and receives a stable device ID.
3. The coordinator records the public key, human-readable label, capabilities and permission profile.
4. Every connection authenticates the device; every state-changing packet is integrity-protected and bound to its sender, destination, event ID and sequence number.
5. Revocation invalidates the device immediately and is checked before each privileged action.

Recommended permission levels:

- **Observe:** read permitted status and telemetry.
- **Propose:** submit messages, plans, patches and task results for review.
- **Execute:** perform explicitly granted actions within a narrow capability scope.
- **Admin:** enroll/revoke devices and change security policy. Keep this limited to the operator.

A device's nickname is not a permission. Permissions must attach to its cryptographic identity.

## Action safety model

All model-produced or remotely supplied actions should pass through one policy gateway. The model may suggest an action; it must not grant itself authority.

| Risk class | Examples | Default |
|---|---|---|
| Read-only | Status, capability lookup, local telemetry | Allow within data scope |
| Reversible local | Draft a message, create a proposed UI patch | Allow as proposal |
| External side effect | Send a message, relay to another agent, create an automation rule | Require configured permission; approval by default |
| High impact | Broadcast, modify security settings, delete data, execute shell/installer commands | Explicit operator approval every time |

Record the requesting device, action, policy decision, approval, execution result and event ID in an audit log.

## Reporting a vulnerability

Do not publish exploitable details in a public issue. Contact the repository owner privately through a trusted channel and include the affected version/commit, impact, reproduction conditions and any suggested mitigation.
