package dev.agync.agenthub.data

import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Nudge
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.model.PendingNudge
import dev.agync.agenthub.model.WaitingOn
import dev.agync.agenthub.model.Sent
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString

sealed interface Connection {
  /** Nothing asked yet since the app opened. */
  data object Connecting : Connection

  data object Online : Connection

  /** No route answered. [lastConnected] and [lastVia] are the last time one did. */
  data class Offline(val attemptedAt: Instant, val lastConnected: Instant?, val lastVia: String?) : Connection

  /** The hub revoked this phone. */
  data object Unpaired : Connection

  data class TooOld(val hubVersion: String, val needs: String) : Connection
}

data class HubState(
  val hub: PairedHub,
  val connection: Connection = Connection.Connecting,
  val snapshot: NowSnapshot? = null,
  val outbox: List<QueuedDecision> = emptyList(),
  val snoozes: Map<String, Instant> = emptyMap(),
  val lastVia: String? = null,
  /** The older whole-hub mark, still read as a floor under every project's cursor. Nothing sets it now. */
  val seenAt: Instant? = null,
  /** Per project, the time of the newest update marked seen on this phone: nothing at or before it is new. */
  val seenCursors: Map<String, Instant> = emptyMap(),
  /** The last time something was marked seen on this phone. */
  val seenMarkedAt: Instant? = null,
  /** Projects marked seen that can still be taken back. The hub's cursor moves when the window ends. */
  val seenHeld: Map<String, SeenHold> = emptyMap(),
  /** Answers this phone holds before sending them, by ask, so they can be taken back. */
  val held: Map<String, HeldDecision> = emptyMap(),
  /** What this phone sent, or holds to send, for each ask, so a row that was answered can say so. */
  val sent: Map<String, Sent> = emptyMap(),
  /** Follow-ups written while the hub could not be reached, oldest first. They send when it is back. */
  val followUps: List<QueuedFollowUp> = emptyList(),
  /** Nudges written while the hub could not be reached, oldest first. They send when it is back. */
  val nudges: List<QueuedNudge> = emptyList(),
)

/** A project's digest marked seen up to its newest update, [eventId] at [at]. */
data class SeenMark(val project: String, val eventId: String, val at: Instant)

/** A mark inside its undo window, with where the cursor and the "marked at" time were before, so Undo puts them back. */
data class SeenHold(val mark: SeenMark, val previous: Instant?, val previousMarkedAt: Instant?, val markedAt: Instant, val previousOwed: String? = null)

/** A held answer that has left the phone, and what the hub made of it. */
data class Released(val decision: QueuedDecision, val label: String, val result: SendResult, val group: String? = null)

/**
 * One paired hub: its cache, what waits to be sent, this phone's snoozes, and the connection.
 * A single place decides what an answer does when the hub cannot be reached or has moved on.
 */
