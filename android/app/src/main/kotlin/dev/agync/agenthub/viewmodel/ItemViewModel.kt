package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.agync.agenthub.data.Connection
import dev.agync.agenthub.data.HubRepository
import dev.agync.agenthub.data.QueuedDecision
import dev.agync.agenthub.data.Refusal
import dev.agync.agenthub.data.SendResult
import dev.agync.agenthub.model.AnswerOptions
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.AskText
import dev.agync.agenthub.model.AskThread
import dev.agync.agenthub.model.FollowUps
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.PendingFollowUp
import dev.agync.agenthub.model.SessionNote
import dev.agync.agenthub.model.ThreadRow
import dev.agync.agenthub.model.ThreadRows
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.NowBuilder
import dev.agync.agenthub.model.SessionState
import dev.agync.agenthub.model.SteadyList
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The item screen's states: open, waiting to send, refused, resolved elsewhere. */
sealed interface ItemUi {
  data object Loading : ItemUi

  data object Missing : ItemUi

  /** The ask waits on you. [position] of [total] counts the asks that need you. */
  data class Open(
    val ask: Ask,
    val position: Int,
    val total: Int,
    val next: Ask?,
    val snoozedUntil: Instant?,
    val offline: Boolean,
    /** The family of a linked ask, so it reads in place: what came before it on the thread. */
    val rows: List<ThreadRow> = emptyList(),
  ) : ItemUi

  /** Answered here while offline: waits to send. */
  data class Queued(val ask: Ask, val queued: QueuedDecision) : ItemUi

  /** The hub refused the queued answer because the ask closed first. */
  data class Refused(val ask: Ask, val queued: QueuedDecision, val refusal: Refusal) : ItemUi

  /**
   * Decided, here or elsewhere. [answeredLine] says who and from where as far as the phone knows, [status] reads "Answered,
   * followed up" once there is a follow-up, [rows] are the thread, and [quote] is what the composer quotes. [followable] is
   * whether a follow-up can be written: a question or an approval the hub took an answer for.
   */
  data class Resolved(
    val ask: Ask,
    val stillNeedYou: Int,
    val answeredLine: String = "",
    val status: String = AskText.outcome(ask.status),
    val rows: List<ThreadRow> = emptyList(),
    val quote: Pair<String, String> = ask.sentence to "",
    val followable: Boolean = false,
    val session: SessionNote? = null,
  ) : ItemUi
}

sealed interface ItemEvent {
  /** The decision went through or is queued. Open [nextAskId] if there is one, else go back. */
  data class Done(val nextAskId: String?, val queued: Boolean) : ItemEvent

  data class Failed(val message: String) : ItemEvent

  data class Snoozed(val until: Instant) : ItemEvent

  /** A note was added to an idea; the idea stays open. */
  data object Noted : ItemEvent

  /** A follow-up was sent, or is queued on this phone to send when the hub is back. */
  data class FollowedUp(val queued: Boolean) : ItemEvent
}

