package dev.agync.agenthub.model

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.data.HubState
import dev.agync.agenthub.data.NowSnapshot
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The digest: grouped by project, one line each, put together from the events the phone already has. */
class DigestTest {
  private val now = Fixtures.now

  private fun ago(minutes: Long): Instant = now.minus(Duration.ofMinutes(minutes))

  private fun event(id: String, kind: EventKind, text: String, minutes: Long, project: String? = "billing-svc") =
    FeedEvent(id, kind, "claude", text, at = ago(minutes), project = project)

  private fun state(events: List<FeedEvent>, cursors: Map<String, Instant> = emptyMap(), floor: Instant? = null) =
    HubState(
      Fixtures.hub, snapshot = NowSnapshot(HubInfo("home hub", "1.23.0", null), now, emptyList(), events, emptyList(), emptyList()),
      seenAt = floor, seenCursors = cursors,
    )

  private val billing =
    listOf(
      event("b1", EventKind.Published, "published release notes v2", 4),
      event("b2", EventKind.Finished, "finished: tests green on staging", 11),
      event("b3", EventKind.Noted, "noted: migration 0042 is additive", 32),
      event("b4", EventKind.Started, "started session release-2.14", 40),
      event("b5", EventKind.Noted, "noted: rounding fixed", 44),
      event("b6", EventKind.Finished, "finished: lint clean", 50),
    )

  @Test fun `each project is one line, the one with the newest update first`() {
    val events = billing + event("d1", EventKind.Published, "published API reference", 2, "docs-site") + event("h1", EventKind.Finished, "finished: nightly backup", 90, "home-lab")
    val lines = DigestBuilder.lines(events)
    assertEquals(listOf("docs-site", "billing-svc", "home-lab"), lines.map { it.project })
    assertEquals(listOf(1, 6, 1), lines.map { it.count })
    assertEquals("b1", lines[1].newest.id)
    assertEquals(listOf("b1", "b2", "b3", "b4", "b5", "b6"), lines[1].events.map { it.id })
  }

  @Test fun `the summary names the newest finished and published items, then counts the rest`() {
    assertEquals("Finished: tests green on staging. Published: release notes v2. 4 more.", DigestBuilder.summary(billing))
  }

  @Test fun `the summary falls back to a note and then to what started when nothing finished or published`() {
    val notes = listOf(event("n1", EventKind.Noted, "noted: disk at 81%", 5), event("n2", EventKind.Started, "started session cleanup", 9))
    assertEquals("Note: disk at 81%. Started: session cleanup.", DigestBuilder.summary(notes))
    assertEquals("Finished: nightly backup. Note: disk at 81%.", DigestBuilder.summary(listOf(event("h1", EventKind.Finished, "finished: nightly backup", 30), notes[0])))
  }

  @Test fun `a single update has no count after it`() {
    assertEquals("Published: Backup report.", DigestBuilder.summary(listOf(event("p1", EventKind.Published, "published Backup report", 3))))
  }

  @Test fun `the verb that opens an event's text is not said twice`() {
    val s = DigestBuilder.summary(listOf(event("f1", EventKind.Finished, "Finished tests green.", 3), event("p1", EventKind.Published, "docs page", 4)))
    assertEquals("Finished: tests green. Published: docs page.", s)
  }

  @Test fun `the lede counts updates and projects, in the singular when there is one`() {
    val view = DigestBuilder.arrange(null, state(billing + event("d1", EventKind.Published, "published API reference", 2, "docs-site"))).view
    assertEquals("7 updates in 2 projects", view.lede)
    assertEquals("1 update in 1 project", DigestBuilder.arrange(null, state(billing.take(1))).view.lede)
  }

  @Test fun `the line above the digest keeps what it opened with while projects are marked seen`() {
    val events = billing + event("h1", EventKind.Finished, "finished: nightly backup", 90, "home-lab")
    val first = DigestBuilder.arrange(null, state(events))
    val after = DigestBuilder.arrange(first.hold, state(events, cursors = mapOf("billing-svc" to ago(4))))
    assertEquals("7 updates in 2 projects", after.view.ledeAtOpen)
    assertEquals("1 update in 1 project", after.view.lede)
  }

  @Test fun `the since time is the last mark before the digest was put together, and holds`() {
    val earlier = ago(300)
    val first = DigestBuilder.arrange(null, state(billing).copy(seenMarkedAt = earlier))
    assertEquals(earlier, first.view.since)
    val after = DigestBuilder.arrange(first.hold, state(billing, cursors = mapOf("billing-svc" to ago(4))).copy(seenMarkedAt = now))
    assertEquals(earlier, after.view.since)
    assertEquals(now, after.view.markedAt)
  }

