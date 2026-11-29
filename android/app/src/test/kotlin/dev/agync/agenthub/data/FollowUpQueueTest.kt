package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.Ask
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A follow-up goes at once when the hub can be reached, waits on the phone under its key when not, and is never sent twice. */
class FollowUpQueueTest {
  private fun answered(rig: Fixtures.Rig): Ask = runBlockingAsk(rig, "RL14")

  private fun runBlockingAsk(rig: Fixtures.Rig, id: String): Ask = kotlinx.coroutines.runBlocking { rig.seeded.ask(id) }

  @Test fun `a follow-up reaches the hub with its text and key`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    assertEquals(SendResult.Sent, rig.repo.followUp(answered(rig), "  also bind to localhost  ", "k1"))
    assertEquals(listOf(Triple("RL14", "also bind to localhost", "k1")), rig.seeded.followUpsPosted)
    assertTrue(rig.repo.state.value.followUps.isEmpty())
  }

  @Test fun `offline it waits on the phone under its key, and goes once when the hub is back`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    val ask = answered(rig)
    rig.seeded.reachable = false
    assertEquals(SendResult.Queued, rig.repo.followUp(ask, "also bind to localhost", "k1"))
    assertEquals(listOf("k1"), rig.repo.state.value.followUps.map { it.key })
    assertEquals(listOf("also bind to localhost"), rig.repo.pendingFollowUps("RL14").map { it.body })
    assertTrue(rig.seeded.followUpsPosted.isEmpty())
    assertTrue("what waits is kept on the phone", rig.store.get("followups.seeded-hub")!!.contains("k1"))
    rig.seeded.reachable = true
    rig.repo.refresh()
    rig.repo.refresh()
    assertEquals(listOf(Triple("RL14", "also bind to localhost", "k1")), rig.seeded.followUpsPosted)
    assertTrue(rig.repo.state.value.followUps.isEmpty())
  }

  @Test fun `a queued follow-up survives the app being closed`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    val ask = answered(rig)
    rig.seeded.reachable = false
    rig.repo.followUp(ask, "later", "k1")
    val again = HubRepository(Fixtures.hub, rig.seeded, rig.store, rig.clock)
    assertEquals(listOf("later"), again.state.value.followUps.map { it.body })
  }

  @Test fun `several follow-ups for one ask all wait, in the order they were written`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    val ask = answered(rig)
    rig.seeded.reachable = false
    rig.repo.followUp(ask, "first", "k1")
    rig.repo.followUp(ask, "second", "k2")
    assertEquals(listOf("first", "second"), rig.repo.pendingFollowUps("RL14").map { it.body })
    rig.seeded.reachable = true
    rig.repo.refresh()
    assertEquals(listOf("first", "second"), rig.seeded.followUpsPosted.map { it.second })
  }

  @Test fun `the same key sent twice is one follow-up on the hub`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    rig.repo.followUp(answered(rig), "once", "k1")
    rig.repo.followUp(answered(rig), "once", "k1")
    assertEquals(1, runBlockingAsk(rig, "RL14").followUps.count { it.body == "once" })
  }

  @Test fun `the hub turning one down is told, not queued, and a queued one it later refuses keeps its text with the reason`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    rig.seeded.prunedAsks += "RL14"
    val r = rig.repo.followUp(answered(rig), "too late", "k1")
    assertEquals(SendResult.Rejected(409, "the session was pruned. Nothing would read this."), r)
    assertTrue(rig.repo.state.value.followUps.isEmpty())
    rig.seeded.prunedAsks.clear()
    val ask = answered(rig)
    rig.seeded.reachable = false
    rig.repo.followUp(ask, "queued then refused", "k2")
    rig.seeded.prunedAsks += "RL14"
    rig.seeded.reachable = true
    rig.repo.refresh()
    val kept = rig.repo.state.value.followUps.single()
    assertEquals("the session was pruned. Nothing would read this.", kept.refusal)
    rig.repo.refresh()
    assertTrue("a refused one is not tried again", rig.seeded.followUpsPosted.isEmpty())
    rig.repo.dropFollowUp("k2")
    assertTrue(rig.repo.state.value.followUps.isEmpty())
  }

  @Test fun `an empty follow-up is not sent`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    assertEquals(SendResult.Failed, rig.repo.followUp(answered(rig), "   ", "k1"))
    assertTrue(rig.seeded.followUpsPosted.isEmpty())
  }

  @Test fun `an open ask cannot be followed up, since it is answered instead`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    val open = runBlockingAsk(rig, "9MX4TB")
    assertEquals(SendResult.Rejected(409, "the ask is open: answer it instead"), rig.repo.followUp(open, "hm", "k1"))
  }

  /** A hub that takes the follow-up and then loses the answer: the send timed out after it landed. */
  private class Lossy(private val inner: HubClient) : HubClient by inner {
    var lose = true

    override suspend fun followUp(askId: String, body: String, idempotencyKey: String) {
      inner.followUp(askId, body, idempotencyKey)
      if (lose) { lose = false; throw HubException.Unreachable("timed out after it landed") }
    }
  }

  @Test fun `a send that landed but never answered is queued, and its retry under the same key adds nothing`() = runTest {
    val rig = Fixtures.rig()
    val lossy = Lossy(rig.seeded)
    val repo = HubRepository(Fixtures.hub, lossy, rig.store, rig.clock)
    repo.refresh()
    val ask = answered(rig)
    assertEquals(SendResult.Queued, repo.followUp(ask, "once only", "k1"))
    repo.refresh()
    assertTrue(repo.state.value.followUps.isEmpty())
    assertEquals(1, runBlockingAsk(rig, "RL14").followUps.count { it.body == "once only" })
  }

  @Test fun `a queued follow-up that is cancelled does not go when the hub is back`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    val ask = answered(rig)
    rig.seeded.reachable = false
    rig.repo.followUp(ask, "changed my mind", "k1")
    rig.repo.dropFollowUp("k1")
    rig.seeded.reachable = true
    rig.repo.refresh()
    assertTrue(rig.seeded.followUpsPosted.isEmpty())
  }
}
