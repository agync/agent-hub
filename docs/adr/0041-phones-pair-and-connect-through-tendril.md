---
type: Decision Record
title: Phones pair and connect through Tendril
description: The hub embeds a Tendril host; Tendril owns pairing, device keys, revocation, routes and the encrypted session, the hub maps a confirmed phone to the operator, and a phone's requests are HTTP/2 over its Tendril session.
tags: [adr, phones, tendril, pairing, transport, identity]
status: stable
---

# 0041. Phones pair and connect through Tendril

## Status

Accepted.

## Context

The operator wants their phone to read, answer, approve and prune the way the
PWA does, from the home LAN, over a tailnet and from anywhere else, without a
certificate on the hub and without the operator running a relay. The REST
surface takes only the admin token, and a phone needs a credential of its own
that the operator can take back.

Each of those needs, a pairing code, a device key, a check against a
man in the middle, revocation, route discovery and an end-to-end encrypted
transport, is a layer the hub would otherwise build. Tendril, a pairing and
transport library, already ships all of them as one piece: a signed
`tendril://pair` URI with up to six route hints, a short authentication string
both sides compare, a roster of paired peers with pending, active and revoked
states, and a hybrid post-quantum Noise session that it routes over LAN,
tailnet or a relay on its own.

## Decision

### Tendril is the layer, used as it ships

The hub embeds a Tendril host and adds no pairing, key, route or revocation
logic of its own. Tendril picks the routes; the hub never selects one. The
host keeps its key and roster under `tendril/` in the data directory.

The host starts on the first "Add a phone", or in the background at serve
time once a phone is paired or waiting, and stops again when no phone is paired
and no code is live. A hub that never pairs a phone opens no port and reaches no
relay. `HUB_PHONES=off` turns phones off, and a build without the `phones`
feature has none. The direct listener is `HUB_PHONES_LISTEN`, the hub's bind
address on port 47319 by default; the container publishes 47319.

### An exception to "no vendor cloud": the relay

Once a phone is added, the hub also offers Tendril's public relay route (the
`n0` relays), so a phone away from home reaches it with no tailnet. This is an
exception to the hub's rule that nothing reaches a vendor cloud, made by the
owner: the relay carries Tendril's end-to-end encrypted session and sees no
content, only that two keys talk; nothing is sent to it before a phone is
added; and `HUB_PHONES_RELAY=off` keeps phones to the LAN and a tailnet. Add a
phone says so in one line. If the relay cannot be reached, the host still
serves phones directly.

The relay route is two hints in the signed URI and the route set: the hub's
stable `iroh://<id>?relay=<home>`, which phones that speak only Wire v1 pair and
reconnect through, and `iroh://v2?relay=<home>`, on the same home relay, which
tells a phone that speaks Wire v2 the hub serves it. The second adds about 70
bytes to the QR code, and a set holds at most six hints and two for each kind
of route, so the two fill the relay share. A phone that predates Wire v2 reads
the second as a node named `v2` and fails that one dial; it still tries the
other routes.

The hub does not publish its address to Pkarr, the public name service the
relay operator runs, and does not resolve through it. Phones reach the hub by
the routes in the signed URI and in the route set Tendril sends them, through
dialers that never look a record up, so a record would only tell anyone who
asks which relay the hub's node id lives on and refresh from the hub's address.
The node id does not change, and the home
relay is the one the relay listener chose at start.

### Pairing

Settings > Phones issues a Tendril code, always the long three-group kind so
its strength never rests on where a claim seems to come from (behind port
forwarding every peer looks local), and its host-signed URI, drawn as a QR
code, with the hub's LAN or tailnet address beside the code for typing it by
hand; a loopback address is never shown. A new code withdraws the one before
it, and Close withdraws the code on screen, so only the code the operator is
looking at can be claimed, and the host takes pairing streams only while one
is live. The phone
pairs, both sides show the check string, and the phone stays pending until the
operator confirms the string in the web app, which calls Tendril's confirm with
it. Refusing forgets the phone's row and revokes the peer in Tendril's roster
with a notice, so the phone is told it was refused the next time it connects
and does not sit out its confirmation window. The host stays up for 15
minutes after refusing or unpairing a phone, even when none is left, so there
is a host to tell it; that linger is held in memory, and a restart drops it. A
session that
reaches the hub between the operator's confirm in Tendril and the update of
the hub's row is closed normally, not as unpaired, so the phone asks again
instead of reading a refusal. A session whose row the hub cannot read is
closed normally too: a failed read says nothing about the phone, and an
unpaired close would make the app forget its pairing. Tendril keeps the refused key as revoked, so
a refused phone pairs again only under a new identity.

### Wire v2 beside Wire v1

The host serves Tendril's Wire v2 and Wire v1 side by side. Wire v2 hides the
hub's host id and signing key from a scanner behind a password-authenticated
handshake keyed by the pairing code, pads and jitters the session so its size
and timing say less, derives a fresh phone-side identity for each dial, and
seals a refusal under the session keys. The code is the same long three-group
code, which the handshake relies on.

