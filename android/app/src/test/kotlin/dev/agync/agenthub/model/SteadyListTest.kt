package dev.agync.agenthub.model

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.data.DecisionKind
import dev.agync.agenthub.data.HubState
import dev.agync.agenthub.data.NowSnapshot
import dev.agync.agenthub.data.QueuedDecision
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteadyListTest {
  private val now = Fixtures.now
  private val zone = ZoneOffset.UTC

  private fun ask(
    id: String, kind: AskKind = AskKind.Question, minutesAgo: Long = 10, deadline: Instant? = null, answers: List<String> = emptyList(),
    prose: String? = null, status: AskStatus = AskStatus.Waiting,
  ) = Ask(id, kind, "agent-$id", "Sentence $id", prose = prose, askedAt = now.minusSeconds(minutesAgo * 60), deadline = deadline, answers = answers, status = status)

  private fun quick(id: String, minutesAgo: Long = 10) = ask(id, answers = listOf("Yes (recommended)", "No"), minutesAgo = minutesAgo)

  private fun state(asks: List<Ask>, snoozes: Map<String, Instant> = emptyMap(), outbox: List<QueuedDecision> = emptyList()) =
    HubState(
      Fixtures.hub,
      snapshot = NowSnapshot(dev.agync.agenthub.model.HubInfo("home hub", "1.23.0", "LAN", emptyList(), null), now, asks, emptyList(), emptyList(), emptyList()),
      snoozes = snoozes, outbox = outbox,
    )

  private fun arrange(hold: SteadyHold?, asks: List<Ask>, sent: Map<String, Sent> = emptyMap(), snoozes: Map<String, Instant> = emptyMap(), outbox: List<QueuedDecision> = emptyList()) =
    SteadyList.arrange(hold, state(asks, snoozes, outbox), now, zone, sent)

  private fun ids(a: Arranged) = a.view.rows.map { it.ask.id }

  @Test fun `an ask due today comes first, then quick ones, then the ones that need reading`() {
    val dueLater = ask("due-late", kind = AskKind.Approval, deadline = now.plusSeconds(3 * 3600))
    val dueSoon = ask("due-soon", kind = AskKind.Approval, deadline = now.plusSeconds(1800))
    val reading = ask("reading", kind = AskKind.Approval)
    val fast = quick("fast")
    val a = arrange(null, listOf(reading, fast, dueLater, dueSoon))
    assertEquals(listOf("due-soon", "due-late", "fast", "reading"), ids(a))
    assertEquals(listOf(SteadyGroup.DueToday, SteadyGroup.DueToday, SteadyGroup.Quick, SteadyGroup.NeedsReading), a.view.rows.map { it.group })
  }

  @Test fun `a deadline on another day is not due today`() {
    assertEquals(SteadyGroup.NeedsReading, SteadyList.groupOf(ask("a", kind = AskKind.Approval, deadline = now.plus(Duration.ofDays(2))), now, zone))
  }

  @Test fun `quick means a pick and a short body`() {
    assertEquals(SteadyGroup.Quick, SteadyList.groupOf(quick("q"), now, zone))
    assertEquals(SteadyGroup.NeedsReading, SteadyList.groupOf(ask("no-pick", answers = listOf("Yes", "No")), now, zone))
    assertEquals(SteadyGroup.NeedsReading, SteadyList.groupOf(ask("long", answers = listOf("Yes (recommended)", "No"), prose = "x".repeat(SteadyList.QUICK_BODY + 1)), now, zone))
    assertEquals(SteadyGroup.NeedsReading, SteadyList.groupOf(ask("approval", kind = AskKind.Approval, answers = listOf("Yes (recommended)")), now, zone))
    assertEquals(SteadyGroup.NeedsReading, SteadyList.groupOf(ask("join", kind = AskKind.Joining), now, zone))
  }

  @Test fun `within a group the oldest ask comes first and the order is the same every time`() {
    val older = quick("older", 50)
    val newer = quick("newer", 5)
    assertEquals(listOf("older", "newer"), ids(arrange(null, listOf(newer, older))))
    assertEquals(listOf("older", "newer"), ids(arrange(null, listOf(older, newer))))
  }

  @Test fun `a later deadline does not move an ask ahead of older ones outside due today`() {
    val older = ask("older", kind = AskKind.Approval, minutesAgo = 90)
    val dueInDays = ask("later-deadline", kind = AskKind.Approval, minutesAgo = 5, deadline = now.plus(Duration.ofDays(3)))
    assertEquals(listOf("older", "later-deadline"), ids(arrange(null, listOf(dueInDays, older))))
  }

  @Test fun `a new ask waits under the line and the order does not move`() {
    val first = arrange(null, listOf(quick("a", 30), quick("b", 20)))
    val arrived = quick("c", 1)
    val next = arrange(first.hold, listOf(quick("a", 30), quick("b", 20), arrived))
    assertEquals(listOf("a", "b"), ids(next))
    assertEquals(listOf("c"), next.view.fresh.map { it.id })
  }

  @Test fun `an older ask that arrives late still waits under the line`() {
    val first = arrange(null, listOf(quick("a", 30)))
    val next = arrange(first.hold, listOf(quick("a", 30), quick("early", 90)))
    assertEquals(listOf("a"), ids(next))
    assertEquals(listOf("early"), next.view.fresh.map { it.id })
  }

  @Test fun `showing the new asks sorts them in and drops what was answered`() {
    val first = arrange(null, listOf(quick("a", 30), quick("b", 20)))
    val answered = listOf(quick("a", 30).copy(status = AskStatus.Answered), quick("b", 20), quick("c", 1))
    val held = arrange(first.hold, answered)
    assertEquals(listOf("a", "b"), ids(held))
    val shown = arrange(null, answered)
    assertEquals(listOf("b", "c"), ids(shown))
    assertTrue(shown.view.fresh.isEmpty())
  }

  @Test fun `an answered ask keeps its row, its place and what was sent`() {
    val asks = listOf(quick("a", 30), quick("b", 20), quick("c", 10))
    val first = arrange(null, asks)
    val sent = Sent("Yes", now)
    val next = arrange(first.hold, asks.filter { it.id != "b" }, sent = mapOf("b" to sent))
    assertEquals(listOf("a", "b", "c"), ids(next))
    assertEquals(RowState.Answered(sent), next.view.rows[1].state)
    assertEquals(RowState.Open, next.view.rows[0].state)
    assertEquals(1, next.view.answered)
    assertEquals(2, next.view.open)
  }

  @Test fun `an ask that closed without this phone is still a row, with nothing sent`() {
    val asks = listOf(quick("a", 30), quick("b", 20))
    val first = arrange(null, asks)
    val next = arrange(first.hold, listOf(asks[0]))
    assertEquals(RowState.Answered(null), next.view.rows[1].state)
  }

  @Test fun `an ask moved to later stays in its place and says so`() {
    val asks = listOf(quick("a", 30), quick("b", 20))
    val first = arrange(null, asks)
    val until = now.plusSeconds(3600)
    val later = arrange(first.hold, asks, snoozes = mapOf("a" to until))
    assertEquals(listOf("a", "b"), ids(later))
    assertEquals(RowState.Later(until), later.view.rows[0].state)
    assertEquals(RowState.Open, arrange(later.hold, asks).view.rows[0].state)
  }

  @Test fun `an answer waiting to send stays in its place`() {
    val asks = listOf(quick("a", 30), quick("b", 20))
    val first = arrange(null, asks)
    val q = QueuedDecision("a", "agent-a", "Sentence a", DecisionKind.Answer, "Yes", queuedAtEpochMilli = now.toEpochMilli())
    assertEquals(RowState.Queued, arrange(first.hold, asks, outbox = listOf(q)).view.rows[0].state)
  }

  @Test fun `a snoozed ask that was never on the list is not a row`() {
    val asks = listOf(quick("a", 30), quick("b", 20))
    val a = arrange(null, asks, snoozes = mapOf("a" to now.plusSeconds(60)))
    assertEquals(listOf("b"), ids(a))
  }

  @Test fun `with nothing fetched there is nothing to show and the hold is kept`() {
    val hold = arrange(null, listOf(quick("a"))).hold
    val none = SteadyList.arrange(hold, HubState(Fixtures.hub), now, zone, emptyMap())
    assertTrue(none.view.rows.isEmpty())
    assertEquals(hold, none.hold)
  }

  @Test fun `seven rows show before the rest are offered`() {
    val asks = (1..11).map { quick("q$it", 100L - it) }
    val v = arrange(null, asks).view
    assertEquals(7, v.visible(false).size)
    assertEquals(11, v.visible(true).size)
  }

  @Test fun `the lede counts what needs you and says the order holds`() {
    val v = arrange(null, listOf(quick("a"), quick("b"))).view
    assertEquals("2 need you. Order holds while you work.", text(SteadyList.lede(v)))
    assertEquals("1 needs you. Order holds while you work.", text(SteadyList.lede(arrange(null, listOf(quick("a"))).view)))
  }

  @Test fun `when only asks that need reading are left it says none is due and that you can stop`() {
    val asks = listOf(quick("a", 30), ask("r", kind = AskKind.Approval))
    val first = arrange(null, asks)
    val next = arrange(first.hold, listOf(asks[1]), sent = mapOf("a" to Sent("Yes", now)))
    assertEquals("1 needs you. None is due today. 1 answered. You can stop here.", text(SteadyList.lede(next.view)))
  }

  @Test fun `a quick ask still waiting means there is no stopping point yet`() {
    val asks = listOf(quick("a", 30), quick("b", 20))
    val first = arrange(null, asks)
    val next = arrange(first.hold, listOf(asks[1]), sent = mapOf("a" to Sent("Yes", now)))
    assertEquals("1 needs you. Order holds while you work.", text(SteadyList.lede(next.view)))
  }

  @Test fun `an empty list states the ordering rule`() {
    assertEquals(
      "Nothing needs you. Asks are listed by deadline, then by how quick they are. The order holds while you answer.",
      text(SteadyList.lede(arrange(null, emptyList()).view)),
    )
  }

  @Test fun `everything answered says you can stop, unless a new ask is waiting`() {
    val asks = listOf(quick("a", 30))
    val first = arrange(null, asks)
    val done = arrange(first.hold, emptyList(), sent = mapOf("a" to Sent("Yes", now)))
    assertEquals("Nothing needs you. 1 answered. You can stop here.", text(SteadyList.lede(done.view)))
    val withNew = arrange(first.hold, listOf(quick("n", 1)), sent = mapOf("a" to Sent("Yes", now)))
    assertEquals("Nothing is left on this list. 1 answered. New asks wait below.", text(SteadyList.lede(withNew.view)))
  }

  @Test fun `an arrival of the same ask data does not change the view`() {
    val asks = listOf(quick("a", 30), quick("b", 20))
    val first = arrange(null, asks)
    assertEquals(first.view, arrange(first.hold, asks).view)
    assertNull(arrange(null, asks).view.fresh.firstOrNull())
  }

  private fun text(spans: List<Span>) = spans.joinToString("") { it.text }
}

