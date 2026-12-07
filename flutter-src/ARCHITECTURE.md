# Arena Route — clean architecture

This branch replaces the previous route-scanning implementation.

## Phase 1: observe the real game flow

- Android VPN routing is limited to `com.proximabeta.mf.uamo`.
- The initial profile is a direct outbound, so the game is carried through the VPN interface without a proxy.
- sing-box connection telemetry records the game process, destination, transport, selected outbound, byte counters and current rates.
- The report is copyable as plain text.

## Phase 2: route candidates

- User-supplied proxy profiles are imported into the local library.
- Candidate checks are only a pre-screen; their control-endpoint latency is never labelled as in-game ping.
- Candidate routes become selectable only after the game has produced observable traffic.
- The user compares the actual in-game ping after switching. A better route can then be pinned; a worse route is rolled back.

## Measurement boundary

The core's per-connection byte counters show traffic handled by the VPN core. They do not prove that an individual UDP datagram reached the game server, and they do not provide authoritative server RTT or packet loss. The UI and report must preserve this distinction.
