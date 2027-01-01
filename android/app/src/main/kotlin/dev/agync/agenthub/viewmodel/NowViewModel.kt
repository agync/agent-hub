package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.agync.agenthub.data.Connection
import dev.agync.agenthub.data.HubRepository
import dev.agync.agenthub.data.SendResult
import dev.agync.agenthub.data.SeenMark
import dev.agync.agenthub.model.AgentMarkdown
import dev.agync.agenthub.model.AnswerOptions
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.DigestBuilder
import dev.agync.agenthub.model.DigestHold
import dev.agync.agenthub.model.DigestView
import dev.agync.agenthub.model.FocusRun
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.NowBuilder
import dev.agync.agenthub.model.NowFilter
import dev.agync.agenthub.model.NowModel
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.model.RunOutcome
import dev.agync.agenthub.model.RunOffer
import dev.agync.agenthub.model.RunView
import dev.agync.agenthub.model.SteadyHold
import dev.agync.agenthub.model.SteadyList
import dev.agync.agenthub.model.SteadyView
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Now screen is, before it is a list. */
sealed interface NowScreenKind {
  data object Loading : NowScreenKind

  data object Content : NowScreenKind

  /** No route answered and nothing is cached. */
  data class Unreachable(val attemptedAt: String, val lastConnected: String?) : NowScreenKind

  data class Unpaired(val deviceName: String) : NowScreenKind

  data class TooOld(val hubVersion: String, val needs: String, val via: String?) : NowScreenKind
}

data class NowUi(
  val hubName: String,
  val kind: NowScreenKind,
  val model: NowModel,
  val filter: NowFilter,
  /** "Tue 24 Nov · 2 live · synced 14:32", or "as of 14:30" when the hub cannot be reached. */
  val meta: String,
  /** The offline banner, or null when connected. */
  val offlineBanner: String?,
  val sinceLabel: String,
  val now: Instant,
  val unsent: List<dev.agync.agenthub.data.QueuedDecision>,
  val refused: List<dev.agync.agenthub.data.QueuedDecision>,
  val lastVia: String?,
  val snoozes: Map<String, Instant> = emptyMap(),
  /** The asks that need the person, in the order they were put in when the list opened. */
  val steady: SteadyView = SteadyView(),
  /** The run offered above the list, or null when there is nothing a run can take. */
  val offer: RunOffer? = null,
  /** The focus run under way, or null. */
  val run: RunView? = null,
  /** What is new, one line per project, in the order it was put together when the digest opened. */
  val digest: DigestView = DigestView(),
  /** What is new right now, for the line on Now: it follows the hub, where [digest] holds the lines the screen opened with. */
  val digestNow: DigestView = DigestView(),
)

sealed interface NowEvent {
  data class Snoozed(val askId: String, val until: String) : NowEvent

  data class Queued(val what: String) : NowEvent

  data class Refused(val what: String) : NowEvent

  /** An answer started its hold: [message] says what goes, and Undo takes it back. */
  data class Held(val askId: String, val message: String) : NowEvent
}

