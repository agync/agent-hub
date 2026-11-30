package dev.agync.agenthub.tendril

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.ThreadRole
import dev.agync.agenthub.model.WaitingOn
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the hub's nudge, waiting_on and withdraw fields read into the model. */
class NudgeJsonTest {
  private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

  @Test fun `an open ask says who it waits on, and a row from before nudges says nothing and cannot be nudged`() {
    val human = HubJson.ask(obj("""{"event_id":"E1","kind":"question","status":"action","summary":"x","waiting_on":"human"}"""), Fixtures.now)!!
    assertEquals(WaitingOn.Human, human.waitingOn)
    assertTrue(human.canNudge)
    assertNull(human.nudge)
    val old = HubJson.ask(obj("""{"event_id":"E1","kind":"question","status":"action","summary":"x"}"""), Fixtures.now)!!
    assertNull(old.waitingOn)
    assertFalse(old.canNudge)
  }

  @Test fun `a nudge with no reply puts the ask on the agent, and a reply hands it back with what the agent wrote`() {
    val asked = HubJson.ask(obj("""{"event_id":"E1","kind":"question","status":"action","summary":"x","waiting_on":"agent","nudge":{"event_id":"N1","ask":"context","note":"What does 95% mean?","at":"2026-11-24T14:02:00Z","actor":"human","delivered_at":"2026-11-24T14:03:00Z","reply":null}}"""), Fixtures.now)!!
    assertTrue(asked.waitingOnAgent)
    val n = asked.nudge!!
    assertEquals("N1", n.eventId)
    assertEquals(NudgeAsk.Context, n.ask)
    assertEquals("What does 95% mean?", n.note)
    assertEquals(Instant.parse("2026-11-24T14:03:00Z"), n.deliveredAt)
    assertNull(n.reply)
    val replied = HubJson.ask(obj("""{"event_id":"E1","kind":"question","status":"action","summary":"x","waiting_on":"human","nudge":{"event_id":"N1","ask":"relevance","note":null,"at":"2026-11-24T14:02:00Z","actor":"human","delivered_at":null,"reply":{"respond":"relevant","body":"Yes, still needed.","at":"2026-11-24T14:20:00Z","event_id":"R1"}}}"""), Fixtures.now)!!
    assertEquals(WaitingOn.Human, replied.waitingOn)
    val r = replied.reply!!
    assertEquals(Respond.Relevant, r.respond)
    assertEquals("Yes, still needed.", r.body)
    assertEquals("R1", r.eventId)
    assertEquals(Instant.parse("2026-11-24T14:20:00Z"), r.at)
  }

  @Test fun `an ask the agent withdrew reads as withdrawn, with who and why, for a question and an approval alike`() {
    val q = HubJson.ask(obj("""{"event_id":"E1","kind":"question","status":"resolved","summary":"x","answer":{"body":null,"actor":"bench-bot","event_id":"A1","answered_at":"2026-11-24T14:20:00Z","withdrawn":true,"reason":"done in #212"}}"""), Fixtures.now)!!
    assertEquals(AskStatus.Withdrawn, q.status)
    assertEquals("done in #212", q.decidedWith)
    assertEquals("bench-bot", q.decidedBy)
    assertNull(q.waitingOn)
    val a = HubJson.ask(obj("""{"event_id":"E2","kind":"approval","status":"resolved","summary":"x","answer":{"body":null,"actor":"bench-bot","event_id":"A2","answered_at":"2026-11-24T14:20:00Z","withdrawn":true,"reason":"no longer needed"}}"""), Fixtures.now)!!
    assertEquals(AskStatus.Withdrawn, a.status)
  }

  @Test fun `the thread reads the nudge and the reply with their words`() {
    val t = HubJson.thread(
      obj(
        """{"event_id":"E01","entries":[
        {"event_id":"E01","kind":"question","role":"ask","ask_id":"E01","summary":"Pricing profiles","actor":"agent","status":"action","created_at":"2026-11-24T13:40:00Z"},
        {"event_id":"E02","kind":"nudge","role":"nudge","ask_id":"E01","summary":"more context wanted","body":"What does 95% mean?","payload":{"ask":"context","note":"What does 95% mean?"},"actor":"human","author":{"kind":"human"},"delivered_at":"2026-11-24T14:03:00Z","created_at":"2026-11-24T14:02:00Z"},
        {"event_id":"E03","kind":"signal","role":"reply","ask_id":"E01","summary":"context added","body":"95% is the share under quota.","respond":"context","actor":"agent","author":{"kind":"participant","agent":"claude","session":{"id":"s1","name":"claude-docs"}},"created_at":"2026-11-24T14:20:00Z"},
        {"event_id":"E04","kind":"answer","role":"answer","ask_id":"E01","summary":"withdrawn","payload":{"withdrawn":true,"reason":"done in #212"},"actor":"agent","author":{"kind":"participant","agent":"claude","session":{"id":"s1","name":"claude-docs"}},"created_at":"2026-11-24T14:30:00Z"}]}""",
      ),
      Fixtures.now,
    )
    val nudge = t.entries[1]
    assertEquals(ThreadRole.Nudge, nudge.role)
    assertEquals(NudgeAsk.Context, nudge.nudgeAsk)
    assertEquals("What does 95% mean?", nudge.text)
    assertTrue(nudge.byYou)
    assertEquals(Instant.parse("2026-11-24T14:03:00Z"), nudge.deliveredAt)
    val reply = t.entries[2]
    assertEquals(ThreadRole.Reply, reply.role)
    assertEquals(Respond.Context, reply.respond)
    assertEquals("95% is the share under quota.", reply.text)
    assertEquals("claude-docs", reply.who)
    val withdraw = t.entries[3]
    assertEquals("a withdraw is the agent's answer, with its reason", "Withdrawn: done in #212", withdraw.text)
    assertFalse(withdraw.byYou)
  }
}
