package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Sent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hold-then-send undo: an answer waits on the phone for the window, with an Undo, and then goes exactly once. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AnswerHoldTest {
  /** Counts what reaches the hub, so a second send cannot hide behind the hub's idempotency. */
  private class Counting(private val inner: HubClient) : HubClient by inner {
    val sent = mutableListOf<String>()

    override suspend fun answer(askId: String, text: String) {
      sent += "$askId: $text"
      inner.answer(askId, text)
    }

    override suspend fun decide(askId: String, approve: Boolean, note: String?) {
      sent += "$askId: ${if (approve) "approve" else "decline"}"
      inner.decide(askId, approve, note)
    }
  }

  private class Rig(scope: CoroutineScope, val store: MemoryStore = MemoryStore(), val clock: Fixtures.MutableClock = Fixtures.clock(), val seeded: SeededHub = SeededHub(clock)) {
    val hub = Counting(seeded)
    val repo = HubRepository(Fixtures.hub, hub, store, clock, scope = scope)

    fun ask(id: String): Ask = repo.state.value.snapshot!!.asks.first { it.id == id }
  }

  private suspend fun TestScope.loaded(scope: CoroutineScope = backgroundScope, store: MemoryStore = MemoryStore()): Rig = Rig(scope, store).also { it.repo.refresh() }

  private val window = HubRepository.HOLD.toMillis()

  @Test fun `the window is five seconds`() {
    assertEquals(5_000, window)
  }

  @Test fun `a held answer waits the window on the phone, then is sent once`() = runTest {
    val rig = loaded()
    assertTrue(rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight"))
    advanceTimeBy(window - 1)
    runCurrent()
    assertEquals(emptyList<String>(), rig.hub.sent)
    assertTrue("9MX4TB" in rig.repo.state.value.held)
    assertEquals(Sent("Yes, tonight", Fixtures.now), rig.repo.state.value.sent["9MX4TB"])
    advanceTimeBy(2)
    runCurrent()
    assertEquals(listOf("9MX4TB: Yes, tonight"), rig.hub.sent)
    assertTrue(rig.repo.state.value.held.isEmpty())
    assertEquals(AskStatus.Answered, rig.seeded.ask("9MX4TB").status)
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(1, rig.hub.sent.size)
  }

  @Test fun `undo inside the window means the answer never leaves the phone`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight")
    advanceTimeBy(window - 1_000)
    assertTrue(rig.repo.undoHold("9MX4TB"))
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(emptyList<String>(), rig.hub.sent)
    assertEquals(AskStatus.Waiting, rig.seeded.ask("9MX4TB").status)
    assertTrue(rig.repo.state.value.held.isEmpty())
    assertFalse("9MX4TB" in rig.repo.state.value.sent)
    assertEquals("nothing is left to send on the next start", "[]", rig.store.get("held.seeded-hub"))
  }

  @Test fun `undo after the window is too late, and says so`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight")
    advanceTimeBy(window + 1)
    runCurrent()
    assertFalse(rig.repo.undoHold("9MX4TB"))
    assertEquals(listOf("9MX4TB: Yes, tonight"), rig.hub.sent)
  }

  @Test fun `leaving the screen sends a held answer at once, and its timer does not send it again`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight")
    advanceTimeBy(1_000)
    rig.repo.flushHeld()
    rig.repo.flushHeld()
    runCurrent()
    assertEquals(listOf("9MX4TB: Yes, tonight"), rig.hub.sent)
    assertFalse("undo cannot take back what has gone", rig.repo.undoHold("9MX4TB"))
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(1, rig.hub.sent.size)
  }

  @Test fun `a second answer to an ask that is held is refused`() = runTest {
    val rig = loaded()
    assertTrue(rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight"))
    assertFalse(rig.repo.holdAnswer(rig.ask("9MX4TB"), "Wait for the weekend", "Wait for the weekend"))
    advanceTimeBy(window + 1)
    runCurrent()
    assertEquals(listOf("9MX4TB: Yes, tonight"), rig.hub.sent)
  }

  @Test fun `an answer held when the app was closed is sent on its next start, once`() = runTest {
    val store = MemoryStore()
    val killed = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val before = loaded(killed, store)
    before.repo.holdAnswer(before.ask("9MX4TB"), "Yes, tonight", "Yes, tonight")
    killed.cancel()
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals("the closed app sent nothing", emptyList<String>(), before.hub.sent)
    val after = Rig(backgroundScope, store, seeded = before.seeded)
    assertEquals(Sent("Yes, tonight", Fixtures.now), after.repo.state.value.sent["9MX4TB"])
    runCurrent()
    assertEquals(listOf("9MX4TB: Yes, tonight"), after.hub.sent)
    assertEquals(AskStatus.Answered, after.seeded.ask("9MX4TB").status)
    assertEquals("[]", store.get("held.seeded-hub"))
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(1, after.hub.sent.size)
  }

  @Test fun `a held answer the hub cannot take yet waits in the outbox, and the person is told`() = runTest {
    val rig = loaded()
    val released = mutableListOf<Released>()
    backgroundScope.launch { rig.repo.released.collect { released += it } }
    rig.seeded.reachable = false
    rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight")
    advanceTimeBy(window + 1)
    runCurrent()
    assertEquals(listOf("9MX4TB"), rig.repo.state.value.outbox.map { it.askId })
    assertEquals(SendResult.Queued, released.single().result)
    assertEquals("what was sent is still remembered", "Yes, tonight", rig.repo.state.value.sent["9MX4TB"]?.label)
    assertEquals("it waits in the outbox, not again in the hold", "[]", rig.store.get("held.seeded-hub"))
  }

  @Test fun `a held answer the hub turns down is not remembered as sent`() = runTest {
    val rig = loaded()
    rig.seeded.rejectAsks += "9MX4TB"
    rig.repo.holdAnswer(rig.ask("9MX4TB"), "Yes, tonight", "Yes, tonight")
    rig.repo.flushHeld()
    runCurrent()
    assertFalse("9MX4TB" in rig.repo.state.value.sent)
  }

  @Test fun `an approval is held and then approved`() = runTest {
    val rig = loaded()
    assertTrue(rig.repo.holdDecision(rig.ask("7HQ2KD"), approve = true, note = null))
    assertEquals("Approved", rig.repo.state.value.held.getValue("7HQ2KD").label)
    advanceTimeBy(window + 1)
    runCurrent()
    assertEquals(listOf("7HQ2KD: approve"), rig.hub.sent)
    assertEquals(AskStatus.Approved, rig.seeded.ask("7HQ2KD").status)
  }
}
