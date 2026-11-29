package dev.agync.agenthub.model

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When two or more asks can be answered together, and when they never can. */
class PilesTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")
  private val publish = listOf("Publish (recommended)", "Hold", "Later")

  private fun question(
    id: String, agent: String = "docs-writer", project: String? = "docs-site", answers: List<String> = publish, session: String? = "s-$agent",
    deadline: Instant? = null, at: Long = 0, status: AskStatus = AskStatus.Waiting, kind: AskKind = AskKind.Question,
  ) = Ask(id, kind, agent, "Publish $id now?", project = project, askedAt = now.plusSeconds(at), deadline = deadline, answers = answers, receipts = Receipts(session = session), status = status)

  private fun ids(piles: List<Pile>) = piles.map { p -> p.asks.map { it.id } }

  @Test fun `questions from one agent with the same options are a pile, in the order they were asked`() {
    val piles = Piles.detect(listOf(question("C", at = 3), question("A", at = 1), question("B", at = 2)), now)
    assertEquals(listOf(listOf("A", "B", "C")), ids(piles))
    assertEquals("docs-writer", piles.single().agent)
    assertEquals("docs-site", piles.single().project)
  }

  @Test fun `asks with no session id never pile, since their sessions cannot be told apart`() {
    assertTrue(Piles.detect(listOf(question("A", session = null), question("B", session = null)), now).isEmpty())
  }

  @Test fun `a repeated option is not the same options as a single one`() {
    assertTrue(Piles.detect(listOf(question("A", answers = listOf("Yes", "No")), question("B", answers = listOf("Yes", "No", "No"))), now).isEmpty())
  }

  @Test fun `one ask alone is not a pile`() {
    assertTrue(Piles.detect(listOf(question("A")), now).isEmpty())
  }

  @Test fun `a different agent, project or session is a different pile`() {
    val asks =
      listOf(
        question("A1"), question("A2"),
        question("B1", agent = "docs-sweep"), question("B2", agent = "docs-sweep"),
        question("C1", project = "home-lab"), question("C2", project = "home-lab"),
        question("D1", session = "other"), question("D2", session = "other"),
      )
    assertEquals(listOf(listOf("A1", "A2"), listOf("B1", "B2"), listOf("C1", "C2"), listOf("D1", "D2")), ids(Piles.detect(asks, now)))
  }

  @Test fun `one agent with different options does not pile`() {
    val asks = listOf(question("A"), question("B", answers = listOf("Publish (recommended)", "Hold")), question("C", answers = listOf("Yes", "No")))
    assertTrue(Piles.detect(asks, now).isEmpty())
  }

  @Test fun `the same options but a different recommendation do not pile`() {
    val asks = listOf(question("A"), question("B", answers = listOf("Publish", "Hold (recommended)", "Later")), question("C", answers = listOf("Publish", "Hold", "Later")))
    assertTrue(Piles.detect(asks, now).isEmpty())
  }

  @Test fun `the same options in another order pile, and each ask is answered with its own text`() {
    val a = question("A")
    val b = question("B", answers = listOf("Hold", "Publish (recommended)", "Later"))
    val pile = Piles.detect(listOf(a, b), now).single()
    assertEquals(listOf("Publish", "Hold", "Later"), pile.options.map { it.label })
    assertEquals("Publish (recommended)", pile.valueFor(a, "Publish"))
    assertEquals("Publish (recommended)", pile.valueFor(b, "Publish"))
    assertEquals("Hold", pile.valueFor(b, "Hold"))
    assertNull(pile.valueFor(b, "Nothing like it"))
  }

  @Test fun `questions with no options to choose from never pile`() {
    assertTrue(Piles.detect(listOf(question("A", answers = emptyList()), question("B", answers = emptyList())), now).isEmpty())
  }

  @Test fun `approvals never pile, alone or among questions`() {
    val approvals = (1..3).map { question("P$it", kind = AskKind.Approval, answers = emptyList()) }
    assertTrue(Piles.detect(approvals, now).isEmpty())
    val withOptions = (1..3).map { question("W$it", kind = AskKind.Approval) }
    assertTrue("an approval is never batched, whatever its answers", Piles.detect(withOptions, now).isEmpty())
    val mixed = Piles.detect(listOf(question("Q1"), question("Q2"), question("AP", kind = AskKind.Approval)), now)
    assertEquals(listOf(listOf("Q1", "Q2")), ids(mixed))
  }

  @Test fun `a joining request and an idea never pile`() {
    val asks = listOf(AskKind.Joining, AskKind.Idea).flatMap { k -> (1..2).map { question("$k$it", kind = k) } }
    assertTrue(Piles.detect(asks, now).isEmpty())
  }

  @Test fun `an ask that is no longer waiting is not in a pile`() {
    val asks = listOf(question("A"), question("B"), question("C", status = AskStatus.Answered))
    assertEquals(listOf(listOf("A", "B")), ids(Piles.detect(asks, now)))
    assertTrue(Piles.detect(listOf(question("A"), question("C", status = AskStatus.Answered)), now).isEmpty())
  }

  @Test fun `at most five asks to a pile, and more become piles of nearly the same size`() {
    assertEquals(listOf(5), Piles.detect((1..5).map { question("Q$it", at = it.toLong()) }, now).map { it.asks.size })
    assertEquals(listOf(3, 3), Piles.detect((1..6).map { question("Q$it", at = it.toLong()) }, now).map { it.asks.size })
    assertEquals(listOf(4, 4, 3), Piles.detect((1..11).map { question("Q$it", at = it.toLong()) }, now).map { it.asks.size })
    assertEquals("the first piles take the oldest asks", listOf("Q1", "Q2", "Q3", "Q4"), Piles.detect((1..7).map { question("Q$it", at = it.toLong()) }, now).first().asks.map { it.id })
  }

  @Test fun `a pile with a deadline inside the hour is split back into singles`() {
    val urgent = question("A", deadline = now.plus(Duration.ofMinutes(59)))
    assertTrue(Piles.detect(listOf(urgent, question("B"), question("C")), now).isEmpty())
    val edge = question("A", deadline = now.plus(Duration.ofHours(1)))
    assertTrue("an hour to the second is still inside it", Piles.detect(listOf(edge, question("B")), now).isEmpty())
  }

  @Test fun `a deadline past the hour does not split a pile, and a deadline already past does`() {
    val later = question("A", deadline = now.plus(Duration.ofMinutes(61)))
    assertEquals(listOf(listOf("A", "B")), ids(Piles.detect(listOf(later, question("B", at = 1)), now)))
    val gone = question("A", deadline = now.minusSeconds(30))
    assertTrue(Piles.detect(listOf(gone, question("B", at = 1)), now).isEmpty())
  }

  @Test fun `only the pile that holds the urgent ask is split back`() {
    val asks = (1..7).map { question("Q$it", at = it.toLong(), deadline = if (it == 7) now.plus(Duration.ofMinutes(10)) else null) }
    val piles = Piles.detect(asks, now)
    assertEquals("Q1..Q4 stay a pile; Q5..Q7 hold the urgent one and are singles", listOf(listOf("Q1", "Q2", "Q3", "Q4")), ids(piles))
  }

  @Test fun `the offer is the pile that holds the ask on screen, and nothing when it is not in one`() {
    val asks = listOf(question("A", at = 1), question("B", at = 2), question("X", agent = "other", at = 3))
    assertEquals(listOf("A", "B"), Piles.offer(asks[1], asks, now)!!.asks.map { it.id })
    assertNull(Piles.offer(asks[2], asks, now))
    assertNull("an ask that is not among the candidates has no pile", Piles.offer(question("Z"), asks, now))
  }

  @Test fun `leaving asks out keeps the order, and a pile of one is no pile`() {
    val pile = Piles.detect((1..3).map { question("Q$it", at = it.toLong()) }, now).single()
    assertEquals(listOf("Q1", "Q3"), pile.without(setOf("Q2"))!!.asks.map { it.id })
    assertNotNull(pile.without(emptySet()))
    assertNull(pile.without(setOf("Q1", "Q2")))
  }

  @Test fun `the pick is the shared recommended option, or none`() {
    assertEquals("Publish", Piles.detect(listOf(question("A"), question("B")), now).single().pick!!.label)
    val none = listOf("Publish", "Hold")
    assertNull(Piles.detect(listOf(question("A", answers = none), question("B", answers = none)), now).single().pick)
  }
}
