# Agent Hub for Android

The phone is where asks are answered. The app pairs with a hub through Tendril, holds
a session open for alerts, and shows Now, Projects, Artifacts and the Hub. It is a
Kotlin and Jetpack Compose app. `DESIGN.md` has the Android rules it is held to.

| Target | What it does |
|---|---|
| `make android/tendril` | Downloads Tendril's release AAR into `android/build/tendril/` and checks its pinned SHA-256; with `TENDRIL_DIR=path` it builds the binding from a checkout instead (`TENDRIL_REF` picks the tag or commit, default `v0.8.0`) |
| `make android/sherpa-onnx` | Prepares the pinned sherpa-onnx Android arm64 library for local Kokoro TTS |
| `make android/tinyasr` | Prepares the pinned TinyASR Android arm64 library for local offline speech recognition |
| `make android/voice-libs` | Runs `make android/sherpa-onnx` and `make android/tinyasr` to prepare the on-device voice libraries |
| `make android/build` | Debug APK |
| `make android/test` | Unit tests, Compose UI tests and a render of every screen |
| `make android/screenshots` | Writes every screen, light and dark, to `android/app/build/screenshots` |
| `make android/lint` | Android lint |
| `make android/devices` | Lists the devices adb sees |
| `make android/device DEVICE=serial` | Installs the debug build (package `dev.agync.agenthub.debug`, never colliding with a release install) and launches it. `HUB_TRANSPORT=tendril` tries a real hub |
| `make android/emu` | Boots the existing emulator and installs the debug build; refuses an x86_64 image, since the app is arm64 only |
| `make android/smoke DEVICE=serial` | Runs the instrumented test that loads Tendril's native library and creates an endpoint, on a device |
| `make android/test-hub HUB_BIN=path TENDRIL_DIR=path` | Builds the host Tendril library from `TENDRIL_DIR`, then runs the transport against a real hub binary and a real Tendril initiator: pair, confirm, `/devices/me`, `/home`, approve, unpair, over Wire v2 for a typed code and Wire v1 for a scanned one. `AGENT_HUB_TEST_RELAY=n0` (needs the network) gives the hub's code the `iroh://v2` hint so a scanned code pairs over Wire v2; `AGENT_HUB_V1_ONLY=1` with a hub from before Wire v2 runs the typed-code fallback instead |
| `make android/release` | Signed release APK, with `ANDROID_KEYSTORE_PROPERTIES=path/to/keystore.properties` |
| `make android/apk VERSION=x.y.z` | Unsigned release APK with that version, as the release workflow builds it before signing |

Needs the Android SDK (`ANDROID_HOME`, default `~/Android/Sdk`, with platform 37 and build-tools),
a JDK 17 or 21, and, only to build the Tendril binding from a checkout, an NDK, CMake 3.22.1 and the Rust target
`aarch64-linux-android`. `android/scripts/gradle.sh` finds them, runs Gradle under a CPU cap, and
installs nothing. The app ships `arm64-v8a` only, because Tendril does.

## Now

Now is a steady list. Asks that need you are grouped as Due today, Quick and Needs reading, and the
order is fixed when the screen opens: answering a row leaves it where it was with what was sent, and
an ask that arrives waits under a line until you press Show. Pull to refresh, Show and coming back
to Now after leaving it put the order together again. Tapping a question or an approval opens it in
a sheet over the list; tapping an answer sends it. Later puts an ask off on this phone only, for an
hour, until this evening or until tomorrow morning, and the hub is not told. The ordering and hold
logic is `model/SteadyList.kt` and is unit tested without a screen.

"Start a run" above the list opens a focus run: at most five questions and approvals, one to a
screen, with the agent's pick ready to send from the dock, and a done screen that says you can stop.
The run is `model/FocusRun.kt`.

Inside a run, questions from one agent with the same project, session, options and recommended
option are offered as a pile: "Answer N together" opens a sheet that lists every ask with a tick,
and one choice is held for each tick. A pile is an offer only. Approvals never pile, a pile is at
most five asks, and one with an ask due within the hour is not offered. `model/Piles.kt` decides
what piles, and is unit tested without a screen. The answers of a pile are held, taken back and
sent as a group by `HubRepository.holdAnswers` and `undoHeld`; each still goes to its own ask
with its own idempotency key. In walk mode the offer is a line and a big button, and a pile is
never sent by voice alone.

