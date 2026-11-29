package dev.agync.agenthub.viewmodel

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.SeenMark
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.DigestBuilder
import dev.agync.agenthub.model.NowFilter
import dev.agync.agenthub.model.RowState
import dev.agync.agenthub.model.Sent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.After
import org.junit.Rule
import org.junit.Test

class NowViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val store = ViewModelStore()
  private var made = 0

  // Held in a store, as an activity holds them, so each test can end them as the activity would.
  private fun vm(rig: Fixtures.Rig): NowViewModel =
    ViewModelProvider.create(store, viewModelFactory { initializer { NowViewModel(rig.repo, Fixtures.fmt(), rig.clock) } })["now-${made++}", NowViewModel::class]

  /** Ends every view model while the test's main dispatcher is still set: a list built after it would resume on the real one. */
  @After fun clear() = store.clear()

  /** The screen is built off the main thread and only for a collector, so a test waits for the state it expects. */
  private suspend fun NowViewModel.until(p: (NowUi) -> Boolean): NowUi = ui.first(p)

  /** A screen on view: something collects the state, as the app does while it is started. */
  private fun TestScope.watch(v: NowViewModel) {
    backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.ui.collect {} }
  }

  @Test fun `before the first fetch the screen is loading`() {
    val rig = Fixtures.rig()
    assertEquals(NowScreenKind.Loading, vm(rig).ui.value.kind)
  }

  @Test fun `nothing is built while no screen collects`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    rig.repo.refresh()
    assertEquals("the screen was built with nobody looking", NowScreenKind.Loading, v.ui.value.kind)
    watch(v)
    assertEquals(NowScreenKind.Content, v.until { it.kind == NowScreenKind.Content }.kind)
  }

  @Test fun `after a fetch Now shows the meta line the board shows`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val ui = v.until { it.kind == NowScreenKind.Content }
    assertEquals(NowScreenKind.Content, ui.kind)
    assertEquals("Tue 24 Nov · 2 live · synced 14:32", ui.meta)
    assertNull(ui.offlineBanner)
  }

  @Test fun `offline with a cache shows the banner with how the hub was last reached`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.seeded.reachable = false
    rig.repo.refresh()
    val ui = v.until { it.offlineBanner != null }
    assertEquals("Cannot reach home hub. Last connected via LAN at 14:32. Answers you give now wait on this phone.", ui.offlineBanner)
    assertEquals("Waiting to send", ui.sinceLabel)
    assertEquals("Tue 24 Nov · as of 14:32", ui.meta)
  }

  @Test fun `offline with no cache is the unreachable screen`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.seeded.reachable = false
    rig.repo.refresh()
    val k = v.until { it.kind is NowScreenKind.Unreachable }.kind as NowScreenKind.Unreachable
    assertEquals("14:32", k.attemptedAt)
    assertNull(k.lastConnected)
  }

  @Test fun `a revoked phone gets its own screen, not the unreachable one`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.seeded.revoked = true
    rig.repo.refresh()
    assertEquals(NowScreenKind.Unpaired("pixel-phone"), v.until { it.kind is NowScreenKind.Unpaired }.kind)
  }

  @Test fun `an old hub gets the update screen with how it is connected`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.seeded.version = "1.11.0"
    rig.repo.refresh()
    assertEquals(NowScreenKind.TooOld("1.11.0", "1.13.0", null), v.until { it.kind is NowScreenKind.TooOld }.kind)
  }

  @Test fun `snoozing an ask moves it to can wait and says so`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val events = mutableListOf<NowEvent>()
    val job = backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.events.collect { events += it } }
    val ask = v.until { u -> u.model.needsYou.any { it.id == "9MX4TB" } }.model.needsYou.first { it.id == "9MX4TB" }
    v.later(ask, Fixtures.now.plusSeconds(3600))
    job.cancel()
    assertTrue(v.until { u -> u.model.canWait.any { it.id == "9MX4TB" } }.model.canWait.any { it.id == "9MX4TB" })
    assertEquals(NowEvent.Snoozed("9MX4TB", "15:32"), events.single())
    v.undoSnooze("9MX4TB")
    assertTrue(v.until { u -> u.model.needsYou.any { it.id == "9MX4TB" } }.model.needsYou.any { it.id == "9MX4TB" })
  }

  private suspend fun NowViewModel.loaded(): NowUi = until { it.steady.rows.isNotEmpty() }

  private fun NowUi.order() = steady.rows.map { it.ask.id }

  @Test fun `the list opens by deadline, then quick, then needs reading`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val ui = v.loaded()
    assertEquals(listOf("7HQ2KD", "DS5REF", "JN3STU", "9MX4TB"), ui.order())
    assertEquals(dev.agync.agenthub.model.SteadyGroup.DueToday, ui.steady.rows.first().group)
  }

  @Test fun `a new ask waits under the line and the rows stay put until it is shown`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val order = v.loaded().order()
    rig.seeded.captureIdea("home-lab", "Try Longhorn for the media volume", null)
    rig.repo.refresh()
    val held = v.until { it.steady.fresh.isNotEmpty() }
    assertEquals(order, held.order())
    assertEquals(1, held.steady.fresh.size)
    assertEquals(order.size + 1, held.model.badge)
    v.show()
    val shown = v.until { it.steady.fresh.isEmpty() && it.steady.rows.size == order.size + 1 }
    assertTrue(shown.steady.rows.any { it.ask.kind == dev.agync.agenthub.model.AskKind.Idea })
  }

  @Test fun `an answered ask keeps its row and place, holds with an undo, then says what was sent`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val before = v.loaded()
    val ask = before.steady.rows.first { it.ask.id == "9MX4TB" }.ask
    assertTrue(v.answer(ask, "Yes, tonight"))
    val holding = v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Holding } }
    assertEquals(before.order(), holding.order())
    assertEquals(RowState.Holding(Sent("Yes, tonight", Fixtures.now)), holding.steady.rows.first { it.ask.id == "9MX4TB" }.state)
    assertTrue("an answer held on the phone no longer needs you", holding.model.needsYou.none { it.id == "9MX4TB" })
    assertEquals(AskStatus.Waiting, rig.seeded.ask("9MX4TB").status)
    rig.repo.flushHeld()
    val after = v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Answered } }
    assertEquals(before.order(), after.order())
    assertEquals(Sent("Yes, tonight", Fixtures.now), (after.steady.rows.first { it.ask.id == "9MX4TB" }.state as RowState.Answered).sent)
    assertEquals(AskStatus.Answered, rig.seeded.ask("9MX4TB").status)
  }

  @Test fun `undo on a held answer leaves the ask open and the hub never hears of it`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.answer(v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask, "Yes, tonight")
    v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Holding } }
    v.undo("9MX4TB")
    val back = v.until { u -> u.steady.rows.first { it.ask.id == "9MX4TB" }.state == RowState.Open }
    assertTrue(back.model.needsYou.any { it.id == "9MX4TB" })
    rig.repo.flushHeld()
    assertEquals(AskStatus.Waiting, rig.seeded.ask("9MX4TB").status)
  }

  @Test fun `an answer given on the item screen marks the held row with what was sent`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.loaded()
    ItemViewModel(rig.repo, "9MX4TB", Fixtures.fmt(), rig.clock).answer("Yes, tonight")
    val holding = v.until { u -> u.steady.rows.first { it.ask.id == "9MX4TB" }.state is RowState.Holding }
    assertEquals(RowState.Holding(Sent("Yes, tonight", Fixtures.now)), holding.steady.rows.first { it.ask.id == "9MX4TB" }.state)
    rig.repo.flushHeld()
    val after = v.until { u -> u.steady.rows.first { it.ask.id == "9MX4TB" }.state is RowState.Answered }
    assertEquals(RowState.Answered(Sent("Yes, tonight", Fixtures.now)), after.steady.rows.first { it.ask.id == "9MX4TB" }.state)
  }

  @Test fun `a run is offered from the list in its order, and moves on as asks are answered`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val offer = v.until { it.offer != null }.offer!!
    assertEquals("a joining request is not in a run", listOf("7HQ2KD", "DS5REF", "9MX4TB"), offer.all.map { it.id })
    assertEquals(listOf("DS5REF"), offer.quick.map { it.id })
    v.startRun(quick = false)
    val first = v.until { it.run != null }.run!!
    assertEquals("7HQ2KD", first.current?.id)
    assertEquals("1 of 3", first.position)
    v.runDecide(first.current!!, approve = true, note = null)
    val second = v.until { it.run?.current?.id == "DS5REF" }.run!!
    assertEquals("2 of 3", second.position)
    assertEquals(dev.agync.agenthub.model.UndoBar("7HQ2KD", "Sent to feat-invoices: Approved"), second.undo)
    v.undo("7HQ2KD")
    val back = v.until { it.run?.current?.id == "7HQ2KD" }.run!!
    assertNull(back.undo)
    v.endRun()
    val done = v.until { it.run?.done != null }.run!!.done!!
    assertEquals("Nothing answered. You can stop here.", done.headline)
    v.closeRun()
    assertNull(v.until { it.run == null }.run)
    rig.repo.flushHeld()
    assertEquals(AskStatus.Waiting, rig.seeded.ask("7HQ2KD").status)
  }

  @Test fun `an answer queued offline that the hub then turns down leaves the ask open again`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.seeded.reachable = false
    v.answer(v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask, "Yes, tonight")
    rig.repo.flushHeld()
    v.until { it.unsent.isNotEmpty() }
    rig.seeded.reachable = true
    rig.seeded.rejectAsks += "9MX4TB"
    rig.repo.refresh()
    val after = v.until { u -> u.unsent.isEmpty() && u.steady.rows.first { it.ask.id == "9MX4TB" }.state == RowState.Open }
    assertTrue(after.model.needsYou.any { it.id == "9MX4TB" })
  }

  @Test fun `discarding a queued answer from the item screen leaves the ask open`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.seeded.reachable = false
    v.answer(v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask, "Yes, tonight")
    rig.repo.flushHeld()
    v.until { it.unsent.isNotEmpty() }
    ItemViewModel(rig.repo, "9MX4TB", Fixtures.fmt(), rig.clock).discardQueued()
    val after = v.until { u -> u.unsent.isEmpty() && u.steady.rows.first { it.ask.id == "9MX4TB" }.state == RowState.Open }
    assertTrue(after.model.needsYou.any { it.id == "9MX4TB" })
  }

  @Test fun `a run passes over an ask answered from the shade meanwhile`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.until { it.offer != null }
    v.startRun(quick = false)
    val first = v.until { it.run != null }.run!!.current!!
    assertEquals("7HQ2KD", first.id)
    rig.seeded.reachable = false
    rig.repo.queueAnswer(first, dev.agync.agenthub.data.DecisionKind.Approve)
    assertEquals("DS5REF", v.until { it.run?.current?.id == "DS5REF" }.run!!.current!!.id)
  }

  @Test fun `Later in a run puts the ask off on this phone and moves on`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.until { it.offer != null }
    v.startRun(quick = false)
    val first = v.until { it.run != null }.run!!.current!!
    v.runLater(first, Fixtures.now.plusSeconds(3600))
    assertEquals("DS5REF", v.until { it.run?.current?.id == "DS5REF" }.run!!.current!!.id)
    assertTrue(rig.repo.state.value.snoozes.containsKey("7HQ2KD"))
  }

  /** Moves the clock a minute and waits for the screen to show it, so a rebuild that was going to happen has happened. */
  private suspend fun NowViewModel.settle(rig: Fixtures.Rig): NowUi {
    rig.clock.at = rig.clock.at.plusSeconds(60)
    tickClock()
    return until { it.now == rig.clock.at }
  }

  private suspend fun answered(v: NowViewModel, rig: Fixtures.Rig): NowUi {
    v.answer(v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask, "Yes, tonight")
    v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Holding } }
    rig.repo.flushHeld()
    return v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Answered } }
  }

  @Test fun `coming back to a screen that never left keeps the answered row`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    answered(v, rig)
    v.enteredNow()
    assertTrue(v.settle(rig).order().contains("9MX4TB"))
  }

  @Test fun `leaving Now and coming back drops the answered row`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    answered(v, rig)
    v.leftNow()
    v.enteredNow()
    assertTrue(v.until { u -> "9MX4TB" !in u.order() }.order().none { it == "9MX4TB" })
  }

  @Test fun `pull to refresh drops the answered row, a plain refresh does not`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    answered(v, rig)
    v.refresh()
    assertTrue(v.settle(rig).order().contains("9MX4TB"))
    v.pullToRefresh()
    assertTrue(v.until { u -> "9MX4TB" !in u.order() }.order().none { it == "9MX4TB" })
  }

  @Test fun `a refresh while an answer is on its way keeps what it was`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val ask = v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask
    rig.seeded.reachable = false
    v.answer(ask, "Yes, tonight")
    rig.repo.flushHeld()
    v.until { it.unsent.isNotEmpty() }
    v.show()
    // The new order is built off the main thread: once a later tick is on screen, it has been applied.
    val reordered = v.settle(rig)
    assertEquals("an answer waiting to send keeps its row through a new order", RowState.Queued, reordered.steady.rows.first { it.ask.id == "9MX4TB" }.state)
    rig.seeded.reachable = true
    rig.repo.refresh()
    val after = v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Answered } }
    assertEquals("Yes, tonight", (after.steady.rows.first { it.ask.id == "9MX4TB" }.state as RowState.Answered).sent?.label)
  }

  @Test fun `the order survives the screen stopping for longer than the subscription lingers`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    val first = backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.ui.collect {} }
    rig.repo.refresh()
    val before = answered(v, rig)
    first.cancel()
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(5_600) }
    watch(v)
    val after = v.until { it.kind == NowScreenKind.Content && it.steady.rows.isNotEmpty() }
    assertEquals(before.order(), after.order())
    assertTrue(after.steady.rows.first { it.ask.id == "9MX4TB" }.state is RowState.Answered)
  }

  @Test fun `an answer the hub turned down is not remembered as sent`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val ask = v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask
    rig.seeded.rejectAsks += "9MX4TB"
    v.answer(ask, "Yes, tonight")
    rig.repo.flushHeld()
    assertEquals(RowState.Open, v.until { u -> u.steady.rows.first { it.ask.id == "9MX4TB" }.state == RowState.Open && "9MX4TB" !in rig.repo.state.value.sent }.steady.rows.first { it.ask.id == "9MX4TB" }.state)
    rig.seeded.rejectAsks -= "9MX4TB"
    rig.seeded.answer("9MX4TB", "Wait for the weekend")
    rig.repo.refresh()
    val after = v.until { u -> u.steady.rows.first { it.ask.id == "9MX4TB" }.state is RowState.Answered }
    assertEquals(RowState.Answered(null), after.steady.rows.first { it.ask.id == "9MX4TB" }.state)
  }

  @Test fun `moving an ask to later keeps its row and says until when`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val before = v.loaded()
    val until = Fixtures.now.plusSeconds(3600)
    v.later(before.steady.rows.first { it.ask.id == "9MX4TB" }.ask, until)
    val after = v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Later } }
    assertEquals(before.order(), after.order())
    assertEquals(RowState.Later(until), after.steady.rows.first { it.ask.id == "9MX4TB" }.state)
    v.undoSnooze("9MX4TB")
    assertEquals(RowState.Open, v.until { u -> u.steady.rows.first { it.ask.id == "9MX4TB" }.state == RowState.Open }.steady.rows.first { it.ask.id == "9MX4TB" }.state)
  }

  @Test fun `answering a question sends it and clears it from needs you`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.answer(v.until { u -> u.model.needsYou.any { it.id == "9MX4TB" } }.model.needsYou.first { it.id == "9MX4TB" }, "Yes, tonight")
    assertTrue(v.until { u -> u.model.needsYou.none { it.id == "9MX4TB" } }.model.needsYou.none { it.id == "9MX4TB" })
    rig.repo.flushHeld()
    v.until { u -> u.model.needsYou.none { it.id == "9MX4TB" } && "9MX4TB" !in rig.repo.state.value.held }
    kotlinx.coroutines.withTimeout(5_000) { while (rig.seeded.ask("9MX4TB").status != AskStatus.Answered) kotlinx.coroutines.yield() }
  }

  @Test fun `answering offline queues and tells the person`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.seeded.reachable = false
    val events = java.util.concurrent.CopyOnWriteArrayList<NowEvent>()
    backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.events.collect { events += it } }
    v.answer(v.until { u -> u.model.needsYou.any { it.id == "9MX4TB" } }.model.needsYou.first { it.id == "9MX4TB" }, "Yes, tonight")
    rig.repo.flushHeld()
    assertEquals(1, v.until { it.unsent.isNotEmpty() }.unsent.size)
    kotlinx.coroutines.withTimeout(5_000) { while (events.none { it is NowEvent.Queued }) kotlinx.coroutines.yield() }
    assertEquals(NowEvent.Held("9MX4TB", "Sent to nightly: Yes, tonight"), events.first())
  }

  @Test fun `the filter narrows the list`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.setFilter(NowFilter.NeedsYou)
    val ui = v.until { it.filter == NowFilter.NeedsYou && it.kind == NowScreenKind.Content }
    assertEquals(NowFilter.NeedsYou, ui.filter)
    assertNotNull(ui.model.needsYou.firstOrNull())
  }

  private suspend fun TestScope.digestVm(rig: Fixtures.Rig): NowViewModel {
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.until { it.digest.rows.isNotEmpty() }
    return v
  }

  @Test fun `what is new is one line per project, newest first, built from the events Now already has`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val digest = digestVm(rig).ui.value.digest
    assertEquals(listOf("billing-svc", "home-lab", "docs-site"), digest.rows.map { it.line.project })
    assertEquals(listOf(5, 4, 2), digest.rows.map { it.line.count })
    assertEquals("11 updates in 3 projects", digest.lede)
    assertEquals("Finished: tests green on staging. Published: release notes v2. 3 more.", digest.rows.first().line.summary)
  }

  @Test fun `a project marked seen keeps its line and its place, and the others do not move`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = digestVm(rig)
    v.markSeen("home-lab")
    val ui = v.until { it.digest.undoing == 1 }
    assertEquals(listOf("billing-svc", "home-lab", "docs-site"), ui.digest.rows.map { it.line.project })
    assertEquals(listOf(false, true, false), ui.digest.rows.map { it.seen })
    assertEquals("7 updates in 2 projects", ui.digest.lede)
    assertTrue(rig.seeded.feedSeen.isEmpty())
  }

  @Test fun `mark all seen, then Undo, puts every line back and the hub never hears`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = digestVm(rig)
    v.markAllSeen()
    val seen = v.until { it.digest.undoing == 3 }
    assertTrue(seen.digest.rows.all { it.seen })
    assertEquals(0, seen.digest.projects)
    assertTrue(v.undoSeen())
    val back = v.until { it.digest.undoing == 0 }
    assertTrue(back.digest.rows.none { it.seen })
    assertEquals("11 updates in 3 projects", back.digest.lede)
    rig.repo.flushHeld()
    assertTrue(rig.seeded.feedSeen.isEmpty())
  }

  @Test fun `leaving the screen tells the hub what was marked seen`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = digestVm(rig)
    v.markSeen("docs-site")
    v.until { it.digest.undoing == 1 }
    rig.repo.flushHeld()
    kotlinx.coroutines.withTimeout(5_000) { while (rig.seeded.feedSeen["docs-site"] == null) kotlinx.coroutines.yield() }
    assertEquals(setOf("docs-site"), rig.seeded.feedSeen.keys)
  }

  @Test fun `an update that arrives waits under a line, and Show puts the digest together again`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = digestVm(rig)
    rig.seeded.captureIdea("home-lab", "Try Longhorn again", null)
    rig.repo.refresh()
    val waiting = v.until { it.digest.fresh == 1 }
    assertEquals(listOf("billing-svc", "home-lab", "docs-site"), waiting.digest.rows.map { it.line.project })
    assertEquals(listOf(5, 4, 2), waiting.digest.rows.map { it.line.count })
    v.showUpdates()
    val shown = v.until { it.digest.fresh == 0 }
    assertEquals(listOf("home-lab", "billing-svc", "docs-site"), shown.digest.rows.map { it.line.project })
    assertEquals(5, shown.digest.rows.first().line.count)
  }

  @Test fun `marking a project seen does not hide an update it had not shown`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = digestVm(rig)
    rig.seeded.captureIdea("home-lab", "Try Longhorn again", null)
    rig.repo.refresh()
    v.until { it.digest.fresh == 1 }
    v.markSeen("home-lab")
    val ui = v.until { it.digest.undoing == 1 }
    assertTrue(ui.digest.rows.first { it.line.project == "home-lab" }.seen)
    assertEquals(1, ui.digest.fresh)
  }

  @Test fun `coming back to Now puts the digest together again and drops what was seen`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = digestVm(rig)
    v.markSeen("home-lab")
    v.until { it.digest.undoing == 1 }
    v.leftNow()
    v.enteredNow()
    val ui = v.until { u -> u.digest.rows.none { it.line.project == "home-lab" } }
    assertEquals(listOf("billing-svc", "docs-site"), ui.digest.rows.map { it.line.project })
  }

  @Test fun `the line on Now follows updates that arrive while Now is up, and opening the digest holds from there`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.repo.markSeen(DigestBuilder.lines(DigestBuilder.unseen(rig.repo.state.value)).map { SeenMark(it.project, it.newest.id, it.newest.at) })
    v.show()
    val calm = v.until { it.kind == NowScreenKind.Content }
    assertEquals(0, calm.digestNow.projects)
    rig.seeded.captureIdea("home-lab", "Try Longhorn again", null)
    rig.repo.refresh()
    val now = v.until { it.digestNow.projects == 1 }
    assertEquals("1 update in 1 project", now.digestNow.lede)
    assertEquals(0, now.digest.projects)
    v.openDigest()
    val opened = v.until { it.digest.projects == 1 }
    assertEquals(0, opened.digest.fresh)
  }
}