class HubRepository(
  val hub: PairedHub,
  val client: HubClient,
  private val store: LocalStore,
  private val clock: Clock = Clock.systemDefaultZone(),
  private val onUnpaired: (String) -> Unit = {},
  private val onActive: (String) -> Unit = {},
  /** Where a held answer waits out its window and is sent. It outlives every screen; it holds no wakelock. */
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
  private val holdWindow: Duration = HOLD,
  /** What the phone keeps of the artifacts it opened. */
  private val copies: ArtifactCopies = MemoryArtifactCopies(),
) {
  private val mutex = Mutex()

  /** Artifacts beyond the list: opening with a copy to fall back on, versions, raw bytes, what changed, comments, and the versions read. */
  val desk: ArtifactDesk by lazy { ArtifactDesk(this, store, copies) }
  private var activeReported = false
  private val outboxKey = "outbox." + hub.id
  private val snoozeKey = "snoozes." + hub.id
  private val seenKey = "seen." + hub.id
  private val heldKey = "held." + hub.id
  private val seenStoreKey = "seenp." + hub.id
  private val followUpKey = "followups." + hub.id
  private val nudgeKey = "nudges." + hub.id
  private val nowCacheKey = "nowcache." + hub.id

  // Guards the held map, its timers and what is on its way, so an answer is claimed for sending exactly once.
  private val holdLock = Any()
  private val timers = HashMap<String, Job>()
  private val inflight = HashMap<String, HeldDecision>()

  // Project to the newest event the hub has yet to be told is seen. Guarded by holdLock, and kept in the store.
  private val owed = HashMap<String, String>()
  private val _holds = MutableSharedFlow<HeldDecision>(extraBufferCapacity = 16)
  private val _released = MutableSharedFlow<Released>(extraBufferCapacity = 16)

  /** Each answer as it starts its hold. */
  val holds: SharedFlow<HeldDecision> = _holds.asSharedFlow()

  /** Each held answer once it has been sent, with what the hub made of it. */
  val released: SharedFlow<Released> = _released.asSharedFlow()

  private val _state =
    loadSeen().let { seen ->
      owed.putAll(seen.owed)
      val nudges = loadNudges()
      val cached = if (hub.unpaired) null else store.get(nowCacheKey)?.let(NowCache::decode)
      MutableStateFlow(
        HubState(
          hub = hub,
          connection = if (hub.unpaired) Connection.Unpaired else Connection.Connecting,
          snapshot = cached?.snapshot?.let { overlay(it, nudges) },
          outbox = loadOutbox(),
          followUps = loadFollowUps(),
          nudges = nudges,
          snoozes = loadSnoozes(),
          lastVia = cached?.lastVia,
          seenAt = store.get(seenKey)?.toLongOrNull()?.let(Instant::ofEpochMilli),
          seenCursors = seen.cursorEpochMilli.mapValues { Instant.ofEpochMilli(it.value) },
          seenMarkedAt = seen.markedAtEpochMilli.takeIf { it > 0 }?.let(Instant::ofEpochMilli),
        ),
      )
    }
  val state: StateFlow<HubState> = _state

  /** The last time the hub answered, as precisely as the clock gives it. Not part of [state], so it never wakes a collector. */
  private var lastReached: Instant? = _state.value.snapshot?.asOf
  private val _syncedAt = MutableStateFlow<Instant?>(null)

  /**
   * When the hub last answered, to the minute, which is all the screens show of it. It is kept out of [state] so a
   * refresh that finds nothing new changes nothing a collector of [state] sees; this one moves at most once a minute.
   */
  val syncedAt: StateFlow<Instant?> = _syncedAt

  val now: Instant get() = clock.instant()

  init {
    // Answers held when the app was closed inside their window are sent now: closing the app never loses one.
    val left = loadHeld()
    if (left.isNotEmpty()) {
      synchronized(holdLock) { left.forEach { inflight[it.decision.askId] = it } }
      _state.update { s -> s.copy(sent = s.sent + left.associate { it.decision.askId to Sent(it.label, it.decision.queuedAt, it.decision.kind.nudge != null) }) }
      left.forEach { h -> scope.launch { deliverHeld(h) } }
    }
  }

  /** Fetches Now, settles the connection, and sends what waited. Safe to call from any trigger. */
  suspend fun refresh() = mutex.withLock { refreshLocked() }

  private suspend fun refreshLocked() {
    // A hub that revoked this phone is not asked again: the person pairs again.
    if (hub.unpaired) return
    try {
      val raw = client.now()
      val snapshot = overlay(raw)
      checkVersion(snapshot.info.version)
      val info = snapshot.info
      if (!hub.wasActive && !activeReported) {
        activeReported = true
        onActive(hub.id)
      }
      val reached = clock.instant()
      lastReached = reached
      _syncedAt.value = reached.truncatedTo(ChronoUnit.MINUTES)
      val via = snapshot.info.via ?: info.via
      // The same hub data over the same route is not news: the state is left alone, so nothing downstream runs.
      _state.update {
        if (it.connection == Connection.Online && it.lastVia == via && it.snapshot?.sameContentAs(snapshot) == true) it
        else it.copy(connection = Connection.Online, snapshot = snapshot, lastVia = via)
      }
      store.put(nowCacheKey, NowCache.encode(raw, via))
      val flushed = flushOutbox()
      flushFollowUps()
      if (flushNudges() || flushed) {
        // What waited has gone through, so what the hub holds has moved on.
        val afterRaw = client.now()
        val after = overlay(afterRaw)
        val changed = _state.value.snapshot?.sameContentAs(after) != true
        if (changed) {
          _state.update { if (it.snapshot?.sameContentAs(after) == true) it else it.copy(snapshot = after) }
          store.put(nowCacheKey, NowCache.encode(afterRaw, afterRaw.info.via ?: via))
        }
      }
      pushOwed()
    } catch (e: HubException) {
      settle(e)
    }
  }

  private fun checkVersion(version: String) {
    if (Versions.compare(version, MIN_HUB_VERSION) < 0) throw HubException.TooOld(version, MIN_HUB_VERSION)
  }

  /** Records what a failed call says about the connection. Rethrows nothing. */
  private fun settle(e: HubException) {
    when (e) {
      is HubException.Unreachable ->
        _state.update {
          it.copy(connection = Connection.Offline(clock.instant(), lastReached, it.lastVia))
        }
      is HubException.Unpaired -> {
        // What the phone kept for this hub is cleared: cached asks, snoozes and remembered passwords. Unsent text stays to copy.
        _state.update { it.copy(connection = Connection.Unpaired, snapshot = null, snoozes = emptyMap()) }
        persistSnoozes()
        store.put(nowCacheKey, null)
        onUnpaired(hub.id)
      }
      is HubException.TooOld -> _state.update { it.copy(connection = Connection.TooOld(e.hubVersion, e.needs)) }
      is HubException.Refused, is HubException.NotAllowed, is HubException.Rejected, is HubException.ServerError -> Unit
    }
  }

  /** Folds a failure raised outside the repository into the connection state. */
  fun guard(e: HubException) = settle(e)

  /** Runs a hub call and folds connection failures into state. Returns null on failure. */
  suspend fun <T> guarded(block: suspend HubClient.() -> T): T? =
    try {
      client.block().also {
        if (_state.value.connection !is Connection.Online) _state.update { s -> s.copy(connection = Connection.Online) }
      }
    } catch (e: HubException) {
      settle(e)
      null
    }

  suspend fun answer(ask: Ask, text: String): SendResult = send(ask, DecisionKind.Answer, text = text) { client.answer(ask.id, text) }

  /**
   * Holds an answer on this phone for the hold window, then sends it. False when one is already held or on its way
   * for this ask: an ask is never answered twice from here.
   */
  fun holdAnswer(ask: Ask, text: String, label: String): Boolean = hold(decisionFor(ask, DecisionKind.Answer, text = text), label)

  /** Holds an approval's decision as [holdAnswer] holds an answer. */
  fun holdDecision(ask: Ask, approve: Boolean, note: String?): Boolean =
    hold(decisionFor(ask, if (approve) DecisionKind.Approve else DecisionKind.Decline, note = note), if (approve) "Approved" else "Declined")

  private fun decisionFor(ask: Ask, kind: DecisionKind, text: String? = null, note: String? = null) =
    QueuedDecision(ask.id, ask.agent, ask.sentence, kind, text, note, null, emptySet(), clock.instant().toEpochMilli())

  private fun hold(q: QueuedDecision, label: String): Boolean {
    val h = HeldDecision(q, label, q.queuedAtEpochMilli + holdWindow.toMillis())
    synchronized(holdLock) {
      if (q.askId in _state.value.held || q.askId in inflight) return false
      _state.update { s -> s.copy(held = s.held + (q.askId to h), sent = s.sent + (q.askId to Sent(label, q.queuedAt, q.kind.nudge != null))) }
      timers[q.askId] =
        scope.launch {
          delay(holdWindow.toMillis())
          release(q.askId, h)
        }
    }
    persistHeld()
    _holds.tryEmit(h)
    return true
  }

  /**
   * Holds one answer to each ask of a pile, [label] being what the person chose, in a single window. They are held,
   * sent and taken back together. False, with nothing held, when [answers] is empty or any of its asks is already held
   * or on its way: no ask is answered twice from here.
   */
  fun holdAnswers(answers: List<Pair<Ask, String>>, label: String): Boolean {
    if (answers.isEmpty()) return false
    val at = clock.instant().toEpochMilli()
    val group = "pile-$at-${answers.first().first.id}"
    val held = answers.map { (ask, text) -> HeldDecision(decisionFor(ask, DecisionKind.Answer, text = text).copy(queuedAtEpochMilli = at), label, at + holdWindow.toMillis(), group) }
    synchronized(holdLock) {
      if (held.any { it.decision.askId in _state.value.held || it.decision.askId in inflight }) return false
      _state.update { s -> s.copy(held = s.held + held.associateBy { it.decision.askId }, sent = s.sent + held.associate { it.decision.askId to Sent(label, it.decision.queuedAt) }) }
      val timer =
        scope.launch {
          delay(holdWindow.toMillis())
          releaseGroup(group)
        }
      held.forEach { timers[it.decision.askId] = timer }
    }
    persistHeld()
    held.forEach { _holds.tryEmit(it) }
    return true
  }

  /** Takes back a held answer before it leaves the phone, and every answer held with it in a pile. False when there is none, or it has already gone. */
  fun undoHold(askId: String): Boolean = undoHeld(askId).isNotEmpty()

  /** As [undoHold], and says which asks came back: the ask itself, or every ask of its pile. Empty when there is nothing to take back. */
  fun undoHeld(askId: String): List<String> {
    val taken =
      synchronized(holdLock) {
        val h = _state.value.held[askId] ?: return emptyList()
        val ids = if (h.group == null) listOf(askId) else _state.value.held.filterValues { it.group == h.group }.keys.toList()
        _state.update { s -> s.copy(held = s.held - ids.toSet(), sent = s.sent - ids.toSet()) }
        ids.forEach { timers.remove(it)?.cancel() }
        ids
      }
    persistHeld()
    return taken
  }

  /** Sends every held answer now, as when the app leaves the screen: an answer is never left waiting on a stopped app. */
  fun flushHeld() {
    val held = _state.value.held.values.toList()
    held.mapNotNull { it.group }.toSet().forEach(::releaseGroup)
    held.filter { it.group == null }.forEach { release(it.decision.askId) }
    _state.value.seenHeld.toList().forEach { (project, hold) -> releaseSeen(project, hold) }
  }

  /** Claims a held answer for sending. A timer passes its own [expected], so it never sends a later hold for the same ask. */
  private fun release(askId: String, expected: HeldDecision? = null) {
    val h =
      synchronized(holdLock) {
        val h = _state.value.held[askId] ?: return
        if (expected != null && h !== expected) return
        _state.update { s -> s.copy(held = s.held - askId) }
        timers.remove(askId)?.cancel()
        inflight[askId] = h
        h
      }
    scope.launch { deliverHeld(h) }
  }

  /** Claims every answer still held in [group] in one step, so no undo can land between two of them. */
  private fun releaseGroup(group: String) {
    val claimed =
      synchronized(holdLock) {
        val members = _state.value.held.filterValues { it.group == group }
        if (members.isEmpty()) return
        _state.update { s -> s.copy(held = s.held - members.keys) }
        members.forEach { (id, h) ->
          timers.remove(id)?.cancel()
          inflight[id] = h
        }
        members.values.toList()
      }
    claimed.forEach { h -> scope.launch { deliverHeld(h) } }
  }

  /** Sends what was held. It stays in the store until the hub has answered, so a process that dies meanwhile sends it on its next start. */
  private suspend fun deliverHeld(h: HeldDecision) {
    val q = h.decision
    if (q.kind.nudge != null) return deliverNudge(h)
    val r = send(q.copy(queuedAtEpochMilli = clock.instant().toEpochMilli())) { deliver(q) }
    synchronized(holdLock) { inflight.remove(q.askId) }
    persistHeld()
    if (r != SendResult.Sent && r != SendResult.Queued) _state.update { s -> s.copy(sent = s.sent - q.askId) }
    _released.tryEmit(Released(q, h.label, r, h.group))
  }

  /**
   * Holds a nudge on this phone for the hold window with an Undo, then sends it, as [holdAnswer] holds an answer. False
   * when the ask cannot take one (the hub does not say who it waits on, an agent already has a nudge, or it is not a
   * question or an approval) or an answer or nudge is already held for it.
   */
  fun holdNudge(ask: Ask, kind: NudgeAsk, note: String?): Boolean {
    if (!ask.canNudge) return false
    val text = note?.trim()?.takeIf { it.isNotEmpty() }?.take(NudgeWords.MAX)
    return hold(decisionFor(ask, DecisionKind.of(kind), text = text), NudgeWords.label(kind))
  }

  /** Sends what was held as a nudge. It is told by [Released] like an answer, and never lands in the answers' outbox. */
  private suspend fun deliverNudge(h: HeldDecision) {
    val q = h.decision
    val r = sendNudge(q)
    synchronized(holdLock) { inflight.remove(q.askId) }
    persistHeld()
    // A nudge is not an answer: the ask is not "sent", it waits on the agent, or it is back on the person if the hub said no.
    _state.update { s -> s.copy(sent = s.sent - q.askId) }
    _released.tryEmit(Released(q, h.label, r, h.group))
  }

  private suspend fun sendNudge(q: QueuedDecision): SendResult {
    val kind = q.kind.nudge ?: return SendResult.Failed
    val key = NudgeWords.key(q.askId, kind, q.text, q.queuedAtEpochMilli)
    // A send that was started is finished or queued even when the screen that asked for it goes away.
    return withContext(NonCancellable) {
      mutex.withLock {
        try {
          val id = client.nudge(q.askId, kind, q.text, key)
          patchNudge(q.askId, Nudge(id.ifEmpty { key }, kind, q.text, clock.instant()))
          refreshLocked()
          SendResult.Sent
        } catch (e: HubException.Unreachable) {
          replaceNudge(QueuedNudge(q.askId, key, kind, q.text, q.agent, q.sentence, q.queuedAtEpochMilli))
          patchNudge(q.askId, Nudge(key, kind, q.text, clock.instant(), queued = true))
          settle(e)
          SendResult.Queued
        } catch (e: HubException.NotAllowed) {
          SendResult.NotAllowed
        } catch (e: HubException.Rejected) {
          SendResult.Rejected(e.status, e.detail)
        } catch (e: HubException.ServerError) {
          SendResult.Failed
        } catch (e: HubException) {
          settle(e)
          SendResult.Failed
        }
      }
    }
  }

  /** The ask as it reads once its nudge is sent or waiting to be: on the agent, with the nudge. The next refresh puts the hub's own copy over it. */
  private fun patchNudge(askId: String, nudge: Nudge) {
    _state.update { s -> s.copy(snapshot = s.snapshot?.let { snap -> snap.copy(asks = snap.asks.map { a -> if (a.id == askId) a.copy(waitingOn = WaitingOn.Agent, nudge = nudge) else a }) }) }
  }

  /** The hub's Now with each nudge that waits on this phone laid over its ask, so the ask reads as asked until the nudge goes. */
  private fun overlay(snapshot: NowSnapshot, nudges: List<QueuedNudge>): NowSnapshot {
    val waiting = nudges.filter { it.refusal == null }.associateBy { it.askId }
    if (waiting.isEmpty()) return snapshot
    return snapshot.copy(
      asks = snapshot.asks.map { a ->
        val q = waiting[a.id]
        if (q != null && a.waitingOn == WaitingOn.Human) a.copy(waitingOn = WaitingOn.Agent, nudge = Nudge(q.key, q.ask, q.note, q.queuedAt, queued = true)) else a
      },
    )
  }

  private fun overlay(snapshot: NowSnapshot): NowSnapshot = overlay(snapshot, _state.value.nudges)

  private suspend fun flushNudges(): Boolean {
    var changed = false
    for (q in _state.value.nudges.filter { it.refusal == null }) {
      // Cancelled while an earlier one was sending: it does not go.
      if (_state.value.nudges.none { it.key == q.key }) continue
      try {
        client.nudge(q.askId, q.ask, q.note, q.key)
        removeNudge(q.key)
        changed = true
      } catch (e: HubException.Rejected) {
        // The hub will never take it, such as an ask answered meanwhile: the text stays, with why, to copy.
        replaceNudge(q.copy(refusal = NudgeWords.refused(e.status, e.detail, q.agent)), onlyIfKept = true)
        changed = true
      } catch (e: HubException.NotAllowed) {
        replaceNudge(q.copy(refusal = "The hub does not let a phone do this."), onlyIfKept = true)
        changed = true
      } catch (e: HubException.ServerError) {
        // Left for the next refresh, and the rest still go.
      } catch (e: HubException.Unreachable) {
        return changed
      } catch (e: HubException) {
        settle(e)
        return changed
      }
    }
    return changed
  }

  /** Nudges for an ask that wait on this phone, or were turned down by the hub, oldest first. */
  fun pendingNudges(askId: String): List<PendingNudge> = _state.value.nudges.filter { it.askId == askId }.map { PendingNudge(it.key, it.ask, it.note, it.queuedAt, it.refusal) }

  /** Drops a nudge that has not been sent, or that the hub refused. The ask reads as waiting on you again. */
  fun dropNudge(key: String) {
    removeNudge(key)
    _state.update { s ->
      s.copy(
        snapshot = s.snapshot?.let { snap ->
          snap.copy(asks = snap.asks.map { a -> if (a.nudge?.queued == true && a.nudge.eventId == key) a.copy(waitingOn = WaitingOn.Human, nudge = null) else a })
        },
      )
    }
  }

  private fun replaceNudge(q: QueuedNudge, onlyIfKept: Boolean = false) {
    _state.update { s ->
      val kept = s.nudges.any { it.key == q.key }
      if (!kept && onlyIfKept) s else s.copy(nudges = if (kept) s.nudges.map { if (it.key == q.key) q else it } else s.nudges + q)
    }
    persistNudges()
  }

  private fun removeNudge(key: String) {
    _state.update { s -> s.copy(nudges = s.nudges.filter { it.key != key }) }
    persistNudges()
  }

  private fun loadNudges(): List<QueuedNudge> =
    store.get(nudgeKey)?.let { runCatching { StoreJson.decodeFromString(ListSerializer(QueuedNudge.serializer()), it) }.getOrNull() }.orEmpty()

  private fun persistNudges() = store.put(nudgeKey, StoreJson.encodeToString(ListSerializer(QueuedNudge.serializer()), _state.value.nudges))

  /**
   * Stops this repository's timers, as when its hub is paired again or forgotten. What it held stays in the store, so
   * the repository built next sends it; [discard] drops it instead.
   */
  fun close(discard: Boolean = false) {
    scope.cancel()
    if (discard) synchronized(holdLock) {
      store.put(heldKey, "[]")
      store.put(nowCacheKey, null)
    }
  }

  /** Records what this phone sent for an ask that is not held, such as an idea resolved from its row. */
  fun markSent(askId: String, label: String) = _state.update { s -> s.copy(sent = s.sent + (askId to Sent(label, clock.instant()))) }

  fun forgetSent(askId: String) = _state.update { s -> s.copy(sent = s.sent - askId) }

  suspend fun decide(ask: Ask, approve: Boolean, note: String?): SendResult =
    send(ask, if (approve) DecisionKind.Approve else DecisionKind.Decline, note = note) { client.decide(ask.id, approve, note) }

  suspend fun admit(ask: Ask, approve: Boolean, name: String, grants: Set<String>): SendResult =
    send(ask, if (approve) DecisionKind.Admit else DecisionKind.TurnAway, name = name, grants = grants) {
      client.admit(ask.id, approve, name, grants)
    }

  /**
   * Puts a decision in the outbox without sending it now, for a caller that could not wait on the hub (a shade button
   * with seconds to live). The idempotency key makes the later send safe even if the hub did get the first.
   */
  suspend fun queueAnswer(ask: Ask, kind: DecisionKind, text: String? = null): SendResult =
    mutex.withLock {
      enqueue(QueuedDecision(ask.id, ask.agent, ask.sentence, kind, text, null, null, emptySet(), clock.instant().toEpochMilli()))
      SendResult.Queued
    }

  suspend fun resolveIdea(ask: Ask): SendResult = send(ask, DecisionKind.Resolve) { client.resolveIdea(ask.id) }

  suspend fun clearIdea(ask: Ask): SendResult = send(ask, DecisionKind.Clear) { client.clearIdea(ask.id) }

  /** A note is not an answer: it never waits in the outbox, and the idea stays where it is. */
  suspend fun replyIdea(ask: Ask, text: String): SendResult =
    mutex.withLock {
      try {
        client.replyIdea(ask.id, text)
        SendResult.Sent
      } catch (e: HubException.Unreachable) {
        settle(e)
        SendResult.Failed
      } catch (e: HubException) {
        settle(e)
        SendResult.Failed
      }
    }

  private suspend fun send(
    ask: Ask,
    kind: DecisionKind,
    text: String? = null,
    note: String? = null,
    name: String? = null,
    grants: Set<String> = emptySet(),
    call: suspend () -> Unit,
  ): SendResult = send(QueuedDecision(ask.id, ask.agent, ask.sentence, kind, text, note, name, grants, clock.instant().toEpochMilli()), call)

  private suspend fun send(q: QueuedDecision, call: suspend () -> Unit): SendResult =
    mutex.withLock {
      try {
        call()
        refreshLocked()
        SendResult.Sent
      } catch (e: HubException.Unreachable) {
        enqueue(q)
        settle(e)
        SendResult.Queued
      } catch (e: HubException.NotAllowed) {
        SendResult.NotAllowed
      } catch (e: HubException.Rejected) {
        // The hub is reachable and said no: a retry would get the same answer, so nothing waits.
        SendResult.Rejected(e.status)
      } catch (e: HubException.ServerError) {
        SendResult.Failed
      } catch (e: HubException.Refused) {
        enqueue(q.copy(refusal = StoredRefusal.of(e.refusal)))
        SendResult.Refused(e.refusal)
      } catch (e: HubException) {
        settle(e)
        SendResult.Failed
      }
    }

  /** Sends what waited. True when at least one went through. */
  private suspend fun flushOutbox(): Boolean {
    var sent = false
    for (q in _state.value.outbox.filter { !it.refused }) {
      try {
        deliver(q)
        remove(q.askId)
        sent = true
      } catch (e: HubException.Refused) {
        replace(q.copy(refusal = StoredRefusal.of(e.refusal)))
        forgetSent(q.askId)
      } catch (e: HubException.Rejected) {
        // The hub will never take this one. It must not hold up what is behind it; the ask stays on Now to answer again.
        remove(q.askId)
        forgetSent(q.askId)
      } catch (e: HubException.NotAllowed) {
        remove(q.askId)
        forgetSent(q.askId)
      } catch (e: HubException.ServerError) {
        // Left for the next refresh, and the rest still go.
      } catch (e: HubException.Unreachable) {
        return sent
      } catch (e: HubException) {
        settle(e)
        return sent
      }
    }
    return sent
  }

  /**
   * Sends a follow-up on an answered ask. Offline it waits on this phone under [key], and goes when the hub is back.
   * A follow-up is not an answer: it never takes the place of one in the outbox, and an ask takes any number of them.
   */
  suspend fun followUp(ask: Ask, body: String, key: String): SendResult {
    val text = body.trim()
    if (text.isEmpty()) return SendResult.Failed
    // A send that was started is finished or queued even when the screen that asked for it goes away.
    return withContext(NonCancellable) { mutex.withLock {
      try {
        client.followUp(ask.id, text, key)
        refreshLocked()
        SendResult.Sent
      } catch (e: HubException.Unreachable) {
        queueFollowUp(QueuedFollowUp(ask.id, key, text, ask.agent, ask.sentence, clock.instant().toEpochMilli()))
        settle(e)
        SendResult.Queued
      } catch (e: HubException.NotAllowed) {
        SendResult.NotAllowed
      } catch (e: HubException.Rejected) {
        SendResult.Rejected(e.status, e.detail)
      } catch (e: HubException.ServerError) {
        SendResult.Failed
      } catch (e: HubException) {
        settle(e)
        SendResult.Failed
      }
    } }
  }

  private suspend fun flushFollowUps() {
    for (q in _state.value.followUps.filter { it.refusal == null }) {
      // Cancelled while an earlier one was sending: it does not go, and a refusal does not bring it back.
      if (_state.value.followUps.none { it.key == q.key }) continue
      try {
        client.followUp(q.askId, q.body, q.key)
        removeFollowUp(q.key)
      } catch (e: HubException.Rejected) {
        // The hub will never take it, such as an ask whose session was pruned: the text stays, with why, to copy.
        replaceFollowUp(q.copy(refusal = e.detail ?: "the hub did not accept it"), onlyIfKept = true)
      } catch (e: HubException.NotAllowed) {
        replaceFollowUp(q.copy(refusal = "not for a phone"), onlyIfKept = true)
      } catch (e: HubException.ServerError) {
        // Left for the next refresh, and the rest still go.
      } catch (e: HubException.Unreachable) {
        return
      } catch (e: HubException) {
        settle(e)
        return
      }
    }
  }

  /** Follow-ups for an ask that wait on this phone, or were turned down by the hub, oldest first. */
  fun pendingFollowUps(askId: String): List<QueuedFollowUp> = _state.value.followUps.filter { it.askId == askId }

  /** Drops a follow-up that has not been sent, or that the hub refused. */
  fun dropFollowUp(key: String) = removeFollowUp(key)

  private fun queueFollowUp(q: QueuedFollowUp) = replaceFollowUp(q)

  private fun replaceFollowUp(q: QueuedFollowUp, onlyIfKept: Boolean = false) {
    _state.update { s ->
      val kept = s.followUps.any { it.key == q.key }
      if (!kept && onlyIfKept) s else s.copy(followUps = if (kept) s.followUps.map { if (it.key == q.key) q else it } else s.followUps + q)
    }
    persistFollowUps()
  }

  private fun removeFollowUp(key: String) {
    _state.update { s -> s.copy(followUps = s.followUps.filter { it.key != key }) }
    persistFollowUps()
  }

  private fun loadFollowUps(): List<QueuedFollowUp> =
    store.get(followUpKey)?.let { runCatching { StoreJson.decodeFromString(ListSerializer(QueuedFollowUp.serializer()), it) }.getOrNull() }.orEmpty()

  private fun persistFollowUps() = store.put(followUpKey, StoreJson.encodeToString(ListSerializer(QueuedFollowUp.serializer()), _state.value.followUps))

  private suspend fun deliver(q: QueuedDecision) =
    when (q.kind) {
      DecisionKind.Answer -> client.answer(q.askId, q.text.orEmpty())
      DecisionKind.Approve -> client.decide(q.askId, true, q.note)
      DecisionKind.Decline -> client.decide(q.askId, false, q.note)
      DecisionKind.Admit -> client.admit(q.askId, true, q.name.orEmpty(), q.grants)
      DecisionKind.TurnAway -> client.admit(q.askId, false, q.name.orEmpty(), q.grants)
      DecisionKind.Resolve -> client.resolveIdea(q.askId)
      DecisionKind.Clear -> client.clearIdea(q.askId)
      DecisionKind.NudgeRelevance, DecisionKind.NudgeContext -> error("a nudge is sent by deliverNudge, never from the answers' outbox")
    }

  fun queuedFor(askId: String): QueuedDecision? = _state.value.outbox.firstOrNull { it.askId == askId }

  /** Cancels an answer that has not been sent, or discards one the hub refused. */
  fun dropQueued(askId: String) {
    remove(askId)
    forgetSent(askId)
  }

  private fun enqueue(q: QueuedDecision) = replace(q)

  private fun replace(q: QueuedDecision) {
    _state.update { s -> s.copy(outbox = s.outbox.filter { it.askId != q.askId } + q) }
    persistOutbox()
  }

  private fun remove(askId: String) {
    _state.update { s -> s.copy(outbox = s.outbox.filter { it.askId != askId }) }
    persistOutbox()
  }

  /** Snoozes an ask on this phone only. */
  fun snooze(askId: String, duration: Duration = SNOOZE) {
    _state.update { it.copy(snoozes = it.snoozes + (askId to clock.instant().plus(duration))) }
    persistSnoozes()
  }

  fun unsnooze(askId: String) {
    _state.update { it.copy(snoozes = it.snoozes - askId) }
    persistSnoozes()
  }

  /**
   * Marks each mark's project seen on this phone now, and holds the hub's cursor for the undo window. The cursor
   * never moves back, so an update newer than the mark stays new.
   */
  fun markSeen(marks: List<SeenMark>) {
    if (marks.isEmpty()) return
    val at = clock.instant()
    synchronized(holdLock) {
      val s = _state.value
      val holds =
        marks.associate { m ->
          // A project marked again inside its window goes back to where it was before the first mark.
          val before = s.seenHeld[m.project]
          m.project to
            SeenHold(
              m, if (before != null) before.previous else s.seenCursors[m.project], if (before != null) before.previousMarkedAt else s.seenMarkedAt, at,
              if (before != null) before.previousOwed else owed[m.project],
            )
        }
      _state.update { st ->
        st.copy(
          seenCursors = st.seenCursors + marks.associate { m -> m.project to maxOf(m.at, st.seenCursors[m.project] ?: m.at) },
          seenMarkedAt = at,
          seenHeld = st.seenHeld + holds,
        )
      }
      for ((project, hold) in holds) {
        owed[project] = hold.mark.eventId
        timers["seen:$project"]?.cancel()
        timers["seen:$project"] =
          scope.launch {
            delay(holdWindow.toMillis())
            releaseSeen(project, hold)
          }
      }
    }
    persistSeen()
  }

  /** Takes back every mark still inside its window: the projects are new again and the hub is never told. False when none is. */
  fun undoSeen(): Boolean {
    synchronized(holdLock) {
      val held = _state.value.seenHeld
      if (held.isEmpty()) return false
      for ((project, hold) in held) {
        timers.remove("seen:$project")?.cancel()
        // What the hub was owed before this mark is owed again; this mark's own call was never made.
        if (owed[project] == hold.mark.eventId) hold.previousOwed?.let { owed[project] = it } ?: owed.remove(project)
      }
      val earliest = held.values.minBy { it.markedAt }
      _state.update { st ->
        st.copy(
          // A cursor that has since moved on, as when the project's feed was opened inside the window, stays where it is.
          seenCursors =
            st.seenCursors.toMutableMap().also { c ->
              for ((p, h) in held) if (c[p] == h.mark.at) { if (h.previous == null) c.remove(p) else c[p] = h.previous }
            },
          seenMarkedAt = earliest.previousMarkedAt,
          seenHeld = emptyMap(),
        )
      }
    }
    persistSeen()
    return true
  }

  /**
   * A project's feed was opened: the phone's cursor follows, and never goes back. [told] is whether the hub took the
   * cursor along with the feed; when it did not, it is owed the newest event.
   */
  fun feedOpened(project: String, at: Instant, eventId: String, told: Boolean) {
    synchronized(holdLock) {
      val now = _state.value.seenCursors[project]
      if (now == null || at.isAfter(now)) _state.update { it.copy(seenCursors = it.seenCursors + (project to at)) }
      if (!told) owed[project] = eventId
    }
    persistSeen()
  }

  private fun releaseSeen(project: String, expected: SeenHold) {
    synchronized(holdLock) {
      if (_state.value.seenHeld[project] !== expected) return
      _state.update { it.copy(seenHeld = it.seenHeld - project) }
      timers.remove("seen:$project")?.cancel()
    }
    scope.launch { mutex.withLock { pushOwed() } }
  }

  /** Tells the hub the cursors it is owed, but not those still inside their window. One it cannot reach stays owed for the next refresh. */
  private suspend fun pushOwed() {
    val due = synchronized(holdLock) { owed.filterKeys { it !in _state.value.seenHeld } }
    for ((project, eventId) in due) {
      try {
        client.markFeedSeen(project, eventId)
        paid(project, eventId)
      } catch (e: HubException.Unreachable) {
        return
      } catch (e: HubException.NotAllowed) {
        paid(project, eventId)
      } catch (e: HubException.Rejected) {
        paid(project, eventId)
      } catch (e: HubException.ServerError) {
        // Left for the next refresh, and the rest still go.
      } catch (e: HubException) {
        settle(e)
        return
      }
    }
  }

  private fun paid(project: String, eventId: String) {
    synchronized(holdLock) { if (owed[project] == eventId) owed.remove(project) }
    persistSeen()
  }

  private fun loadSeen(): SeenStore =
    store.get(seenStoreKey)?.let { runCatching { StoreJson.decodeFromString(SeenStore.serializer(), it) }.getOrNull() } ?: SeenStore()

  // Written under the lock, so an older snapshot can never land after a newer one.
  private fun persistSeen() =
    synchronized(holdLock) {
      val s = _state.value
      store.put(
        seenStoreKey,
        StoreJson.encodeToString(SeenStore.serializer(), SeenStore(s.seenCursors.mapValues { it.value.toEpochMilli() }, s.seenMarkedAt?.toEpochMilli() ?: 0, owed.toMap())),
      )
    }

  /** The ask as the hub has it now, for a notification that is opened after the ask was decided. */
  suspend fun askById(id: String): Ask? =
    _state.value.snapshot?.asks?.firstOrNull { it.id == id } ?: guarded { ask(id) }

  /** The ids of asks that wait on the hub and are not decided. */
  fun waitingIds(): Set<String> =
    _state.value.snapshot?.asks?.filter { it.status == AskStatus.Waiting }?.map { it.id }?.toSet().orEmpty()

  private fun loadOutbox(): List<QueuedDecision> =
    store.get(outboxKey)?.let { runCatching { StoreJson.decodeFromString(ListSerializer(QueuedDecision.serializer()), it) }.getOrNull() }.orEmpty()

  private fun persistOutbox() = store.put(outboxKey, StoreJson.encodeToString(ListSerializer(QueuedDecision.serializer()), _state.value.outbox))

  private fun loadHeld(): List<HeldDecision> =
    store.get(heldKey)?.let { runCatching { StoreJson.decodeFromString(ListSerializer(HeldDecision.serializer()), it) }.getOrNull() }.orEmpty()

  // Written under the lock, so an older snapshot can never land after a newer one.
  private fun persistHeld() =
    synchronized(holdLock) {
      store.put(heldKey, StoreJson.encodeToString(ListSerializer(HeldDecision.serializer()), _state.value.held.values + inflight.values))
    }

  private fun loadSnoozes(): Map<String, Instant> =
    store.get(snoozeKey)?.let { runCatching { StoreJson.decodeFromString(Snoozes.serializer(), it) }.getOrNull() }
      ?.untilEpochMilli?.mapValues { Instant.ofEpochMilli(it.value) }.orEmpty()

  private fun persistSnoozes() =
    store.put(snoozeKey, StoreJson.encodeToString(Snoozes.serializer(), Snoozes(_state.value.snoozes.mapValues { it.value.toEpochMilli() })))

  companion object {
    const val MIN_HUB_VERSION = "1.13.0"
    val SNOOZE: Duration = Duration.ofHours(1)

    /** How long an answer waits on the phone, with an Undo, before it is sent. */
    val HOLD: Duration = Duration.ofSeconds(5)
  }
}

sealed interface SendResult {
  data object Sent : SendResult

  data object Queued : SendResult

  data class Refused(val refusal: Refusal) : SendResult

  data object Failed : SendResult

  /** The hub does not let a phone do this one: it is for the web app. Nothing waits to be sent. */
  data object NotAllowed : SendResult

  /** The hub turned the call down with a 4xx. It is not queued: the same call would get the same answer. */
  data class Rejected(val status: Int, val detail: String? = null) : SendResult
}

object Versions {
  /** Compares dotted numeric versions: 1.13.0 against 1.9.2. Anything that is not a number counts as 0. */
  fun compare(a: String, b: String): Int {
    val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
    val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) {
      val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
      if (c != 0) return c
    }
    return 0
  }
}
