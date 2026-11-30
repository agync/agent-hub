package dev.agync.agenthub.alerts

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.data.DevicePrefs
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskText
import dev.agync.agenthub.model.FeedEvent
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Respond
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An agent's reply to a nudge arrives as a fresh ask notice, once per reply; a withdraw is quiet. */
class NudgeAlertTest {
  private class Poster : AlertPoster {
    val posted = mutableListOf<Ask>()
    val cancelled = mutableListOf<String>()

    override fun post(hubId: String, hubName: String, ask: Ask, groupKey: String?) { posted += ask }

    override fun cancel(hubId: String, askId: String) { cancelled += askId }

    override fun summary(hubId: String, hubName: String, summary: AskSummary) = true

    override fun cancelSummary(hubId: String) = Unit

    override fun postFinished(hubId: String, hubName: String, event: FeedEvent) = Unit

    override fun connection(hubName: String, status: String) = true
  }

  private fun engine(rig: Fixtures.Rig, poster: Poster) = AlertEngine(rig.repo, poster, { DevicePrefs() }, rig.clock)

  @Test fun `an ask the person nudged leaves the shade while it waits on the agent`() = runTest {
    val rig = Fixtures.rig()
    val poster = Poster()
    val e = engine(rig, poster)
    e.onTick()
    rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "why", "k1")
    e.onTick()
    assertEquals(listOf("9MX4TB"), poster.cancelled)
    e.onTick()
    assertEquals("nothing is posted for an ask that waits on the agent", 4, poster.posted.size)
  }

  @Test fun `the agent's reply posts the ask again once, as a fresh notice, and the same reply is not told twice`() = runTest {
    val rig = Fixtures.rig()
    val poster = Poster()
    val e = engine(rig, poster)
    e.onTick()
    rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "why", "k1")
    e.onTick()
    rig.seeded.respond("9MX4TB", Respond.Context, "It means tonight, 22:00.")
    e.onTick()
    val again = poster.posted.filter { it.id == "9MX4TB" }
    assertEquals(2, again.size)
    assertEquals("It means tonight, 22:00.", again.last().reply!!.body)
    e.onTick()
    e.onTick()
    assertEquals("the same reply is one notice", 2, poster.posted.count { it.id == "9MX4TB" })
  }

  @Test fun `a second reply is a second notice, and the dedupe is by ask and reply together`() = runTest {
    val rig = Fixtures.rig()
    val poster = Poster()
    val e = engine(rig, poster)
    e.onTick()
    for ((i, r) in listOf(Respond.Relevant, Respond.Context).withIndex()) {
      rig.seeded.nudge("9MX4TB", if (r == Respond.Relevant) NudgeAsk.Relevance else NudgeAsk.Context, null, "k$i")
      e.onTick()
      rig.seeded.respond("9MX4TB", r, "reply $i")
      e.onTick()
    }
    assertEquals(listOf("reply 0", "reply 1"), poster.posted.filter { it.id == "9MX4TB" }.mapNotNull { it.reply?.body })
    assertEquals("the other asks were posted once", 1, poster.posted.count { it.id == "7HQ2KD" })
  }

  @Test fun `a withdraw is quiet, the notice goes and nothing is posted`() = runTest {
    val rig = Fixtures.rig()
    val poster = Poster()
    val e = engine(rig, poster)
    e.onTick()
    rig.seeded.withdraw("9MX4TB", "answered elsewhere", "nightly")
    e.onTick()
    assertEquals(listOf("9MX4TB"), poster.cancelled)
    assertEquals(1, poster.posted.count { it.id == "9MX4TB" })
  }

  @Test fun `a reply that arrives between two ticks replaces the notice, so it alerts, and a re-post of the same reply stays silent`() = runTest {
    val rig = Fixtures.rig()
    val poster = Poster()
    val e = engine(rig, poster)
    e.onTick()
    rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "why", "k1")
    rig.seeded.respond("9MX4TB", Respond.Context, "Tonight, 22:00.")
    e.onTick()
    assertEquals("the old notice goes first, so the new one alerts", listOf("9MX4TB"), poster.cancelled)
    assertEquals(2, poster.posted.count { it.id == "9MX4TB" })
    e.repostAll()
    assertEquals("a re-post cancels nothing", listOf("9MX4TB"), poster.cancelled)
  }

  @Test fun `the notice is titled Updated or Still relevant with the ask, and the lock screen says nothing of it`() = runTest {
    val rig = Fixtures.rig()
    rig.repo.refresh()
    rig.seeded.nudge("9MX4TB", NudgeAsk.Context, "why", "k1")
    rig.seeded.respond("9MX4TB", Respond.Context, "It means tonight, 22:00.")
    rig.repo.refresh()
    val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }
    assertEquals("Updated: Upgrade k3s to 1.31 tonight?", AskText.notificationTitle(ask))
    assertEquals("nightly: It means tonight, 22:00.", AskText.notificationBody(ask))
    assertEquals("An agent asks a question", AskText.lockTitle(ask.kind))
    val relevant = ask.copy(nudge = ask.nudge!!.copy(reply = ask.reply!!.copy(respond = Respond.Relevant, body = null)))
    assertEquals("Still relevant: Upgrade k3s to 1.31 tonight?", AskText.notificationTitle(relevant))
    assertEquals("nightly says it still matters.", AskText.notificationBody(relevant))
    assertTrue(AskText.notificationTitle(ask.copy(nudge = null)).startsWith("nightly asks"))
  }
}
