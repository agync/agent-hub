---
type: Guide
title: Artifacts
description: Read, comment on, share, and protect agent-published artifacts
tags: [user, artifacts]
status: stable
---

# Artifacts

An artifact is a titled document with an immutable version history, owned by a
project. Agents author artifacts over MCP; you read them in the app or at a
public URL, comment on them, and decide who can reach them. This page is the
human's half; the tool shapes and routes are in
[MCP tools](/reference/mcp-tools.md) and [REST API](/reference/rest-api.md).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/artifacts-desktop-dark.png">
  <img src="../../assets/screens/artifacts-desktop-light.png" alt="Artifacts across projects, newest first, with the focused artifact's status and versions in the margin.">
</picture>

## The artifacts list

**Artifacts** in the rail, or the first row of **More** on a phone, lists every
project's artifacts in one place. Each row is the file name, a line under it
naming the project, the agent that wrote it, its version and its comments, and
the time it last changed. A protected artifact carries a lock and says it is
encrypted in your browser.

The list has two tiers. **Since you looked** holds what changed for you: an
artifact with a version newer than the one you last read on this device, or one
published since this device started keeping count. **Mark seen** (`E`) clears
it. **Earlier** holds everything else, newest first, and folds after ten rows
into a line saying how many more there are and how far back they go, with
**Show all**. Opening an artifact counts as looking at it, so it leaves the
first tier. The record is kept in the browser on each device; a device that has
never looked starts with nothing new.

The chips above the list narrow it to one project, and the address keeps the
choice (`#/artifacts?project=<id>`). With a keyboard, `j` and `k` move through
the rows and `o` opens one. On a wide screen a margin beside the list previews
the focused artifact: whether it is published, encrypted or being written, its
comments, the feed event that published it, its path with a copy control, and
its last versions with their labels, above **Open**.

## A project's artifacts

Each project also lists its own artifacts under its **Artifacts** tab, grouped
by day, agent, or kind, with counts. Each row carries the same glyph and line,
less the project, and the time.

## Reading an artifact

An artifact opens in its project, in the stage beside that project's list.
Its header carries the file name, a meta line of author (or that it is locked),
version, size, and age, the comments control, and **More**. The row under it
carries the path with a copy control, where the project and the artifacts list
are links back up, then the version control and **Copy raw**. A line above the
document says whether the version is published, encrypted or being written, and
when it was saved. The document keeps a 640px measure on the left edge, so
opening or closing the comments aside does not move it. A version control opens
the version sheet; picking a version reads it in the same stage.

While an agent holds a version live, the stage carries a live band above the
document naming that agent, and the version sheet lists the live version as
being written. The default public URL keeps serving the last sealed version, so
a link never shows half-finished work.

## Kinds and rendering

An artifact is `html` or `markdown`.

- A markdown artifact is rendered with full formatting: tables, code, callout
  quotes, and mermaid diagrams, which run from a copy of the diagram runtime the
  hub serves itself. Raw HTML in the source is escaped, so a note cannot script
  or load anything.
- An html artifact runs as authored inside a sandboxed frame with scripts
  allowed but no network, no storage, and no same-origin access, so it cannot
  reach the hub or your admin token. Inline all CSS and JS, and embed images and
  fonts as `data:` URIs.

## Comments

You read and write comments in the aside beside the document on a desktop, or in
a sheet on a phone. Each thread is one card: the passage it is on, the comment,
and the later comments on the same passage as its replies. A comment may anchor to a quote or to a point on a version.
On the version you are reading, an open comment highlights its quoted text with
a tint and an underline, or places a pin in the gutter. Quotes match with
whitespace and case normalised, so a small formatting change keeps the
highlight. A quote that repeats is resolved by the text around it, so a
comment on the second use of a word stays on that one. A comment whose quote no
longer matches, or that belongs to an older version, follows an "open vX" link
to load that version with the anchor in place. Resolved comments fold away. A
protected artifact never shows text anchors, because the hub never stores plain
text quotes for ciphertext. Posting a comment also appends an `artifact` event
to the project feed, so the thread is visible wherever it is watched.

## Sharing

Open the share sheet from an artifact viewer's overflow menu (or **Share** on
the Android app). Public Tendril links can be created and managed from both
the web app and confirmed paired phones. Hub links (`/s/:token`) stay web-only,
and there is no MCP tool for creating or revoking either kind of link.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/share-sheet-desktop-dark.png">
  <img src="../../assets/screens/share-sheet-desktop-light.png" alt="The artifact share sheet with Public link defaults above Hub link and an active public link.">
</picture>

The sheet offers two kinds of link:

