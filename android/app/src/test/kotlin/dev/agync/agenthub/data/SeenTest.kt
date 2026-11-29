package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.DigestBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Marking a project seen from the digest: it is seen on this phone at once, the hub's cursor moves only after the
 * undo window, and an Undo inside the window means the hub never hears of it.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SeenTest {
  private class Rig(scope: CoroutineScope, val store: MemoryStore = MemoryStore(), val clock: Fixtures.MutableClock = Fixtures.clock(), val seeded: SeededHub = SeededHub(clock)) {
    val repo = HubRepository(Fixtures.hub, seeded, store, clock, scope = scope)

    fun mark(vararg projects: String): List<SeenMark> =
      DigestBuilder.lines(DigestBuilder.unseen(repo.state.value)).filter { it.project in projects }.map { SeenMark(it.project, it.newest.id, it.newest.at) }
  }

  private suspend fun TestScope.loaded(store: MemoryStore = MemoryStore()): Rig = Rig(backgroundScope, store).also { it.repo.refresh() }

  private val window = HubRepository.HOLD.toMillis()

  @Test fun `a project marked seen is seen on the phone at once, and the hub is told after the window`() = runTest {
    val rig = loaded()
    val marks = rig.mark("home-lab")
    assertEquals(1, marks.size)
    assertTrue(DigestBuilder.unseen(rig.repo.state.value).any { it.project == "home-lab" })
    rig.repo.markSeen(marks)
    assertTrue(DigestBuilder.unseen(rig.repo.state.value).none { it.project == "home-lab" })
    assertEquals(setOf("home-lab"), rig.repo.state.value.seenHeld.keys)
    assertEquals(Fixtures.now, rig.repo.state.value.seenMarkedAt)
    advanceTimeBy(window - 1)
    runCurrent()
    assertTrue(rig.seeded.feedSeen.isEmpty())
    advanceTimeBy(2)
    runCurrent()
    assertEquals(marks.single().eventId, rig.seeded.feedSeen["home-lab"])
    assertTrue(rig.repo.state.value.seenHeld.isEmpty())
  }

  @Test fun `undo inside the window puts the project back and the hub never hears of it`() = runTest {
    val rig = loaded()
    rig.repo.markSeen(rig.mark("home-lab", "docs-site"))
    assertEquals(2, rig.repo.state.value.seenHeld.size)
    advanceTimeBy(window - 1_000)
    assertTrue(rig.repo.undoSeen())
    assertTrue(rig.repo.state.value.seenHeld.isEmpty())
    assertTrue(DigestBuilder.unseen(rig.repo.state.value).mapTo(HashSet()) { it.project }.containsAll(setOf("home-lab", "docs-site")))
    assertNull(rig.repo.state.value.seenMarkedAt)
    advanceTimeBy(60_000)
    runCurrent()
    assertTrue(rig.seeded.feedSeen.isEmpty())
    assertFalse(rig.repo.undoSeen())
  }

  @Test fun `undo takes back only the cursor that was moved, not an earlier one`() = runTest {
    val rig = loaded()
    val first = rig.mark("home-lab")
    rig.repo.markSeen(first)
    advanceTimeBy(window + 1)
    runCurrent()
    val cursor = rig.repo.state.value.seenCursors["home-lab"]
    rig.seeded.captureIdea("home-lab", "Another idea", null)
    rig.repo.refresh()
    rig.repo.markSeen(rig.mark("home-lab"))
    assertTrue(rig.repo.undoSeen())
    assertEquals(cursor, rig.repo.state.value.seenCursors["home-lab"])
  }

  @Test fun `what was marked seen stays seen after the app is opened again`() = runTest {
    val store = MemoryStore()
    val rig = loaded(store)
    rig.repo.markSeen(rig.mark("home-lab"))
    advanceTimeBy(window + 1)
    runCurrent()
    val again = Rig(backgroundScope, store).also { it.repo.refresh() }
    assertTrue(DigestBuilder.unseen(again.repo.state.value).none { it.project == "home-lab" })
    assertEquals(Fixtures.now, again.repo.state.value.seenMarkedAt)
  }

  @Test fun `a mark the hub could not take is sent when it can be reached again`() = runTest {
    val rig = loaded()
    rig.seeded.reachable = false
    rig.repo.markSeen(rig.mark("home-lab"))
    advanceTimeBy(window + 1)
    runCurrent()
    assertTrue(rig.seeded.feedSeen.isEmpty())
    assertTrue(DigestBuilder.unseen(rig.repo.state.value).none { it.project == "home-lab" })
    rig.seeded.reachable = true
    rig.repo.refresh()
    assertTrue(rig.seeded.feedSeen.containsKey("home-lab"))
  }

  @Test fun `a mark that closes with the app is sent by the next launch`() = runTest {
    val store = MemoryStore()
    val rig = loaded(store)
    rig.repo.markSeen(rig.mark("home-lab"))
    val again = Rig(backgroundScope, store, rig.clock, rig.seeded).also { it.repo.refresh() }
    assertTrue(again.seeded.feedSeen.containsKey("home-lab"))
  }

  @Test fun `a hub that does not let a phone move the cursor is not asked again, and the phone still keeps it seen`() = runTest {
    val rig = loaded()
    rig.seeded.refuseSeen = true
    rig.repo.markSeen(rig.mark("home-lab"))
    advanceTimeBy(window + 1)
    runCurrent()
    rig.seeded.refuseSeen = false
    rig.repo.refresh()
    assertTrue(rig.seeded.feedSeen.isEmpty())
    assertTrue(DigestBuilder.unseen(rig.repo.state.value).none { it.project == "home-lab" })
  }

  @Test fun `opening a project's feed moves its cursor on the phone and never back`() = runTest {
    val rig = loaded()
    val newest = DigestBuilder.lines(DigestBuilder.unseen(rig.repo.state.value)).first { it.project == "home-lab" }.newest
    rig.repo.feedOpened("home-lab", newest.at, newest.id, told = true)
    assertTrue(DigestBuilder.unseen(rig.repo.state.value).none { it.project == "home-lab" })
    rig.repo.feedOpened("home-lab", newest.at.minusSeconds(3600), "older", told = true)
    assertEquals(newest.at, rig.repo.state.value.seenCursors["home-lab"])
  }

  @Test fun `undo gives back what the hub was already owed, not nothing`() = runTest {
    val rig = loaded()
    rig.seeded.reachable = false
    val first = rig.mark("home-lab")
    rig.repo.markSeen(first)
    advanceTimeBy(window + 1)
    runCurrent()
    rig.seeded.reachable = true
    rig.seeded.captureIdea("home-lab", "Another idea", null)
    rig.seeded.reachable = false
    rig.seeded.reachable = true
    rig.repo.markSeen(rig.mark("home-lab").ifEmpty { listOf(SeenMark("home-lab", "newer", Fixtures.now.plusSeconds(60))) })
    assertTrue(rig.repo.undoSeen())
    rig.repo.refresh()
    assertEquals(first.single().eventId, rig.seeded.feedSeen["home-lab"])
  }

  @Test fun `undo leaves a cursor that moved on inside the window, as when the feed was opened`() = runTest {
    val rig = loaded()
    val mark = rig.mark("home-lab").single()
    rig.repo.markSeen(listOf(mark))
    rig.repo.feedOpened("home-lab", mark.at.plusSeconds(60), "later", told = true)
    assertTrue(rig.repo.undoSeen())
    assertEquals(mark.at.plusSeconds(60), rig.repo.state.value.seenCursors["home-lab"])
  }

  @Test fun `a feed opened while the hub could not be reached is told to it on the next refresh`() = runTest {
    val rig = loaded()
    val newest = DigestBuilder.lines(DigestBuilder.unseen(rig.repo.state.value)).first { it.project == "home-lab" }.newest
    rig.repo.feedOpened("home-lab", newest.at, newest.id, told = false)
    assertTrue(rig.seeded.feedSeen.isEmpty())
    rig.repo.refresh()
    assertEquals(newest.id, rig.seeded.feedSeen["home-lab"])
  }
}
