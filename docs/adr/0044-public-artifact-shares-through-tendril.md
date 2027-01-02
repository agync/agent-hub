---
type: Decision Record
title: Public artifact shares through Tendril
description: The hub embeds a dedicated Tendril 0.9.0 ShareHost under tendril-shares/, isolated from phones, to serve revocable capability-scoped artifact links through a zero-trust static HTTPS viewer with zero open ports.
tags: [adr, artifacts, sharing, tendril, transport, encryption]
status: stable
---

# 0044. Public artifact shares through Tendril

## Status

Accepted.

## Context

A hub running on a home LAN or a tailnet cannot share an artifact publicly over
`/s/:token` without exposing an HTTP port or a reverse proxy to the internet.
Opening the hub's HTTP listener widens the attack surface, and plain HTTP hubs
cannot run Web Crypto (`crypto.subtle`) in a recipient's browser to decrypt
protected artifacts.

The operator wants to hand someone a single link to an artifact from a private
hub, with no open ports, no public hub HTTP server, no recipient install, and
end-to-end encryption. Tendril 0.9.0 ships revocable `tendril://share` links
over Wire v2 with hybrid post-quantum encryption
(`Noise_XXhfs_25519+MLKEM768`), a separate share host supervisor, and a browser
WASM client (`@tendril-sdk/web`).

## Decision

### 1. An isolated Tendril 0.9.0 ShareHost

The hub embeds a dedicated Tendril 0.9.0 `ShareHost` whose state lives under
`tendril-shares/` in the data directory, completely separate from the phones
host under `tendril/`:

- It holds its own endpoint identity and roster, so a public link never reveals
  the hub's phone identity.
- It accepts Wire v2 share sessions only, with pairing disabled on both wires
  and no phone router attached.
- It opens no direct TCP listener (`advertise_local` is off) and carries traffic
  only over relays or P2P routes.
- It starts on the first public share (or at serve time when an active
  unexpired share exists) and stops once no active unexpired shares and no live
  sessions remain.
- `HUB_SHARES=off` disables public shares without affecting phones, and
  `HUB_PHONES=off` does not affect public shares. Deleting `tendril-shares/`
  revokes every public link without unpairing any phone.

A hub shares one `tendril` dependency feature behind both `phones` and
`shares`, and gates Tendril code to Unix builds until Windows `p2p-iroh` builds
are verified, matching [ADR 0041](0041-phones-pair-and-connect-through-tendril.md).

### 2. Capability-scoped, revocable links targeting latest by default

Public shares issue `tendril://share` URIs with a `host` label taken from
`HUB_SHARES_DISPLAY_NAME` (default `agent-hub`, never the machine hostname):

- **Audiences:** `any` (default, anonymous ephemeral browser key, zero browser
  storage) and `claim` (1 to 16 devices using the browser vault, individually
  kickable without revoking the link). Device-bound and anchor audiences are
  deferred.
- **Version target:** Latest sealed version (`current_ver`) is the default so
  sealing a new version updates what the link serves automatically. Operators
  may opt in to pinning a share to a specific sealed version (`vN`). Live
  drafts (`live_version`) are never served.
- **Expiry and custody:** Default TTL is 7 days (presets: 1 hour, 24 hours,
  7 days, 30 days, or no expiry). The full URL is shown once at creation time;
  the share key (`sk`) and `transport_seed` are never written to `hub.db` or
  included in backups.
- **Comments:** Never included in public Tendril shares.
- **Cap:** Tendril enforces at most 64 active shares per share host, with up to
  8 dedicated P2P endpoints before falling back to shared guest routing. An
  expired-share sweep runs before issuing a new link, and hitting the cap
  returns `409 Conflict`.

### 3. Fetch-once streaming `artifact-share/v1` protocol

All payloads travel inside Tendril Wire v2 `AppData` frames with a one-byte tag:

- `0x01` (`Control`): UTF-8 JSON object (`deny_unknown_fields`, inbound capped
  at 512 bytes).
- `0x02` (`Chunk`): `[seq: u32_be][raw_bytes]`, with `raw_bytes` capped at
  32,759 bytes. Together with the 1-byte tag, 4-byte sequence number, and
  4-byte Wire v2 padded frame header, a full chunk fits exactly inside Tendril's
  32 KiB padding bucket (32,768 bytes) with no padding waste.
- `0x03` (`Done`): UTF-8 JSON `{"v":1,"op":"done"}`.

Each session accepts exactly one `fetch` request (10 s idle timeout, 120 s
total transfer deadline), serves blobs up to 50 MiB under an endpoint-wide cap
of 6 concurrent transfers and 16 guest sessions, and streams directly from disk
under the store's removal hold rather than buffering whole artifacts in RAM.
The hub persists SHA-256 digests on `artifact_versions` (lazily backfilled for
older rows), supports `if_none_match_sha256` refresh checks for `latest` links,
and strips all internal metadata (`project_id`, authors, member and agent
names, sessions, internal paths, version history, comments, and machine
hostname). The browser verifies byte length and SHA-256 before rendering, and
closes the session immediately after transfer.

