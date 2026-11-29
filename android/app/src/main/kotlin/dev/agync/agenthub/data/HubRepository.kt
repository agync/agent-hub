package dev.agync.agenthub.data

import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Sent
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
  val seenAt: Instant? = null,
  /** Answers this phone holds before sending them, by ask, so they can be taken back. */
  val held: Map<String, HeldDecision> = emptyMap(),
  /** What this phone sent, or holds to send, for each ask, so a row that was answered can say so. */
  val sent: Map<String, Sent> = emptyMap(),
)

/** A held answer that has left the phone, and what the hub made of it. */
data class Released(val decision: QueuedDecision, val label: String, val result: SendResult)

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
) {
  private val mutex = Mutex()
  private var activeReported = false
  private val outboxKey = "outbox." + hub.id
  private val snoozeKey = "snoozes." + hub.id
  private val seenKey = "seen." + hub.id
  private val heldKey = "held." + hub.id

  // Guards the held map, its timers and what is on its way, so an answer is claimed for sending exactly once.
  private val holdLock = Any()
  private val timers = HashMap<String, Job>()
  private val inflight = HashMap<String, HeldDecision>()
  private val _holds = MutableSharedFlow<HeldDecision>(extraBufferCapacity = 16)
  private val _released = MutableSharedFlow<Released>(extraBufferCapacity = 16)

  /** Each answer as it starts its hold. */
  val holds: SharedFlow<HeldDecision> = _holds.asSharedFlow()

  /** Each held answer once it has been sent, with what the hub made of it. */
  val released: SharedFlow<Released> = _released.asSharedFlow()

  private val _state =
    MutableStateFlow(
      HubState(
        hub = hub,
        connection = if (hub.unpaired) Connection.Unpaired else Connection.Connecting,
        outbox = loadOutbox(),
        snoozes = loadSnoozes(),
        seenAt = store.get(seenKey)?.toLongOrNull()?.let(Instant::ofEpochMilli),
      ),
    )
  val state: StateFlow<HubState> = _state

  /** The last time the hub answered, as precisely as the clock gives it. Not part of [state], so it never wakes a collector. */
  private var lastReached: Instant? = null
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
      _state.update { s -> s.copy(sent = s.sent + left.associate { it.decision.askId to Sent(it.label, it.decision.queuedAt) }) }
      left.forEach { h -> scope.launch { deliverHeld(h) } }
    }
  }

  /** Fetches Now, settles the connection, and sends what waited. Safe to call from any trigger. */
  suspend fun refresh() = mutex.withLock { refreshLocked() }

  private suspend fun refreshLocked() {
    // A hub that revoked this phone is not asked again: the person pairs again.
    if (hub.unpaired) return
    try {
      val snapshot = client.now()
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
      if (flushOutbox()) {
        // What waited has gone through, so what the hub holds has moved on.
        val after = client.now()
        _state.update { if (it.snapshot?.sameContentAs(after) == true) it else it.copy(snapshot = after) }
      }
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
      _state.update { s -> s.copy(held = s.held + (q.askId to h), sent = s.sent + (q.askId to Sent(label, q.queuedAt))) }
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

  /** Takes back a held answer before it leaves the phone. False when there is none, or it has already gone. */
  fun undoHold(askId: String): Boolean {
    synchronized(holdLock) {
      if (askId !in _state.value.held) return false
      _state.update { s -> s.copy(held = s.held - askId, sent = s.sent - askId) }
      timers.remove(askId)?.cancel()
    }
    persistHeld()
    return true
  }

  /** Sends every held answer now, as when the app leaves the screen: an answer is never left waiting on a stopped app. */
  fun flushHeld() {
    _state.value.held.keys.toList().forEach { release(it) }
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

  /** Sends what was held. It stays in the store until the hub has answered, so a process that dies meanwhile sends it on its next start. */
  private suspend fun deliverHeld(h: HeldDecision) {
    val q = h.decision
    val r = send(q.copy(queuedAtEpochMilli = clock.instant().toEpochMilli())) { deliver(q) }
    synchronized(holdLock) { inflight.remove(q.askId) }
    persistHeld()
    if (r != SendResult.Sent && r != SendResult.Queued) _state.update { s -> s.copy(sent = s.sent - q.askId) }
    _released.tryEmit(Released(q, h.label, r))
  }

  /**
   * Stops this repository's timers, as when its hub is paired again or forgotten. What it held stays in the store, so
   * the repository built next sends it; [discard] drops it instead.
   */
  fun close(discard: Boolean = false) {
    scope.cancel()
    if (discard) synchronized(holdLock) { store.put(heldKey, "[]") }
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

  private suspend fun deliver(q: QueuedDecision) =
    when (q.kind) {
      DecisionKind.Answer -> client.answer(q.askId, q.text.orEmpty())
      DecisionKind.Approve -> client.decide(q.askId, true, q.note)
      DecisionKind.Decline -> client.decide(q.askId, false, q.note)
      DecisionKind.Admit -> client.admit(q.askId, true, q.name.orEmpty(), q.grants)
      DecisionKind.TurnAway -> client.admit(q.askId, false, q.name.orEmpty(), q.grants)
      DecisionKind.Resolve -> client.resolveIdea(q.askId)
      DecisionKind.Clear -> client.clearIdea(q.askId)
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

  /** "Mark seen": the Since you looked list starts from now. */
  suspend fun markSeen() {
    val at = clock.instant()
    store.put(seenKey, at.toEpochMilli().toString())
    _state.update { it.copy(seenAt = at) }
    guarded { markSeen() }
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
  data class Rejected(val status: Int) : SendResult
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