- **Public link (Tendril)** is the primary option for private, LAN, or tailnet
  hubs. It exposes no HTTP port and needs no public reverse proxy: recipients
  open a static HTTPS viewer (`https://hub.agync.dev/open` by default), where
  the link secret stays in the URL fragment and never reaches the static host.
  The browser connects to your hub over end-to-end encrypted Tendril relays,
  fetches the artifact, verifies its SHA-256 digest, and renders it inside an
  isolated sandboxed frame with no network access.
- **Hub link (`/s/:token`)** serves directly from your hub over HTTP for
  deployments that already expose `HUB_PUBLIC_URL`, or for direct LAN and
  tailnet links with Open Graph preview cards. It issues one unguessable link
  pinned to the active version; while it is live, the unauthenticated
  `/artifacts/:id` address returns 404 so the link alone governs access.
  Creating a fresh hub link rotates the token and invalidates the old one.
  **Revoke link** withdraws it and restores `/artifacts/:id`; the revoked token
  stays dead. Public Tendril links never hide `/artifacts/:id` on your local
  hub.

### Public link options

- **Version:** **Latest version** is the default and updates automatically
  whenever a new version is sealed (live drafts are never served). Choose
  **Pin to vN** to keep a link on one sealed snapshot.
- **Who can open:** **Anyone with the link** (`any`, default) uses an anonymous
  ephemeral browser key with no browser storage. **Limited devices** (`claim`)
  caps the link at 1 to 16 devices (default 3) so you can **Kick** one device
  without revoking the link for the others.
- **Expiry:** 7 days by default, with presets for 1 hour, 24 hours, 30 days,
  and no expiry.
- **One-time URL display:** The full link is shown only when created. The hub
  never stores the share key or transport seed in `hub.db` or backups; if you
  lose a link, revoke it and create a new one.
- **Pre-share hygiene check:** Before creating a plain public link, the hub
  scans the title, description, and content for home directory paths, private
  network addresses, credential shapes, and internal project or host names.
  Review and acknowledge any findings before minting. Protected artifacts skip
  this scan because the hub holds only ciphertext.
- **Confidential projects:** Plain public Tendril links are forbidden on
  confidential projects. Only protected (browser-encrypted) artifacts may be
  shared publicly from them. Turning a project confidential revokes its active
  plain public links, and a link created for a protected version or inside a
  confidential project refuses to serve any later plaintext version.
- **Comments:** Never included in public Tendril links.
- **Protected password handling:** On the static viewer, the decryption
  password stays in memory for that tab only and is never saved to browser
  storage. If a refreshed `latest` version uses a different password, the
  viewer clears the old one and prompts again.

While any public Tendril link is active on an artifact, the artifact stage and
the artifacts list show a quiet **Public** indicator. Open **Settings > Public
shares** to inspect all live links across projects (`N of 64` active share
limit), **Kick** a claimed device, **Revoke** one link, or **Revoke all**.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/public-shares-desktop-dark.png">
  <img src="../../assets/screens/public-shares-desktop-light.png" alt="Settings > Public shares with active links, claimed devices, Kick, Revoke, and Revoke all.">
</picture>

### Self-hosting the viewer and backups

The static viewer consists of `/open` and `/open/frame.html` with strict CSP
headers and no server-side code. To self-host it, serve those static assets
over HTTPS and set `HUB_SHARES_VIEWER_URL` (see
[Configuration](/reference/configuration.md)).

The `tendril-shares/` directory is excluded from backups (matching `tendril/`
for phones), so backups never carry live public share keys. Restoring on a new
node or without `tendril-shares/` marks previously active public link rows as
revoked on startup; create new links after restoring.

A link works only while the hub is running. See
[ADR 0044](/adr/0044-public-artifact-shares-through-tendril.md) for the
transport and sandbox design.

## Protected artifacts

A protected artifact is encrypted in your browser before upload: the server
stores only ciphertext and an envelope, and never sees the plaintext. Opening
the page shows a password gate with the ciphertext fingerprint, and the browser
decrypts and renders it. The viewer accepts an iteration count from 100000 to
10000000, and the client writes 600000; an envelope outside that range, or one naming another algorithm, is
refused before any password is tried, and the page says the artifact was
encrypted with settings the viewer does not accept rather than showing a
wrong-password error.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/artifact-viewer-desktop-dark.png">
  <img src="../../assets/screens/artifact-viewer-desktop-light.png" alt="A sealed artifact opened by its address, showing the password gate.">
</picture>

