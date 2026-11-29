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

/** A pile inside a focus run: when it is offered, how a run moves on after one, and what undo and the done screen say. */
class PileRunTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")
  private val publish = listOf("Publish (recommended)", "Hold")

  private fun docs(id: String, at: Long) = Ask(id, AskKind.Question, "docs-writer", "Publish $id?", project = "docs-site", askedAt = now.plusSeconds(at), answers = publish, receipts = Receipts(session = "s1"))

  private fun single(id: String) = Ask(id, AskKind.Question, "other-$id", "Which $id?", project = "docs-site", askedAt = now, answers = listOf("Yes", "No"))

  private fun approval(id: String) = Ask(id, AskKind.Approval, "deployer", "Deploy $id", askedAt = now)

  private val d1 = docs("D1", 1)
  private val d2 = docs("D2", 2)
  private val d3 = docs("D3", 3)
  private val s1 = single("S1")
  private val ap = approval("AP")
  private val waiting = setOf("D1", "D2", "D3", "S1", "AP")

  private fun run(vararg asks: Ask) = FocusRun(asks.toList(), quick = false)

  private fun view(run: FocusRun, held: Map<String, HeldDecision> = emptyMap(), waiting: Set<String> = this.waiting) =
    RunView.of(run, SteadyView(), held, waiting, now)

  private fun held(ask: Ask, label: String, group: String?) =
    HeldDecision(QueuedDecision(ask.id, ask.agent, ask.sentence, DecisionKind.Answer, label, queuedAtEpochMilli = 0), label, 5_000, group)

  @Test fun `the pile is offered on a question that shares its answers with later ones in the run`() {
    val v = view(run(d1, s1, d2, d3))
    assertEquals(listOf("D1", "D2", "D3"), v.pile!!.asks.map { it.id })
  }

  @Test fun `no pile is offered on an approval, or on a question alone`() {
    assertNull(view(run(ap, d1, d2)).pile)
    assertNull(view(run(s1, d1, d2)).pile)
    assertNull(view(run(d1, s1)).pile)
  }

  @Test fun `an ask the run has already moved past or no longer waits is not in the pile`() {
    val skipped = run(d1, d2, d3).skip("D1", waiting)
    assertEquals(listOf("D2", "D3"), view(skipped).pile!!.asks.map { it.id })
    assertNull("one left is no pile", view(run(d1, d2, d3), waiting = waiting - "D2" - "D3").pile)
  }

  @Test fun `answering a pile marks every ask answered and the run lands on the next ask, none skipped`() {
    val r = run(d1, s1, d2, d3).answeredTogether(listOf("D1", "D2", "D3"), "Publish", waiting - "D1" - "D2" - "D3")
    assertEquals("S1", r.asks[r.index].id)
    assertFalse(r.done)
    assertEquals(setOf("D1", "D2", "D3"), r.outcomes.keys)
    assertEquals(RunOutcome.Answered("Publish"), r.outcomes["D2"])
  }

  @Test fun `a pile that was the whole run ends it`() {
    val r = run(d1, d2).answeredTogether(listOf("D1", "D2"), "Publish", emptySet())
    assertTrue(r.done)
  }

  @Test fun `undo on any answer of a pile takes the whole pile back, on the first ask`() {
    val r = run(d1, s1, d2, d3).answeredTogether(listOf("D1", "D2", "D3"), "Publish", setOf("S1")).answered("S1", "Yes", emptySet())
    val back = r.undo(listOf("D3", "D1", "D2"))
    assertTrue(back.outcomes.keys == setOf("S1"))
    assertEquals("D1", back.asks[back.index].id)
    assertFalse(back.done)
  }

  @Test fun `the done screen counts decisions as well as asks`() {
    val r = run(d1, d2, d3, s1).answeredTogether(listOf("D1", "D2", "D3"), "Publish", setOf("S1")).answered("S1", "Yes", emptySet())
    val done = view(r, waiting = emptySet()).done!!
    assertEquals(4, done.answered.size)
    assertEquals(2, done.decisions)
    assertEquals("4 done in 2 decisions. You can stop here.", done.headline)
  }

  @Test fun `with no pile the headline is as it was`() {
    val done = view(run(s1).answered("S1", "Yes", emptySet()), waiting = emptySet()).done!!
    assertEquals(1, done.decisions)
    assertEquals("1 done. You can stop here.", done.headline)
  }

  @Test fun `an answer the hub did not take is dropped from the count`() {
    val r = run(d1, d2).answeredTogether(listOf("D1", "D2"), "Publish", emptySet()).forget("D2")
    val done = view(r, waiting = emptySet()).done!!
    assertEquals(1, done.answered.size)
    assertEquals(1, done.decisions)
  }

  @Test fun `the undo bar says how many answers a held pile holds and offers to undo them all`() {
    val r = run(d1, d2, d3).answeredTogether(listOf("D1", "D2", "D3"), "Publish", emptySet())
    val held = listOf(d1, d2, d3).associate { it.id to held(it, "Publish", "g1") }
    val bar = view(r, held, emptySet()).undo!!
    assertEquals("Sent to docs-writer: 3 answers, Publish", bar.message)
    assertEquals(3, bar.count)
    assertEquals("Undo all", bar.actionLabel)
  }

  @Test fun `a single held answer keeps the bar it had`() {
    val r = run(s1, d1).answered("S1", "Yes", setOf("D1"))
    val bar = view(r, mapOf("S1" to held(s1, "Yes", null)), setOf("D1")).undo!!
    assertEquals(UndoBar("S1", "Sent to other-S1: Yes"), bar)
    assertEquals("Undo", bar.actionLabel)
  }
}
