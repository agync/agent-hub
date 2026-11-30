package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.click
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.AppContainer
import dev.agync.agenthub.data.HubClientFactory
import dev.agync.agenthub.data.MemoryStore
import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.nav.Navigator
import dev.agync.agenthub.nav.Route
import dev.agync.agenthub.pairing.SeededPairing
import java.time.Duration
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class NudgePhone(val clock: Fixtures.MutableClock = Fixtures.clock(), val hub: SeededHub = SeededHub(clock), hold: Duration = Duration.ofMillis(200)) {
  val platform = FakePlatform()
  val navigator = Navigator()
  val container = AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { hub }, Fixtures.fmt(), "pixel-phone", holdWindow = hold)

  init { container.registry.add(Fixtures.hub) }

  val repo get() = container.repository(Fixtures.hub)
}

/** Asking the agent for more, or whether an ask still matters, through the real screens against the seeded hub. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class NudgeFlowsTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun locale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private val sweep = "Which section should the API reference live under?"
  private val k3s = "Upgrade k3s to 1.31 tonight?"

  private fun show(app: NudgePhone) = compose.setContent { AppRoot(app.container, app.platform, app.navigator) }

  private fun waitFor(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = true, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node with '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun waitForDesc(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node described '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun gone(text: String) = compose.onAllNodes(hasText(text, substring = true, ignoreCase = true)).fetchSemanticsNodes().isEmpty()

  private fun startRun(label: String) {
    waitForDesc("Now, 4 need you")
    // The list is built off the main thread, so the badge can be up before the offer is.
    compose.waitUntil(5_000) { compose.onAllNodes(hasText(label, substring = true) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    compose.onNode(hasText(label, substring = true) and hasClickAction()).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("Run")).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) {
    compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
    compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(matcher)
  }

  private fun status(app: NudgePhone, id: String) = runBlocking { app.hub.ask(id) }

  private fun inSheet(desc: String) = compose.onNode(hasContentDescription(desc) and hasAnyAncestor(hasTestTag("Quick sheet")))

  // The focus run

  @Test fun `a run's question has a Not ready to answer group under its answers, with two named rows`() {
    val app = NudgePhone()
    show(app)
    startRun("The quick one")
    waitFor("Not ready to answer")
    compose.onNodeWithText("Still relevant?").assertExists()
    compose.onNodeWithText("Ask for more context").assertExists()
    compose.onNodeWithContentDescription("Ask docs-sweep if this still matters: $sweep").assertExists()
    compose.onNodeWithContentDescription("Ask docs-sweep for more context: $sweep").assertExists()
    val answers = compose.onNodeWithContentDescription("Answer docs-sweep: Guides").fetchSemanticsNode().boundsInRoot.bottom
    val group = compose.onNodeWithContentDescription("Ask docs-sweep if this still matters: $sweep").fetchSemanticsNode().boundsInRoot.top
    assertTrue("the group sits under the answers", group > answers)
    compose.assertEveryControlIsNamedAndBigEnough()
  }

  @Test fun `an approval has the group under its note field`() {
    val app = NudgePhone()
    show(app)
    startRun("All 3")
    waitFor("1 of 3")
    val note = compose.onNodeWithContentDescription("Note for feat-invoices").fetchSemanticsNode().boundsInRoot.bottom
    val group = compose.onNodeWithContentDescription("Ask feat-invoices for more context: Run the migration on staging").fetchSemanticsNode().boundsInRoot.top
    assertTrue(group > note)
    compose.onNodeWithText("Not ready to answer", ignoreCase = true).assertExists()
  }

  @Test fun `the reply row's field says Your answer, since text typed there answers the ask`() {
    val app = NudgePhone()
    show(app)
    startRun("The quick one")
    compose.onNodeWithText("Reply in my own words").performClick()
    waitFor("Your answer")
    assertTrue(gone("Your reply"))
  }

  @Test fun `Still relevant is one tap, the run moves on, the bar says what was asked with an Undo, and the hub is told after the window`() {
    val app = NudgePhone()
    show(app)
    startRun("All 3")
    waitFor("1 of 3")
    compose.onNodeWithContentDescription("Later, on this phone").performClick()
    compose.onNode(hasText("In 1 hour") and hasClickAction()).performClick()
    waitFor("2 of 3")
    compose.onNodeWithContentDescription("Ask docs-sweep if this still matters: $sweep").performClick()
    waitFor("3 of 3")
    waitFor("Asked docs-sweep if “Which section should the API…” still matters")
    compose.onNode(hasText("Undo") and hasClickAction()).assertExists()
    compose.waitUntil(5_000) { app.hub.nudgesPosted.isNotEmpty() }
    assertEquals(NudgeAsk.Relevance, app.hub.nudgesPosted.single().ask)
    assertEquals("the ask stays open", AskStatus.Waiting, status(app, "DS5REF").status)
  }

  @Test fun `Undo inside the window takes the nudge back, and the ask is on screen again with nothing sent`() {
    val app = NudgePhone(hold = Duration.ofMinutes(1))
    show(app)
    startRun("The quick one")
    compose.onNodeWithContentDescription("Ask docs-sweep if this still matters: $sweep").performClick()
    waitFor("Asked docs-sweep if")
    compose.onNode(hasText("Undo") and hasClickAction()).performClick()
    waitFor("1 of 1 quick one")
    assertTrue(gone("Asked docs-sweep if"))
    assertTrue(app.hub.nudgesPosted.isEmpty())
    assertTrue(app.repo.state.value.held.isEmpty())
  }

  @Test fun `Ask for more opens one sheet with starters and a field, sends the note, and the run moves on`() {
    val app = NudgePhone()
    show(app)
    startRun("The quick one")
    compose.onNodeWithContentDescription("Ask docs-sweep for more context: $sweep").performClick()
    waitFor("Ask docs-sweep for more")
    waitFor("The ask stays open. You can still answer it.")
    waitFor("Optional. It gets this on its next hub call.")
    compose.onNodeWithText("What changes between the options?").assertExists()
    compose.onNodeWithText("Show the numbers").assertExists()
    compose.onNodeWithText("Why now?").assertExists()
    assertTrue("no starter is selected", app.hub.nudgesPosted.isEmpty())
    compose.onNodeWithText("Show the numbers").performClick()
    compose.onNodeWithContentDescription("What do you need to know?").performTextInput(" and the dates")
    compose.onNode(hasText("Ask for more") and hasClickAction()).assertIsEnabled().performClick()
    waitFor("Asked docs-sweep for more on")
    compose.waitUntil(5_000) { app.hub.nudgesPosted.isNotEmpty() }
    val posted = app.hub.nudgesPosted.single()
    assertEquals(NudgeAsk.Context, posted.ask)
    assertEquals("Show the numbers and the dates", posted.note)
    assertTrue("the sheet is closed", gone("The ask stays open. You can still answer it."))
  }

  @Test fun `the sheet can be cancelled, and an empty note is fine`() {
    val app = NudgePhone()
    show(app)
    startRun("The quick one")
    compose.onNodeWithContentDescription("Ask docs-sweep for more context: $sweep").performClick()
    waitFor("Ask docs-sweep for more")
    compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
    assertTrue(gone("The ask stays open. You can still answer it."))
    compose.onNodeWithContentDescription("Ask docs-sweep for more context: $sweep").performClick()
    compose.onNode(hasText("Ask for more") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { app.hub.nudgesPosted.isNotEmpty() }
    assertEquals(null, app.hub.nudgesPosted.single().note)
  }

  @Test fun `the done screen lists what was asked, and a withdraw seen during the run shows its reason`() {
    val app = NudgePhone()
    show(app)
    startRun("All 3")
    compose.onNodeWithContentDescription("Ask feat-invoices for more context: Run the migration on staging").performClick()
    compose.onNode(hasText("Ask for more") and hasClickAction()).performClick()
    waitFor("2 of 3")
    compose.onNodeWithContentDescription("Ask docs-sweep if this still matters: $sweep").performClick()
    waitFor("3 of 3")
    compose.waitUntil(5_000) { app.hub.nudgesPosted.size == 2 }
    runBlocking { app.hub.withdraw("DS5REF", "done in #212", "docs-sweep"); app.repo.refresh() }
    compose.onNodeWithContentDescription("End the run").performClick()
    waitFor("Asked the agent")
    waitFor("Withdrawn by docs-sweep: done in #212")
    waitFor("asked for more · waits on Now when it replies")
    waitFor("Run the migration on staging")
  }

  // The quick sheet

  @Test fun `the quick sheet has the same two rows, and Ask for more swaps its content, with no second sheet`() {
    val app = NudgePhone()
    show(app)
    waitForDesc("Now, 4 need you")
    compose.onNode(hasText("Which section should the API reference", substring = true) and hasClickAction()).performTouchInput { click(androidx.compose.ui.geometry.Offset(30f, 30f)) }
    waitFor("Why you see this")
    waitFor("Not ready to answer")
    compose.onNodeWithText("More context").assertDoesNotExist()
    inSheet("Ask docs-sweep if this still matters: $sweep").assertExists()
    inSheet("Ask docs-sweep for more context: $sweep").performClick()
    waitFor("The ask stays open. You can still answer it.")
    assertEquals("one sheet, not two", 1, compose.onAllNodes(hasTestTag("Quick sheet")).fetchSemanticsNodes().size)
    assertTrue("the answers went with the swap", gone("Why you see this"))
    compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
    waitFor("Why you see this")
    inSheet("Ask docs-sweep for more context: $sweep").performClick()
    compose.onNode(hasText("Ask for more") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("Quick sheet")).fetchSemanticsNodes().isEmpty() }
    compose.waitUntil(5_000) { app.hub.nudgesPosted.isNotEmpty() }
    waitFor("Asked for more · 14:32")
  }

  @Test fun `Still relevant from the quick sheet closes it and the row says so in place`() {
    val app = NudgePhone()
    show(app)
    waitForDesc("Now, 4 need you")
    compose.onNode(hasText("Which section should the API reference", substring = true) and hasClickAction()).performTouchInput { click(androidx.compose.ui.geometry.Offset(30f, 30f)) }
    inSheet("Ask docs-sweep if this still matters: $sweep").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("Quick sheet")).fetchSemanticsNodes().isEmpty() }
    waitFor("Asked if it still matters · 14:32")
    compose.waitUntil(5_000) { app.hub.nudgesPosted.isNotEmpty() }
  }

  // Now

  private fun nudged(app: NudgePhone, id: String = "9MX4TB", kind: NudgeAsk = NudgeAsk.Context, note: String? = "What does tonight mean?") {
    runBlocking {
      app.hub.nudge(id, kind, note, "k-$id")
      app.hub.deliverNudges(id)
      app.repo.refresh()
    }
  }

  @Test fun `an ask waiting on the agent sits under Can wait with a neutral pill and when it was asked and given, and no verbs`() {
    val app = NudgePhone()
    nudged(app)
    show(app)
    waitForDesc("Now, 3 need you")
    scrollTo(hasText("Can wait", ignoreCase = true))
    waitFor("Waiting on nightly")
    waitFor("asked for more 14:32 · given 14:32")
    compose.onNodeWithContentDescription("Answer nightly: Yes, tonight").assertDoesNotExist()
    compose.onNode(hasText("Waiting on nightly") ).assertExists()
  }

  @Test fun `the agent's reply puts it back in Needs you with a copper Updated and what the agent did`() {
    val app = NudgePhone()
    nudged(app)
    runBlocking { app.hub.respond("9MX4TB", Respond.Context, "It means tonight, 22:00."); app.repo.refresh() }
    show(app)
    waitForDesc("Now, 4 need you")
    scrollTo(hasText("Updated 14:32"))
    waitFor("nightly added context")
    assertTrue(gone("Waiting on nightly"))
  }

  @Test fun `Now rows carry no nudge actions`() {
    val app = NudgePhone()
    show(app)
    waitForDesc("Now, 4 need you")
    assertTrue(gone("Still relevant?"))
    assertTrue(gone("Ask for more context"))
  }

  // The opened ask

  @Test fun `an opened ask has the rows under its answers, and nudging leaves for the next ask`() {
    val app = NudgePhone()
    app.navigator.push(Route.Item("9MX4TB"))
    show(app)
    waitFor(k3s)
    waitFor("Not ready to answer")
    compose.onNodeWithContentDescription("Ask nightly for more context: $k3s").performScrollTo().performClick()
    waitFor("Ask nightly for more")
    compose.onNode(hasText("Ask for more") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { app.hub.nudgesPosted.isNotEmpty() }
    assertEquals("9MX4TB", app.hub.nudgesPosted.single().askId)
  }

  @Test fun `once asked, the status becomes the neutral pill, the rows give way, and the thread shows the nudge and the reply`() {
    val app = NudgePhone()
    nudged(app)
    app.navigator.push(Route.Item("9MX4TB"))
    show(app)
    waitFor("Waiting on nightly")
    waitFor("Asked 14:32, no reply yet")
    assertTrue("a second nudge is not offered", gone("Ask for more context"))
    waitFor("asked for more: What does tonight mean?")
    waitFor("Delivered 14:32, given to the agent")
    runBlocking { app.hub.respond("9MX4TB", Respond.Context, "It means tonight, 22:00."); app.repo.refresh() }
    waitFor("Updated 14:32")
    waitFor("added context: It means tonight, 22:00.")
  }

  @Test fun `added context sits behind a rule with who added it and when, and the Context expander opens by itself`() {
    val app = NudgePhone()
    nudged(app)
    runBlocking { app.hub.respond("9MX4TB", Respond.Context, "It means tonight, 22:00."); app.repo.refresh() }
    show(app)
    startRun("All 3")
    waitFor("1 of 3")
    compose.onNodeWithContentDescription("Later, on this phone").performClick()
    compose.onNode(hasText("In 1 hour") and hasClickAction()).performClick()
    waitFor("2 of 3")
    compose.onNodeWithContentDescription("Later, on this phone").performClick()
    compose.onNode(hasText("In 1 hour") and hasClickAction()).performClick()
    waitFor("3 of 3")
    waitFor("+ 1 added")
    compose.onNodeWithText("More context").assertDoesNotExist()
    waitFor("Added by nightly · 14:32")
    waitFor("It means tonight, 22:00.")
    waitFor("You asked: What does tonight mean?")
    waitFor("Updated 14:32")
  }

  @Test fun `the expander is named Context in a run and in the sheet`() {
    val app = NudgePhone()
    show(app)
    startRun("The quick one")
    compose.onNodeWithText("Context").assertExists()
    compose.onNodeWithText("More context").assertDoesNotExist()
  }

  // Offline and refusals

  @Test fun `with the hub out of reach the nudge waits on the phone, the ask reads as asked, and it goes when the hub is back`() {
    val app = NudgePhone()
    app.navigator.push(Route.Item("9MX4TB"))
    show(app)
    waitFor(k3s)
    app.hub.reachable = false
    compose.onNodeWithContentDescription("Ask nightly if this still matters: $k3s").performScrollTo().performClick()
    compose.waitUntil(5_000) { app.repo.state.value.nudges.isNotEmpty() }
    assertTrue(app.hub.nudgesPosted.isEmpty())
    app.navigator.push(Route.Item("9MX4TB"))
    waitFor("Waiting to send, this phone sends it when the hub is back")
    app.hub.reachable = true
    runBlocking { app.repo.refresh(); app.repo.refresh() }
    assertEquals(1, app.hub.nudgesPosted.size)
    assertTrue(app.repo.state.value.nudges.isEmpty())
  }

  @Test fun `an ask answered elsewhere while the nudge was held says so in plain words`() {
    val app = NudgePhone(hold = Duration.ofMillis(600))
    show(app)
    startRun("The quick one")
    compose.onNodeWithContentDescription("Ask docs-sweep if this still matters: $sweep").performClick()
    runBlocking { app.hub.answer("DS5REF", "Guides") }
    compose.waitUntil(8_000) { compose.onAllNodes(hasText("That ask was answered first, so docs-sweep was not asked.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    assertTrue(app.hub.nudgesPosted.isEmpty())
  }
}
