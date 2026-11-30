package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.WaitingOn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A nudge is held on the phone for the answer's five seconds with an Undo, goes once, and waits on the phone under its
 * key when the hub cannot be reached. The ask stays open throughout, and the hub's refusals come back in plain words.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class NudgeQueueTest {
  private val window = HubRepository.HOLD.toMillis()

  private suspend fun Fixtures.Rig.loaded(): Fixtures.Rig = also { repo.refresh() }

  private fun Fixtures.Rig.ask(id: String): Ask = repo.state.value.snapshot!!.asks.first { it.id == id }

  @Test fun `a nudge waits the window with its Undo, then goes once, and the ask waits on the agent`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    assertTrue(rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Context, "  What does tonight mean?  "))
    advanceTimeBy(window - 1)
    runCurrent()
    assertTrue("nothing has left the phone", rig.seeded.nudgesPosted.isEmpty())
    assertTrue("9MX4TB" in rig.repo.state.value.held)
    assertEquals("Asked for more", rig.repo.state.value.sent["9MX4TB"]!!.label)
    assertTrue(rig.repo.state.value.sent["9MX4TB"]!!.nudge)
    advanceTimeBy(2)
    runCurrent()
    val posted = rig.seeded.nudgesPosted.single()
    assertEquals("9MX4TB", posted.askId)
    assertEquals(NudgeAsk.Context, posted.ask)
    assertEquals("What does tonight mean?", posted.note)
    val after = rig.ask("9MX4TB")
    assertEquals("the ask stays open", AskStatus.Waiting, after.status)
    assertEquals(WaitingOn.Agent, after.waitingOn)
    assertTrue("a nudge is not an answer, so no sent mark is left to hide the ask when the agent replies", rig.repo.state.value.sent.isEmpty())
    advanceTimeBy(60_000)
    runCurrent()
    assertEquals(1, rig.seeded.nudgesPosted.size)
  }

  @Test fun `undo inside the window means the nudge never leaves the phone`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Relevance, null)
    advanceTimeBy(window - 1_000)
    assertEquals(listOf("9MX4TB"), rig.repo.undoHeld("9MX4TB"))
    advanceTimeBy(60_000)
    runCurrent()
    assertTrue(rig.seeded.nudgesPosted.isEmpty())
    assertEquals(WaitingOn.Human, rig.seeded.ask("9MX4TB").waitingOn)
    assertFalse("9MX4TB" in rig.repo.state.value.sent)
  }

  @Test fun `leaving the app inside the window sends the nudge at once`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Relevance, null)
    rig.repo.flushHeld()
    runCurrent()
    assertEquals(NudgeAsk.Relevance, rig.seeded.nudgesPosted.single().ask)
  }

  @Test fun `a nudge held when the app was closed is sent on the next start, once`() = runTest {
    val store = MemoryStore()
    val rig = Fixtures.Rig(store = store, scope = backgroundScope).loaded()
    rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Context, "why")
    val again = HubRepository(Fixtures.hub, rig.seeded, store, rig.clock, scope = backgroundScope)
    runCurrent()
    assertEquals(1, rig.seeded.nudgesPosted.size)
    assertEquals("the same record is not sent twice", 1, rig.seeded.nudgesPosted.map { it.key }.toSet().size)
    assertTrue(again.state.value.held.isEmpty())
  }

  @Test fun `an ask that is held, answered or not nudgeable is not nudged`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    val ask = rig.ask("9MX4TB")
    assertTrue(rig.repo.holdAnswer(ask, "Yes, tonight", "Yes, tonight"))
    assertFalse("an ask already held for an answer takes no nudge", rig.repo.holdNudge(ask, NudgeAsk.Context, null))
    assertFalse("a joining request has no agent to ask", rig.repo.holdNudge(rig.ask("JN3STU"), NudgeAsk.Relevance, null))
    assertTrue(rig.repo.holdNudge(rig.ask("DS5REF"), NudgeAsk.Relevance, null))
    assertFalse("a second nudge for the same ask waits for the first", rig.repo.holdNudge(rig.ask("DS5REF"), NudgeAsk.Relevance, null))
  }

  @Test fun `offline it waits on the phone under its key, reads as asked, and goes once when the hub is back`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    val ask = rig.ask("9MX4TB")
    rig.seeded.reachable = false
    rig.repo.holdNudge(ask, NudgeAsk.Context, "why")
    advanceTimeBy(window + 1)
    runCurrent()
    val queued = rig.repo.state.value.nudges.single()
    assertEquals("9MX4TB", queued.askId)
    assertTrue(rig.seeded.nudgesPosted.isEmpty())
    assertTrue("what waits is kept on the phone", rig.store.get("nudges.seeded-hub")!!.contains(queued.key))
    val shown = rig.ask("9MX4TB")
    assertEquals("the ask reads as waiting on the agent while its nudge waits", WaitingOn.Agent, shown.waitingOn)
    assertTrue(shown.nudge!!.queued)
    assertEquals(listOf(queued.key), rig.repo.pendingNudges("9MX4TB").map { it.key })
    rig.seeded.reachable = true
    rig.repo.refresh()
    rig.repo.refresh()
    assertEquals(listOf(queued.key), rig.seeded.nudgesPosted.map { it.key })
    assertTrue(rig.repo.state.value.nudges.isEmpty())
    assertEquals(WaitingOn.Agent, rig.ask("9MX4TB").waitingOn)
    assertFalse(rig.ask("9MX4TB").nudge!!.queued)
  }

  @Test fun `a queued nudge survives the app being closed, and can be cancelled before it goes`() = runTest {
    val store = MemoryStore()
    val rig = Fixtures.Rig(store = store, scope = backgroundScope).loaded()
    rig.seeded.reachable = false
    rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Relevance, null)
    advanceTimeBy(window + 1)
    runCurrent()
    val again = HubRepository(Fixtures.hub, rig.seeded, store, rig.clock, scope = backgroundScope)
    assertEquals(1, again.state.value.nudges.size)
    again.dropNudge(again.state.value.nudges.single().key)
    assertTrue(again.state.value.nudges.isEmpty())
    rig.seeded.reachable = true
    again.refresh()
    assertTrue("a cancelled nudge never reaches the hub", rig.seeded.nudgesPosted.isEmpty())
    assertEquals(WaitingOn.Human, again.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }.waitingOn)
  }

  @Test fun `a nudge sent twice under one key is one nudge on the hub`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "why", "k1")
    rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "why", "k1")
    assertEquals(1, rig.seeded.nudgesPosted.size)
  }

  private fun refusal(rig: Fixtures.Rig, scope: TestScope, setup: suspend () -> Unit, ask: String = "9MX4TB"): Released? {
    var released: Released? = null
    scope.backgroundScope.launch { rig.repo.released.collect { released = it } }
    scope.runCurrent()
    kotlinx.coroutines.runBlocking { setup() }
    rig.repo.holdNudge(rig.ask(ask), NudgeAsk.Context, null)
    scope.advanceTimeBy(window + 1)
    scope.runCurrent()
    return released
  }

  @Test fun `an ask answered while the nudge was held is refused in the hub's words, and nothing waits or is kept`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    val r = refusal(rig, this, { rig.seeded.answer("9MX4TB", "Yes, tonight") })!!
    val rejected = r.result as SendResult.Rejected
    assertEquals(409, rejected.status)
    assertTrue(rejected.detail!!.contains("already resolved"))
    assertTrue(rig.repo.state.value.nudges.isEmpty())
    assertFalse("9MX4TB" in rig.repo.state.value.sent)
  }

  @Test fun `a nudge already open, a pruned session and a deadline are each refused with the hub's reason`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    val open = refusal(rig, this, { rig.seeded.nudge("9MX4TB", NudgeAsk.Relevance, null, "elsewhere") })!!.result as SendResult.Rejected
    assertTrue(open.detail!!.contains("already has a nudge"))
    val pruned = refusal(rig, this, { rig.seeded.prunedAsks += "DS5REF" }, ask = "DS5REF")!!.result as SendResult.Rejected
    assertTrue(pruned.detail!!.contains("pruned"))
    val closing = refusal(rig, this, { rig.seeded.closingAsks += "7HQ2KD" }, ask = "7HQ2KD")!!.result as SendResult.Rejected
    assertTrue(closing.detail!!.contains("deadline"))
  }

  @Test fun `a queued nudge the hub later refuses keeps its text with the reason, and the ask is back on you`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    rig.seeded.reachable = false
    rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Context, "why")
    advanceTimeBy(window + 1)
    runCurrent()
    rig.seeded.reachable = true
    rig.seeded.answer("9MX4TB", "Yes, tonight")
    rig.repo.refresh()
    val kept = rig.repo.state.value.nudges.single()
    assertEquals("That ask was answered first, so nightly was not asked.", kept.refusal)
    assertEquals("why", kept.note)
    assertNull("a refused nudge no longer reads as asked", rig.repo.state.value.snapshot!!.asks.firstOrNull { it.id == "9MX4TB" }?.nudge)
    rig.repo.dropNudge(kept.key)
    assertTrue(rig.repo.state.value.nudges.isEmpty())
  }

  @Test fun `the agent's reply puts the ask back on you with it, and a withdraw resolves it with its reason`() = runTest {
    val rig = Fixtures.Rig(scope = backgroundScope).loaded()
    rig.repo.holdNudge(rig.ask("9MX4TB"), NudgeAsk.Context, "why")
    advanceTimeBy(window + 1)
    runCurrent()
    rig.seeded.respond("9MX4TB", Respond.Context, "It means tonight, 22:00.")
    rig.repo.refresh()
    val back = rig.ask("9MX4TB")
    assertEquals(WaitingOn.Human, back.waitingOn)
    assertEquals("It means tonight, 22:00.", back.reply!!.body)
    rig.seeded.withdraw("DS5REF", "done in #212", "docs-sweep")
    rig.repo.refresh()
    assertTrue(rig.repo.state.value.snapshot!!.asks.none { it.id == "DS5REF" && it.waiting })
    val gone = rig.seeded.ask("DS5REF")
    assertEquals(AskStatus.Withdrawn, gone.status)
    assertEquals("done in #212", gone.decidedWith)
  }
}
