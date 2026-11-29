package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.Refusal
import dev.agync.agenthub.data.HubRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ItemViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val store = ViewModelStore()
  private var made = 0

  // Held in a store, as an activity holds them, so each test can end them as the activity would.
  private fun vm(rig: Fixtures.Rig, id: String): ItemViewModel =
    ViewModelProvider.create(store, viewModelFactory { initializer { ItemViewModel(rig.repo, id, Fixtures.fmt(), rig.clock) } })["item-${made++}", ItemViewModel::class]

  /** Ends every view model while the test's main dispatcher is still set. */
  @After fun clear() = store.clear()

  private fun TestScope.collect(v: ItemViewModel, into: MutableList<ItemEvent>) = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { v.events.collect { into += it } }

  @Test fun `an approval is open with its position and the next ask`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    rig.repo.snooze("DS5REF")
    val ui = vm(rig, "7HQ2KD").ui.value as ItemUi.Open
    assertEquals(3, ui.total)
    assertTrue(ui.position in 1..3)
    assertTrue(ui.next != null)
  }

  @Test fun `approving holds the decision, opens the next ask, and sends it after the window`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val v = vm(rig, "7HQ2KD")
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.decide(true, "go ahead")
    job.cancel()
    val done = events.single() as ItemEvent.Done
    assertEquals(false, done.queued)
    assertTrue(done.nextAskId != null)
    assertEquals(dev.agync.agenthub.model.AskStatus.Waiting, rig.seeded.ask("7HQ2KD").status)
    advanceTimeBy(HubRepository.HOLD.toMillis() + 1)
    runCurrent()
    assertTrue(v.ui.value is ItemUi.Resolved)
  }

  @Test fun `the next ask follows the steady list, not newest first`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val ui = vm(rig, "7HQ2KD").ui.value as ItemUi.Open
    assertEquals("DS5REF", ui.next?.id)
    assertEquals(1, ui.position)
  }

  @Test fun `the next ask is the one below it on the list, and the top after the last`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    assertEquals("JN3STU", (vm(rig, "DS5REF").ui.value as ItemUi.Open).next?.id)
    assertEquals("7HQ2KD", (vm(rig, "9MX4TB").ui.value as ItemUi.Open).next?.id)
  }

  @Test fun `the next ask follows the order Now holds when it has one`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val ui =
      ViewModelProvider.create(store, viewModelFactory { initializer { ItemViewModel(rig.repo, "7HQ2KD", Fixtures.fmt(), rig.clock) { listOf("7HQ2KD", "9MX4TB", "DS5REF") } } })["ordered", ItemViewModel::class]
        .ui.value as ItemUi.Open
    assertEquals("9MX4TB", ui.next?.id)
  }

  @Test fun `an answer typed offline waits and the screen shows the queued state`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    rig.seeded.reachable = false
    val v = vm(rig, "9MX4TB")
    v.answer("Yes, tonight. Start after 22:00.")
    rig.repo.flushHeld()
    runCurrent()
    val q = v.ui.value as ItemUi.Queued
    assertEquals("Yes, tonight. Start after 22:00.", q.queued.text)
  }

  @Test fun `a refusal turns the screen into the refused state and keeps the text to copy`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    rig.seeded.refuseNext = Refusal.AnsweredElsewhere(Fixtures.now, "Wait for the weekend")
    val v = vm(rig, "9MX4TB")
    v.answer("Yes, tonight")
    rig.repo.flushHeld()
    runCurrent()
    val r = v.ui.value as ItemUi.Refused
    assertEquals("Yes, tonight", r.queued.text)
    assertEquals(Refusal.AnsweredElsewhere(Fixtures.now, "Wait for the weekend"), r.refusal)
    v.discardQueued()
    assertTrue(v.ui.value is ItemUi.Open || v.ui.value is ItemUi.Resolved)
  }

  @Test fun `an ask decided elsewhere opens as resolved`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    rig.seeded.decide("7HQ2KD", true, null)
    rig.repo.refresh()
    val ui = vm(rig, "7HQ2KD").ui.value as ItemUi.Resolved
    assertEquals(3, ui.stillNeedYou)
  }

  @Test fun `an unknown ask is missing`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    assertEquals(ItemUi.Missing, vm(rig, "nope").ui.value)
  }

  @Test fun `snoozing says until when and hides the verb`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val v = vm(rig, "9MX4TB")
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.snooze()
    job.cancel()
    assertEquals(Fixtures.now.plusSeconds(3600), (events.single() as ItemEvent.Snoozed).until)
    assertEquals(Fixtures.now.plusSeconds(3600), (v.ui.value as ItemUi.Open).snoozedUntil)
  }

  @Test fun `a blank reply is not sent`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val v = vm(rig, "9MX4TB")
    v.answer("   ")
    assertTrue(v.ui.value is ItemUi.Open)
    assertNull(rig.repo.queuedFor("9MX4TB"))
  }

  @Test fun `approving a joining ask can grant the confidential project it asked for`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val v = vm(rig, "JN3STU")
    v.admit(true, "studio-mac", setOf("space-a"))
    assertEquals("studio-mac", rig.seeded.members().first { it.name == "studio-mac" && !it.pending }.name)
    assertEquals("space-a", rig.seeded.members().first { it.name == "studio-mac" && !it.pending }.grants.single().project)
  }

  private suspend fun idea(rig: Fixtures.Rig): String {
    rig.seeded.captureIdea("home-lab", "Try Longhorn", null)
    rig.repo.refresh()
    return rig.repo.state.value.snapshot!!.asks.first { it.kind == dev.agync.agenthub.model.AskKind.Idea }.id
  }

  @Test fun `resolving an idea closes it and leaves the screen`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = vm(rig, idea(rig))
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.resolveIdea()
    job.cancel()
    assertTrue(events.single() is ItemEvent.Done)
    assertEquals(dev.agync.agenthub.model.AskStatus.Resolved, (v.ui.value as ItemUi.Resolved).ask.status)
  }

  @Test fun `a note on an idea keeps it open and says it was noted`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val v = vm(rig, idea(rig))
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.replyIdea("  Check the disks first ")
    job.cancel()
    assertEquals(listOf<ItemEvent>(ItemEvent.Noted), events)
    assertTrue(v.ui.value is ItemUi.Open)
    assertEquals("Check the disks first", rig.seeded.ideaNotes.single().second)
  }

  @Test fun `a refused approval tells the person to use the web app`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    rig.seeded.refuseAdmitFromPhone = true
    val v = vm(rig, "JN3STU")
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.admit(true, "studio-mac", emptySet())
    job.cancel()
    val failed = events.single() as ItemEvent.Failed
    assertTrue(failed.message, failed.message.contains("web app"))
    assertTrue(v.ui.value is ItemUi.Open)
  }

  private fun waitingFollowUpAsk(id: String, session: String? = null, sessionName: String? = null) =
    dev.agync.agenthub.model.Ask(
      id = id, kind = dev.agync.agenthub.model.AskKind.Question, agent = "docs-sweep", sentence = "Which port?", askedAt = Fixtures.now.minusSeconds(3600),
      status = dev.agync.agenthub.model.AskStatus.Answered, decidedAt = Fixtures.now.minusSeconds(3000), decidedWith = "8080 (recommended)", decidedBy = "human",
      receipts = dev.agync.agenthub.model.Receipts(session = session, sessionName = sessionName, eventId = id),
    )

  @Test fun `an answer sent from this phone is told as sent from this phone, not as decided on another device`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.repo.refresh()
    val v = vm(rig, "9MX4TB")
    v.answer("Yes, tonight")
    advanceTimeBy(HubRepository.HOLD.toMillis() + 1)
    runCurrent()
    val ui = v.ui.value as ItemUi.Resolved
    assertEquals("Answered from this phone at 14:32", ui.answeredLine)
    assertEquals("Answered", ui.status)
    assertTrue(ui.followable)
  }

  @Test fun `an old answered ask opens by its id with its thread, the first ask left to the title`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    val ui = vm(rig, "RL14").ui.value as ItemUi.Resolved
    assertEquals("Answered by you at 14:02", ui.answeredLine)
    assertEquals("Answered, followed up", ui.status)
    assertEquals(listOf("Cut it", "wait for #88", "holding, #88 lands about 2h", "asks: Cut without #89?", "yes"), ui.rows.map { it.text })
    assertEquals(listOf("14:02", "14:09", "14:11", "14:17", "14:22"), ui.rows.map { it.at })
    assertEquals("Delivered 14:10, given to the agent", ui.rows[1].status)
    assertEquals(listOf(false, false, false, true, true), ui.rows.map { it.nested })
    assertEquals("Cut 1.4 today?" to "You followed up at 14:09: wait for #88", ui.quote)
  }

  @Test fun `a follow-up is sent under its key, shows as sent and not yet given, and the ask reads followed up`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.seeded.archive(waitingFollowUpAsk("Q1"))
    val v = vm(rig, "Q1")
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.followUp("Use 9090 instead", "k-1")
    job.cancel()
    assertEquals(listOf<ItemEvent>(ItemEvent.FollowedUp(queued = false)), events)
    assertEquals(listOf(Triple("Q1", "Use 9090 instead", "k-1")), rig.seeded.followUpsPosted)
    val ui = v.ui.value as ItemUi.Resolved
    assertEquals("Answered, followed up", ui.status)
    assertEquals("Sent, not yet given to the agent", ui.rows.last().status)
  }

  @Test fun `a follow-up offline waits on the phone and the ask already reads followed up`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.seeded.archive(waitingFollowUpAsk("Q1"))
    val v = vm(rig, "Q1")
    rig.seeded.reachable = false
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.followUp("Use 9090 instead", "k-1")
    job.cancel()
    assertEquals(listOf<ItemEvent>(ItemEvent.FollowedUp(queued = true)), events)
    val ui = v.ui.value as ItemUi.Resolved
    assertEquals("Answered, followed up", ui.status)
    assertEquals(dev.agync.agenthub.model.FollowUps.WAITING, ui.rows.last().status)
    assertEquals("k-1", ui.rows.last().pendingKey)
    v.dropFollowUp("k-1")
    assertEquals("Answered", (v.ui.value as ItemUi.Resolved).status)
  }

  @Test fun `a follow-up the hub refuses says why and leaves the screen as it was`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.seeded.archive(waitingFollowUpAsk("Q1"))
    rig.seeded.prunedAsks += "Q1"
    val v = vm(rig, "Q1")
    val events = mutableListOf<ItemEvent>()
    val job = collect(v, events)
    v.followUp("Use 9090 instead", "k-1")
    job.cancel()
    val failed = events.single() as ItemEvent.Failed
    assertTrue(failed.message, failed.message.contains("pruned"))
    assertEquals("Answered", (v.ui.value as ItemUi.Resolved).status)
  }

  @Test fun `a follow-up to a session that ended says it is given when the session resumes`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.seeded.archive(waitingFollowUpAsk("Q1", session = "01JDQ8AB"))
    val v = vm(rig, "Q1")
    v.followUp("Use 9090 instead", "k-1")
    val ui = v.ui.value as ItemUi.Resolved
    assertEquals("Sent, given to the agent when feat-invoices/migrations resumes", ui.rows.last().status)
  }

  @Test fun `a linked ask that waits shows what it follows and the thread before it`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.seeded.addLinkedAsk()
    rig.repo.refresh()
    val ui = vm(rig, "RL16").ui.value as ItemUi.Open
    assertEquals("re: Cut 1.4 today?", dev.agync.agenthub.model.AskText.reLine(ui.ask))
    assertEquals("asked: Cut 1.4 today?", ui.rows.first().text)
    assertEquals(6, ui.rows.size)
  }

  @Test fun `a follow-up the hub refused later does not make the ask read followed up`() = runTest {
    val rig = Fixtures.rig(backgroundScope)
    rig.seeded.archive(waitingFollowUpAsk("Q1"))
    val v = vm(rig, "Q1")
    rig.seeded.reachable = false
    v.followUp("too late", "k-1")
    rig.seeded.prunedAsks += "Q1"
    rig.seeded.reachable = true
    rig.repo.refresh()
    val ui = v.ui.value as ItemUi.Resolved
    assertEquals("Answered", ui.status)
    assertEquals("Not sent: the session was pruned. Nothing would read this.", ui.rows.last().status)
  }
}
