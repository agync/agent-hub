package dev.agync.agenthub.model

import dev.agync.agenthub.data.DecisionKind
import dev.agync.agenthub.data.HeldDecision
import dev.agync.agenthub.data.QueuedDecision
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRunTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")

  private fun question(id: String, rec: Boolean = true, words: Int = 10) =
    Ask(id, AskKind.Question, "agent-$id", "Question $id?", prose = List(words) { "word" }.joinToString(" "), askedAt = now, answers = listOf(if (rec) "Yes (recommended)" else "Yes", "No"))

  private fun approval(id: String) = Ask(id, AskKind.Approval, "agent-$id", "Approve $id", askedAt = now)

  private fun joining(id: String) = Ask(id, AskKind.Joining, id, "$id wants to join the hub", askedAt = now)

  private fun row(ask: Ask, group: SteadyGroup, state: RowState = RowState.Open) = SteadyRow(ask, group, state)

  private val a = approval("A")
  private val q1 = question("Q1")
  private val q2 = question("Q2", rec = false, words = 600)
  private val q3 = question("Q3")

  private val view =
    SteadyView(
      listOf(
        row(a, SteadyGroup.DueToday), row(q1, SteadyGroup.Quick), row(q3, SteadyGroup.Quick), row(joining("J"), SteadyGroup.NeedsReading), row(q2, SteadyGroup.NeedsReading),
      ),
    )

  private val waiting = setOf("A", "Q1", "Q2", "Q3", "J")

  @Test fun `the offer takes the open questions and approvals in the list's order, and names the quick ones`() {
    val offer = FocusRun.offer(view)!!
    assertEquals(listOf("A", "Q1", "Q3", "Q2"), offer.all.map { it.id })
    assertEquals(listOf("Q1", "Q3"), offer.quick.map { it.id })
  }

  @Test fun `a run is at most five asks`() {
    val many = SteadyView((1..8).map { row(question("Q$it"), SteadyGroup.Quick) })
    val offer = FocusRun.offer(many)!!
    assertEquals(5, offer.all.size)
    assertEquals(8, offer.waiting)
  }

  @Test fun `answered, held and put off rows are not offered, and with nothing open there is no offer`() {
    val sent = Sent("Yes", now)
    val v = SteadyView(listOf(row(q1, SteadyGroup.Quick, RowState.Answered(sent)), row(q3, SteadyGroup.Quick, RowState.Holding(sent)), row(a, SteadyGroup.DueToday, RowState.Later(now))))
    assertNull(FocusRun.offer(v))
  }

  @Test fun `the estimate is in whole minutes from kind, answers and reading time`() {
    assertEquals(30, FocusRun.seconds(approval("X")))
    assertEquals(15 + 6 + 3, FocusRun.seconds(question("X", words = 10)))
    assertEquals(15 + 6 + 180, FocusRun.seconds(question("X", words = 600)))
    assertEquals(1, FocusRun.minutes(listOf(approval("X"))))
    assertEquals(5, FocusRun.minutes(listOf(a, q1, q3, q2)))
  }

  @Test fun `a run moves on after each answer and says where it is`() {
    var run = FocusRun.start(FocusRun.offer(view)!!, quick = false)
    assertEquals("1 of 4", run.position())
    assertEquals("A", run.asks[run.settle(waiting).index].id)
    run = run.answered("A", "Approved", waiting)
    assertEquals("Q1", run.asks[run.index].id)
    assertEquals("2 of 4", run.position())
    run = run.later("Q1", now.plusSeconds(3600), waiting)
    assertEquals("Q3", run.asks[run.index].id)
    run = run.answered("Q3", "Yes", waiting).answered("Q2", "No", waiting)
    assertTrue(run.done)
  }

  @Test fun `a quick run counts quick ones`() {
    val run = FocusRun.start(FocusRun.offer(view)!!, quick = true)
    assertEquals(listOf("Q1", "Q3"), run.asks.map { it.id })
    assertEquals("1 of 2 quick ones", run.position())
  }

  @Test fun `an ask answered elsewhere is passed over`() {
    val run = FocusRun.start(FocusRun.offer(view)!!, quick = false).answered("A", "Approved", waiting - "Q1")
    assertEquals("Q3", run.asks[run.index].id)
  }

  @Test fun `undo brings the ask back on screen with nothing recorded`() {
    val run = FocusRun.start(FocusRun.offer(view)!!, quick = false).answered("A", "Approved", waiting).answered("Q1", "Yes", waiting)
    val back = run.undo("Q1")
    assertEquals("Q1", back.asks[back.index].id)
    assertFalse("Q1" in back.outcomes)
    assertTrue("A" in back.outcomes)
  }

  @Test fun `undo on the last answer leaves the done screen for that ask`() {
    val run = FocusRun.start(FocusRun.offer(view)!!, quick = true).answered("Q1", "Yes", waiting).answered("Q3", "Yes", waiting)
    assertTrue(run.done)
    val back = run.undo("Q3")
    assertFalse(back.done)
    assertEquals("Q3", back.asks[back.index].id)
  }

  @Test fun `the done screen says you can stop, lists the answers and what is left, and offers to keep going`() {
    val run = FocusRun.start(FocusRun.offer(view)!!, quick = true).answered("Q1", "Yes", waiting).end()
    val after = view.copy(rows = view.rows.map { if (it.ask.id == "Q1") it.copy(state = RowState.Answered(Sent("Yes", now))) else it }, fresh = listOf(question("NEW")))
    val v = RunView.of(run, after, emptyMap(), waiting)
    val done = v.done!!
    assertEquals("1 done. You can stop here.", done.headline)
    assertEquals(listOf("Q1" to "Yes"), done.answered.map { it.first.id to it.second })
    assertEquals(listOf("A", "Q3", "J", "Q2"), done.left.map { it.id })
    assertEquals("1 left is due today.", done.dueLine)
    assertEquals("an ask that arrived during the run did not join it", 1, done.newAsks)
    assertEquals(listOf("A", "Q3", "Q2"), done.more!!.all.map { it.id })
  }

  @Test fun `ending at once still lands on the stop, not a warning`() {
    val v = RunView.of(FocusRun.start(FocusRun.offer(view)!!, quick = false).end(), view, emptyMap(), waiting)
    assertEquals("Nothing answered. You can stop here.", v.done!!.headline)
  }

  @Test fun `the undo bar names the last answer still held in the run`() {
    val run = FocusRun.start(FocusRun.offer(view)!!, quick = false).answered("A", "Approved", waiting)
    val held = mapOf("A" to HeldDecision(QueuedDecision("A", "agent-A", "Approve A", DecisionKind.Approve, queuedAtEpochMilli = 0), "Approved", 5_000))
    val v = RunView.of(run, view, held, waiting)
    assertEquals(UndoBar("A", "Sent to agent-A: Approved"), v.undo)
    assertEquals("Q1", v.current!!.id)
    assertNull(RunView.of(run, view, emptyMap(), waiting).undo)
  }
}
