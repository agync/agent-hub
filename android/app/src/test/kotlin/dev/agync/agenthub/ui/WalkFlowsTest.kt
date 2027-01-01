package dev.agync.agenthub.ui

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.activity.ComponentActivity
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.AppContainer
import dev.agync.agenthub.data.HubClient
import dev.agync.agenthub.data.HubClientFactory
import dev.agync.agenthub.data.MemoryStore
import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Receipts
import dev.agync.agenthub.model.AudioSample
import dev.agync.agenthub.model.MicKind
import dev.agync.agenthub.nav.Navigator
import dev.agync.agenthub.nav.Route
import dev.agync.agenthub.pairing.SeededPairing
import java.time.Duration
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app on a seeded hub, with faked speech. [confidential] projects are reported so by the hub. */
private class WalkApp(hold: Duration = Duration.ofMillis(200), confidential: Set<String> = emptySet()) {
  val clock = Fixtures.clock()
  val hub = SeededHub(clock)
  val platform = FakePlatform()
  val navigator = Navigator()
  private val client: HubClient =
    object : HubClient by hub {
      override suspend fun projects() = hub.projects().map { if (it.name in confidential) it.copy(confidential = true) else it }
    }
  val container = AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { client }, Fixtures.fmt(), "pixel-phone", holdWindow = hold)
  val kit get() = platform.voice

  init {
    container.registry.add(Fixtures.hub)
  }

  val repo get() = container.repository(Fixtures.hub)
}

