package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Receipts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pile's answers are held together: one window, one Undo for the lot, and nothing leaves the phone before it ends. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PileHoldTest {
  private class Counting(private val inner: HubClient) : HubClient by inner {
    val sent = mutableListOf<String>()

    override suspend fun answer(askId: String, text: String) {
      sent += "$askId: $text"
      inner.answer(askId, text)
    }
  }

  private class Rig(scope: CoroutineScope, val store: MemoryStore = MemoryStore(), val clock: Fixtures.MutableClock = Fixtures.clock(), val seeded: SeededHub = SeededHub(clock)) {
    val hub = Counting(seeded)
    val repo = HubRepository(Fixtures.hub, hub, store, clock, scope = scope)

    fun ask(id: String): Ask = repo.state.value.snapshot!!.asks.first { it.id == id }

    fun pile(vararg ids: String): List<Pair<Ask, String>> = ids.map { ask(it) to "Publish (recommended)" }
  }

  private fun docs(id: String) =
    Ask(id, AskKind.Question, "docs-writer", "Publish $id?", project = "docs-site", askedAt = Fixtures.now, answers = listOf("Publish (recommended)", "Hold"), receipts = Receipts(session = "s1"))

  private suspend fun TestScope.loaded(scope: CoroutineScope = backgroundScope, store: MemoryStore = MemoryStore()): Rig =
    Rig(scope, store).also { rig -> listOf("P1", "P2", "P3", "P4").forEach { rig.seeded.post(docs(it)) }; rig.repo.refresh() }

  private val window = HubRepository.HOLD.toMillis()

  @Test fun `every answer of a pile waits the one window, and then each goes once with its own ask`() = runTest {
    val rig = loaded()
    assertTrue(rig.repo.holdAnswers(rig.pile("P1", "P2", "P3"), "Publish"))
    assertEquals(setOf("P1", "P2", "P3"), rig.repo.state.value.held.keys)
    assertEquals("one group for the lot", 1, rig.repo.state.value.held.values.mapNotNull { it.group }.toSet().size)
    advanceTimeBy(window - 1)
    runCurrent()
    assertEquals(emptyList<String>(), rig.hub.sent)
    advanceTimeBy(2)
    runCurrent()
    assertEquals(listOf("P1", "P2", "P3").map { "$it: Publish (recommended)" }, rig.hub.sent)
    assertTrue(rig.repo.state.value.held.isEmpty())
    listOf("P1", "P2", "P3").forEach { assertEquals(AskStatus.Answered, rig.seeded.ask(it).status) }
    assertEquals("the fourth was never in it", AskStatus.Waiting, rig.seeded.ask("P4").status)
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(3, rig.hub.sent.size)
  }

  @Test fun `undo on one answer of the pile cancels all of them before anything leaves the phone`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswers(rig.pile("P1", "P2", "P3"), "Publish")
    advanceTimeBy(window - 1_000)
    assertEquals(setOf("P1", "P2", "P3"), rig.repo.undoHeld("P2").toSet())
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(emptyList<String>(), rig.hub.sent)
    listOf("P1", "P2", "P3").forEach { assertEquals(AskStatus.Waiting, rig.seeded.ask(it).status) }
    assertTrue(rig.repo.state.value.held.isEmpty())
    assertTrue(rig.repo.state.value.sent.isEmpty())
    assertEquals("nothing is left to send on the next start", "[]", rig.store.get("held.seeded-hub"))
  }

  @Test fun `undo after the window is too late for every answer in the pile`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswers(rig.pile("P1", "P2"), "Publish")
    advanceTimeBy(window + 1)
    runCurrent()
    assertFalse(rig.repo.undoHold("P1"))
    assertEquals(emptyList<String>(), rig.repo.undoHeld("P2"))
    assertEquals(2, rig.hub.sent.size)
  }

  @Test fun `a pile and a single answer are held apart, and undoing one leaves the other`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswers(rig.pile("P1", "P2"), "Publish")
    rig.repo.holdAnswer(rig.ask("P3"), "Hold", "Hold")
    assertEquals(listOf("P3"), rig.repo.undoHeld("P3"))
    assertEquals(setOf("P1", "P2"), rig.repo.state.value.held.keys)
    advanceTimeBy(window + 1)
    runCurrent()
    assertEquals(listOf("P1: Publish (recommended)", "P2: Publish (recommended)"), rig.hub.sent)
  }

  @Test fun `two piles are two groups, and undoing one leaves the other`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswers(rig.pile("P1", "P2"), "Publish")
    rig.repo.holdAnswers(rig.pile("P3", "P4"), "Publish")
    assertEquals(setOf("P3", "P4"), rig.repo.undoHeld("P4").toSet())
    advanceTimeBy(window + 1)
    runCurrent()
    assertEquals(setOf("P1: Publish (recommended)", "P2: Publish (recommended)"), rig.hub.sent.toSet())
  }

  @Test fun `an ask already held refuses the whole pile, and nothing is held`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswer(rig.ask("P2"), "Hold", "Hold")
    assertFalse(rig.repo.holdAnswers(rig.pile("P1", "P2", "P3"), "Publish"))
    assertEquals(setOf("P2"), rig.repo.state.value.held.keys)
    assertFalse("P1" in rig.repo.state.value.sent)
  }

  @Test fun `leaving the screen sends the whole pile at once, once`() = runTest {
    val rig = loaded()
    rig.repo.holdAnswers(rig.pile("P1", "P2"), "Publish")
    advanceTimeBy(1_000)
    rig.repo.flushHeld()
    rig.repo.flushHeld()
    runCurrent()
    assertEquals(2, rig.hub.sent.size)
    assertFalse(rig.repo.undoHold("P1"))
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(2, rig.hub.sent.size)
  }

  @Test fun `a pile held when the app was closed is sent in full on its next start`() = runTest {
    val store = MemoryStore()
    val killed = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val before = loaded(killed, store)
    before.repo.holdAnswers(before.pile("P1", "P2"), "Publish")
    killed.cancel()
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(emptyList<String>(), before.hub.sent)
    val after = Rig(backgroundScope, store, seeded = before.seeded)
    runCurrent()
    assertEquals(setOf("P1: Publish (recommended)", "P2: Publish (recommended)"), after.hub.sent.toSet())
    assertEquals("[]", store.get("held.seeded-hub"))
  }

  @Test fun `a pile with no answers holds nothing`() = runTest {
    val rig = loaded()
    assertFalse(rig.repo.holdAnswers(emptyList(), "Publish"))
    assertTrue(rig.repo.state.value.held.isEmpty())
  }
}