A phone pairs on whichever wire its app speaks, with the same code and the
same check string. The app pairs a scanned code over Wire v2 when the URI carries
the `iroh://v2` hint and over Wire v1 when it does not, so a hub with no relay
route pairs scanned phones on Wire v1. A typed code carries no hint, so the app
tries Wire v2 first and falls back to Wire v1 only on the failures a hub without
Wire v2 produces (connection refused, the stream closed on the first bytes, the
handshake unanswered for ten seconds); Tendril 0.3.0 gave a pairing failure no
type or code, so the app matches a closed list of its transport messages and
treats any other failure, a refusal and a code the hub turned down as final,
since a second try would only burn the code. Tendril 0.6 and later add
`PairingSasRequired` and `PairingSasMismatch` for confirmation SAS failures in
Rust, and typed pairing errors with stable codes (`TendrilPairingException`) in
the Android binding. The app keeps the wire it paired on
for each hub and dials that hub on it only. The hub drains the Wire v2 pairing and session queues next
to the Wire v1 ones, with one pairing manager, and one session type stands for
both wires in the bridge, the live map and the close path. A refused or
pending Wire v2 phone is told the same things a Wire v1 one is, sealed under
the handshake, on the routes the hub serves for it: the direct listener, an
overlay and, once it is confirmed, its `iroh://v2` listener.

The devices table records the wire a phone paired on, and the devices list
reports it as `wire` (1 or 2). A phone that pairs over Wire v2 holds Wire v2
secrets and is never accepted over Wire v1 again, which Tendril enforces. A
phone paired before Wire v2 stays on Wire v1 until it is unpaired and paired
again. The hub adds no route that upgrades a phone in place, so it never mints
a pairing code for a phone to claim over a session; a phone that pairs again
over Wire v2 under the key Tendril holds as active stays active there, and the
hub's row follows and records wire 2.

Each active Wire v2 phone has an `iroh://v2` listener of its own on the public
relay, whose identity changes every hour, so two endpoints run near the turn of
the hour. The host brings them in step with Tendril's roster when it starts and
after every confirm, refuse, unpair and Wire v2 pairing, and Tendril's own
check stops a listener whose phone is no longer usable between those. They map
ports on the router as the stable relay listener does, which is Tendril's
default for a server, and publish nothing to Pkarr. A hub with no relay route
runs none.

### One principal: the operator on a phone

A table, `devices`, holds one row per paired phone: its Tendril device id,
name, state and when it paired, was confirmed, was unpaired and was last seen.
Tendril's roster decides who may open a session; this row decides who a
request acts as. A request over an active phone's session is the operator, as
the PWA is, with the phone named on the principal. It is not a member and holds
no token.

What the phone may call is an allow-list of the routes the app needs: reading
Now, the inbox, projects, feeds, sessions, artifacts and members, answering,
deciding, approving or refusing a joining machine, capturing ideas, ending a
session, and pruning with its undo. Every other route is refused by the route
the request matched, before a handler runs, with `forbidden` and the reason
`operator_only`, and a route added later is refused until it is added to the
list. A test walks every route the router serves and fails on one with no
decision.

Among the refusals are the operator's controls over credentials and the hub
itself (members, tokens, grants, phones, notify targets, renaming,
declassifying or deleting a project, backups), and share links and viewer
passes, which would keep working after the phone is unpaired. Approving a
joining machine stays open to the phone by the owner's choice: it issues a
member token, and unpairing the phone does not undo it. A phone approves the
machine as it asked and grants only projects it asked for; renaming the member,
sharing, or granting any other project is refused as `operator_only` and stays
with the web app. A machine names the projects it asks for when it enrols
(`projects`), and the request on the inbox carries them, so the phone can offer
each one to grant. An artifact's frame page, which a share link hides from everyone else, is
open to the phone as it is to the operator's viewer, since the phone cannot
mint the viewer's pass.

The device routes take writes only from the hub's own web app (the browser's
`Sec-Fetch-Site` or `Origin` says same-origin), so on an open loopback hub a
page on another site cannot pair and confirm a phone of its own through the
operator's browser. Same-origin alone is defeated by DNS rebinding, where a
stranger's name resolves to the hub and the browser sends it as both `Host` and
`Origin`, so every device route also requires a `Host` the hub owns: an IP
literal, a loopback name, or the host of `HUB_PUBLIC_URL`. The list shows a
check string only for the newest pending phone, and only to that app.

A network client cannot become a phone: the phone principal is set only by
the transport that serves a Tendril session, and any `Authorization`, cookie
or agent header a phone sends is removed before routing.

### Transport: HTTP/2 over the session

The payloads of the session's data frames, in order, form one byte stream in
each direction, and that stream carries HTTP/2 with prior knowledge, the phone
as client and the hub as server. The hub serves it with the same router as its
HTTP listener, minus the MCP endpoint.

This is the simplest mapping that reaches the existing REST API and the event
stream unchanged:

- No new protocol: HTTP/2 is the framing, so there is no request envelope,
  stream id or chunking scheme of the hub's own to specify, version and test.
- One session carries the held event stream and any number of requests at
  once, as HTTP/2 streams, so the phone needs one connection per hub.
