# Implementation plan and review checklist

This checklist is intentionally ordered by risk. Feature work that increases remote authority should wait until the earlier security work is complete.

## P0 - protect the current prototype

- [ ] Stop exposing unauthenticated Phone Hub endpoints to untrusted networks.
- [ ] Define authenticated node enrollment and revocation.
- [ ] Add authenticated WebSocket handshake before accepting packets.
- [ ] Authenticate and authorize HTTP history and installer endpoints.
- [ ] Replace nickname-based identity with stable device identity.
- [ ] Add packet schema versioning, signatures, unique event IDs and replay rejection.
- [ ] Make remote blueprint/rule patches proposals requiring local approval.
- [ ] Add a central policy gateway for Jarvis actions and automation side effects.
- [ ] Encrypt stored Tailscale/API credentials with Android Keystore-backed keys.
- [ ] Exclude secrets from Android backups and test credential migration/rotation.
- [ ] Migrate HTTP/WebSocket transport to authenticated TLS/WSS or document and enforce an equivalent secure transport boundary.

## P1 - correct reliability defects

- [ ] Distinguish generic Android VPN state from actual Tailscale state.
- [ ] Make unsupported automation triggers/actions impossible to enable, or implement them.
- [x] Delete Firestore message subcollections before deleting a thread parent (now drains in 200-document batches).
- [ ] Make large deletion resumable and test more than 200 messages.
- [ ] Persist event IDs and reject duplicate delivery before rules, relay or actions execute.
- [ ] Define background-service ownership of transport start/stop and process restart recovery.
- [x] Replace silent repository coroutine exception handling with Android error logging; visible diagnostics remain open.
- [ ] Add reconnect, network-switch, process-death and duplicate-delivery tests.

## Changes already made in this branch

- Repository-level uncaught coroutine failures are no longer silently discarded; they are written to Android error logs.
- Thread deletion now drains all message documents in bounded batches before deleting the parent document, instead of stopping after the first 200 messages.

These source changes have not yet been compiled or exercised against Firebase. CI and runtime tests remain required.

## P2 - coordination foundations

- [ ] Define versioned node capability schema.
- [ ] Add device heartbeat, capability expiry and workload telemetry.
- [ ] Add durable task records and explicit lifecycle states.
- [ ] Add worker leases, dependency handling, bounded retries and idempotency keys.
- [ ] Add policy checks to task assignment and execution.
- [ ] Add evidence references and independent verification status.

## P3 - operator experience

- [ ] Keep favorite agent slots while supporting an unbounded node registry.
- [ ] Add an operations dashboard for nodes, tasks, resource usage and sync health.
- [ ] Add approval inbox and security audit trail.
- [ ] Add shared project memory with provenance and explicit sharing scopes.
- [ ] Add topology visualization and event/task history search.

## Acceptance criteria for security completion

- Unenrolled devices cannot establish an authenticated session.
- A device cannot impersonate another device by changing its nickname or presence payload.
- A valid packet replayed later is rejected and cannot trigger a second side effect.
- Revoked devices lose access without reinstalling the app.
- Remote nodes cannot silently alter app rules, permissions or UI behavior.
- Every privileged action records requester, policy decision, approval and result.
- History and installer endpoints disclose nothing to unauthenticated clients.
- Secrets do not appear in logs, backups or exported diagnostic bundles.

## Test matrix

| Area | Minimum test |
|---|---|
| Identity | Unknown device, invalid proof, revoked key, nickname spoof |
| Transport | Disconnect/reconnect, Wi-Fi to mobile, Tailscale unavailable, malformed packet |
| Replay | Same event twice, stale sequence, duplicate after app restart |
| Authorization | Observe-only node attempts send, rule change, broadcast and admin action |
| Automation | Every declared trigger/action pair; unsupported pair rejected |
| Firestore | Delete empty, small, 200+, and partially failed thread deletion |
| Lifecycle | Background/foreground, process death, service restart, user disables mesh |
| Sync | Offline queue, duplicate delivery, stale update, cloud unavailable |
| Verification | Claimed success without evidence must not display as verified |

## Scope notes

The existing app has useful foundations: Compose UI, local persistence, Firebase ownership rules/tests, transport abstractions and a working hub/bridge concept. Preserve them. Do not begin with a rewrite.

This plan records intended work; unchecked items are not implemented merely because they are documented here.