Every answer and approval decision waits on the phone for `HubRepository.HOLD` (5 seconds) with an
Undo, then sends. The hold lives in `HubRepository`, on a coroutine scope that outlives the screens
and holds no wakelock. It is written to the phone's store as it starts, sent at once when the app
leaves the screen, and sent on the next start if the app was closed inside the window. A held answer
is claimed for sending once; a send cut short by the process dying is sent again on the next start,
and the hub's idempotency key makes that second send a no-op.

## Walk mode

"Walk mode: read aloud" under the run offer is the same focus run, read aloud and answered by voice
or big buttons. Speech runs on the phone only, never through a cloud service: users can optionally
download Kokoro English (`~98 MB`, via sherpa-onnx) for natural offline voices and TinyASR English
(`~34 MB`, with Silero VAD) for offline speech recognition on Android 8+. Until a pack is downloaded
or when Phone default is selected, Walk mode uses Android's offline `TextToSpeech` and on-device
`SpeechRecognizer` (Android 12 and later). A phone without an on-device recogniser or downloaded
TinyASR pack gets buttons; there is no cloud fallback. Only the answer goes to the hub, through the
same hold and undo as any other.

`RECORD_AUDIO` is asked for when walk mode starts, after a screen that says why; a denial leaves
read aloud and buttons. A 2 second sample (`AudioRecord`, median of 100 ms windows) turns the room
into Good, Noisy, Too noisy or Not on this phone, with the margin thresholds in `model/Voice.kt`
(`AudioCheck`) as starting points to tune on devices. The mic opens only while an ask is on screen
and Answer by voice is held, or after the options when "Listen after reading" is on; it closes on
each result, and the lift of the finger is watched on the walk screen itself, since the button pressed is
replaced by the listening screen. With no offline voice nothing is spoken, rather than send the text
to a network voice. Both engines are let go when walk mode ends, its screen goes or the app stops, and the
screen is kept on only while an ask is being read or answered. Nothing runs in the background.

The walk is a state machine, `model/Walk.kt`, with the short command parser and the readout in
`model/Voice.kt`; both are unit tested without a screen or an engine. `voice/Voice.kt` runs the
machine against the engines, and `voice/AndroidVoice.kt` is the Android side. Tests use the fakes in
`src/test/.../voice/FakeVoice.kt`. Voice settings (speech and voice engines, model downloads,
preview, speed, what the speaker reads, listen after reading) are under Settings, Voice, and are
kept per phone.

## Follow-ups and threads

An answered ask opens on who answered and from where: "from this phone" only when `HubState.sent` records
that this phone sent it, since the hub says only "human". `model/FollowUps.kt` holds the words (the delivery
line, what the agent was told last without "(recommended)", the quote, the outcome line) and
`model/Thread.kt` turns the hub's thread, in event order, into rows, with a linked ask and its answer set in.
Both are unit tested without a screen. The thread comes from `GET /inbox/{id}/thread`; when that cannot be
read, the rows are worked out from the ask alone.

