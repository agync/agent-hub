package dev.agync.agenthub.model

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.data.DecisionKind
import dev.agync.agenthub.data.HeldDecision
import dev.agync.agenthub.data.HubState
import dev.agync.agenthub.data.NowSnapshot
import dev.agync.agenthub.data.QueuedDecision
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a nudge does to the model: who an ask waits on, where Now puts it, how a run moves past it, and the words. */
class NudgesTest {
  private val now = Fixtures.now
  private val fmt = Fixtures.fmt()
  private fun at(hhmm: String) = Instant.parse("2026-11-24T$hhmm:00Z")

  private fun nudge(ask: NudgeAsk = NudgeAsk.Context, reply: NudgeReply? = null, delivered: Instant? = at("14:03")) = Nudge("N1", ask, "What does 95% mean here?", at("14:02"), deliveredAt = delivered, reply = reply)

  private fun question(id: String = "Q1", waitingOn: WaitingOn? = WaitingOn.Human, nudge: Nudge? = null, kind: AskKind = AskKind.Question, status: AskStatus = AskStatus.Waiting) =
    Ask(id, kind, "claude-docs", "Pricing profiles 015: use balance fallback?", prose = "Go's API answers 429 once the quota is spent. The bench finished 95% of calls.", askedAt = at("13:40"), answers = listOf("Blocking mode only (recommended)", "Add an on_limit setting"), status = status, waitingOn = waitingOn, nudge = nudge)

  private fun state(vararg asks: Ask, held: Map<String, HeldDecision> = emptyMap(), sent: Map<String, Sent> = emptyMap()) =
    HubState(Fixtures.hub, snapshot = NowSnapshot(HubInfo("home hub", "1.25.0", "LAN", emptyList(), null), now, asks.toList(), emptyList(), emptyList(), emptyList()), held = held, sent = sent)

  @Test fun `an ask can be nudged only while it waits on you and the hub says so`() {
    assertTrue(question().canNudge)
    assertTrue(question(kind = AskKind.Approval).canNudge)
    assertFalse("a hub from before nudges does not say who waits", question(waitingOn = null).canNudge)
    assertFalse("a second nudge is refused while one has no reply", question(waitingOn = WaitingOn.Agent, nudge = nudge()).canNudge)
    assertFalse(question(kind = AskKind.Joining).canNudge)
    assertFalse(question(kind = AskKind.Idea).canNudge)
    assertFalse(question(status = AskStatus.Answered).canNudge)
  }

  @Test fun `an ask waits on the agent only while open, and its reply shows only once it is back on you`() {
    val reply = NudgeReply(Respond.Context, "95% is the share of calls under quota.", at("14:20"), "R1")
    assertTrue(question(waitingOn = WaitingOn.Agent, nudge = nudge()).waitingOnAgent)
    assertNull(question(waitingOn = WaitingOn.Agent, nudge = nudge(reply = reply)).reply)
    assertEquals(reply, question(nudge = nudge(reply = reply)).reply)
    assertNull(question(waitingOn = null).reply)
  }

  @Test fun `Now puts an ask waiting on the agent under Can wait, and brings it back to Needs you when the agent replies`() {
    val asked = question("Q1", WaitingOn.Agent, nudge())
    val other = question("Q2")
    val m = NowBuilder.build(state(asked, other), now, fmt)
    assertEquals(listOf("Q2"), m.needsYou.map { it.id })
    assertEquals(listOf("Q1"), m.canWait.map { it.id })
    assertEquals(1, m.badge)
    val replied = asked.copy(waitingOn = WaitingOn.Human, nudge = nudge(reply = NudgeReply(Respond.Relevant, null, at("14:20"), "R1")))
    val back = NowBuilder.build(state(replied, other), now, fmt)
    assertEquals(setOf("Q1", "Q2"), back.needsYou.map { it.id }.toSet())
    assertTrue(back.canWait.isEmpty())
  }

  @Test fun `a nudge held on the phone leaves Needs you, and shows as asked on its row`() {
    val ask = question()
    val h = HeldDecision(QueuedDecision(ask.id, ask.agent, ask.sentence, DecisionKind.NudgeContext, "why", queuedAtEpochMilli = now.toEpochMilli()), "Asked for more", now.plusSeconds(5).toEpochMilli())
    val s = state(ask, held = mapOf(ask.id to h), sent = mapOf(ask.id to Sent("Asked for more", now, nudge = true)))
    assertTrue(NowBuilder.build(s, now, fmt).needsYou.isEmpty())
    val row = SteadyList.arrange(SteadyHold(listOf(Held(ask, SteadyGroup.Quick))), s, now, ZoneOffset.UTC, s.sent).view.rows.single()
    assertTrue(row.state is RowState.Holding)
    assertTrue((row.state as RowState.Holding).sent.nudge)
  }

