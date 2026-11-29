package dev.agync.agenthub.model

import dev.agync.agenthub.Fixtures
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpsTest {
  private val fmt = Fixtures.fmt()
  private fun at(hhmm: String) = Instant.parse("2026-11-24T${hhmm}:00Z")

  private fun ask(
    status: AskStatus = AskStatus.Answered, with: String? = "Cut it (recommended)", by: String? = "human", ups: List<FollowUp> = emptyList(), kind: AskKind = AskKind.Question,
  ) = Ask(
    id = "A1", kind = kind, agent = "release-bot", sentence = "Cut 1.4 today?", askedAt = at("13:58"), status = status, decidedAt = at("14:02"), decidedWith = with, decidedBy = by, followUps = ups,
  )

  @Test fun `a delivered follow-up says when it was given to the agent, and that is all it claims`() {
    assertEquals("Delivered 14:10, given to the agent", FollowUps.delivery(at("14:10"), fmt, SessionNote("feat-payments", ended = false)))
  }

  @Test fun `a follow-up not yet given says so, and one for an ended session says it waits for the session to resume`() {
    assertEquals("Sent, not yet given to the agent", FollowUps.delivery(null, fmt, SessionNote("feat-payments", ended = false)))
    assertEquals("Sent, not yet given to the agent", FollowUps.delivery(null, fmt, null))
    assertEquals("Sent, given to the agent when feat-payments resumes", FollowUps.delivery(null, fmt, SessionNote("feat-payments", ended = true)))
  }

  @Test fun `what the agent was told last drops the recommended mark and a newer follow-up wins`() {
    assertEquals("Cut it", FollowUps.told(ask()))
    assertEquals("wait for #88", FollowUps.told(ask(ups = listOf(FollowUp("U1", "cut it", at("14:05")), FollowUp("U2", "wait for #88", at("14:09"))))))
    assertEquals("Approved: staging only", FollowUps.told(ask(AskStatus.Approved, "staging only", kind = AskKind.Approval)))
    assertEquals("Declined", FollowUps.told(ask(AskStatus.Declined, null, kind = AskKind.Approval)))
  }

  @Test fun `the composer quotes the question and the last thing told, with the time`() {
    assertEquals("Cut 1.4 today?" to "You told release-bot at 14:02: Cut it", FollowUps.quote(ask(), fmt))
    val after = ask(ups = listOf(FollowUp("U1", "wait for #88", at("14:09"))))
    assertEquals("Cut 1.4 today?" to "You followed up at 14:09: wait for #88", FollowUps.quote(after, fmt))
  }

  @Test fun `the quote of an ask that closed at its deadline says nobody answered, not that the agent was told`() {
    assertEquals("Cut 1.4 today?" to "It closed at 14:02 with no answer.", FollowUps.quote(ask(AskStatus.ClosedAtDeadline, null, by = "hub"), fmt))
  }

  @Test fun `an answer sent from this phone says so, and one the phone did not send does not claim a device`() {
    val mine = Sent("Cut it", at("14:02"))
    assertEquals("Answered from this phone at 14:02", FollowUps.answeredLine(ask(), mine, fmt))
    assertEquals("Answered by you at 14:02", FollowUps.answeredLine(ask(), null, fmt))
    assertEquals("Approved by you at 14:02", FollowUps.answeredLine(ask(AskStatus.Approved, null, kind = AskKind.Approval), null, fmt))
  }

  @Test fun `an answer by an agent or by the deadline names who did it`() {
    assertEquals("Answered by build-bot at 14:02", FollowUps.answeredLine(ask(by = "build-bot"), null, fmt))
    assertEquals("Declined by the hub at 14:02", FollowUps.answeredLine(ask(AskStatus.Declined, null, by = "hub", kind = AskKind.Approval), null, fmt))
    assertEquals("Closed at 14:02 by its deadline. No one answered.", FollowUps.answeredLine(ask(AskStatus.ClosedAtDeadline, null, by = "hub"), null, fmt))
  }

  @Test fun `the status word gains followed up once a follow-up exists or waits to send`() {
    assertEquals("Answered", FollowUps.statusWord(ask(), 0))
    assertEquals("Answered, followed up", FollowUps.statusWord(ask(), 1))
    assertEquals("Approved, followed up", FollowUps.statusWord(ask(AskStatus.Approved, ups = listOf(FollowUp("U1", "x", at("14:09")))), 0))
  }

  @Test fun `a linked ask reads re and the first ask, and says so plainly when that ask is gone`() {
    assertEquals("re: Cut 1.4 today?", AskText.reLine(ask().copy(parent = AskParent("A0", "Cut 1.4 today?"))))
    assertEquals("re: an earlier ask", AskText.reLine(ask().copy(parent = AskParent("A0", null))))
    assertNull(AskText.reLine(ask()))
  }

  private fun entry(id: String, role: ThreadRole, askId: String, who: String, text: String, hhmm: String, byYou: Boolean = false, delivered: String? = null, open: Boolean = false) =
    ThreadEntry(id, role, askId, who, byYou, text, at(hhmm), delivered?.let(::at), open)

  private val family =
    AskThread(
      "E01",
      listOf(
        entry("E01", ThreadRole.Ask, "E01", "release-bot", "Cut 1.4 today?", "13:58"),
        entry("E02", ThreadRole.Answer, "E01", "You", "Cut it", "14:02", byYou = true),
        entry("E03", ThreadRole.FollowUp, "E01", "You", "wait for #88", "14:09", byYou = true, delivered = "14:10"),
        entry("E04", ThreadRole.Reply, "E01", "release-bot", "holding, #88 lands about 2h", "14:11"),
        entry("E05", ThreadRole.LinkedAsk, "E05", "release-bot", "Cut without #89?", "16:05", open = true),
        entry("E06", ThreadRole.Answer, "E05", "You", "yes", "16:07", byYou = true),
      ),
    )

  @Test fun `the thread is in the hub's event order whatever order it arrives in, with who and when on every row`() {
    val shuffled = family.copy(entries = family.entries.reversed())
    val rows = ThreadRows.of("E01", shuffled, emptyList(), fmt, SessionNote("release-1-4", false))
    assertEquals(listOf("E02", "E03", "E04", "E05", "E06"), rows.map { it.id })
    assertEquals(listOf("You", "You", "release-bot", "release-bot", "You"), rows.map { it.who })
    assertEquals(listOf("14:02", "14:09", "14:11", "16:05", "16:07"), rows.map { it.at })
  }

  @Test fun `the ask on screen is the title, so it has no row, and a linked ask and what answers it are set in`() {
    val rows = ThreadRows.of("E01", family, emptyList(), fmt, null)
    assertEquals(listOf(false, false, false, true, true), rows.map { it.nested })
    assertEquals("asks: Cut without #89?", rows[3].text)
    assertEquals("Waiting on you", rows[3].status)
    assertEquals("yes", rows[4].text)
  }

  @Test fun `an answer on the thread reads without the agent's mark on it`() {
    val t = AskThread("E01", listOf(entry("E02", ThreadRole.Answer, "E01", "You", "Cut it (recommended)", "14:02", byYou = true)))
    assertEquals("Cut it", ThreadRows.of("E01", t, emptyList(), fmt, null).single().text)
  }

  @Test fun `a follow-up row says where it stands and a reply and an answer say nothing extra`() {
    val rows = ThreadRows.of("E01", family, emptyList(), fmt, SessionNote("release-1-4", false))
    assertEquals("Delivered 14:10, given to the agent", rows[1].status)
    assertNull(rows[0].status)
    assertNull(rows[2].status)
  }

  @Test fun `a follow-up waiting on this phone comes last and says it waits, and a refused one says why`() {
    val pending = listOf(PendingFollowUp("k1", "also bind to localhost", at("16:30")), PendingFollowUp("k2", "too late", at("16:31"), "the session was pruned"))
    val rows = ThreadRows.of("E01", family, pending, fmt, null)
    assertEquals(listOf("also bind to localhost", "too late"), rows.takeLast(2).map { it.text })
    assertEquals(FollowUps.WAITING, rows[rows.size - 2].status)
    assertEquals("Not sent: the session was pruned", rows.last().status)
    assertEquals("k2", rows.last().pendingKey)
  }

  @Test fun `viewing a linked ask draws the first ask too, since the title is the linked one`() {
    val rows = ThreadRows.of("E05", family, emptyList(), fmt, null)
    assertEquals("asked: Cut 1.4 today?", rows.first().text)
    assertTrue(rows.none { it.id == "E05" })
  }

  @Test fun `an ask the thread route cannot be reached for still reads as an answer then its follow-ups`() {
    val a = ask(ups = listOf(FollowUp("U1", "wait for #88", at("14:09"), at("14:10"))))
    val rows = ThreadRows.of(a.id, ThreadRows.fromAsk(a, fmt), emptyList(), fmt, null)
    assertEquals(listOf("Cut it", "wait for #88"), rows.map { it.text })
    assertEquals("Delivered 14:10, given to the agent", rows[1].status)
  }
}