A follow-up is `HubRepository.followUp`: it posts to `POST /inbox/{id}/follow-up` with the text and an
idempotency key made once per composer sheet, and offline it waits in `HubState.followUps` (its own list,
kept under `followups.<hub>`, because an ask takes many and the answers' outbox holds one per ask). It goes
on the next refresh after the outbox, a refusal is kept with its reason and not retried, and the same key
sent twice is one follow-up on the hub. A follow-up is not held for the 5 second undo. The run's Follow up
bar and the done screen's rows come from `RunView.targets`; walk mode does not offer a follow-up by voice.
The seeded hub carries a release ask with a follow-up, a reply and a linked ask (`SeededHub.addLinkedAsk`
puts a waiting linked ask on Now) so the screens and tests have something to read.

## Nudges

A question or an approval the person is not ready to answer can be put to its agent: "Still relevant?" and "Ask for
more context", in a "Not ready to answer" group under the answers in a run, the quick sheet and an opened ask. A nudge
is `HubRepository.holdNudge`: it is held for the same 5 seconds with an Undo as an answer (a `DecisionKind.NudgeRelevance`
or `NudgeContext` in the same held map, so flush on leaving and recovery after a close come for free), and then
`POST /inbox/{id}/nudge` under a key made from the held record. It never enters the answers' outbox: offline it waits in
`HubState.nudges` (kept under `nudges.<hub>`, like follow-ups), the ask reads as waiting on its agent meanwhile, and one
the hub refuses keeps its text with the reason in plain words (`NudgeWords.refused`). The controls are drawn only for an
ask with `Ask.canNudge`, which needs the hub to say `waiting_on`, so a hub from before nudges shows none. Walk mode puts an ask to its agent by voice ("still relevant", "ask for more context": `Said.Nudge`, shown as Heard as and sent only on "send" or a tap) or with two 64 dp buttons, through the same `runNudge` hold; "more context" is still `Said.MoreContext`, told apart by the word "ask".

An ask the agent has not replied to (`Ask.waitingOnAgent`) leaves Needs you for Can wait, and out of runs and alerts.
Its reply (`Ask.reply`) brings it back with a copper "Updated" and what the agent added, which a run, the sheet and the
opened ask draw under the "Context" in place. `model/Nudges.kt` holds the types and the words; `AlertEngine` keeps what
the shade was told by ask and reply id, so a reply is one notice. Walk mode does not offer a nudge yet.

## Updates

"Since you looked" is a digest, not a stream. Now shows one line, "11 updates in 3 projects", and
Open digest opens a screen with one line per project: a count and a summary of the newest finished
and published items by name. A line opens to its updates, and the check marks the project seen.
Nothing there is an ask. The grouping, the summary and the held order are `model/Digest.kt`, unit
tested without a screen. It is built from the snapshot Now already refetches: there is no new
route and no polling.

Seen is a cursor per project, kept on the phone and moved at once. `HubRepository.markSeen` holds
the hub's `feed/seen` call for the same 5 seconds as an answer, so Undo puts the cursor back and the
hub never hears of it; a call the hub cannot take yet is kept in the store and sent on a later
refresh. Opening a project's feed moves its cursor too.

## Artifacts

An artifact opens on a summary: the agent's description (or the opening paragraph), the version, how long it
reads, what changed since the version this phone last marked read, and for Markdown a list of headings. The
last read version is `data/ArtifactReads.kt`, kept per phone and per hub and never sent. What changed is
`model/ArtifactText.kt` (`ArtifactChanges`): both versions' text from `/raw?version=N`, split into paragraphs
under their headings and compared, with HTML reduced to its text. All of it is unit tested without a screen.

Share and Save to device are `model/ArtifactExport.kt` (file name, version, the protected warning and its gate)
and `data/ArtifactHandoff.kt` (the bytes, decrypted on the phone for a protected artifact). The screens go
through `ui/FileHandoff.kt`, which `MainActivity` implements: Share is `ACTION_SEND` over a `FileProvider` URI
for a file in `cache/shared` (one file at a time, cleared on the next share and on start), and Save is
`ACTION_CREATE_DOCUMENT` starting at Downloads. The app holds no storage permission. A protected artifact
warns on every Share and Save, in `ArtifactExport.gate`, which keeps no memory of an earlier yes.

A comment is posted by `ArtifactDesk.comment` with the anchor from `model/CommentAnchors.kt`: the page is
asked for its selection with one fixed `evaluateJavascript` call and answers with the quote and 32 characters
either side. The web view has no JavaScript interface, no file access and no network. The last opened version
of each artifact is kept in `files/artifacts` (a protected one only sealed), so the reader, Share and Save work
with the hub out of reach; `data/ArtifactCopies.kt`.

## Signing

The release key never lives in this repository. `keystore.properties` holds `storeFile`,
`storePassword`, `keyAlias` and `keyPassword`; a relative `storeFile` is read next to the
properties file. Point `ANDROID_KEYSTORE_PROPERTIES` (or the Gradle property
`agenthub.keystoreProperties`) at it. Without one, the release build is unsigned.

Every GitHub release carries a signed APK: the release workflow builds it unsigned and signs it in
a separate job with the key held in the `release-signing` environment (see `RELEASING.md`).

## Which hub the app talks to

`-PhubTransport=seeded` runs the whole app against built-in sample data, with a pairing that accepts
any code, so every screen can be used with no hub. `-PhubTransport=tendril` is the real transport:
pairing and the REST API go through a Tendril session (HTTP/2 over the session, OkHttp on a pipe
socket, no credential). Debug builds and the screenshots default to seeded, the release build to
tendril; the property overrides either.

## Layout

- `ui/theme` tokens, type, glyphs and controls; `ui/screens` one file per area; `ui/Root.kt` the shell
- `data` the hub client contract, the seeded hub, the repository (cache, offline queue, snooze)
- `viewmodel` state holders; `model` the words and counts the screens show
- `alerts` the refetch-and-notify logic, the notification poster, the held-session service, the tile
- `tendril` the only code that touches Tendril: the session pipe, the HTTP transport, the hub client and its JSON mapping; `pairing` the seam in front of it
- `widgets` the three launcher widgets (Glance): they read the cache and only open the app