  @Test fun `a row held by the list keeps its place as asked, and is open again once the agent replies, until Show`() {
    val ask = question()
    val hold = SteadyHold(listOf(Held(ask, SteadyGroup.Quick)))
    val asked = ask.copy(waitingOn = WaitingOn.Agent, nudge = nudge())
    val state = SteadyList.arrange(hold, state(asked), now, ZoneOffset.UTC, emptyMap()).view.rows.single().state
    assertEquals(RowState.Asked(nudge()), state)
    val replied = ask.copy(nudge = nudge(reply = NudgeReply(Respond.Context, "more", at("14:20"), "R1")))
    assertEquals(RowState.Open, SteadyList.arrange(hold, state(replied), now, ZoneOffset.UTC, emptyMap()).view.rows.single().state)
    val fresh = SteadyList.arrange(null, state(asked), now, ZoneOffset.UTC, emptyMap())
    assertTrue("a new order leaves an ask waiting on the agent to Can wait", fresh.view.rows.isEmpty() && fresh.view.fresh.isEmpty())
  }

  @Test fun `a nudge in flight is not counted as an answer`() {
    val ask = question()
    val sent = mapOf(ask.id to Sent("Asked for more", now, nudge = true))
    val view = SteadyList.arrange(SteadyHold(listOf(Held(ask, SteadyGroup.Quick))), state(ask, sent = sent), now, ZoneOffset.UTC, sent).view
    assertEquals(0, view.answered)
    assertEquals("Asked for more", ((view.rows.single().state) as RowState.Answered).sent!!.label)
  }

  @Test fun `a run moves past a nudged ask like Later, and Undo brings it back`() {
    val a = question("A")
    val b = question("B")
    val waiting = setOf("A", "B")
    val run = FocusRun(listOf(a, b), quick = false).asked("A", NudgeAsk.Relevance, waiting - "A")
    assertEquals(1, run.index)
    assertEquals(RunOutcome.Asked(NudgeAsk.Relevance), run.outcomes["A"])
    val back = run.undo("A")
    assertEquals(0, back.index)
    assertTrue(back.outcomes.isEmpty())
  }

  private fun held(ask: Ask, kind: DecisionKind, note: String? = null) =
    HeldDecision(QueuedDecision(ask.id, ask.agent, ask.sentence, kind, note, queuedAtEpochMilli = now.toEpochMilli()), NudgeWords.label(if (kind == DecisionKind.NudgeContext) NudgeAsk.Context else NudgeAsk.Relevance), now.plusSeconds(5).toEpochMilli())

  @Test fun `the bar above the dock names the agent and what it was asked, with the ask clipped`() {
    val a = question("A")
    val run = FocusRun(listOf(a, question("B")), quick = false).asked("A", NudgeAsk.Context, setOf("B"))
    val h = mapOf("A" to held(a, DecisionKind.NudgeContext))
    val view = RunView.of(run, SteadyView(), h, setOf("B"))
    assertEquals("Asked claude-docs for more on “Pricing profiles 015: use balance…”", view.undo!!.message)
    assertEquals("Undo", view.undo.actionLabel)
    val rel = RunView.of(FocusRun(listOf(a, question("B")), quick = false).asked("A", NudgeAsk.Relevance, setOf("B")), SteadyView(), mapOf("A" to held(a, DecisionKind.NudgeRelevance)), setOf("B"))
    assertEquals("Asked claude-docs if “Pricing profiles 015: use balance…” still matters", rel.undo!!.message)
  }

  @Test fun `the done screen lists what was asked, with where each stands and a withdraw's reason`() {
    val waiting = question("A")
    val replied = question("B", nudge = nudge(reply = NudgeReply(Respond.Context, "95% is the share under quota.", at("14:20"), "R1")))
    val withdrawn = question("C", status = AskStatus.Withdrawn, waitingOn = null).copy(decidedBy = "bench-bot", decidedWith = "done in #212", decidedAt = at("14:20"))
    val answered = question("D", status = AskStatus.Answered, waitingOn = null)
    val run = FocusRun(listOf(waiting, replied, withdrawn, answered, question("E")), quick = false)
      .asked("A", NudgeAsk.Context, emptySet()).asked("B", NudgeAsk.Relevance, emptySet()).asked("C", NudgeAsk.Relevance, emptySet()).asked("D", NudgeAsk.Context, emptySet()).end()
    val latest = mapOf("A" to waiting.copy(waitingOn = WaitingOn.Agent, nudge = nudge()), "B" to replied, "C" to withdrawn, "D" to answered)
    val done = RunView.of(run, SteadyView(), emptyMap(), emptySet(), latest = latest).done!!
    assertEquals(
      listOf(
        "asked for more · waits on Now when it replies",
        "claude-docs added context · back in Needs you",
        "Withdrawn by bench-bot: done in #212",
        "answered, no longer waits",
      ),
      done.asked.map { it.line },
    )
    assertEquals(listOf("A", "B", "C", "D"), done.asked.map { it.ask.id })
  }