/** Walk mode, driven through the real screens and the focus run against the seeded hub, with fakes for speech. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class WalkFlowsTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun locale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private fun waitFor(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node with '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun tap(text: String) = compose.onNode(hasText(text, substring = true) and hasClickAction()).performClick()

  private fun open(app: WalkApp, needs: Int = 4) {
    compose.setContent { AppRoot(app.container, app.platform, app.navigator) }
    compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Now, $needs need you")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithContentDescription("Walk mode: read the asks aloud and answer by voice").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("Walk")).fetchSemanticsNodes().isNotEmpty() }
  }

  /** Allows the mic, passes the check and starts reading. */
  private fun startReading(app: WalkApp, asks: Int = 3, needs: Int = 4) {
    open(app, needs)
    tap("Allow the microphone")
    waitFor("Good for voice")
    tap("Read $asks asks")
    waitFor("Reading 1 of $asks")
  }

  private fun talk() = compose.onNodeWithContentDescription("Answer by voice. Hold to talk.").performClick()

  @Test fun `walk mode gives its reason before asking for the mic, checks the audio, then reads the first ask with captions`() {
    val app = WalkApp()
    open(app)
    waitFor("Walk mode reads your asks aloud")
    assertEquals("the mic is not asked for before the reason", 0, app.platform.micAsked)
    tap("Allow the microphone")
    waitFor("Good for voice")
    assertEquals(1, app.platform.micAsked)
    waitFor("Voice stays on this phone. Only your answer goes to your hub.")
    compose.onNodeWithText("On this phone, English").assertExists()
    tap("Read 3 asks")
    waitFor("Reading 1 of 3")
    assertTrue(app.kit.said.toString(), app.kit.said.first() == "Run the migration on staging.")
    compose.onNode(hasText("Run the migration on staging", substring = true)).assertExists()
    assertTrue("the mic stays shut while an ask is read", app.kit.listeners.isEmpty())
  }

  @Test fun `a voice answer is shown before it goes, and send holds it with the run's undo`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    talk()
    assertTrue(app.kit.listener!!.open)
    app.kit.listener!!.say("approve")
    waitFor("HEARD AS")
    compose.onNodeWithText("Approve").assertExists()
    assertTrue("nothing is held before send", app.repo.state.value.held.isEmpty())
    tap("Send: Approve")
    waitFor("Reading 2 of 3")
    waitFor("Say undo.")
    assertEquals(setOf("7HQ2KD"), app.repo.state.value.held.keys)
    assertTrue(app.kit.said.toString(), "Sent, Approve. Say undo to take it back." in app.kit.said)
    assertEquals(AskStatus.Waiting, runBlocking { app.hub.ask("7HQ2KD") }.status)
  }

  @Test fun `saying send with nothing picked on an approval sends nothing`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    talk()
    app.kit.listener!!.say("send")
    waitFor("Say approve or decline first.")
    assertTrue(app.repo.state.value.held.isEmpty())
    compose.onNodeWithText("Reading 1 of 3").assertExists()
  }

  @Test fun `undo by voice takes the answer back and the ask is read again`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("Reading 2 of 3")
    talk()
    app.kit.listener!!.say("undo")
    waitFor("Reading 1 of 3")
    assertTrue(app.repo.state.value.held.isEmpty())
    assertEquals(2, app.kit.said.count { it == "Run the migration on staging." })
  }

  @Test fun `lifting the finger off Answer by voice closes the mic, though the screen changed under it`() {
    val app = WalkApp()
    startReading(app)
    val talk = compose.onNodeWithContentDescription("Answer by voice. Hold to talk.")
    talk.performTouchInput { down(center) }
    compose.waitUntil(5_000) { app.kit.listener?.open == true }
    waitFor("Listening")
    compose.onNode(hasTestTag("Walk")).performTouchInput { up() }
    compose.waitUntil(5_000) { app.kit.listener!!.stops == 1 }
  }

  private fun heldNudge(app: WalkApp, id: String) = app.repo.state.value.held[id]?.decision?.kind?.nudge

  @Test fun `ask for more context is heard as, shown before it goes, and held with the run's undo on send`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    talk()
    app.kit.listener!!.say("ask for more context")
    waitFor("HEARD AS")
    compose.onNodeWithText("Ask feat-invoices for more context").assertExists()
    assertTrue("nothing is held before send", app.repo.state.value.held.isEmpty())
    tap("Send: Ask for more")
    waitFor("Reading 2 of 3")
    waitFor("Say undo.")
    assertEquals(NudgeAsk.Context, heldNudge(app, "7HQ2KD"))
    assertTrue(app.kit.said.toString(), "Asked feat-invoices for more. Say undo to take it back." in app.kit.said)
    assertTrue("nothing is sent to the hub while it is held", app.hub.nudgesPosted.isEmpty())
  }

  @Test fun `is this still relevant is heard as, and a spoken send holds it`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    talk()
    app.kit.listener!!.say("is this still relevant")
    waitFor("Ask feat-invoices if this still matters")
    assertTrue(app.repo.state.value.held.isEmpty())
    tap("Send: Still relevant?")
    waitFor("Reading 2 of 3")
    assertEquals(NudgeAsk.Relevance, heldNudge(app, "7HQ2KD"))
  }

  @Test fun `more context still reads the context and holds nothing`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    val before = app.kit.said.size
    talk()
    app.kit.listener!!.say("more context")
    compose.waitUntil(5_000) { app.kit.said.size > before }
    assertTrue(app.repo.state.value.held.isEmpty())
    compose.onNodeWithText("Reading 1 of 3").assertExists()
    compose.onNodeWithText("HEARD AS").assertDoesNotExist()
  }

  @Test fun `Say undo takes a nudge back and the ask is read again`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    tap("Still relevant?")
    waitFor("Reading 2 of 3")
    assertEquals(NudgeAsk.Relevance, heldNudge(app, "7HQ2KD"))
    talk()
    app.kit.listener!!.say("undo")
    waitFor("Reading 1 of 3")
    assertTrue(app.repo.state.value.held.isEmpty())
    assertTrue(app.hub.nudgesPosted.isEmpty())
  }

  @Test fun `the two buttons put the ask to its agent, with the undo, and name the ask`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    compose.onNodeWithContentDescription("Ask feat-invoices if this still matters: Run the migration on staging").assertExists()
    compose.onNodeWithContentDescription("Ask feat-invoices for more context: Run the migration on staging").performClick()
    waitFor("Reading 2 of 3")
    assertEquals(NudgeAsk.Context, heldNudge(app, "7HQ2KD"))
    assertTrue(app.kit.said.toString(), "Asked feat-invoices for more. Say undo to take it back." in app.kit.said)
  }

  @Test fun `the buttons are drawn only for an ask that can be put to its agent`() {
    val report = dev.agync.agenthub.model.AudioReport(MicKind.Bluetooth, true, AudioSample(-52.0, false), true)
    val ask = Ask("Q9", AskKind.Question, "docs-sweep", "Which section?", askedAt = Fixtures.now, answers = listOf("Guides", "Reference"))
    fun walk(a: Ask) = dev.agync.agenthub.model.WalkMachine(dev.agync.agenthub.model.SpeakerReads.Titles, zone = java.time.ZoneOffset.UTC, now = { Fixtures.now }).apply { open(true, true); checked(report); start(); shown(a, false) }.state
    val shown = androidx.compose.runtime.mutableStateOf(walk(ask.copy(waitingOn = dev.agync.agenthub.model.WaitingOn.Human)))
    compose.setContent { PhoneFrame(false) { dev.agync.agenthub.ui.screens.WalkScreen(shown.value, null, 1, 0f, dev.agync.agenthub.ui.screens.WalkActions()) } }
    compose.onNodeWithText("Still relevant?").assertExists()
    compose.onNodeWithText("Ask for more context").assertExists()
    shown.value = walk(ask.copy(waitingOn = dev.agync.agenthub.model.WaitingOn.Agent))
    compose.waitForIdle()
    compose.onNodeWithText("Still relevant?").assertDoesNotExist()
    compose.onNodeWithText("Ask for more context").assertDoesNotExist()
  }

  @Test fun `the end screen counts what was answered and what was put to the agent`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("Reading 2 of 3")
    tap("Still relevant?")
    waitFor("Reading 3 of 3")
    compose.onNodeWithContentDescription("End walk mode").performClick()
    waitFor("Walk mode ended")
    waitFor("1 answered, 1 asked the agent. You can stop here.")
  }

  @Test fun `with only nudges the end screen says nothing answered and how many were asked`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    tap("Ask for more context")
    waitFor("Reading 2 of 3")
    compose.onNodeWithContentDescription("End walk mode").performClick()
    waitFor("Nothing answered, 1 asked the agent. You can stop here.")
  }

  @Test fun `in a confidential project a nudge is said by its kind, never the ask's words`() {
    val app = WalkApp(hold = Duration.ofMinutes(1), confidential = setOf("billing-svc"))
    startReading(app)
    talk()
    app.kit.listener!!.say("ask for more")
    waitFor("HEARD AS")
    tap("Send: Ask for more")
    waitFor("Reading 2 of 3")
    assertEquals(NudgeAsk.Context, heldNudge(app, "7HQ2KD"))
    assertTrue(app.kit.said.toString(), "Asked for more. Say undo to take it back." in app.kit.said)
    assertTrue(app.kit.said.toString(), app.kit.said.none { "migration" in it || "staging" in it || "feat-invoices" in it })
  }

  @Test fun `Undo on the end screen takes the answer back and walk mode stays ended`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    startReading(app)
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("Reading 2 of 3")
    compose.onNodeWithContentDescription("End walk mode").performClick()
    waitFor("Walk mode ended")
    val spoken = app.kit.said.size
    tap("Undo")
    compose.waitUntil(5_000) { app.repo.state.value.held.isEmpty() }
    compose.waitForIdle()
    compose.onNodeWithText("Walk mode ended").assertExists()
    assertEquals("nothing is read after the end", spoken, app.kit.said.size)
    assertEquals(AskStatus.Waiting, runBlocking { app.hub.ask("7HQ2KD") }.status)
  }

  @Test fun `with the mic denied it still reads aloud, with the buttons in front and no voice`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    app.platform.micAnswer = false
    open(app)
    tap("Allow the microphone")
    waitFor("Microphone off")
    tap("Read 3 asks")
    waitFor("1 of 3")
    waitFor("Voice answers are off")
    assertTrue(app.kit.said.isNotEmpty())
    compose.onNodeWithContentDescription("Answer by voice. Hold to talk.").assertDoesNotExist()
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("2 of 3")
    assertEquals(setOf("7HQ2KD"), app.repo.state.value.held.keys)
    assertTrue(app.kit.listeners.isEmpty())
  }

  @Test fun `with no headphones the first walk asks what to read on the speaker, and the next one remembers`() {
    val app = WalkApp()
    app.kit.report = app.kit.report.copy(mic = MicKind.Phone, headphones = false)
    open(app)
    tap("Allow the microphone")
    waitFor("No headphones. Read aloud on the speaker?")
    compose.onNode(hasText("Titles only") and hasClickAction()).assertExists()
    tap("Start: titles only")
    waitFor("Read 3 titles")
    assertEquals("titles", app.container.prefs.state.value.speakerReads)
    tap("Read 3 titles")
    waitFor("Reading 1 of 3")
    assertEquals("feat-invoices asks: Run the migration on staging.", app.kit.said.first())
    compose.onNodeWithContentDescription("End walk mode").performClick()
    waitFor("Walk mode ended")
    tap("Done")
    compose.waitUntil(5_000) { app.navigator.current == Route.Now }
    compose.onNodeWithContentDescription("Walk mode: read the asks aloud and answer by voice").performClick()
    waitFor("Titles only, remembered")
    compose.onNodeWithText("No headphones. Read aloud on the speaker?").assertDoesNotExist()
    compose.onNode(hasText("Captions only this time") and hasClickAction()).assertExists()
  }

  @Test fun `too noisy pauses walk mode, and it carries on with buttons`() {
    val app = WalkApp()
    app.kit.report = app.kit.report.copy(sample = AudioSample(-28.0, false))
    open(app)
    tap("Allow the microphone")
    waitFor("Walk mode paused")
    waitFor("Too noisy for voice")
    tap("Check again")
    waitFor("Walk mode paused")
    assertEquals(2, app.kit.checks)
    tap("Continue with buttons")
    waitFor("1 of 3")
    compose.onNodeWithContentDescription("Answer by voice. Hold to talk.").assertDoesNotExist()
  }

  @Test fun `ending walk mode turns off the mic and the speaker and says so`() {
    val app = WalkApp()
    startReading(app)
    talk()
    compose.onNodeWithContentDescription("End walk mode").performClick()
    waitFor("Walk mode ended")
    waitFor("The mic is off. Nothing will be read aloud.")
    assertTrue(app.kit.speaker!!.released)
    assertTrue(app.kit.listener!!.released)
    assertFalse(app.kit.listener!!.open)
    tap("Done")
    compose.waitUntil(5_000) { app.navigator.current == Route.Now }
  }

  @Test fun `the app leaving the screen ends walk mode and lets the engines go`() {
    val app = WalkApp()
    startReading(app)
    talk()
    compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
    compose.waitUntil(2_000) { app.kit.speaker!!.released && app.kit.listener!!.released }
    assertFalse(app.kit.listener!!.open)
  }

  @Test fun `a confidential project is read as an ask in a confidential project`() {
    val app = WalkApp(confidential = setOf("billing-svc"))
    startReading(app)
    assertEquals("An ask in a confidential project.", app.kit.said.first())
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("Reading 2 of 3")
    assertTrue(app.kit.said.toString(), app.kit.said.none { "migration" in it || "staging" in it })
  }

  @Test fun `with nothing waiting it says so and never asks for the mic`() {
    val app = WalkApp()
    runBlocking {
      app.hub.decide("7HQ2KD", true, null)
      app.hub.answer("9MX4TB", "Yes")
      app.hub.answer("DS5REF", "Guides")
    }
    compose.setContent { AppRoot(app.container, app.platform, app.navigator) }
    compose.waitUntil(5_000) { app.repo.state.value.snapshot != null }
    app.navigator.push(Route.Walk)
    waitFor("Nothing to read.")
    assertEquals(0, app.platform.micAsked)
    tap("Back to Now")
    compose.waitUntil(5_000) { app.navigator.current == Route.Now }
  }

  @Test fun `in walk mode every control is named and at least 48 by 48`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    open(app)
    compose.assertEveryControlIsNamedAndBigEnough()
    tap("Allow the microphone")
    waitFor("Good for voice")
    compose.assertEveryControlIsNamedAndBigEnough()
    tap("Read 3 asks")
    waitFor("Reading 1 of 3")
    compose.assertEveryControlIsNamedAndBigEnough()
    talk()
    app.kit.listener!!.say("decline the migration needs a backup first", "decline the migration needs a pickup first")
    waitFor("HEARD AS")
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("backup, unsure. Fix this word").performClick()
    waitFor("Replace \"backup\"")
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("Use pickup").performClick()
    compose.onNodeWithContentDescription("End walk mode").performClick()
    waitFor("Walk mode ended")
    compose.assertEveryControlIsNamedAndBigEnough()
  }

  /** Three docs-writer questions with the same answers join the run, which then reads five asks. */
  private fun postPile(app: WalkApp) {
    listOf("P1" to 30L, "P2" to 20L, "P3" to 10L).forEach { (id, minutes) ->
      app.hub.post(
        Ask(
          id, AskKind.Question, "docs-writer", "Publish $id now?", project = "docs-site", tool = "claude", askedAt = Fixtures.now.minusSeconds(minutes * 60),
          answers = listOf("Publish (recommended)", "Hold", "Later"), receipts = Receipts(session = "docs-writer-s"),
        ),
      )
    }
  }

  /** Reads and answers the two asks ahead of the pile, by tap, so the pile's first ask is on screen. */
  private fun walkToPile(app: WalkApp) {
    postPile(app)
    startReading(app, asks = 5, needs = 7)
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("Reading 2 of 5")
    compose.onNodeWithContentDescription("Answer docs-sweep: Reference").performClick()
    waitFor("Reading 3 of 5")
  }

  @Test fun `an ask in a pile is read with one line saying a tap answers them, and shows one big button`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    walkToPile(app)
    waitFor("Can answer together")
    assertTrue(app.kit.said.toString(), "Two more from docs-writer have the same answers. To answer all three together, tap Answer 3 together." in app.kit.said)
    compose.onNodeWithContentDescription("Answer 3 questions from docs-writer together").assertExists()
  }

  @Test fun `no spoken word sends a pile, and send answers the ask on screen alone`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    walkToPile(app)
    talk()
    app.kit.listener!!.say("answer all three together")
    waitFor("HEARD AS")
    assertTrue("nothing went by voice alone", app.repo.state.value.held.keys.none { it.startsWith("P") })
    compose.onNodeWithContentDescription("Cancel, nothing is sent").performClick()
    talk()
    app.kit.listener!!.say("send")
    waitFor("Reading 4 of 5")
    assertEquals("only the ask on screen was sent", setOf("7HQ2KD", "DS5REF", "P1"), app.repo.state.value.held.keys)
    assertTrue(app.repo.state.value.held.getValue("P1").group == null)
  }

  @Test fun `a tap sends the pile, it is confirmed aloud, and saying undo takes every answer back`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    walkToPile(app)
    compose.onNodeWithContentDescription("Answer 3 questions from docs-writer together").performClick()
    waitFor("docs-site · 3 questions")
    compose.onNode(hasContentDescription("Send to 3 of 3 asks from docs-writer: Publish, recommended")).performClick()
    waitFor("5 answered in 3 decisions. You can stop here.")
    assertEquals(setOf("7HQ2KD", "DS5REF", "P1", "P2", "P3"), app.repo.state.value.held.keys)
    assertTrue(app.kit.said.toString(), "Sent 3 answers, Publish. Undo is on screen." in app.kit.said || "Sent 3 answers, Publish. Say undo to take them back." in app.kit.said)
    compose.onNode(hasText("Undo all") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { app.repo.state.value.held.keys == setOf("7HQ2KD", "DS5REF") }
    listOf("P1", "P2", "P3").forEach { assertEquals(AskStatus.Waiting, runBlocking { app.hub.ask(it) }.status) }
  }

  @Test fun `a confidential pile is offered on screen and never spoken`() {
    val app = WalkApp(hold = Duration.ofMinutes(1), confidential = setOf("docs-site"))
    walkToPile(app)
    waitFor("Can answer together")
    assertTrue(app.kit.said.toString(), app.kit.said.none { "together" in it || "docs-writer" in it })
  }

  @Test fun `in walk mode the pile offer and its sheet are named and at least 48 by 48`() {
    val app = WalkApp(hold = Duration.ofMinutes(1))
    walkToPile(app)
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("Answer 3 questions from docs-writer together").performClick()
    waitFor("docs-site · 3 questions")
    compose.assertEveryControlIsNamedAndBigEnough()
  }

  @Test fun `voice settings triggers download, cancel, delete, and retry callbacks for model packs`() {
    val models = androidx.compose.runtime.mutableStateOf(dev.agync.agenthub.model.VoiceModelsState())
    val downloads = mutableListOf<dev.agync.agenthub.model.ModelPackId>()
    val cancels = mutableListOf<dev.agync.agenthub.model.ModelPackId>()
    val deletes = mutableListOf<dev.agync.agenthub.model.ModelPackId>()
    compose.setContent {
      PhoneFrame(false) {
        dev.agync.agenthub.ui.screens.VoiceSettingsScreen(
          info = dev.agync.agenthub.voice.VoiceInfo("Not on this phone", "The phone's own voice, offline"),
          prefs = dev.agync.agenthub.data.DevicePrefs(speakerReads = "titles"),
          onBack = {},
          onSpeed = {},
          onSpeaker = {},
          onListenAfter = {},
          modelsState = models.value,
          onDownloadModel = { downloads += it },
          onCancelModel = { cancels += it },
          onDeleteModel = { deletes += it },
        )
      }
    }
    waitFor("Not downloaded, ~126 MB")
    waitFor("Not downloaded, ~34 MB")
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("Download Kokoro English").performClick()
    compose.onNodeWithContentDescription("Download TinyASR English").performClick()
    assertEquals(listOf(dev.agync.agenthub.model.ModelPackId.KokoroEn, dev.agync.agenthub.model.ModelPackId.TinyAsrEn), downloads)

    models.value = dev.agync.agenthub.model.VoiceModelsState(
      kokoro = dev.agync.agenthub.model.ModelState.Downloading(49L * 1024 * 1024, 98L * 1024 * 1024),
      tinyAsr = dev.agync.agenthub.model.ModelState.Failed("Network timeout"),
    )
    compose.waitForIdle()
    waitFor("Downloading 50%")
    waitFor("Network timeout")
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("Cancel Kokoro English download").performClick()
    compose.onNodeWithContentDescription("Retry TinyASR English download").performClick()
    assertEquals(listOf(dev.agync.agenthub.model.ModelPackId.KokoroEn), cancels)
    assertEquals(dev.agync.agenthub.model.ModelPackId.TinyAsrEn, downloads.last())

    models.value = dev.agync.agenthub.model.VoiceModelsState(
      kokoro = dev.agync.agenthub.model.ModelState.Ready(98L * 1024 * 1024),
      tinyAsr = dev.agync.agenthub.model.ModelState.Extracting,
    )
    compose.waitForIdle()
    waitFor("Downloaded, 98 MB")
    waitFor("Unpacking...")
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("Delete Kokoro English").performClick()
    waitFor("Delete Kokoro English?")
    assertTrue("delete waits for dialog confirmation", deletes.isEmpty())
    compose.onNodeWithText("Cancel").performClick()
    assertTrue(deletes.isEmpty())
    compose.onNodeWithContentDescription("Delete Kokoro English").performClick()
    waitFor("Delete Kokoro English?")
    compose.onNode(hasText("Delete") and !hasContentDescription("Delete Kokoro English")).performClick()
    assertEquals(listOf(dev.agync.agenthub.model.ModelPackId.KokoroEn), deletes)
  }

  @Test fun `voice picker selects and previews Kokoro voices when ready and disables them before download`() {
    val models = androidx.compose.runtime.mutableStateOf(dev.agync.agenthub.model.VoiceModelsState())
    val selectedTts = mutableListOf<Pair<dev.agync.agenthub.model.TtsEngine, String>>()
    val previews = mutableListOf<String>()
    compose.setContent {
      PhoneFrame(false) {
        dev.agync.agenthub.ui.screens.VoiceSettingsScreen(
          info = dev.agync.agenthub.voice.VoiceInfo("English, on this phone", "The phone's own voice, offline"),
          prefs = dev.agync.agenthub.data.DevicePrefs(speakerReads = "titles", ttsEngine = "kokoro", ttsVoiceId = "af_bella"),
          onBack = {},
          onSpeed = {},
          onSpeaker = {},
          onListenAfter = {},
          modelsState = models.value,
          onSelectTts = { engine, voiceId -> selectedTts += engine to voiceId },
          onPreviewVoice = { previews += it },
        )
      }
    }
    compose.onNodeWithContentDescription("Change voice").performClick()
    waitFor("Download Kokoro first")
    compose.onNodeWithContentDescription("Preview Bella").assertDoesNotExist()
    compose.onNodeWithText("Phone default").performClick()
    assertEquals(listOf(dev.agync.agenthub.model.TtsEngine.System to "af_bella"), selectedTts)

    models.value = dev.agync.agenthub.model.VoiceModelsState(
      kokoro = dev.agync.agenthub.model.ModelState.Ready(98L * 1024 * 1024),
    )
    compose.waitForIdle()
    compose.onNodeWithContentDescription("Change voice").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Preview Bella")).fetchSemanticsNodes().isNotEmpty() }
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithContentDescription("Preview Bella").performClick()
    assertEquals(listOf("af_bella"), previews)
    compose.onNodeWithText("Emma").performScrollTo().performClick()
    assertEquals(dev.agync.agenthub.model.TtsEngine.Kokoro to "bf_emma", selectedTts.last())
  }

  @Test fun `speech pack engine chips appear when TinyASR is ready and invoke onSelectStt`() {
    val models = androidx.compose.runtime.mutableStateOf(dev.agync.agenthub.model.VoiceModelsState())
    val selectedStt = mutableListOf<dev.agync.agenthub.model.SttEngine>()
    compose.setContent {
      PhoneFrame(false) {
        dev.agync.agenthub.ui.screens.VoiceSettingsScreen(
          info = dev.agync.agenthub.voice.VoiceInfo("TinyASR, on this phone", "The phone's own voice, offline"),
          prefs = dev.agync.agenthub.data.DevicePrefs(speakerReads = "titles", sttEngine = "tinyasr"),
          onBack = {},
          onSpeed = {},
          onSpeaker = {},
          onListenAfter = {},
          modelsState = models.value,
          onSelectStt = { selectedStt += it },
        )
      }
    }
    compose.onNodeWithText("TinyASR").assertDoesNotExist()
    models.value = dev.agync.agenthub.model.VoiceModelsState(
      tinyAsr = dev.agync.agenthub.model.ModelState.Ready(34L * 1024 * 1024),
    )
    compose.waitForIdle()
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNodeWithText("Phone default").performClick()
    compose.onNodeWithText("TinyASR").performClick()
    assertEquals(listOf(dev.agync.agenthub.model.SttEngine.System, dev.agync.agenthub.model.SttEngine.TinyAsr), selectedStt)
  }
}