- Every route, status code and problem body is the one the PWA already gets.

A JSON envelope per request was the alternative. It is easier to write on the
phone, but it is a second protocol beside HTTP that the hub would own, which is
the kind of custom layer this decision removes.

### Unpairing

Unpairing marks the row unpaired first, so a request in flight is refused with
`unauthenticated` and the reason `device_unpaired`, then revokes the peer in
Tendril's roster with a notice, then closes every live session of the phone
with Tendril's revoked close code, 4001. A phone unpaired while the host was
not running is revoked in the roster, with a notice, when the host starts.

Every request over a phone's session checks the phone's row first, so a phone
unpaired while its session is open is refused on its next request even before
the session is closed.

### Stopping

The hub closes every phone session with a close frame and gives the running
ones a few seconds to finish before it checkpoints the store. Sending a close
frame waits at most two seconds, so a phone that stopped reading cannot hold
the hub.

### Wake, for later

`HUB_PHONES_WAKE_FILE` names a private file of Tendril's wake configuration
keys. It is read and checked when the host starts and kept for a later wake
provider (iOS, APNs). Nothing sends a wake yet. Tendril checks the target as
it reads the file: a URL naming a link-local or metadata address, or a
cleartext `http` URL that is not loopback, stops the host from starting.

### Version

The dependency is Tendril 0.8.0 from crates.io, with the `auto-advertise` and
`p2p-iroh` features, so a container build fetches no Tendril source from git.
Tendril 0.8.0 requires cryptographic proof of possession for every host signing
key presented during the handshake (`HostHello.key_proof`) and for every
incoming key in a rotation chain (`RotationRecord.new_sig`), on both Wire v1
and Wire v2. Phones are not available on Windows hubs yet: the dependency is declared for
Unix only, and a Windows build behaves as one without the `phones` feature
until the Windows build of the p2p-iroh stack is verified.

## Consequences

- A session checks requests against a copy of Tendril's roster taken when it
  opened. Unpairing closes the session at once, so the copy matters only for
  Tendril's own timers (rekeying), which keep running on it until the session
  ends. This is a known limit.
- A write a phone makes is recorded as the operator's, like any write from the
  web app. The store's author record has no place for the device, so which
  phone made it is in the hub's log only.
- Backups do not carry `tendril/`. Restored on the node that made the backup,
  with `tendril/` left in place, phones keep working. Restored anywhere else,
  the hub has a new Tendril key that no phone pinned: unpair every phone and
  pair it again.

- The hub's build carries Tendril, and with its public relay the Iroh stack.
- A phone's credential is its Tendril key. Losing the phone is handled by
  unpairing it; nothing on the phone is a bearer token that works elsewhere.
- Tendril answers a pending phone with an authenticated refusal, so a phone
  that connects before the operator confirms it can tell "not confirmed yet"
  from "unreachable". A refused or unpaired phone gets the same, as a revoked
  refusal, because the hub records a notice when it revokes. The notice is kept
  for 30 days and is heard only while the host runs, which it does while any
  phone is paired and for 15 minutes after a refusal or an unpairing. A phone
  that comes back after the host stopped, or after the 30 days, still sees its
  connection fail and tells "unpaired" from "unreachable" by its own record
  and repeated failures.
- A phone on Wire v2 does not fall back to Wire v1, on any route. Rolling the
  hub back to a build without Wire v2 strands every phone that paired over it;
  each pairs again.
- Tendril 0.8.0 breaks wire compatibility with 0.7.x and earlier peers because
  `HostHello.key_proof` is required and the Wire v2 `msg2` minimum envelope
  rises from 4096 to 8192 bytes; the hub and its phones upgrade together.
  Existing unrotated pairings reload unchanged once both sides upgrade.
  Persisted identities with pre-0.8 `RotationRecord` entries lack `new_sig`
  and fail to load, and single-frame `HostHello.rotation` chains hold at most
  3 links on both Wire v1 and Wire v2.
- A Wire v2 handshake carries a timestamp, and a phone whose clock differs from
  the hub's by more than five minutes is answered as a decoy on every route,
  the LAN included. The hub shows no reason; the phone's clock is the thing to
  check.
- A Wire v2 phone that is pending or refused has no `iroh://v2` listener, since
  only confirmed phones do, and the linger after a refusal serves it on the
  routes it does have. Away from home it is not told; it waits out its window.
- A phone away from home that has Wire v2 reaches the hub only through its
  `iroh://v2` route, since Wire v2 drops the stable route. If the relay is
  down, it reaches the hub on the LAN or a tailnet only.
- Until Wire v1 is dropped the stable node id stays known to anyone who holds a
  pairing code, a route set or a Wire v1 phone, and the relay sees it. Dropping
  Pkarr removes the public record, not that.
- The path a phone connected over is Tendril's to report. The hub does not
  show it until Tendril exposes it.

## See also

- [Operating model](/architecture/operating-model.md)
- [ADR 0012](0012-agent-identity-and-trust.md), [ADR 0039](0039-members-agents-and-sessions.md)
- [Phones](/operate/phones.md)