class LaterTimesTest {
  private val zone = ZoneOffset.UTC

  private fun ask(deadline: Instant? = null) = Ask("a", AskKind.Question, "agent", "Sentence", askedAt = Fixtures.now, deadline = deadline)

  private fun at(s: String) = Instant.parse(s)

  @Test fun `three times are offered and an hour is the default`() {
    val o = LaterTimes.options(ask(), at("2026-11-24T14:32:00Z"), zone)
    assertEquals(listOf("In 1 hour", "This evening", "Tomorrow morning"), o.map { it.label })
    assertEquals(listOf(at("2026-11-24T15:32:00Z"), at("2026-11-24T18:00:00Z"), at("2026-11-25T09:00:00Z")), o.map { it.until })
    assertEquals(listOf(true, false, false), o.map { it.default })
  }

  @Test fun `this evening is left out once it is less than an hour away`() {
    val o = LaterTimes.options(ask(), at("2026-11-24T17:30:00Z"), zone)
    assertEquals(listOf("In 1 hour", "Tomorrow morning"), o.map { it.label })
  }

  @Test fun `a time after the deadline is marked and is not the default`() {
    val o = LaterTimes.options(ask(at("2026-11-24T16:00:00Z")), at("2026-11-24T14:32:00Z"), zone)
    assertEquals(listOf(false, true, true), o.map { it.afterDeadline })
    assertEquals(listOf(true, false, false), o.map { it.default })
  }

