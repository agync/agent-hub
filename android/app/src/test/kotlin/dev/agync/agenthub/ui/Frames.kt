package dev.agync.agenthub.ui

import androidx.compose.runtime.Composable
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.data.Refusal
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.pairing.Handshake
import dev.agync.agenthub.pairing.PairOffer
import dev.agync.agenthub.ui.screens.ArtifactsScreen
import dev.agync.agenthub.ui.screens.HubScreen
import dev.agync.agenthub.ui.screens.ItemActions
import dev.agync.agenthub.ui.screens.ItemScreen
import dev.agync.agenthub.ui.screens.MemberScreen
import dev.agync.agenthub.ui.screens.NowActions
import dev.agync.agenthub.ui.screens.NowScreen
import dev.agync.agenthub.ui.screens.PairActions
import dev.agync.agenthub.ui.screens.PairScreen
import dev.agync.agenthub.ui.screens.ProjectScreen
import dev.agync.agenthub.ui.screens.ProjectsScreen
import dev.agync.agenthub.ui.screens.SessionScreen
import dev.agync.agenthub.ui.screens.SettingsActions
import dev.agync.agenthub.ui.screens.SearchScreen
import dev.agync.agenthub.ui.screens.SettingsScreen
import dev.agync.agenthub.ui.screens.StorageScreen
import dev.agync.agenthub.ui.screens.ViewerScreen
import dev.agync.agenthub.ui.screens.ArtifactHandoffs
import dev.agync.agenthub.ui.screens.HandoffRequest
import dev.agync.agenthub.ui.screens.ViewerSheet
import dev.agync.agenthub.data.ArtifactHandoff
import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.Handoff
import dev.agync.agenthub.model.SavedFile
import dev.agync.agenthub.model.Selection
import dev.agync.agenthub.viewmodel.ChangesState
import dev.agync.agenthub.viewmodel.ViewerMode
import dev.agync.agenthub.data.DevicePrefs
import dev.agync.agenthub.viewmodel.ArtifactsViewModel
import dev.agync.agenthub.viewmodel.HubViewModel
import dev.agync.agenthub.viewmodel.ItemViewModel
import dev.agync.agenthub.viewmodel.MemberViewModel
import dev.agync.agenthub.viewmodel.NowScreenKind
import dev.agync.agenthub.viewmodel.NowViewModel
import dev.agync.agenthub.model.PairWait
import dev.agync.agenthub.viewmodel.PairStep
import dev.agync.agenthub.viewmodel.StopReason
import dev.agync.agenthub.viewmodel.ProjectViewModel
import dev.agync.agenthub.viewmodel.SearchViewModel
import dev.agync.agenthub.viewmodel.ProjectsViewModel
import dev.agync.agenthub.viewmodel.SessionViewModel
import dev.agync.agenthub.viewmodel.ViewerViewModel
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.NowBuilder
import dev.agync.agenthub.model.RowState
import dev.agync.agenthub.model.Sent
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.SteadyGroup
import dev.agync.agenthub.model.SteadyHold
import dev.agync.agenthub.model.SteadyList
import dev.agync.agenthub.ui.screens.QuickSheet
import dev.agync.agenthub.ui.screens.DigestActions
import dev.agync.agenthub.ui.screens.DigestScreen
import dev.agync.agenthub.model.DigestBuilder
import dev.agync.agenthub.model.DigestView
import dev.agync.agenthub.data.SeenHold
import dev.agync.agenthub.data.SeenMark
import dev.agync.agenthub.ui.screens.RunActions
import dev.agync.agenthub.ui.screens.RunScreen
import dev.agync.agenthub.data.DecisionKind
import dev.agync.agenthub.data.HeldDecision
import dev.agync.agenthub.data.QueuedDecision
import dev.agync.agenthub.model.FocusRun
import dev.agync.agenthub.model.RunView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import kotlinx.coroutines.runBlocking

/** One board frame: how to draw it and the device it is drawn on. */
class Frame(val name: String, val time: String = "14:32", val fontScale: Float = 1f, val tablet: Boolean = false, val nav: Int? = null, val badge: Int = 3, val content: @Composable () -> Unit)