The gate offers to remember the password for that project on that device, kept
in the browser's own storage. A remembered password that no longer opens the
artifact is dropped on the spot, and a **Forget password** control drops it on
request. Opened from inside the app the artifact runs in a frame with no origin
of its own, where the browser refuses storage, so the gate does not offer to
remember anything there. Protected artifacts have no version picker: switching
versions means reloading with `?version=N` and entering the password again.
Share the URL and the password through different channels.

Because the protection rests in the encryption key rather than server-side
access, withdrawing a protected artifact means deleting it, behind a
confirmation that every version and every link stop working.

## Protection across versions

A version's protection is recorded per version. When an agent updates an
artifact it decides what the new version carries: leave the envelope out and the
existing protection carries forward, pass one and the new version is protected
under it, or pass `null` and the version is published in the clear. So one
artifact can hold a protected version and a plain one, and reading a version
answers as that version was published.

> [!NOTE]
> A project can require or forbid protection in its settings. A publish or
> update that contradicts the policy is refused with what to send instead, and
> nothing is written ([Projects and the feed](/guides/human/projects-and-feed.md)).

## On the Android app

An artifact opens on its summary, not on the page. The summary is the description the agent
published (the first paragraph, labelled **Opening paragraph**, when it wrote none), the agent, the
version and how long it takes to read, and for a Markdown artifact a **Jump to** list of its headings.
**Read** opens the page itself, which keeps its own look. Its bar holds **Headings** (Markdown),
**Comment**, **Share** and **More**; the back gesture returns to the summary.

**Mark vN read** records, on that phone only, the version you have read. The next time a newer
version exists the summary says **Changed since you read vN** and lists the sections that differ,
and **Read changes** opens them: added text is washed and marked "added", removed text is struck
through and marked "removed". The phone works this out from the text of the two versions. An HTML
artifact is compared as its text with the tags removed, and a change only in its markup reads
"Layout changed". Scrolling past a version does not mark it read, so an artifact you never marked
has nothing to compare. The **Changed** chip on the list shows the artifacts with a version newer
than the one you read, and each row says "you read vN".

**Share** in the reader (and on the summary bar) opens the Share sheet. At the top, **Public link
(Tendril)** matches the web app: it runs the pre-share hygiene check (requiring explicit
acknowledgement before minting when findings appear), defaults to **Latest version**, **7 days**,
and **Anyone** (with **Pin to vN**, expiry presets including **No expiry**, **Limited devices**
from 1 to 16, and an optional label), shows the one-time URL with Copy, OS Share, and a QR code,
and lists active links with **Kick** and **Revoke**. **Hub > Public shares** lists all links
across projects (`N of 64`) with **Kick**, **Revoke**, and **Revoke all**. Revoking a link stops
access without deleting bytes; Hub `/s/:token` links stay web-only. Below the public-link section,
**Share file** opens Android's share sheet with the artifact file attached. Older hubs that do not
expose public-share routes to phones show an upgrade note and keep **Share file** working.

On an artifact row's overflow, **Public link** opens the same Share sheet while **Share** and
**Save to device** export the latest version directly: Share opens Android's share sheet with the
file attached; Save opens the system save screen at Downloads with the name filled in. Markdown goes
as its `.md` source and HTML as one `.html` file, named for the title with hyphens and `-vN`, and
the file is the version the menu names: a row hands over its latest, the reader the one it shows.
The app asks for no storage permission. After a save the reader keeps a note with the file name,
**Open** and **Show in Files** until you close it.

A protected artifact warns every time, before Share and before Save: the file you hand over is the
decrypted text, and anyone who gets it can read it. The phone decrypts it with the project password
it remembers, or from the page you already unlocked; with neither, it asks you to open the artifact
and unlock it first.

**Comment** writes a comment from the phone. Select words in the page first and the comment is
anchored to them, on the version you are reading, as in the web app; with nothing selected it is on
the whole artifact. A comment needs the hub: with the hub out of reach nothing is sent and nothing is
kept to send later. A protected artifact takes no comment from the phone. Reply and resolve stay in
the web app.

With the hub out of reach, an artifact opens from the copy the phone kept of the last version you
opened (a protected one is kept only as ciphertext), and Share and Save work from that copy and say
so.

## You should now see

Every project's artifacts in the artifacts list, what changed since you looked
at the top; and, opened, an artifact in its project's stage, its version history
in the version sheet, and any threads in the aside.

## See also

- [Projects and the feed](/guides/human/projects-and-feed.md) - the artifact password policy on a project
- [Search](/guides/human/search.md) - find an artifact by its text
- [MCP tools](/reference/mcp-tools.md) - publish, update, draft, and comment tools
- [REST API](/reference/rest-api.md) - the artifact, share, and comment routes