  @Test fun `with every time past the deadline nothing is the default`() {
    val o = LaterTimes.options(ask(at("2026-11-24T15:00:00Z")), at("2026-11-24T14:32:00Z"), zone)
    assertTrue(o.all { it.afterDeadline })
    assertTrue(o.none { it.default })
  }
}

class AskWordsTest {
  private fun ask(prose: String? = null, onSilence: String? = null) =
    Ask("a", AskKind.Question, "claude", "Which branch?", prose = prose, askedAt = Fixtures.now, onSilence = onSilence)

  @Test fun `what happens if you do nothing comes first when the ask says`() {
    assertEquals("If you do nothing: declined at 18:00.", AskText.why(ask("Staging ran clean. Rolls out one node at a time.", "Declined at 18:00")))
  }

  @Test fun `otherwise the first sentence of the body is the why`() {
    assertEquals("Why you see this: Staging ran clean.", AskText.why(ask("Staging ran clean. Rolls out one node at a time.")))
  }

  @Test fun `with no body the why still names who waits`() {
    assertEquals("Why you see this: claude is waiting for you.", AskText.why(ask()))
    assertEquals("Why you see this: claude is waiting for you.", AskText.why(ask("  ")))
  }

  @Test fun `the context leaves out the sentence the why quoted`() {
    assertEquals("Rolls out one node at a time.", AskText.contextAfterWhy(ask("Staging ran clean. Rolls out one node at a time.")))
    assertEquals("Staging ran clean. Rolls out.", AskText.contextAfterWhy(ask("Staging ran clean. Rolls out.", "Declined at 18:00")))
    assertNull(AskText.contextAfterWhy(ask("Staging ran clean.")))
    assertNull(AskText.contextAfterWhy(ask()))
  }

  @Test fun `a body of more than a minute says how long it takes to read`() {
    assertNull(SteadyList.readTime(ask("A few words.")))
    assertNull(SteadyList.readTime(ask(List(200) { "word" }.joinToString(" "))))
    assertEquals("about 2 min read", SteadyList.readTime(ask(List(201) { "word" }.joinToString(" "))))
    assertNull(SteadyList.readTime(ask()))
  }
}
