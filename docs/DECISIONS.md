# Architecture decision records

These decisions capture the current operator direction. They are constraints for implementation, not claims that the corresponding runtime features already exist.

## ADR-001: P920 is the primary coordinator

**Status:** Accepted

The Lenovo ThinkStation P920 is the primary Hermes Mesh coordinator. It owns the durable node registry, task planning, delegation, operational history and project-level coordination.

Other computers operate as independent worker nodes. They retain local autonomy and local state, but they do not silently elect themselves coordinator when the P920 is unreachable.

The Android phone is a mobile control surface and may provide an opportunistic Phone Hub, but it is not the source of truth for mesh state.

**Consequences**
- Coordinator authority must be represented explicitly in authenticated device identity and policy, never inferred from a hostname, nickname or IP address.
- Worker nodes must queue or pause work safely when the coordinator is unavailable. They must not create conflicting coordinator state.
- Coordinator recovery and backup are required. A future failover mechanism needs an explicit operator-approved leader lease and fencing protocol; automatic multi-master behavior is out of scope.
- The P920 must be able to operate the mesh locally without requiring the phone or a cloud service to remain online.

## ADR-002: Cloud services are synchronization infrastructure, not mesh authority

**Status:** Accepted

Firebase and other cloud services may synchronize explicitly shared data and support remote connectivity, but they must not become the sole authority for local node operation or task execution.

**Consequences**
- Core coordination state must have a durable local representation on the P920.
- Cloud unavailability must not erase local task state or prevent local node-to-node work.
- Synchronization must define conflict handling, replay protection and provenance before it is trusted for privileged state.
- Private agent memory and local files are not shared by default.

## ADR-003: Human approval is the authority boundary for privileged actions

**Status:** Accepted

A model-generated plan, remote chat message, discovered node or capability advertisement is a proposal, not authorization.

**Consequences**
- Privileged actions must pass through a policy gateway bound to authenticated device identity and scoped permissions.
- High-impact actions require explicit operator approval.
- Until the approval system exists, side-effecting model actions remain blocked. Do not remove the existing fail-closed guard to make a demo appear functional.
- Approval decisions and execution results must be auditable.

## ADR-004: Evolve the existing Android application

**Status:** Accepted

Preserve the current Android/Compose application and its working local persistence and transport abstractions. Extend it incrementally rather than replacing it with a rewrite.

**Consequences**
- New protocol and coordinator services should be introduced behind versioned interfaces.
- Existing clients must reject unknown privileged message types safely.
- Protocol migrations require compatibility tests across old and new node versions.
