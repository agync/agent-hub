package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Receipts
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A pile offered inside a focus run: answered together, held together, and undone together. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PileRunViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val store = ViewModelStore()
  private var made = 0

  private fun TestScope.vm(rig: Fixtures.Rig): NowViewModel =
    ViewModelProvider.create(store, viewModelFactory { initializer { NowViewModel(rig.repo, Fixtures.fmt(), rig.clock, StandardTestDispatcher(testScheduler)) } })["pile-${made++}", NowViewModel::class]

  @After fun clear() = store.clear()

  private suspend fun NowViewModel.until(p: (NowUi) -> Boolean): NowUi = ui.first(p)

  private fun TestScope.watch(v: NowViewModel) {
    backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.ui.collect {} }
  }

  private fun docs(id: String, minutes: Long) =
    Ask(
      id, AskKind.Question, "docs-writer", "Publish $id now?", project = "docs-site", tool = "claude", askedAt = Fixtures.now.minusSeconds(minutes * 60),
      answers = listOf("Publish (recommended)", "Hold", "Later"), receipts = Receipts(session = "docs-writer-s"),
    )

  /** Sends what is held and lets the sends finish: the repository holds and sends on the test's scheduler. */
  private fun TestScope.flush(rig: Fixtures.Rig) {
    rig.repo.flushHeld()
    runCurrent()
  }

  private suspend fun Fixtures.Rig.hubAsk(id: String) = seeded.ask(id)

  private val earlier = setOf("7HQ2KD", "DS5REF")

  private fun Fixtures.Rig.heldNow() = repo.state.value.held.keys - earlier

  /** The seeded hub, with three same-shaped questions from docs-writer among the run's five. */
  private suspend fun TestScope.inRun(): Triple<Fixtures.Rig, NowViewModel, NowUi> {
    val rig = Fixtures.rig(backgroundScope)
    listOf(docs("P1", 30), docs("P2", 20), docs("P3", 10)).forEach(rig.seeded::post)
    val v = vm(rig)
    watch(v)
    rig.repo.refresh()
    v.until { it.offer != null }
    v.startRun(quick = false)
    var ui = v.until { it.run != null }
    // The approval and the docs-sweep question come first; answering them brings the run to the pile.
    v.runDecide(ui.run!!.current!!, approve = true, note = null)
    rig.clock.at = rig.clock.at.plusSeconds(1)
    ui = v.until { it.run?.current?.id == "DS5REF" }
    v.runAnswer(ui.run!!.current!!, "Guides")
    ui = v.until { it.run?.current?.id == "P1" }
    // The newest hold is the pile's: the earlier two were given a moment before it.
    rig.clock.at = rig.clock.at.plusSeconds(1)
    return Triple(rig, v, ui)
  }

  @Test fun `the run offers the pile on its first ask, with every ask it covers`() = runTest {
    val (_, _, ui) = inRun()
    assertEquals(listOf("P1", "P2", "P3"), ui.run!!.pile!!.asks.map { it.id })
    assertEquals("Publish", ui.run.pile.pick!!.label)
  }

  @Test fun `answering the pile holds every answer, and the run moves past all of them`() = runTest {
    val (rig, v, ui) = inRun()
    assertTrue(v.runAnswerPile(ui.run!!.pile!!.asks, "Publish"))
    val after = v.until { it.run?.done?.answered?.size == 5 }
    assertEquals(setOf("P1", "P2", "P3"), rig.heldNow())
    assertEquals("nothing has left the phone", AskStatus.Waiting, rig.hubAsk("P1").status)
    assertEquals("Sent to docs-writer: 3 answers, Publish", after.run!!.undo!!.message)
    assertEquals("5 done in 3 decisions. You can stop here.", after.run.done!!.headline)
    flush(rig)
    listOf("P1", "P2", "P3").forEach { id ->
      assertEquals(AskStatus.Answered, rig.hubAsk(id).status)
      assertEquals("answered docs-writer: Publish (recommended)", rig.hubAsk(id).decidedWith)
    }
  }

  @Test fun `undo on the bar takes the whole pile back, and the pile is offered again`() = runTest {
    val (rig, v, ui) = inRun()
    v.runAnswerPile(ui.run!!.pile!!.asks, "Publish")
    // The bar already offers the earlier answer's undo; it is the pile's once the run has been built again.
    val held = v.until { it.run?.undo?.askId in setOf("P1", "P2", "P3") }
    assertTrue(v.undo(held.run!!.undo!!.askId))
    val back = v.until { it.run?.current?.id == "P1" }
    assertEquals("the two answers given before the pile are still held", "DS5REF", back.run!!.undo!!.askId)
    assertEquals(listOf("P1", "P2", "P3"), back.run.pile!!.asks.map { it.id })
    assertTrue(rig.heldNow().isEmpty())
    flush(rig)
    listOf("P1", "P2", "P3").forEach { id -> assertEquals(AskStatus.Waiting, rig.hubAsk(id).status) }
  }

  @Test fun `an ask left out stays in the run to be answered on its own`() = runTest {
    val (rig, v, ui) = inRun()
    val pile = ui.run!!.pile!!
    assertTrue(v.runAnswerPile(pile.asks.filter { it.id != "P2" }, "Publish"))
    val after = v.until { it.run?.current?.id == "P2" }
    assertEquals(setOf("P1", "P3"), rig.heldNow())
    assertNull("one ask is no pile", after.run!!.pile)
    assertEquals("Sent to docs-writer: 2 answers, Publish", after.run.undo!!.message)
    v.runAnswer(after.run.current!!, "Hold")
    val done = v.until { it.run?.done?.answered?.size == 5 }.run!!.done!!
    assertEquals(listOf("7HQ2KD", "DS5REF", "P1", "P2", "P3"), done.answered.map { it.first.id }.sorted())
    assertEquals("5 done in 4 decisions. You can stop here.", done.headline)
  }

  @Test fun `leaving all out sends nothing`() = runTest {
    val (rig, v, _) = inRun()
    assertFalse(v.runAnswerPile(emptyList(), "Publish"))
    assertTrue(rig.heldNow().isEmpty())
  }

  @Test fun `an answer the label does not name is refused whole`() = runTest {
    val (rig, v, ui) = inRun()
    assertFalse(v.runAnswerPile(ui.run!!.pile!!.asks, "Not an option"))
    assertTrue(rig.heldNow().isEmpty())
  }

  @Test fun `an ask answered elsewhere meanwhile drops out of the pile`() = runTest {
    val (rig, v, ui) = inRun()
    rig.seeded.answer("P2", "Hold")
    rig.repo.refresh()
    val after = v.until { it.run?.pile?.asks?.map { a -> a.id } == listOf("P1", "P3") }
    assertNotNull(after.run!!.pile)
  }

  @Test fun `an answer of the pile the hub turns down is named, and the others stay sent`() = runTest {
    val (rig, v, ui) = inRun()
    val events = mutableListOf<NowEvent>()
    backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.events.collect { events += it } }
    rig.seeded.rejectAsks += "P2"
    v.runAnswerPile(ui.run!!.pile!!.asks, "Publish")
    flush(rig)
    assertEquals(AskStatus.Answered, rig.hubAsk("P1").status)
    assertEquals(AskStatus.Answered, rig.hubAsk("P3").status)
    assertEquals(AskStatus.Waiting, rig.hubAsk("P2").status)
    assertEquals(listOf(NowEvent.Refused("The hub did not accept your answer to “Publish P2 now?”")), events.filterIsInstance<NowEvent.Refused>())
  }

  @Test fun `two answers of the pile that fail are named in one message`() = runTest {
    val (rig, v, ui) = inRun()
    val events = mutableListOf<NowEvent>()
    backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { v.events.collect { events += it } }
    rig.seeded.rejectAsks += setOf("P1", "P2")
    v.runAnswerPile(ui.run!!.pile!!.asks, "Publish")
    flush(rig)
    val message = events.filterIsInstance<NowEvent.Refused>().last().what
    assertTrue(message, message.startsWith("The hub did not accept 2 answers: ") && "“Publish P1 now?”" in message && "“Publish P2 now?”" in message)
  }

  @Test fun `walk mode's undo takes back the newest pile whole`() = runTest {
    val (rig, v, ui) = inRun()
    v.runAnswerPile(ui.run!!.pile!!.asks, "Publish")
    assertTrue(v.undoLatest())
    assertTrue(rig.heldNow().isEmpty())
  }
}