private val noPair = PairActions({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
private val noNow = NowActions({}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
private val noDigest = DigestActions({}, {}, {}, {}, {}, {})
private val noItem = ItemActions({}, {}, {}, {}, {}, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {})

object Frames {
  val names =
    listOf(
      "pair-welcome", "pair-scan", "pair-confirm", "pair-sas", "pair-sas-slow", "pair-confirmed", "pair-refused", "pair-ran-out", "pair-notify", "pair-manual", "pair-code-failed", "pair-camera-denied", "pair-notify-denied",
      "pair-too-old", "home", "home-top", "home-steady", "home-since", "digest", "digest-open", "digest-seen", "digest-all-seen", "digest-calm", "digest-200", "home-steady-200", "home-held", "home-new", "home-done", "home-holding", "run-offer", "run-approval", "run-ask", "run-ask-context", "run-sent", "run-undo", "run-later", "run-done", "run-pile", "run-pile-sheet", "run-pile-left", "run-pile-undo", "walk-pile", "walk-pile-sheet", "walk-d1", "walk-d2", "walk-d3", "walk-d4", "walk-d5", "walk-d6", "walk-nudge-heard", "walk-nudge-undo", "walk-nudge-ended", "walk-v1", "walk-v2", "walk-v3", "walk-v3b", "walk-v4", "walk-v5", "quick-sheet", "quick-sheet-rec", "quick-approval", "quick-later", "home-live", "home-rec", "home-empty", "home-offline", "unreachable", "unpaired", "home-200",
      "item-question", "item-question-rec", "item-approval", "item-enrol", "item-queued", "item-refused", "item-resolved",
      "run-nudge-sheet", "run-nudge-undo", "run-nudge-done", "run-ask-updated", "quick-nudge", "home-asked", "home-waiting-agent", "item-waiting", "item-updated",
      "projects", "project-feed", "project-sessions", "session", "artifacts", "artifact-viewer", "artifact-locked",
      "artifact-menu", "artifact-summary-plain", "artifact-summary-protected", "artifact-changes", "artifact-reader", "artifact-headings", "artifact-more", "artifact-versions", "artifact-saved", "artifact-share-warning", "artifact-save-warning", "artifact-offline", "artifact-compose", "artifact-comments",
      "hub", "member", "settings", "hub-page", "hub-page-other", "hub-unpair", "hub-unpair-unreachable", "storage-prune", "tablet", "nav-200", "search",
    )

  private fun rigLoaded(): Fixtures.Rig = Fixtures.rig().also { runBlocking { it.repo.refresh() } }

  private fun nowVm(rig: Fixtures.Rig) = NowViewModel(rig.repo, Fixtures.fmt(), rig.clock)

  /** The loaded Now the person sees, built the way the screen builds it: a fresh view model starts as Loading until something collects it. */
  private fun loadedUi(rig: Fixtures.Rig, vm: NowViewModel) =
    vm.ui.value.copy(kind = NowScreenKind.Content, meta = "Tue 24 Nov · 2 live · synced 14:32", lastVia = "LAN")

  /** Now with the steady list in [hold]'s order, built the way the view model builds it. */
  private fun steadyUi(rig: Fixtures.Rig, hold: SteadyHold? = null, sent: Map<String, Sent> = emptyMap(), state: dev.agync.agenthub.data.HubState = rig.repo.state.value): dev.agync.agenthub.viewmodel.NowUi {
    val view = SteadyList.arrange(hold, state, Fixtures.now, fmt.zone, sent).view
    return nowVm(rig).ui.value.copy(
      kind = NowScreenKind.Content, meta = "Tue 24 Nov · 2 live · synced 14:32", lastVia = "LAN",
      model = NowBuilder.build(state, Fixtures.now, fmt), steady = view, offer = FocusRun.offer(view), digest = DigestBuilder.arrange(null, state).view, digestNow = DigestBuilder.arrange(null, state).view,
    )
  }

  /** A decision held on the phone, as the repository holds one, without a timer that could send it mid-frame. */
  private fun held(ask: dev.agync.agenthub.model.Ask, kind: DecisionKind, text: String?, label: String) =
    HeldDecision(QueuedDecision(ask.id, ask.agent, ask.sentence, kind, text, queuedAtEpochMilli = Fixtures.now.toEpochMilli()), label, Fixtures.now.plusSeconds(5).toEpochMilli())

  /** The digest as it is put together, then with [marked] projects marked seen on the phone, still inside their undo window. */
  private fun digestView(rig: Fixtures.Rig, marked: Set<String> = emptySet(), calm: Boolean = false): DigestView {
    val state = rig.repo.state.value
    val first = DigestBuilder.arrange(null, state)
    if (marked.isEmpty()) return first.view
    val marks = first.view.rows.filter { it.line.project in marked }.map { SeenMark(it.line.project, it.line.newest.id, it.line.newest.at) }
    val after =
      state.copy(
        seenCursors = marks.associate { it.project to it.at }, seenMarkedAt = Fixtures.now,
        seenHeld = if (calm) emptyMap() else marks.associate { it.project to SeenHold(it, null, null, Fixtures.now) },
      )
    return DigestBuilder.arrange(if (calm) null else first.hold, after).view
  }

  private val noRun = RunActions({}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }, {}, {}, {})

  /** The run of every ask Now offers, moved on past [answered], with [held] still on the phone. */
  private fun runView(rig: Fixtures.Rig, answered: List<Pair<String, String>>, held: Map<String, HeldDecision>, end: Boolean = false, opened: dev.agync.agenthub.model.Arranged = opened(rig), withSent: Boolean = false): RunView {
    val sent = held.mapValues { Sent(it.value.label, Fixtures.now) } + answered.associate { (id, label) -> id to Sent(label, Fixtures.now) }
    val state = rig.repo.state.value.let { s -> s.copy(held = held, sent = sent) }
    val view = SteadyList.arrange(opened.hold, state, Fixtures.now, fmt.zone, state.sent).view
    val waiting = state.snapshot!!.asks.filter { it.waiting }.mapTo(HashSet()) { it.id }
    var run = FocusRun.start(FocusRun.offer(opened.view)!!, quick = false)
    for ((id, label) in answered) run = run.answered(id, label, waiting)
    if (end) run = run.end()
    return RunView.of(run, view, held, waiting, sent = if (withSent) sent else emptyMap())
  }

  private fun opened(rig: Fixtures.Rig) = SteadyList.arrange(null, rig.repo.state.value, Fixtures.now, fmt.zone, emptyMap())

  /** The run's nudge frames: the form over the ask, the bar after a nudge, the done screen with what was asked, and an ask the agent added to. */
  private fun nudgeRunFrame(name: String, rig: Fixtures.Rig): Frame {
    rig.repo.unsnooze("DS5REF")
    val opened = opened(rig)
    val asks = rig.repo.state.value.snapshot!!.asks.associateBy { it.id }
    val waiting = asks.values.filter { it.waiting }.mapTo(HashSet()) { it.id }
    fun nudgeHeld(id: String, kind: NudgeAsk) = held(asks.getValue(id), DecisionKind.of(kind), null, NudgeWords.label(kind))
    val run0 = FocusRun.start(FocusRun.offer(opened.view)!!, quick = false)
    return when (name) {
      "run-nudge-sheet" -> {
        val view = runView(rig, listOf("7HQ2KD" to "Approved"), emptyMap(), opened = opened)
        Frame(name) { RunScreen(view, fmt, Fixtures.now, noRun, initialNudge = true) }
      }
      "run-nudge-undo" -> {
        val h = mapOf("DS5REF" to nudgeHeld("DS5REF", NudgeAsk.Context))
        val state = rig.repo.state.value.copy(held = h, sent = mapOf("DS5REF" to Sent("Asked for more", Fixtures.now, nudge = true)))
        val run = run0.later("7HQ2KD", Fixtures.now.plusSeconds(3600), waiting).asked("DS5REF", NudgeAsk.Context, waiting - "DS5REF")
        val view = RunView.of(run, SteadyList.arrange(opened.hold, state, Fixtures.now, fmt.zone, state.sent).view, h, waiting - "DS5REF", sent = state.sent)
        Frame(name) { RunScreen(view, fmt, Fixtures.now, noRun) }
      }
      "run-nudge-done" -> {
        runBlocking {
          rig.seeded.nudge("7HQ2KD", NudgeAsk.Context, "Which tables?", "k1")
          rig.seeded.nudge("DS5REF", NudgeAsk.Relevance, null, "k2")
          rig.seeded.withdraw("DS5REF", "done in #212", "docs-sweep")
          rig.repo.refresh()
        }
        val latest = rig.repo.state.value.snapshot!!.asks.associateBy { it.id }
        val run = run0.asked("7HQ2KD", NudgeAsk.Context, emptySet()).asked("DS5REF", NudgeAsk.Relevance, emptySet()).end()
        val view = RunView.of(run, SteadyList.arrange(null, rig.repo.state.value, Fixtures.now, fmt.zone, emptyMap()).view, emptyMap(), emptySet(), latest = latest)
        Frame(name) { RunScreen(view, fmt, Fixtures.now, noRun) }
      }
      else -> {
        runBlocking {
          rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "What does tonight mean?", "k1")
          rig.seeded.deliverNudges("9MX4TB")
          rig.seeded.respond("9MX4TB", Respond.Context, "Tonight means 22:00, after the backups finish. The drain takes about 20 minutes a node.")
          rig.repo.refresh()
        }
        val latest = rig.repo.state.value.snapshot!!.asks.associateBy { it.id }
        val ids = setOf("7HQ2KD", "DS5REF", "9MX4TB")
        val run = FocusRun(opened.view.rows.map { it.ask }.filter { it.id in ids }, quick = false).later("7HQ2KD", Fixtures.now.plusSeconds(3600), ids).later("DS5REF", Fixtures.now.plusSeconds(3600), ids)
        val view = RunView.of(run, SteadyList.arrange(opened.hold, rig.repo.state.value, Fixtures.now, fmt.zone, emptyMap()).view, emptyMap(), ids, latest = latest)
        Frame(name) { RunScreen(view, fmt, Fixtures.now, noRun) }
      }
    }
  }

  private val headset = dev.agync.agenthub.model.AudioReport(dev.agync.agenthub.model.MicKind.Bluetooth, true, dev.agync.agenthub.model.AudioSample(-52.0, false), true)
  private val phoneMic = dev.agync.agenthub.model.AudioReport(dev.agync.agenthub.model.MicKind.Phone, false, dev.agync.agenthub.model.AudioSample(-40.0, false), true)

  /** Walk mode's frames, each put in its state the way a walk would put it there, over a run of three seeded asks. */
  private fun walkFrame(name: String, rig: Fixtures.Rig): Frame {
    rig.repo.unsnooze("DS5REF")
    val asks = rig.repo.state.value.snapshot!!.asks.associateBy { it.id }
    val ref = asks.getValue("DS5REF")
    val approve = asks.getValue("7HQ2KD")
    val waiting = asks.values.filter { it.waiting }.mapTo(HashSet()) { it.id }
    val steady = opened(rig).view
    var run = FocusRun(listOf(ref, approve, asks.getValue("9MX4TB")), quick = false)
    var held = emptyMap<String, HeldDecision>()
    fun machine(remembered: dev.agync.agenthub.model.SpeakerReads? = dev.agync.agenthub.model.SpeakerReads.Titles, first: Boolean = false) =
      dev.agync.agenthub.model.WalkMachine(remembered, firstCheck = first, zone = fmt.zone, now = { Fixtures.now })
    val m =
      when (name) {
        "walk-d1" -> machine(first = true).apply { open(true, true); checked(headset) }
        "walk-d2" -> machine().apply { open(true, true); checked(headset); start(); shown(ref, false); phraseStarted(0) }
        "walk-d3" -> machine().apply { open(true, true); checked(headset); start(); shown(ref, false); talk(); heard(listOf("put it under reference please", "put it under preference please")) }
        "walk-d4" -> {
          held = mapOf("DS5REF" to held(ref, DecisionKind.Answer, "Reference (recommended)", "Reference"))
          run = run.answered("DS5REF", "Reference", waiting)
          machine().apply { open(true, true); checked(headset); start(); shown(approve, false); phraseStarted(1) }
        }
        "walk-d5" -> {
          run = run.answered("DS5REF", "Reference", waiting).answered("7HQ2KD", "Approved", waiting).end()
          machine().apply { open(true, true); checked(headset); start(); shown(asks.getValue("9MX4TB").copy(prose = "Compare:\n\n| node | now |\n|---|---|\n| a | 1.30 |"), false); runDone() }
        }
        "walk-d6" -> machine().apply { open(false, false) }
        "walk-nudge-heard" -> machine().apply { open(true, true); checked(headset); start(); shown(ref, false); talk(); heard(listOf("ask for more context")) }
        "walk-nudge-undo" -> {
          held = mapOf("DS5REF" to held(ref, DecisionKind.of(NudgeAsk.Context), null, NudgeWords.label(NudgeAsk.Context)))
          run = run.asked("DS5REF", NudgeAsk.Context, waiting - "DS5REF")
          machine().apply { open(true, true); checked(headset); start(); shown(approve, false); phraseStarted(1) }
        }
        "walk-nudge-ended" -> {
          run = run.answered("DS5REF", "Reference", waiting).asked("7HQ2KD", NudgeAsk.Context, waiting).end()
          machine().apply { open(true, true); checked(headset); start(); shown(asks.getValue("9MX4TB"), false); runDone() }
        }
        "walk-v1" -> machine().apply { open(true, true); checked(headset.copy(sample = dev.agync.agenthub.model.AudioSample(-40.0, false))); start(); shown(ref, false) }
        "walk-v2" -> machine().apply { open(true, true); checked(headset.copy(mic = dev.agync.agenthub.model.MicKind.Phone, sample = dev.agync.agenthub.model.AudioSample(-29.0, false))) }
        "walk-v3" -> machine(remembered = null).apply { open(true, true); checked(phoneMic) }
        "walk-v3b" -> machine().apply { open(true, true); checked(phoneMic) }
        else -> {
          run = run.answered("DS5REF", "Reference", waiting)
          machine().apply { open(true, true); checked(headset); start(); shown(approve, false); talk(); heard(listOf("decline the migration needs a backup first", "decline the migration needs a pickup first", "decline the migration needs a back up first")) }
        }
      }
    val view = RunView.of(run, steady, held, waiting)
    val walk = m.state
    return Frame(name) {
      dev.agync.agenthub.ui.screens.WalkScreen(walk, view, 3, 0.6f, dev.agync.agenthub.ui.screens.WalkActions(), fixing = if (name == "walk-v4") 5 else null)
    }
  }

  /** Three questions from docs-writer with the same answers: the pile the board draws. */
  private val pileAsks =
    listOf("Getting started" to 30L, "Pairing a phone" to 20L, "Storage and prune" to 10L).mapIndexed { i, (page, minutes) ->
      dev.agync.agenthub.model.Ask(
        "PG${i + 1}", dev.agync.agenthub.model.AskKind.Question, "docs-writer", "Publish $page?", prose = "The page is built and checked. It goes live on the docs site.",
        project = "docs-site", tool = "claude", askedAt = Fixtures.now.minusSeconds(minutes * 60), answers = listOf("Publish (recommended)", "Hold", "Later"),
        receipts = dev.agync.agenthub.model.Receipts(session = "docs-writer-s"),
      )
    }

  /** The run frames of a pile: three same-shaped asks, on screen, opened, with one left out, held with Undo all, and in walk mode. */
  private fun pileFrame(name: String): Frame {
    val ids = pileAsks.mapTo(HashSet()) { it.id }
    var run = FocusRun(pileAsks, quick = false)
    var held = emptyMap<String, HeldDecision>()
    var waiting: Set<String> = ids
    if (name == "run-pile-undo") {
      held = pileAsks.associate { it.id to held(it, DecisionKind.Answer, "Publish (recommended)", "Publish").copy(group = "g1") }
      waiting = emptySet()
      run = run.answeredTogether(ids.toList(), "Publish", waiting)
    }
    val view = RunView.of(run, dev.agync.agenthub.model.SteadyView(), held, waiting, Fixtures.now)
    if (name.startsWith("walk-pile")) {
      val machine =
        dev.agync.agenthub.model.WalkMachine(dev.agync.agenthub.model.SpeakerReads.Titles, zone = fmt.zone, now = { Fixtures.now }).apply {
          open(true, true); checked(headset); start(); shown(pileAsks.first(), false, pile = view.pile); phraseStarted(0)
        }
      return Frame(name) { dev.agync.agenthub.ui.screens.WalkScreen(machine.state, view, 3, 0.6f, dev.agync.agenthub.ui.screens.WalkActions(), initialPile = name == "walk-pile-sheet") }
    }
    return Frame(name) {
      RunScreen(view, fmt, Fixtures.now, noRun, initialPile = name == "run-pile-sheet" || name == "run-pile-left", initialLeft = if (name == "run-pile-left") setOf("PG2") else emptySet())
    }
  }
  private fun artifactHandoffs(rig: Fixtures.Rig) =
    ArtifactHandoffs(ArtifactHandoff(rig.repo, { null }, { _, _ -> null }), FileHandoff.None, {}, {})

  /** The viewer of [id] as a person sees it who marked v3 read: the changes since then are worked out already. */
  private fun changed(rig: Fixtures.Rig, id: String, mode: ViewerMode = ViewerMode.Summary): ViewerViewModel {
    rig.repo.desk.reads.markRead(id, 3)
    val vm = ViewerViewModel(rig.repo, id)
    val view = runBlocking { rig.repo.desk.open(id, 4) }
    vm.show(4)
    vm.changes.value = ChangesState.Ready(3, 4, runBlocking { rig.repo.desk.changes(view, 3)!! })
    vm.mode.value = mode
    return vm
  }

  private fun linkedAsk(rig: Fixtures.Rig) = rig.repo.state.value.snapshot!!.asks.first { it.id == "7HQ2KD" }.copy(agent = "claude", sentence = "wants you to approve this plan before the migration runs")

  private fun itemVm(rig: Fixtures.Rig, id: String) = ItemViewModel(rig.repo, id, Fixtures.fmt(), rig.clock)

  private val fmt: Fmt = Fixtures.fmt()
  private val hs = Handshake("h", "home hub", "k7m2 qwxa 4fbn r3td", "LAN")

  private fun waiting(seconds: Long, checkedAgo: Long? = null): PairWait {
    val since = Fixtures.now.minusSeconds(seconds)
    return PairWait(since, since.plusSeconds(15 * 60), checkedAgo?.let { Fixtures.now.minusSeconds(it) })
  }

  private val offer = PairOffer("tendril://pair?v=1", "home hub", "TND-4F9K-22XQ-8N3P", Fixtures.now.plusSeconds(15 * 60))

  fun build(name: String): Frame {
    val rig = rigLoaded()
    val now = Fixtures.now
    rig.repo.snooze("DS5REF")
    return when (name) {
      "pair-welcome" -> Frame(name) { PairScreen(PairStep.Welcome, DevicePrefs(), fmt, noPair) {} }
      "pair-scan" -> Frame(name) { PairScreen(PairStep.Scan(), DevicePrefs(), fmt, noPair, scanner = {}) }
      "pair-confirm" -> Frame(name) { PairScreen(PairStep.Confirm(offer, "pixel-phone"), DevicePrefs(), fmt, noPair) {} }
      "pair-sas" -> Frame(name) { PairScreen(PairStep.CheckString(hs, wait = waiting(42)), DevicePrefs(), fmt, noPair, clock = Fixtures.clock()) {} }
      "pair-sas-slow" -> Frame(name) { PairScreen(PairStep.CheckString(hs, wait = waiting(125, checkedAgo = 2)), DevicePrefs(), fmt, noPair, clock = Fixtures.clock()) {} }
      "pair-confirmed" -> Frame(name) { PairScreen(PairStep.Confirmed(hs), DevicePrefs(), fmt, noPair) {} }
      "pair-refused" -> Frame(name) { PairScreen(PairStep.Stopped(StopReason.Refused), DevicePrefs(), fmt, noPair) {} }
      "pair-ran-out" -> Frame(name) { PairScreen(PairStep.Stopped(StopReason.RanOut(Fixtures.now)), DevicePrefs(), fmt, noPair) {} }
      "pair-notify" -> Frame(name) { PairScreen(PairStep.Alerts("home hub"), DevicePrefs(alertFinished = false), fmt, noPair) {} }
      "pair-manual" -> Frame(name) { PairScreen(PairStep.Manual("TND-4F9K-22XQ-8N3P", "192.168.1.10:48732"), DevicePrefs(), fmt, noPair) {} }
      "pair-code-failed" -> Frame(name) { PairScreen(PairStep.CodeFailed(), DevicePrefs(), fmt, noPair) {} }
      "pair-camera-denied" -> Frame(name) { PairScreen(PairStep.Scan(cameraDenied = true), DevicePrefs(), fmt, noPair) {} }
      "pair-notify-denied" -> Frame(name) { PairScreen(PairStep.Alerts("home hub", notificationsDenied = true), DevicePrefs(), fmt, noPair) {} }
      "pair-too-old" -> {
        rig.seeded.version = "1.11.0"
        runBlocking { rig.repo.refresh() }
        Frame(name) { NowScreen(nowVm(rig).ui.value, fmt, noNow) }
      }
      "home" -> Frame(name, nav = 0, badge = 3) { NowScreen(nowVm(rig).ui.value, fmt, noNow) }
      "home-top" -> Frame(name, nav = 0, badge = 3) { NowScreen(loadedUi(rig, nowVm(rig)), fmt, noNow) }
      "home-steady" -> {
        rig.repo.unsnooze("DS5REF")
        Frame(name, nav = 0, badge = 4) { NowScreen(steadyUi(rig), fmt, noNow) }
      }
      "home-since" -> {
        rig.repo.unsnooze("DS5REF")
        Frame(name, nav = 0, badge = 4) { NowScreen(steadyUi(rig), fmt, noNow, initialScrollIndex = 30) }
      }
      "digest", "digest-200" -> Frame(name, fontScale = if (name == "digest-200") 2f else 1f) { DigestScreen(digestView(rig), fmt, noDigest) }
      "digest-open" -> Frame(name) { DigestScreen(digestView(rig), fmt, noDigest, initialOpen = setOf("billing-svc")) }
      "digest-seen" -> Frame(name) { DigestScreen(digestView(rig, setOf("home-lab")), fmt, noDigest) }
      "digest-all-seen" -> Frame(name) { DigestScreen(digestView(rig, setOf("billing-svc", "home-lab", "docs-site")), fmt, noDigest) }
      "digest-calm" -> Frame(name) { DigestScreen(digestView(rig, setOf("billing-svc", "home-lab", "docs-site"), calm = true), fmt, noDigest) }
      "home-steady-200" -> {
        rig.repo.unsnooze("DS5REF")
        Frame(name, nav = 0, badge = 4, fontScale = 2f) { NowScreen(steadyUi(rig), fmt, noNow) }
      }
      "home-held", "home-new" -> {
        rig.repo.unsnooze("DS5REF")
        val first = opened(rig)
        val picked = first.view.rows.first { it.group == SteadyGroup.Quick }.ask
        runBlocking {
          rig.repo.answer(picked, picked.answers.first())
          rig.seeded.captureIdea("home-lab", "Try Longhorn for the media volume", null)
          rig.repo.refresh()
        }
        val sent = mapOf(picked.id to Sent("Reference", Fixtures.now))
        Frame(name, nav = 0, badge = 4) { NowScreen(steadyUi(rig, first.hold, sent), fmt, noNow, initialScrollIndex = if (name == "home-new") 8 else 3) }
      }
      "home-done" -> {
        rig.repo.unsnooze("DS5REF")
        val first = opened(rig)
        val sent = mutableMapOf<String, Sent>()
        runBlocking {
          for (row in first.view.rows.filter { it.group != SteadyGroup.NeedsReading }) {
            if (row.ask.kind == AskKind.Approval) { rig.repo.decide(row.ask, true, null); sent[row.ask.id] = Sent("Approved", Fixtures.now) }
            else { rig.repo.answer(row.ask, row.ask.answers.first()); sent[row.ask.id] = Sent("Reference", Fixtures.now) }
          }
        }
        Frame(name, nav = 0, badge = 2) { NowScreen(steadyUi(rig, first.hold, sent), fmt, noNow) }
      }
      "home-holding" -> {
        rig.repo.unsnooze("DS5REF")
        val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == "DS5REF" }
        val h = held(ask, DecisionKind.Answer, ask.answers.first(), "Reference")
        val state = rig.repo.state.value.copy(held = mapOf("DS5REF" to h), sent = mapOf("DS5REF" to Sent("Reference", Fixtures.now)))
        val first = opened(rig)
        Frame(name, nav = 0, badge = 3) { NowScreen(steadyUi(rig, first.hold, state.sent, state), fmt, noNow.copy(onStartRun = {}), initialScrollIndex = 4) }
      }
      "run-pile", "run-pile-sheet", "run-pile-left", "run-pile-undo", "walk-pile", "walk-pile-sheet" -> pileFrame(name)
      "run-offer" -> {
        rig.repo.unsnooze("DS5REF")
        Frame(name, nav = 0, badge = 4) { NowScreen(steadyUi(rig), fmt, noNow.copy(onStartRun = {}, onWalk = {})) }
      }
      "run-approval", "run-ask", "run-ask-context", "run-sent", "run-undo", "run-later", "run-done" -> {
        rig.repo.unsnooze("DS5REF")
        val asks = rig.repo.state.value.snapshot!!.asks.associateBy { it.id }
        val approved = held(asks.getValue("7HQ2KD"), DecisionKind.Approve, null, "Approved")
        val view =
          when (name) {
            "run-approval", "run-later" -> runView(rig, emptyList(), emptyMap())
            "run-ask", "run-ask-context" -> runView(rig, listOf("7HQ2KD" to "Approved"), emptyMap())
            "run-sent" -> runView(rig, listOf("7HQ2KD" to "Approved"), emptyMap(), withSent = true)
            "run-undo" -> runView(rig, listOf("7HQ2KD" to "Approved"), mapOf("7HQ2KD" to approved))
            else -> {
              val before = opened(rig)
              runBlocking {
                rig.repo.decide(asks.getValue("7HQ2KD"), true, null)
                rig.repo.answer(asks.getValue("DS5REF"), "Reference (recommended)")
              }
              runView(rig, listOf("7HQ2KD" to "Approved", "DS5REF" to "Reference"), emptyMap(), end = true, opened = before)
            }
          }
        Frame(name) { RunScreen(view, fmt, Fixtures.now, noRun, initialLater = name == "run-later", initialContext = name == "run-ask-context") }
      }
      "run-nudge-sheet", "run-nudge-undo", "run-nudge-done", "run-ask-updated" -> nudgeRunFrame(name, rig)
      "quick-nudge" -> {
        rig.repo.unsnooze("DS5REF")
        val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == "DS5REF" }
        Frame(name, nav = 0, badge = 4) {
          Box(Modifier.fillMaxSize()) {
            NowScreen(steadyUi(rig), fmt, noNow)
            QuickSheet(ask, fmt, Fixtures.now, {}, {}, {}, {}, initialNudge = true)
          }
        }
      }
      "home-asked", "home-waiting-agent" -> {
        rig.repo.unsnooze("DS5REF")
        val first = opened(rig)
        runBlocking {
          rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "What does tonight mean?", "k1")
          rig.seeded.deliverNudges("9MX4TB")
          rig.seeded.nudge("DS5REF", NudgeAsk.Relevance, null, "k2")
          rig.seeded.respond("DS5REF", Respond.Context, "Reference keeps it beside the CLI pages.")
          rig.repo.refresh()
        }
        Frame(name, nav = 0, badge = 3) {
          if (name == "home-asked") NowScreen(steadyUi(rig, first.hold), fmt, noNow.copy(onStartRun = {}), initialScrollIndex = 7)
          else NowScreen(steadyUi(rig), fmt, noNow.copy(onStartRun = {}), initialScrollIndex = 9)
        }
      }
      "item-waiting", "item-updated" -> {
        runBlocking {
          rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "What does tonight mean?", "k1")
          rig.seeded.deliverNudges("9MX4TB")
          if (name == "item-updated") rig.seeded.respond("9MX4TB", Respond.Context, "Tonight means 22:00, after the backups finish.")
          rig.repo.refresh()
        }
        Frame(name) { ItemScreen(itemVm(rig, "9MX4TB").ui.value, fmt, now, noItem) }
      }
      "walk-d1", "walk-d2", "walk-d3", "walk-d4", "walk-d5", "walk-d6", "walk-nudge-heard", "walk-nudge-undo", "walk-nudge-ended", "walk-v1", "walk-v2", "walk-v3", "walk-v3b", "walk-v4" -> walkFrame(name, rig)
      "walk-v5" ->
        Frame(name) {
          dev.agync.agenthub.ui.screens.VoiceSettingsScreen(
            dev.agync.agenthub.voice.VoiceInfo("English, on this phone", "English 2, offline"), DevicePrefs(speakerReads = "titles"), {}, {}, {}, {},
          )
        }
      "quick-sheet", "quick-sheet-rec", "quick-approval", "quick-later" -> {
        rig.repo.unsnooze("DS5REF")
        val id = when (name) { "quick-sheet" -> "9MX4TB"; "quick-sheet-rec" -> "DS5REF"; "quick-approval" -> "7HQ2KD"; else -> "7HQ2KD" }
        val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == id }
        Frame(name, nav = 0, badge = 4) {
          Box(Modifier.fillMaxSize()) {
            NowScreen(steadyUi(rig), fmt, noNow)
            QuickSheet(ask, fmt, Fixtures.now, {}, {}, {}, {}, initialLater = name == "quick-later")
          }
        }
      }
      "home-live" -> Frame(name, nav = 0, badge = 3) { NowScreen(nowVm(rig).ui.value, fmt, noNow, initialScrollIndex = 6) }
      "home-rec" -> Frame(name, nav = 0, badge = 3) { NowScreen(nowVm(rig).ui.value.copy(kind = NowScreenKind.Content), fmt, noNow, initialScrollIndex = 6) }
      "home-empty" -> {
        val state = rig.repo.state.value.snapshot!!.asks
        runBlocking {
          for (a in state) when (a.kind) {
            dev.agync.agenthub.model.AskKind.Approval -> rig.repo.decide(a, true, null)
            dev.agync.agenthub.model.AskKind.Question -> rig.repo.answer(a, a.answers.first())
            dev.agync.agenthub.model.AskKind.Joining -> rig.repo.admit(a, true, a.agent, emptySet())
            dev.agync.agenthub.model.AskKind.Idea -> rig.repo.resolveIdea(a)
          }
        }
        Frame(name, time = "16:05", nav = 0, badge = 0) { NowScreen(nowVm(rig).ui.value, fmt, noNow) }
      }
      "home-offline" -> {
        rig.seeded.reachable = false
        runBlocking {
          rig.repo.refresh()
          rig.repo.answer(rig.repo.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }, "Yes, tonight")
        }
        Frame(name, time = "14:41", nav = 0, badge = 2) { NowScreen(nowVm(rig).ui.value, fmt, noNow) }
      }
      "unreachable" -> {
        val cold = Fixtures.rig().also { it.seeded.reachable = false }
        runBlocking { cold.repo.refresh() }
        Frame(name) { NowScreen(nowVm(cold).ui.value, fmt, noNow) }
      }
      "unpaired" -> {
        rig.seeded.reachable = false
        runBlocking { rig.repo.answer(rig.repo.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }, "Yes, tonight. Start after 22:00 so the backups finish first.") }
        rig.seeded.reachable = true
        rig.seeded.revoked = true
        runBlocking { rig.repo.refresh() }
        Frame(name) { NowScreen(nowVm(rig).ui.value, fmt, noNow) }
      }
      "search" -> {
        val vm = SearchViewModel(rig.repo)
        vm.setQuery("backup")
        vm.submit()
        Frame(name) { SearchScreen(vm, fmt, now, {}, {}) }
      }
      "nav-200" -> Frame(name, nav = 0, badge = 5, fontScale = 2f) { }
      "home-200" -> Frame(name, nav = 0, badge = 3, fontScale = 2f) { NowScreen(nowVm(rig).ui.value, fmt, noNow) }
      "item-question" -> Frame(name) { ItemScreen(itemVm(rig, "9MX4TB").ui.value, fmt, now, noItem) }
      "item-question-rec" -> Frame(name) { ItemScreen(itemVm(rig, "DS5REF").ui.value, fmt, now, noItem) }
      "item-approval" -> Frame(name) { ItemScreen(itemVm(rig, "7HQ2KD").ui.value, fmt, now, noItem) }
      "item-enrol" -> Frame(name) { ItemScreen(itemVm(rig, "JN3STU").ui.value, fmt, now, noItem) }
      "item-queued" -> {
        rig.seeded.reachable = false
        runBlocking { rig.repo.answer(rig.repo.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }, "Yes, tonight. Start after 22:00 so the backups finish first.") }
        Frame(name, time = "14:41") { ItemScreen(itemVm(rig, "9MX4TB").ui.value, fmt, now, noItem) }
      }
      "item-refused" -> {
        rig.seeded.reachable = false
        runBlocking { rig.repo.answer(rig.repo.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }, "Yes, tonight. Start after 22:00 so the backups finish first.") }
        rig.seeded.reachable = true
        rig.seeded.refuseNext = Refusal.AnsweredElsewhere(now.plusSeconds(4 * 60), "Wait for the weekend")
        runBlocking { rig.repo.refresh() }
        Frame(name, time = "14:52") { ItemScreen(itemVm(rig, "9MX4TB").ui.value, fmt, now, noItem) }
      }
      "item-resolved" -> {
        runBlocking { rig.seeded.decide("7HQ2KD", true, null); rig.repo.refresh() }
        Frame(name, time = "14:44") { ItemScreen(itemVm(rig, "7HQ2KD").ui.value, fmt, now, noItem) }
      }
      "projects" -> Frame(name, nav = 1, badge = 3) {
        val vm = ProjectsViewModel(rig.repo)
        val projects = vm.projects.state.value
        ProjectsScreen(projects, rig.repo.state.value, vm.waitingByProject(rig.repo.state.value, now), 3, fmt, now, "home hub", {}, {}, {}, {}, {})
      }
      "project-feed" -> Frame(name, nav = 1, badge = 3) { ProjectScreen(ProjectViewModel(rig.repo, "home-lab"), rig.repo.state.value, fmt, now, {}, {}, {}, {}, {}, {}) }
      "project-sessions" -> Frame(name, nav = 1, badge = 3) { ProjectScreen(ProjectViewModel(rig.repo, "billing-svc"), rig.repo.state.value, fmt, now, {}, {}, {}, {}, {}, {}, initialTab = 1) }
      "session" -> Frame(name, nav = 1, badge = 3) { SessionScreen(SessionViewModel(rig.repo, "01JDQ7RT"), fmt, now, {}, {}, {}, {}, {}) }
      "artifacts" -> Frame(name, nav = 2, badge = 3) {
        rig.repo.desk.reads.markRead("ar1", 3)
        rig.repo.desk.reads.markRead("ar5", 1)
        ArtifactsScreen(ArtifactsViewModel(rig.repo), fmt, now, "home hub", {}, {}, {}, {}, {}, handoffs = artifactHandoffs(rig))
      }
      "artifact-menu" -> Frame(name, nav = 2, badge = 3) {
        val v = runBlocking { rig.seeded.artifacts() }.first { it.id == "ar2" }
        ArtifactsScreen(ArtifactsViewModel(rig.repo), fmt, now, "home hub", {}, {}, {}, {}, {}, handoffs = artifactHandoffs(rig), initialMenu = v)
      }
      "artifact-viewer" -> Frame(name) { ViewerScreen(changed(rig, "ar1"), fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, askFor = linkedAsk(rig)) }
      "artifact-locked" -> Frame(name) { ViewerScreen(ViewerViewModel(rig.repo, "ar4").also { it.mode.value = ViewerMode.Reader }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}) }
      "artifact-summary-protected" -> Frame(name) { ViewerScreen(ViewerViewModel(rig.repo, "ar4"), fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}) }
      "artifact-summary-plain" -> Frame(name) { ViewerScreen(ViewerViewModel(rig.repo, "ar2"), fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}) }
      "artifact-changes" -> Frame(name) { ViewerScreen(changed(rig, "ar1", ViewerMode.Changes), fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, askFor = linkedAsk(rig)) }
      "artifact-reader" -> Frame(name) { ViewerScreen(ViewerViewModel(rig.repo, "ar1").also { it.mode.value = ViewerMode.Reader }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}) }
      "artifact-headings" -> Frame(name) { ViewerScreen(changed(rig, "ar1", ViewerMode.Reader), fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialSheet = ViewerSheet.Headings) }
      "artifact-more" -> Frame(name) { ViewerScreen(changed(rig, "ar1", ViewerMode.Reader), fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialSheet = ViewerSheet.More) }
      "artifact-versions" -> Frame(name) { ViewerScreen(ViewerViewModel(rig.repo, "ar1").also { it.mode.value = ViewerMode.Reader; it.loadVersions() }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialSheet = ViewerSheet.Versions) }
      "artifact-saved" -> Frame(name) {
        ViewerScreen(ViewerViewModel(rig.repo, "ar1").also { it.mode.value = ViewerMode.Reader; it.saved.value = SavedFile("migration-plan-v3.md", "content://downloads/migration-plan-v3.md", "text/markdown") }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {})
      }
      "artifact-share-warning" -> Frame(name) {
        val s = runBlocking { rig.seeded.artifacts() }.first { it.id == "ar4" }
        ViewerScreen(ViewerViewModel(rig.repo, "ar4").also { it.mode.value = ViewerMode.Reader }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialRequest = HandoffRequest(ArtifactExport.target(s), Handoff.Share))
      }
      "artifact-save-warning" -> Frame(name) {
        val s = runBlocking { rig.seeded.artifacts() }.first { it.id == "ar4" }
        ArtifactsScreen(ArtifactsViewModel(rig.repo), fmt, now, "home hub", {}, {}, {}, {}, {}, handoffs = artifactHandoffs(rig), initialRequest = HandoffRequest(ArtifactExport.target(s), Handoff.Save))
      }
      "artifact-offline" -> {
        runBlocking { rig.repo.desk.open("ar1", 3) }
        rig.seeded.reachable = false
        Frame(name, time = "09:30") { ViewerScreen(ViewerViewModel(rig.repo, "ar1").also { it.mode.value = ViewerMode.Reader }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialSheet = ViewerSheet.More) }
      }
      "artifact-compose" -> Frame(name) {
        ViewerScreen(
          ViewerViewModel(rig.repo, "ar1").also { it.mode.value = ViewerMode.Reader }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialSheet = ViewerSheet.Compose,
          initialSelection = Selection("batches of 2,000", "line items in ", " with 200 ms"),
        )
      }
      "artifact-comments" -> Frame(name) { ViewerScreen(ViewerViewModel(rig.repo, "ar1").also { it.mode.value = ViewerMode.Reader }, fmt, now, FakePlatform().protectedGate, "seeded-hub", {}, {}, initialSheet = ViewerSheet.Comments) }
      "hub" -> Frame(name, nav = 3, badge = 3) {
        HubScreen(HubViewModel(rig.repo), fmt, now, "home hub", "1.13.0", "LAN", {}, {}, {}, {}, {}, {}, null, null, "pixel-phone, this one · tablet", {})
      }
      "member" -> Frame(name, nav = 3, badge = 3) { MemberScreen(MemberViewModel(rig.repo, "laptop"), fmt, now, {}, {}, {}, {}, {}) }
      "settings" -> Frame(name) {
        SettingsScreen(
          listOf(Fixtures.hub, dev.agync.agenthub.data.PairedHub("work-lab", "work-lab", "pixel-phone")), Fixtures.hub.id, "LAN", mapOf("work-lab" to 1), DevicePrefs(), listOf("space-a"),
          SettingsActions({}, {}, {}, {}, {}, {}, {}, {}, {}),
        )
      }
      "hub-page", "hub-page-other", "hub-unpair", "hub-unpair-unreachable" -> {
        val other = name == "hub-page-other"
        val hub = if (other) dev.agync.agenthub.data.PairedHub("work-lab", "work-lab", "pixel-phone", wire = 2) else Fixtures.hub
        val step = when (name) { "hub-unpair" -> dev.agync.agenthub.ui.screens.UnpairStep.Confirm; "hub-unpair-unreachable" -> dev.agync.agenthub.ui.screens.UnpairStep.Unreachable; else -> dev.agync.agenthub.ui.screens.UnpairStep.Closed }
        Frame(name) { dev.agync.agenthub.ui.screens.HubPage(hub, !other, "LAN", {}, {}, { dev.agync.agenthub.data.UnpairOutcome.Done }, {}, initialStep = step) }
      }
      "storage-prune" -> Frame(name) { StorageScreen(HubViewModel(rig.repo), fmt, {}, showPrune = true) }
      "tablet" -> Frame(name, tablet = true) { TabletPreview(rig, fmt) }
      else -> error("no frame $name")
    }
  }
}