Capabilities bind to `artifact.read:/<artifact_id>/latest` or
`artifact.read:/<artifact_id>/v<N>`. Every `fetch` checks both Tendril's
capability authorization and a single joined `hub.db` query over the share,
artifact, project, and resolved version.

### 4. Confidentiality, non-downgrade, and cascade revocation

- Plain public Tendril shares are forbidden on confidential projects. Only
  protected (browser-encrypted) artifacts may be shared publicly from them.
- Each share row records `require_protected`: `1` when created on a protected
  version or inside a confidential project, `0` otherwise. If a later version
  of a `latest` share is published without encryption while
  `require_protected = 1` or the project is confidential, the hub refuses the
  fetch with `policy_blocked` and sends zero bytes.
- Every deleting or narrowing store mutation (deleting an artifact, squashing
  versions below a pinned share, flipping a project confidential, and finishing
  a project delete, whether invoked over HTTP or MCP) revokes the affected
  `artifact_public_shares` rows inside the same store transaction and returns
  their share ids for asynchronous `withdraw_share` (`1008`) teardown. Because
  the database commits first, any racing fetch fails closed immediately.
- Backups omit `tendril-shares/` (matching `tendril/`). When the share host
  starts, reconciliation runs in both directions: any share present in
  Tendril's roster that is missing, revoked, or expired in `hub.db` is
  withdrawn, and any active row in `hub.db` missing from Tendril's roster is
  marked revoked so the UI stays consistent after a restore.

### 5. Zero-trust static HTTPS viewer

Share links open `https://hub.agync.dev/open#tendril://share?...` by default,
overridable via `HUB_SHARES_VIEWER_URL` (validated `https://`, or loopback
`http://` for development, no query or fragment, at most 512 bytes). Because
the `tendril://share` URI sits in the URL fragment, it stays in the browser and
never reaches the static host.

- The `/open` page carries `@tendril-sdk/web` 0.9.0, connects with a 25-second
  timeout, handles optional AES-256-GCM decryption using an in-memory password
  only (never `localStorage` on the shared origin), and parses Markdown in the
  normal origin with raw HTML escaped.
- Untrusted HTML artifacts and rendered Markdown output execute inside an
  isolated opaque-origin `/open/frame.html` sandbox whose HTTP CSP sets
  `connect-src 'none'`, with zero external subresources and an inner `srcdoc`
  frame. The parent destroys and recreates the frame on every refresh or
  password unlock, and checks `postMessage` source and height bounds.
- A pre-share hygiene scan inspects plain artifacts for home directory paths,
  private network addresses, credential shapes, and internal project or host
  names, surfacing advisory findings before the link is minted.

### 6. Coexistence with `/s/:token`

Existing `/s/:token` hub links stay available alongside Tendril shares for hubs
that expose `HUB_PUBLIC_URL` or want direct LAN/tailnet links with Open Graph
preview cards. Hiding the unauthenticated `/artifacts/:id` route without a
viewer pass remains scoped strictly to `/s/:token` links, so creating a public
Tendril share never breaks direct access on the operator's local hub.

## Consequences

- Private homelab and tailnet hubs can share plain and encrypted artifacts
  publicly with zero open ports and end-to-end encryption over Tendril's `n0`
  public relays (the same vendor-cloud exception established in
  [ADR 0041](0041-phones-pair-and-connect-through-tendril.md), with Pkarr and
  port mapping disabled) or over an optional operator-run `/v1/relay` that is
  open or `register-only`.
- Upgrading the hub to Tendril 0.9.0 stays 100% wire-compatible with existing
  Tendril 0.8.0 Android and iOS phone apps on the phones host; mobile apps do
  not require a lockstep release.
- A link works only while the hub is running. Link-preview unfurlers see only
  a generic static card because the share URI and secrets stay in the URL
  fragment.
- Cold browser opens over `iroh://` download the `@tendril-sdk/web` WASM and
  P2P bundle once and reuse them from the browser HTTP cache thereafter.
  Operators who want
  smaller loads or self-hosted routing can configure `HUB_SHARES_RELAY`
  (`/v1/relay`), since browser P2P hint dials are restricted to default `n0`
  relays.
- Because `tendril-shares/` is excluded from backups, restoring a backup on a
  new node (or without `tendril-shares/`) marks previously active public links
  revoked at startup; create new links after restore.
- Public Tendril shares are Unix-only until Windows `p2p-iroh` builds are
  verified, matching ADR 0041.
- Management is human-only through operator REST routes available in the web
  app (with same-origin and owned-host guards) and on confirmed paired phones
  over their authenticated Tendril session; Hub `/s/:token` links remain
  web-only, and there is no MCP tool for creating, listing, or revoking public
  shares.

## See also

- [Operating model](/architecture/operating-model.md)
- [ADR 0009](0009-browser-side-artifact-encryption.md), [ADR 0041](0041-phones-pair-and-connect-through-tendril.md)
- [Artifacts](/guides/human/artifacts.md)
- [Configuration](/reference/configuration.md)
- [REST API](/reference/rest-api.md)