  @Test fun `with nothing in the run to read, an ask that is not in the latest snapshot still reads as asked`() {
    val a = question("A")
    val run = FocusRun(listOf(a), quick = false).asked("A", NudgeAsk.Relevance, emptySet()).end()
    val done = RunView.of(run, SteadyView(), emptyMap(), emptySet()).done!!
    assertEquals("asked if it still matters · waits on Now when it replies", done.asked.single().line)
  }

  @Test fun `the words say what was asked in the past tense, and why the hub said no, plainly`() {
    assertEquals("Asked for more", NudgeWords.label(NudgeAsk.Context))
    assertEquals("Asked if it still matters", NudgeWords.label(NudgeAsk.Relevance))
    assertEquals("asked for more 14:02 · given 14:03", NudgeWords.asked(nudge(), fmt))
    assertEquals("asked if still relevant 14:02", NudgeWords.asked(nudge(NudgeAsk.Relevance, delivered = null), fmt))
    assertEquals("Updated 14:20", NudgeWords.updated(NudgeReply(Respond.Context, "x", at("14:20"), "R"), fmt))
    assertEquals("Still relevant 14:20", NudgeWords.updated(NudgeReply(Respond.Relevant, null, at("14:20"), "R"), fmt))
    assertEquals("That ask was answered first, so claude was not asked.", NudgeWords.refused(409, "question Q1 is already resolved; nothing waits on a nudge", "claude"))
    assertEquals("You already asked claude. It has not replied yet.", NudgeWords.refused(409, "question Q1 already has a nudge with no reply yet", "claude"))
    assertEquals("That session was pruned, so nothing would read it.", NudgeWords.refused(409, "the session Q1 was asked in was pruned; nothing would read this", "claude"))
    assertEquals("That ask reached its deadline and is closing, so claude was not asked.", NudgeWords.refused(409, "approval Q1 reached its deadline and is closing", "claude"))
    assertEquals("The hub no longer holds that ask.", NudgeWords.refused(404, null, "claude"))
  }

  @Test fun `the thread draws the nudge with an arrow and the agent's reply with its respond and body, and a queued nudge last`() {
    val entries =
      listOf(
        ThreadEntry("E01", ThreadRole.Ask, "E01", "claude-docs", false, "Pricing profiles 015", at("13:40")),
        ThreadEntry("E02", ThreadRole.Nudge, "E01", "You", true, "What does 95% mean here?", at("14:02"), at("14:03"), nudgeAsk = NudgeAsk.Context),
        ThreadEntry("E03", ThreadRole.Reply, "E01", "claude-docs", false, "95% is the share of calls under quota.", at("14:20"), respond = Respond.Context),
        ThreadEntry("E04", ThreadRole.Nudge, "E01", "You", true, "", at("14:25"), null, nudgeAsk = NudgeAsk.Relevance),
        ThreadEntry("E05", ThreadRole.Reply, "E01", "claude-docs", false, "", at("14:26"), respond = Respond.Relevant),
      )
    val rows = ThreadRows.of("E01", AskThread("E01", entries), emptyList(), fmt, null, listOf(PendingNudge("k1", NudgeAsk.Context, "later", at("14:30"))))
    assertEquals(listOf("→", "·", "→", "·", "→"), rows.map { it.mark })
    assertEquals("asked for more: What does 95% mean here?", rows[0].text)
    assertEquals("Delivered 14:03, given to the agent", rows[0].status)
    assertEquals("added context: 95% is the share of calls under quota.", rows[1].text)
    assertEquals("asked if it still matters", rows[2].text)
    assertEquals("Sent, not yet given to the agent", rows[2].status)
    assertEquals("says it still matters", rows[3].text)
    assertEquals("k1", rows[4].pendingKey)
    assertEquals("Waiting to send, this phone sends it when the hub is back", rows[4].status)
    val refused = ThreadRows.of("E01", AskThread("E01", entries), emptyList(), fmt, null, listOf(PendingNudge("k1", NudgeAsk.Context, null, at("14:30"), "That session was pruned, so nothing would read it.")))
    assertEquals("Not sent: That session was pruned, so nothing would read it.", refused.last().status)
  }
}