class NowViewModel(
  private val repo: HubRepository,
  private val fmt: Fmt,
  private val clock: Clock,
  private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
  private val filter = MutableStateFlow(NowFilter.All)
  private val tick = MutableStateFlow(clock.instant())
  private val _events = MutableSharedFlow<NowEvent>(extraBufferCapacity = 8)
  val events: SharedFlow<NowEvent> = _events.asSharedFlow()

  private val run = MutableStateFlow<FocusRun?>(null)

  /** Asks the run put to the agent that the hub no longer lists as waiting, read once: a withdraw shows its reason on the done screen. */
  private val settled = MutableStateFlow<Map<String, Ask>>(emptyMap())
  private val tried = HashSet<String>()

  /** Counts the times the person asked for the order to be put together again. */
  private val reorder = MutableStateFlow(0)

  /** Counts the times the person asked for the digest to be put together again. */
  private val digestRev = MutableStateFlow(0)

  private data class Knobs(val reorder: Int, val run: FocusRun?, val digest: Int, val settled: Map<String, Ask>)

  private class Held(val rev: Int, val hold: SteadyHold?)

  private class HeldDigest(val rev: Int, val hold: DigestHold?)

  // Kept here, not in the flow, so it outlives the pause between the app leaving the screen and coming back.
  private val held = AtomicReference(Held(0, null))
  private val heldDigest = AtomicReference(HeldDigest(0, null))
  private var away = false

  val ui: StateFlow<NowUi> =
    combine(repo.state, repo.syncedAt, filter, tick, combine(reorder, run, digestRev, settled) { r, f, d, s -> Knobs(r, f, d, s) }) { state, syncedAt, f, now, (rev, focus, drev, resolved) ->
      val model = NowBuilder.build(state, now, fmt)
      val box = held.get()
      val arranged = SteadyList.arrange(box.hold.takeIf { box.rev == rev }, state, now, fmt.zone, state.sent)
      held.compareAndSet(box, Held(rev, arranged.hold))
      val dbox = heldDigest.get()
      val digest = DigestBuilder.arrange(dbox.hold.takeIf { dbox.rev == drev }, state)
      heldDigest.compareAndSet(dbox, HeldDigest(drev, digest.hold))
      val offline = state.connection as? Connection.Offline
      val snapshot = state.snapshot
      val kind =
        when {
          state.connection is Connection.Unpaired -> NowScreenKind.Unpaired(repo.hub.deviceName)
          state.connection is Connection.TooOld ->
            NowScreenKind.TooOld(state.connection.hubVersion, state.connection.needs, state.lastVia)
          snapshot == null && offline != null ->
            NowScreenKind.Unreachable(fmt.time(offline.attemptedAt), offline.lastConnected?.let(fmt::time)?.let { t -> via(state.lastVia, t) })
          snapshot == null -> NowScreenKind.Loading
          else -> NowScreenKind.Content
        }
      val status = statusLines(state, model, syncedAt, now)
      NowUi(
        hubName = repo.hub.name,
        kind = kind,
        model = model,
        filter = f,
        meta = status.meta,
        offlineBanner = status.offlineBanner,
        sinceLabel = status.sinceLabel,
        now = now,
        unsent = state.outbox.filter { !it.refused },
        refused = state.outbox.filter { it.refused },
        lastVia = state.lastVia,
        snoozes = state.snoozes,
        steady = arranged.view,
        offer = FocusRun.offer(arranged.view),
        run = focus?.let {
          RunView.of(
            it, arranged.view, state.held, waitingIds(state), now, state.sent, state.outbox.filter { q -> !q.refused }.mapTo(HashSet()) { q -> q.askId },
            latest = resolved + snapshot?.asks.orEmpty().associateBy { a -> a.id },
          )
        },
        digest = digest.view,
        digestNow = DigestBuilder.arrange(null, state).view,
      )
    }
      // The list is built off the main thread, and only while a screen is collecting it: with the app in the background
      // nothing is built, and it is built once more, from the latest state, when the screen comes back.
      .flowOn(dispatcher)
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initialUi())

  private data class StatusLines(val meta: String, val offlineBanner: String?, val sinceLabel: String)

  private fun statusLines(
    state: dev.agync.agenthub.data.HubState,
    model: NowModel,
    syncedAt: Instant?,
    now: Instant,
  ): StatusLines {
    val offline = state.connection as? Connection.Offline
    val snapshot = state.snapshot
    val meta =
      when {
        offline != null && snapshot != null -> "${fmt.day(now)} · as of ${fmt.time(syncedAt ?: snapshot.asOf)}"
        state.connection is Connection.Connecting && snapshot != null -> "${fmt.day(now)} · ${model.live.count { it.parent == null }} live · syncing"
        else -> "${fmt.day(now)} · ${model.live.count { it.parent == null }} live · synced ${fmt.time(syncedAt ?: snapshot?.asOf ?: now)}"
      }
    val banner =
      offline?.takeIf { snapshot != null }?.let {
        val last = it.lastConnected?.let { t -> "Last connected ${via(state.lastVia, fmt.time(t))}. " }.orEmpty()
        "Cannot reach ${repo.hub.name}. ${last}Answers you give now wait on this phone."
      }
    return StatusLines(meta, banner, if (offline != null) "Waiting to send" else "Since you looked")
  }

  private fun initialUi(): NowUi {
    val state = repo.state.value
    val now = clock.instant()
    val model = NowBuilder.build(state, now, fmt)
    val hasCache = state.snapshot != null && state.connection !is Connection.Unpaired && state.connection !is Connection.TooOld
    val steady = SteadyList.arrange(null, state, now, fmt.zone, if (hasCache) state.sent else emptyMap()).view
    val digest = DigestBuilder.arrange(null, state).view
    val status = if (hasCache) statusLines(state, model, repo.syncedAt.value, now) else StatusLines("", null, "Since you looked")
    return NowUi(
      hubName = repo.hub.name,
      kind = if (hasCache) NowScreenKind.Content else NowScreenKind.Loading,
      model = model,
      filter = NowFilter.All,
      meta = status.meta,
      offlineBanner = status.offlineBanner,
      sinceLabel = status.sinceLabel,
      now = now,
      unsent = if (hasCache) state.outbox.filter { !it.refused } else emptyList(),
      refused = if (hasCache) state.outbox.filter { it.refused } else emptyList(),
      lastVia = if (hasCache) state.lastVia else null,
      snoozes = if (hasCache) state.snoozes else emptyMap(),
      steady = steady,
      offer = if (hasCache) FocusRun.offer(steady) else null,
      digest = digest,
      digestNow = digest,
    )
  }

  init {
    viewModelScope.launch {
      repo.holds.collect { h ->
        val d = h.decision
        _events.tryEmit(NowEvent.Held(d.askId, d.kind.nudge?.let { NudgeWords.held(d.agent, it, d.sentence) } ?: "Sent to ${d.agent}: ${h.label}"))
      }
    }
    viewModelScope.launch {
      combine(run, repo.state) { r, s -> r to s }.collect { (r, s) ->
        val snap = s.snapshot ?: return@collect
        val listed = snap.asks.filter { it.waiting }.mapTo(HashSet()) { it.id }
        for ((id, outcome) in r?.outcomes.orEmpty()) {
          // Once per ask, and only while the hub answers: a failed read must not set off another on the state it changes.
          if (outcome is RunOutcome.Asked && s.connection is Connection.Online && id !in listed && id !in s.held && id !in settled.value && tried.add(id)) {
            repo.askById(id)?.let { a -> settled.update { it + (id to a) } }
          }
        }
      }
    }
    viewModelScope.launch {
      // The sentences of a pile's answers that met one result, so one message names them all and none is lost to the next.
      val together = HashMap<String, MutableList<String>>()
      repo.released.collect { r ->
        if (r.decision.kind.nudge != null) {
          val agent = r.decision.agent
          val event =
            when (val res = r.result) {
              SendResult.Sent -> null
              SendResult.Queued -> NowEvent.Queued("Your message to $agent waits on this phone until the hub is back")
              is SendResult.Rejected -> NowEvent.Refused(NudgeWords.refused(res.status, res.detail, agent))
              is SendResult.Refused, SendResult.Failed -> NowEvent.Refused("The hub could not take that, so $agent was not asked. Try again.")
              SendResult.NotAllowed -> NowEvent.Refused("The hub does not let a phone ask the agent.")
            }
          if (event != null) {
            if (r.result != SendResult.Queued) run.update { it?.forget(r.decision.askId) }
            _events.tryEmit(event)
          }
          return@collect
        }
        val decision = r.decision.kind != dev.agync.agenthub.data.DecisionKind.Answer
        val named = r.group?.let { g -> together.getOrPut("$g|${r.result::class}") { mutableListOf() }.also { it += "“${AgentMarkdown.title(r.decision.sentence)}”" } }
        val many = named != null && named.size > 1
        // One answer of a pile that did not go says which, since the others went.
        val what = if (named != null) "answer to ${named.last()}" else if (decision) "decision" else "answer"
        val list = named?.joinToString(", ").orEmpty()
        val event =
          when (r.result) {
            SendResult.Sent -> null
            SendResult.Queued -> NowEvent.Queued(if (many) "${named.size} of your answers wait on this phone" else "Your $what waits on this phone")
            is SendResult.Refused -> NowEvent.Refused(if (many) "${named.size} answers were not sent: $list" else "Your $what was not sent")
            is SendResult.Rejected -> NowEvent.Refused(if (many) "The hub did not accept ${named.size} answers: $list" else "The hub did not accept your $what")
            SendResult.Failed -> NowEvent.Refused(if (many) "The hub could not take ${named.size} answers: $list. Try again." else "The hub could not take your $what. Try again.")
            SendResult.NotAllowed -> NowEvent.Refused("Approve this one from the web app. The hub does not let a phone do it.")
          }
        if (event != null) {
          if (r.result != SendResult.Queued) run.update { it?.forget(r.decision.askId) }
          _events.tryEmit(event)
        }
      }
    }
  }

  /** The asks still open for a run: waiting on the hub, and not already answered from this phone some other way. */
  private fun waitingIds(state: dev.agync.agenthub.data.HubState): Set<String> {
    val answered = state.outbox.filter { !it.refused }.mapTo(HashSet()) { it.askId } + state.held.keys + state.sent.keys
    return state.snapshot?.asks.orEmpty().filter { it.waiting && !it.waitingOnAgent && it.id !in answered }.mapTo(HashSet()) { it.id }
  }

  private fun via(via: String?, time: String) = if (via != null) "via $via at $time" else "at $time"

  fun setFilter(f: NowFilter) {
    filter.value = f
  }

  /** The minute hand: lets "due in" lines and snoozes expire on screen. */
  fun tickClock() {
    tick.value = clock.instant()
  }

  fun refresh() {
    viewModelScope.launch {
      repo.refresh()
      tickClock()
    }
  }

  /** Pull to refresh: fetches, and puts the order together again. */
  fun pullToRefresh() {
    viewModelScope.launch {
      repo.refresh()
      show()
      tickClock()
    }
  }

  /** "Show" on the new asks, or a refresh: the order is put together again from what waits now, and answered rows go. */
  fun show() {
    reorder.update { it + 1 }
    digestRev.update { it + 1 }
  }

  /** The digest is opened: it is put together from what is new now, and holds from there. */
  fun openDigest() {
    digestRev.update { it + 1 }
  }

  /** "Show" on the new updates: the digest is put together again from what is new now. */
  fun showUpdates() {
    digestRev.update { it + 1 }
  }

  /** The ids in the order the list holds them, for the item screen's next ask. */
  fun heldOrder(): List<String> = held.get().hold?.held?.map { it.ask.id }.orEmpty()

  fun leftNow() {
    away = true
  }

  /** Back on Now after leaving it. A rotation or a return from another app is not leaving, and changes nothing. */
  fun enteredNow() {
    if (away) {
      away = false
      show()
    }
  }

  /** Holds an answer on this phone for the undo window, then sends it. False when one is already held for the ask. */
  fun answer(ask: Ask, text: String): Boolean = repo.holdAnswer(ask, text, AnswerOptions.of(listOf(text)).first().label)

  fun resolveIdea(ask: Ask) = closeIdea(ask, resolve = true)

  fun clearIdea(ask: Ask) = closeIdea(ask, resolve = false)

  /** An idea is the person's own note, not an answer to an agent: it is not held, and goes at once. */
  private fun closeIdea(ask: Ask, resolve: Boolean) {
    repo.markSent(ask.id, if (resolve) "Resolved" else "Cleared")
    viewModelScope.launch {
      val r = if (resolve) repo.resolveIdea(ask) else repo.clearIdea(ask)
      if (r != SendResult.Sent && r != SendResult.Queued) repo.forgetSent(ask.id)
      if (r == SendResult.Queued) _events.tryEmit(NowEvent.Queued("Waits on this phone until the hub is back"))
    }
  }

  /** Holds a nudge on [ask] for the undo window, then sends it. False when the ask cannot take one now. */
  fun nudge(ask: Ask, kind: NudgeAsk, note: String?): Boolean = repo.holdNudge(ask, kind, note)

  /** A nudge in a run: held like an answer, and the run moves on as it does for Later. */
  fun runNudge(ask: Ask, kind: NudgeAsk, note: String?) {
    if (nudge(ask, kind, note)) run.update { it?.asked(ask.id, kind, waiting()) }
  }

  /** Holds an approval's decision as [answer] holds an answer. */
  fun decide(ask: Ask, approve: Boolean, note: String? = null): Boolean = repo.holdDecision(ask, approve, note?.trim()?.takeIf { it.isNotEmpty() })

  /** A follow-up on an answer this phone sent. It goes at once, or waits on the phone until the hub is back. */
  suspend fun followUp(ask: Ask, body: String, key: String): SendResult = repo.followUp(ask, body, key)

  /** Undo: takes back an answer still held on this phone, and the whole pile it was held with. In a run, the asks come back on screen. */
  fun undo(askId: String): Boolean {
    val taken = repo.undoHeld(askId)
    if (taken.isNotEmpty()) run.update { it?.undo(taken) }
    return taken.isNotEmpty()
  }

  /** Starts a run from the offer: the quick ones, or every ask it can take. */
  fun startRun(quick: Boolean) {
    val offer = ui.value.offer ?: return
    run.value = FocusRun.start(offer, quick)
  }

  /** Walk mode starts the same run, every ask it can take. False when nothing waits. */
  fun startWalk(): Boolean {
    if (ui.value.offer == null) return false
    startRun(quick = false)
    return run.value != null
  }

  /** Walk mode's "next": the ask is passed over unanswered and stays on Now. */
  fun runSkip(ask: Ask) = run.update { it?.skip(ask.id, waiting()) }

  /** Walk mode's "undo": takes back the newest answer of the run still held on the phone. */
  fun undoLatest(): Boolean {
    val inRun = run.value?.asks?.mapTo(HashSet()) { it.id } ?: return false
    val newest = RunView.newestHeld(repo.state.value.held, inRun) ?: return false
    return undo(newest.decision.askId)
  }

  /** Keep going from the done screen: a new run from what is open now. */
  fun keepGoing() = startRun(quick = false)

  private fun waiting() = waitingIds(repo.state.value)

  fun runAnswer(ask: Ask, text: String) {
    if (answer(ask, text)) run.update { it?.answered(ask.id, AnswerOptions.of(listOf(text)).first().label, waiting()) }
  }

  /**
   * Answers the asks of a pile with one choice, [label], each with its own text for it. Only questions of the run
   * go: an approval is never answered this way. One hold covers them all. False, with nothing held, when any of them
   * cannot take it.
   */
  fun runAnswerPile(asks: List<Ask>, label: String): Boolean {
    val inRun = run.value?.asks?.mapTo(HashSet()) { it.id } ?: return false
    if (asks.isEmpty() || asks.any { it.kind != AskKind.Question || it.id !in inRun }) return false
    val answers = asks.map { ask -> ask to (AnswerOptions.of(ask.answers).firstOrNull { it.label == label }?.value ?: return false) }
    if (!repo.holdAnswers(answers, label)) return false
    run.update { it?.answeredTogether(asks.map { a -> a.id }, label, waiting()) }
    return true
  }

  fun runDecide(ask: Ask, approve: Boolean, note: String?) {
    if (decide(ask, approve, note)) run.update { it?.answered(ask.id, if (approve) "Approved" else "Declined", waiting()) }
  }

  fun runLater(ask: Ask, until: Instant) {
    later(ask, until)
    run.update { it?.later(ask.id, until, waiting()) }
  }

  /** The close glyph: the run ends where it is, on the done screen. */
  fun endRun() = run.update { it?.end() }

  fun closeRun() {
    run.value = null
  }

  /** Whether a run is under way, before the screen state built off the main thread has caught up. */
  fun inRun(): Boolean = run.value != null

  /** Later: puts the ask off until [until] on this phone only. The hub is not told and the agent keeps waiting. */
  fun later(ask: Ask, until: Instant) {
    repo.snooze(ask.id, Duration.between(clock.instant(), until))
    tickClock()
    _events.tryEmit(NowEvent.Snoozed(ask.id, fmt.time(until)))
  }

  fun undoSnooze(askId: String) {
    repo.unsnooze(askId)
    tickClock()
  }

  fun cancelQueued(askId: String) {
    repo.forgetSent(askId)
    repo.dropQueued(askId)
  }

  /** Marks the project's digest line seen, up to the newest update the line shows. The hub is told after the undo window. */
  fun markSeen(project: String) = markSeen { it.line.project == project }

  fun markAllSeen() = markSeen { true }

  private fun markSeen(pick: (dev.agync.agenthub.model.DigestRow) -> Boolean) {
    repo.markSeen(ui.value.digest.unseen.filter(pick).map { SeenMark(it.line.project, it.line.newest.id, it.line.newest.at) })
  }

  /** Undo on the digest: takes back every project marked seen that is still inside its window. */
  fun undoSeen(): Boolean = repo.undoSeen()
}
