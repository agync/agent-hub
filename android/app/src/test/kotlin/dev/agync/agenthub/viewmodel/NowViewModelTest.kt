package dev.agync.agenthub.viewmodel

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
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
import org.junit.Rule
import org.junit.Test

class NowViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private fun vm(rig: Fixtures.Rig) = NowViewModel(rig.repo, Fixtures.fmt(), rig.clock)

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

  @Test fun `an answered ask keeps its row and place, and says what was sent`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    val before = v.loaded()
    val ask = before.steady.rows.first { it.ask.id == "9MX4TB" }.ask
    v.answer(ask, "Yes, tonight")
    val after = v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Answered } }
    assertEquals(before.order(), after.order())
    assertEquals(Sent("Yes, tonight", Fixtures.now), (after.steady.rows.first { it.ask.id == "9MX4TB" }.state as RowState.Answered).sent)
    assertTrue(after.model.needsYou.none { it.id == "9MX4TB" })
  }

  /** Moves the clock a minute and waits for the screen to show it, so a rebuild that was going to happen has happened. */
  private suspend fun NowViewModel.settle(rig: Fixtures.Rig): NowUi {
    rig.clock.at = rig.clock.at.plusSeconds(60)
    tickClock()
    return until { it.now == rig.clock.at }
  }

  private suspend fun answered(v: NowViewModel): NowUi {
    v.answer(v.loaded().steady.rows.first { it.ask.id == "9MX4TB" }.ask, "Yes, tonight")
    return v.until { u -> u.steady.rows.any { it.ask.id == "9MX4TB" && it.state is RowState.Answered } }
  }

  @Test fun `coming back to a screen that never left keeps the answered row`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    answered(v)
    v.enteredNow()
    assertTrue(v.settle(rig).order().contains("9MX4TB"))
  }

  @Test fun `leaving Now and coming back drops the answered row`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    answered(v)
    v.leftNow()
    v.enteredNow()
    assertTrue(v.until { u -> "9MX4TB" !in u.order() }.order().none { it == "9MX4TB" })
  }

  @Test fun `pull to refresh drops the answered row, a plain refresh does not`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    answered(v)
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
    v.until { it.unsent.isNotEmpty() }
    v.show()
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
    val before = answered(v)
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
    assertEquals(RowState.Open, v.until { true }.steady.rows.first { it.ask.id == "9MX4TB" }.state)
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
  }

  @Test fun `answering offline queues and tells the person`() = runTest {
    val rig = Fixtures.rig()
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    rig.seeded.reachable = false
    val events = mutableListOf<NowEvent>()
    val job = backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.events.collect { events += it } }
    v.answer(v.until { u -> u.model.needsYou.any { it.id == "9MX4TB" } }.model.needsYou.first { it.id == "9MX4TB" }, "Yes, tonight")
    job.cancel()
    assertTrue(events.single() is NowEvent.Queued)
    assertEquals(1, v.until { it.unsent.isNotEmpty() }.unsent.size)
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
}