  @Test fun `an ask, an answer and an approval are never an update`() {
    val events =
      listOf(
        event("a1", EventKind.Asked, "asks: Upgrade k3s?", 3), event("a2", EventKind.Answered, "answered nightly: Yes", 4),
        event("a3", EventKind.Approved, "approved claude: Run the migration", 5), event("p1", EventKind.Published, "published Backup report", 6),
      )
    val view = DigestBuilder.arrange(null, state(events)).view
    assertEquals(listOf("p1"), view.rows.single().line.events.map { it.id })
  }

  @Test fun `an event with no project has no line to be under`() {
    assertTrue(DigestBuilder.arrange(null, state(listOf(event("x", EventKind.Published, "published something", 3, project = null)))).view.rows.isEmpty())
  }

  @Test fun `only what is above a project's own cursor is new`() {
    val s = state(billing + event("d1", EventKind.Published, "published API reference", 2, "docs-site"), cursors = mapOf("billing-svc" to ago(30)))
    val view = DigestBuilder.arrange(null, s).view
    assertEquals(listOf("b1", "b2"), view.rows.first { it.line.project == "billing-svc" }.line.events.map { it.id })
    assertEquals(listOf("docs-site", "billing-svc"), view.rows.map { it.line.project })
  }

  @Test fun `the older whole-hub mark still hides what it hid`() {
    val view = DigestBuilder.arrange(null, state(billing, floor = ago(20))).view
    assertEquals(listOf("b1", "b2"), view.rows.single().line.events.map { it.id })
  }

  @Test fun `the order and the lines hold while new updates wait under a line`() {
    val first = DigestBuilder.arrange(null, state(billing + event("h1", EventKind.Finished, "finished: nightly backup", 90, "home-lab")))
    val more = billing + event("h1", EventKind.Finished, "finished: nightly backup", 90, "home-lab") +
      listOf(event("h2", EventKind.Published, "published Backup report", 1, "home-lab"), event("d1", EventKind.Published, "published API reference", 0, "docs-site"))
    val later = DigestBuilder.arrange(first.hold, state(more))
    assertEquals(first.view.rows.map { it.line }, later.view.rows.map { it.line })
    assertEquals(listOf("billing-svc", "home-lab"), later.view.rows.map { it.line.project })
    assertEquals(2, later.view.fresh)
    val reshown = DigestBuilder.arrange(null, state(more))
    assertEquals(listOf("docs-site", "home-lab", "billing-svc"), reshown.view.rows.map { it.line.project })
    assertEquals(0, reshown.view.fresh)
  }

  @Test fun `a project marked seen keeps its line and its place, and says it is seen`() {
    val events = billing + event("h1", EventKind.Finished, "finished: nightly backup", 90, "home-lab")
    val first = DigestBuilder.arrange(null, state(events))
    val after = DigestBuilder.arrange(first.hold, state(events, cursors = mapOf("billing-svc" to ago(4))))
    assertEquals(listOf("billing-svc", "home-lab"), after.view.rows.map { it.line.project })
    assertEquals(listOf(true, false), after.view.rows.map { it.seen })
    assertEquals(first.view.rows[0].line, after.view.rows[0].line)
    assertEquals(1, after.view.projects)
    assertEquals(1, after.view.updates)
  }

  @Test fun `an update that arrives for a seen project waits under the line and does not unsee it`() {
    val first = DigestBuilder.arrange(null, state(billing.take(2)))
    val seen = mapOf("billing-svc" to ago(4))
    val arrived = billing.take(2) + event("b7", EventKind.Finished, "finished: deploy", 0)
    val after = DigestBuilder.arrange(first.hold, state(arrived, cursors = seen))
    assertTrue(after.view.rows.single().seen)
    assertEquals(1, after.view.fresh)
    assertEquals(0, after.view.projects)
  }

  @Test fun `nothing new gives no lines`() {
    val view = DigestBuilder.arrange(null, state(emptyList())).view
    assertTrue(view.rows.isEmpty())
    assertEquals(0, view.fresh)
    assertFalse(view.rows.any())
    assertNull(view.markedAt)
  }

  @Test fun `a line stays open when its events scroll out of what the hub keeps, until the person marks it seen`() {
    val first = DigestBuilder.arrange(null, state(billing))
    val after = DigestBuilder.arrange(first.hold, state(emptyList()))
    assertFalse(after.view.rows.single().seen)
    assertEquals(1, after.view.projects)
    val marked = DigestBuilder.arrange(first.hold, state(emptyList(), cursors = mapOf("billing-svc" to ago(4))))
    assertTrue(marked.view.rows.single().seen)
  }
}