class ItemViewModel(
  private val repo: HubRepository,
  private val askId: String,
  private val fmt: Fmt,
  private val clock: Clock,
  /** The ids in the order Now holds them, so the next ask is the one below it on the list. */
  private val heldOrder: () -> List<String> = { emptyList() },
) : ViewModel() {
  private val fetched = MutableStateFlow<Ask?>(null)
  private val _events = MutableSharedFlow<ItemEvent>(extraBufferCapacity = 4)
  val events: SharedFlow<ItemEvent> = _events.asSharedFlow()

  private val thread = MutableStateFlow<AskThread?>(null)
  private val session = MutableStateFlow<SessionNote?>(null)

  val ui: StateFlow<ItemUi> =
    combine(repo.state, fetched, thread, session) { state, fetchedAsk, family, sessionNote ->
      val now = clock.instant()
      val inSnapshot = state.snapshot?.asks?.firstOrNull { it.id == askId }
      // What the hub says now about a decided ask beats the list's copy, which may be older.
      val ask = fetchedAsk?.takeIf { it.status != AskStatus.Waiting } ?: inSnapshot ?: fetchedAsk
      val queued = state.outbox.firstOrNull { it.askId == askId }
      val needs = steadyOrder(NowBuilder.build(state, now, fmt).needsYou, now)
      when {
        queued != null && queued.refusal != null && ask != null -> ItemUi.Refused(ask, queued, queued.refusal.toRefusal())
        queued != null && ask != null -> ItemUi.Queued(ask, queued)
        ask == null -> if (state.snapshot != null || state.connection is Connection.Offline) ItemUi.Missing else ItemUi.Loading
        ask.status != AskStatus.Waiting -> resolved(ask, needs.size, state, family, sessionNote)
        else -> {
          val idx = needs.indexOfFirst { it.id == askId }
          val position = if (idx >= 0) idx + 1 else needs.size + 1
          // The ask below this one on the list, or the top of the list from the last one.
          val next = if (idx >= 0) (needs.drop(idx + 1) + needs.take(idx)).firstOrNull() else needs.firstOrNull()
          // A linked ask reads with its family, and so does an ask the person nudged, or has a nudge waiting on this phone for.
          val pendingNudges = repo.pendingNudges(askId)
          val fam = family ?: AskThread(askId, emptyList(), fromHub = false).takeIf { pendingNudges.isNotEmpty() }
          val rows = if ((ask.parent != null || ask.nudge != null || pendingNudges.isNotEmpty()) && fam != null) ThreadRows.of(askId, fam, emptyList(), fmt, sessionNote, pendingNudges) else emptyList()
          ItemUi.Open(ask, position, needs.size.coerceAtLeast(position), next, state.snoozes[askId]?.takeIf { it.isAfter(now) }, state.connection is Connection.Offline, rows)
        }
      }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ItemUi.Loading)

  private fun resolved(ask: Ask, stillNeedYou: Int, state: dev.agync.agenthub.data.HubState, family: AskThread?, sessionNote: SessionNote?): ItemUi.Resolved {
    val sent = state.sent[askId]
    // A question answered from this phone is told as it was sent, without the agent's mark on it.
    val shown = if (sent != null && ask.kind == AskKind.Question && ask.status == AskStatus.Answered && ask.followUps.isEmpty()) ask.copy(decidedWith = sent.label) else ask
    val pending = repo.pendingFollowUps(askId).map { PendingFollowUp(it.key, it.body, it.queuedAt, it.refusal) }
    val thread = family ?: ThreadRows.fromAsk(shown, fmt)
    val followable = (ask.kind == AskKind.Question || ask.kind == AskKind.Approval) && ask.status != AskStatus.Withdrawn
    return ItemUi.Resolved(
      ask = shown, stillNeedYou = stillNeedYou,
      answeredLine = FollowUps.answeredLine(shown, sent, fmt),
      status = FollowUps.statusWord(shown, pending.count { it.refusal == null }),
      rows = ThreadRows.of(askId, thread, pending, fmt, sessionNote),
      quote = FollowUps.quote(shown, fmt),
      followable = followable,
      session = sessionNote,
    )
  }

  init {
    // A notification can open an ask the cache never saw: ask the hub for it.
    if (repo.state.value.snapshot?.asks?.none { it.id == askId } != false) {
      viewModelScope.launch { fetched.value = repo.askById(askId) }
    }
    // A decided ask, and a linked one, read as a thread: fetched when it is known, and again when a follow-up leaves the phone.
    viewModelScope.launch {
      combine(
        repo.state.map { s -> s.snapshot?.asks?.firstOrNull { it.id == askId }?.status }.distinctUntilChanged(),
        fetched.map { it?.status }.distinctUntilChanged(),
        repo.state.map { s -> s.followUps.count { it.askId == askId } }.distinctUntilChanged(),
        // A nudge sent, or the agent's reply to it, changes what the thread says.
        repo.state.map { s -> s.snapshot?.asks?.firstOrNull { it.id == askId }?.nudge?.let { it.eventId to it.reply?.eventId } }.distinctUntilChanged(),
      ) { _, _, _, _ -> }.collect { reload() }
    }
  }

  /** Reads the ask, its thread and its session again, for a screen that is open on a decided or linked ask. */
  private suspend fun reload() {
    val known = fetched.value ?: repo.state.value.snapshot?.asks?.firstOrNull { it.id == askId } ?: return
    if (known.status == AskStatus.Waiting && known.parent == null && known.nudge == null) return
    repo.guarded { ask(askId) }?.let { fetched.value = it }
    val ask = fetched.value ?: known
    repo.guarded { thread(askId) }?.let { thread.value = it }
    ask.receipts.session?.let { id ->
      repo.guarded { session(id) }?.let { s -> session.value = SessionNote(ask.receipts.sessionName ?: s.name, s.state == SessionState.Ended) }
    }
  }

  /** Sends a follow-up on this decided ask. It is not held: it goes at once, or waits on the phone under [key] until the hub is back. */
  fun followUp(body: String, key: String) {
    val ask = (ui.value as? ItemUi.Resolved)?.ask
    if (ask == null || body.isBlank()) {
      _events.tryEmit(ItemEvent.Failed("This ask cannot be followed up."))
      return
    }
    viewModelScope.launch {
      when (val r = repo.followUp(ask, body, key)) {
        SendResult.Sent -> { reload(); _events.tryEmit(ItemEvent.FollowedUp(queued = false)) }
        SendResult.Queued -> _events.tryEmit(ItemEvent.FollowedUp(queued = true))
        is SendResult.Rejected -> _events.tryEmit(ItemEvent.Failed(r.detail?.let { "The hub did not take it: $it" } ?: "The hub did not accept that."))
        SendResult.NotAllowed -> _events.tryEmit(ItemEvent.Failed("The hub does not let a phone follow up on this."))
        else -> _events.tryEmit(ItemEvent.Failed("The hub could not take that. Try again."))
      }
    }
  }

  /** Drops a follow-up or a nudge that has not been sent, or that the hub refused: a key names one or the other. */
  fun dropFollowUp(key: String) {
    repo.dropFollowUp(key)
    repo.dropNudge(key)
  }

  /** Holds a nudge on this open ask for the undo window and moves on, as an answer does. */
  fun nudge(kind: NudgeAsk, note: String?) {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    val next = nextAfter()
    if (repo.holdNudge(ask, kind, note)) _events.tryEmit(ItemEvent.Done(next, queued = false))
    else _events.tryEmit(ItemEvent.Failed("This ask cannot be asked about right now."))
  }

  /** The steady list's order: the rows as Now holds them, then any it has not shown yet, in the order it would give them. */
  private fun steadyOrder(needs: List<Ask>, now: Instant): List<Ask> {
    val held = heldOrder().withIndex().associate { (i, id) -> id to i }
    val (onList, rest) = needs.partition { it.id in held }
    return onList.sortedBy { held.getValue(it.id) } + SteadyList.order(rest, now, fmt.zone).map { it.ask }
  }

  private fun nextAfter(): String? = (ui.value as? ItemUi.Open)?.next?.id

  private fun finish(r: SendResult, next: String?) {
    when (r) {
      SendResult.Sent -> _events.tryEmit(ItemEvent.Done(next, queued = false))
      SendResult.Queued -> _events.tryEmit(ItemEvent.Done(next, queued = true))
      is SendResult.Refused -> Unit // the item screen turns into the refused state by itself
      SendResult.Failed -> _events.tryEmit(ItemEvent.Failed("The hub could not take that. Try again."))
      is SendResult.Rejected -> _events.tryEmit(ItemEvent.Failed("The hub did not accept that."))
      SendResult.NotAllowed -> _events.tryEmit(ItemEvent.Failed("Approve this one from the web app. The hub does not let a phone do it."))
    }
  }

  /** Holds the answer on this phone for the undo window and moves on. What the hub makes of it is told on Now. */
  fun answer(text: String) {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    if (text.isBlank()) return
    val next = nextAfter()
    val t = text.trim()
    if (repo.holdAnswer(ask, t, AnswerOptions.of(listOf(t)).first().label)) _events.tryEmit(ItemEvent.Done(next, queued = false))
  }

  fun decide(approve: Boolean, note: String?) {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    val next = nextAfter()
    if (repo.holdDecision(ask, approve, note?.trim()?.takeIf { it.isNotEmpty() })) _events.tryEmit(ItemEvent.Done(next, queued = false))
  }

  fun admit(approve: Boolean, name: String, grants: Set<String>) {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    val next = nextAfter()
    viewModelScope.launch { finish(repo.admit(ask, approve, name.trim().ifEmpty { ask.agent }, grants), next) }
  }

  fun resolveIdea() = closeIdea(resolve = true)

  fun clearIdea() = closeIdea(resolve = false)

  private fun closeIdea(resolve: Boolean) {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    val next = nextAfter()
    viewModelScope.launch { finish(if (resolve) repo.resolveIdea(ask) else repo.clearIdea(ask), next) }
  }

  /** A note on the idea. The item stays open: the field empties on [ItemEvent.Noted]. */
  fun replyIdea(text: String) {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    if (text.isBlank()) return
    viewModelScope.launch {
      when (repo.replyIdea(ask, text.trim())) {
        SendResult.Sent -> _events.tryEmit(ItemEvent.Noted)
        else -> _events.tryEmit(ItemEvent.Failed("The hub could not take that note. Try again."))
      }
    }
  }

  fun snooze() {
    val ask = (ui.value as? ItemUi.Open)?.ask ?: return
    repo.snooze(ask.id)
    _events.tryEmit(ItemEvent.Snoozed(clock.instant().plus(HubRepository.SNOOZE)))
  }

  /** Cancels a queued answer, or discards a refused one. */
  fun discardQueued() = repo.dropQueued(askId)

  fun kindOf(): AskKind? = (ui.value as? ItemUi.Open)?.ask?.kind
}
