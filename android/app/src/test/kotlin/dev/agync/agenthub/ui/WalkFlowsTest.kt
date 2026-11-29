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
import dev.agync.agenthub.model.AskStatus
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

  private fun open(app: WalkApp) {
    compose.setContent { AppRoot(app.container, app.platform, app.navigator) }
    compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Now, 4 need you")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithContentDescription("Walk mode: read the asks aloud and answer by voice").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("Walk")).fetchSemanticsNodes().isNotEmpty() }
  }

  /** Allows the mic, passes the check and starts reading. */
  private fun startReading(app: WalkApp) {
    open(app)
    tap("Allow the microphone")
    waitFor("Good for voice")
    tap("Read 3 asks")
    waitFor("Reading 1 of 3")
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
}
