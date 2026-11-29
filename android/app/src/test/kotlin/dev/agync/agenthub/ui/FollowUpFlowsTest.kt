package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.AppContainer
import dev.agync.agenthub.data.HubClientFactory
import dev.agync.agenthub.data.MemoryStore
import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.model.AskStatus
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

private class Phone(val clock: Fixtures.MutableClock = Fixtures.clock(), val hub: SeededHub = SeededHub(clock), hold: Duration = Duration.ofMillis(200)) {
  val platform = FakePlatform()
  val navigator = Navigator()
  val container = AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { hub }, Fixtures.fmt(), "pixel-phone", holdWindow = hold)

  init { container.registry.add(Fixtures.hub) }

  val repo get() = container.repository(Fixtures.hub)
}

/** Following up on an answered ask, and the thread, through the real screens and view models against the seeded hub. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class FollowUpFlowsTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun locale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private fun show(app: Phone) = compose.setContent { AppRoot(app.container, app.platform, app.navigator) }

  private fun waitFor(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node with '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun waitForDesc(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node described '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun gone(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()

  private fun startRun(label: String) {
    compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Now, 4 need you")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNode(hasText(label, substring = true) and hasClickAction()).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("Run")).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun composer(text: String) {
    compose.onNodeWithContentDescription("Follow up to release-bot").performTextInput(text)
    compose.onNode(hasText("Send follow-up") and hasClickAction()).performClick()
  }

  @Test fun `an old answered ask opens with its thread, who and when, and where its follow-up stands`() {
    val app = Phone()
    app.navigator.push(Route.Item("RL14"))
    show(app)
    waitFor("Answered, followed up")
    waitFor("Answered by you at 14:02")
    waitFor("wait for #88")
    waitFor("Delivered 14:10, given to the agent")
    waitFor("holding, #88 lands about 2h")
    waitFor("Cut without #89?")
    assertTrue("the wrong old text is gone", gone("decided on another device"))
    compose.onNode(hasText("Follow up") and hasClickAction()).assertExists()
  }

  @Test fun `an answer sent from this phone says so when the ask is opened again`() {
    val app = Phone()
    app.navigator.push(Route.Item("9MX4TB"))
    show(app)
    waitFor("Upgrade k3s to 1.31 tonight?")
    compose.onNodeWithContentDescription("Answer nightly: Yes, tonight").performClick()
    compose.waitUntil(5_000) { runBlocking { app.hub.ask("9MX4TB") }.status == AskStatus.Answered }
    app.navigator.push(Route.Item("9MX4TB"))
    waitFor("Answered from this phone at")
    assertTrue(gone("decided on another device"))
  }

  @Test fun `Follow up opens a composer that quotes the question and what the agent was told, and sending shows it under the answer`() {
    val app = Phone()
    app.navigator.push(Route.Item("RL14"))
    show(app)
    waitFor("Answered, followed up")
    compose.onNode(hasText("Follow up") and hasClickAction()).performClick()
    waitFor("A message to release-bot. The recorded answer does not change.")
    waitFor("You followed up at 14:09: wait for #88")
    composer("also hold the notes")
    compose.waitUntil(5_000) { app.hub.followUpsPosted.isNotEmpty() }
    assertEquals("also hold the notes", app.hub.followUpsPosted.single().second)
    waitFor("Sent, not yet given to the agent")
    assertTrue("the composer closes once it is sent", gone("A message to release-bot"))
  }

  @Test fun `with the hub out of reach the follow-up waits on the phone, says so, and goes when the hub is back`() {
    val app = Phone()
    app.navigator.push(Route.Item("RL14"))
    show(app)
    waitFor("Answered, followed up")
    app.hub.reachable = false
    compose.onNode(hasText("Follow up") and hasClickAction()).performClick()
    composer("also hold the notes")
    waitFor("Waiting to send, this phone sends it when the hub is back")
    assertTrue(app.hub.followUpsPosted.isEmpty())
    app.hub.reachable = true
    runBlocking { app.repo.refresh() }
    compose.waitUntil(5_000) { app.hub.followUpsPosted.size == 1 }
  }

  @Test fun `a follow-up the hub refuses keeps the sheet open and says why`() {
    val app = Phone()
    app.hub.prunedAsks += "RL14"
    app.navigator.push(Route.Item("RL14"))
    show(app)
    waitFor("Answered, followed up")
    compose.onNode(hasText("Follow up") and hasClickAction()).performClick()
    composer("too late")
    waitFor("pruned")
    waitFor("A message to release-bot")
  }

  @Test fun `a linked ask on Now says what it follows, and so does its quick sheet`() {
    val app = Phone()
    app.hub.addLinkedAsk()
    show(app)
    waitForDesc("Now, 5 need you")
    compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(hasText("re: Cut 1.4 today?"))
    waitFor("re: Cut 1.4 today?")
    compose.onNode(hasText("Ship the release notes without #89?", substring = true) and hasClickAction()).performTouchInput { click(androidx.compose.ui.geometry.Offset(30f, 30f)) }
    waitFor("Why you see this")
    assertTrue("the row and the sheet both say what it follows", compose.onAllNodes(hasText("re: Cut 1.4 today?")).fetchSemanticsNodes().size >= 2)

  }

  @Test fun `a run shows Follow up once the answer has left the phone, and the done screen lists it for every answer`() {
    val app = Phone()
    show(app)
    startRun("The quick one")
    waitFor("1 of 1 quick one")
    compose.onNodeWithContentDescription("Send Reference, recommended").performClick()
    compose.waitUntil(5_000) { runBlocking { app.hub.ask("DS5REF") }.status == AskStatus.Answered }
    waitFor("1 done. You can stop here.")
    compose.onNodeWithContentDescription("Follow up to docs-sweep: Which section should the API reference live under?").performClick()
    waitFor("A message to docs-sweep. The recorded answer does not change.")
    waitFor("You told docs-sweep at 14:32: Reference")
    compose.onNodeWithContentDescription("Follow up to docs-sweep").performTextInput("Put it under Guides after all")
    compose.onNode(hasText("Send follow-up") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { app.hub.followUpsPosted.isNotEmpty() }
    assertEquals("DS5REF" to "Put it under Guides after all", app.hub.followUpsPosted.single().let { it.first to it.second })
    assertTrue(gone("A message to docs-sweep"))
  }

  @Test fun `in a run the undo bar comes first, and Follow up takes its place when nothing is held`() {
    val app = Phone(hold = Duration.ofMillis(600))
    show(app)
    startRun("All 3")
    waitFor("1 of 3")
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("2 of 3")
    waitFor("Sent to feat-invoices: Approved")
    assertTrue("while it is held, only Undo", compose.onAllNodes(hasText("Follow up") and hasClickAction()).fetchSemanticsNodes().isEmpty())
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Follow up") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    waitFor("Sent to feat-invoices: Approved")
    assertTrue(gone("Undo"))
  }

  /** A run with the first ask approved, the hold over, and the Sent bar on the second ask. */
  private fun sentBar(app: Phone) {
    show(app)
    startRun("All 3")
    waitFor("1 of 3")
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("2 of 3")
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Follow up") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    waitFor("Sent to feat-invoices: Approved")
  }

  @Test fun `the Sent bar goes by itself after 6 seconds`() {
    val app = Phone(hold = Duration.ofMillis(300))
    sentBar(app)
    compose.mainClock.advanceTimeBy(5_500)
    assertTrue("still there before 6 seconds", !gone("Sent to feat-invoices: Approved"))
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
    assertTrue("gone after 6 seconds", gone("Sent to feat-invoices: Approved"))
    assertTrue(compose.onAllNodes(hasText("Follow up") and hasClickAction()).fetchSemanticsNodes().isEmpty())
  }

  @Test fun `a swipe dismisses the Sent bar`() {
    val app = Phone(hold = Duration.ofMillis(300))
    sentBar(app)
    compose.onNodeWithTag("Sent bar").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertTrue(gone("Sent to feat-invoices: Approved"))
  }

  @Test fun `the close glyph dismisses the Sent bar, and Follow up stays on the done screen`() {
    val app = Phone(hold = Duration.ofMillis(300))
    sentBar(app)
    compose.onNodeWithContentDescription("Dismiss").performClick()
    assertTrue(gone("Sent to feat-invoices: Approved"))
    compose.onNodeWithContentDescription("End the run").performClick()
    waitFor("You can stop here.")
    compose.onNode(hasContentDescription("Follow up to feat-invoices", substring = true) and hasClickAction()).assertExists()
  }

  @Test fun `the Sent bar is never shown while the reply composer is open`() {
    val app = Phone(hold = Duration.ofMillis(300))
    sentBar(app)
    compose.onNode(hasContentDescription("Reply to", substring = true) and hasClickAction()).performClick()
    compose.waitForIdle()
    assertTrue("the composer is open", compose.onAllNodes(hasContentDescription("Reply to", substring = true) and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty())
    assertTrue(gone("Sent to feat-invoices: Approved"))
  }

  @Test fun `the next answer brings its own Sent bar after one was dismissed`() {
    val app = Phone(hold = Duration.ofMillis(300))
    sentBar(app)
    compose.onNodeWithContentDescription("Dismiss").performClick()
    assertTrue(gone("Sent to feat-invoices: Approved"))
    compose.onAllNodes(hasContentDescription("Answer ", substring = true) and hasClickAction())[0].performClick()
    waitFor("3 of 3")
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Follow up") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test fun `the answered item and the composer have every control named and at least 48 by 48`() {
    val app = Phone()
    app.navigator.push(Route.Item("RL14"))
    show(app)
    waitFor("Answered, followed up")
    compose.assertEveryControlIsNamedAndBigEnough()
    compose.onNode(hasText("Follow up") and hasClickAction()).performClick()
    waitFor("A message to release-bot")
    compose.assertEveryControlIsNamedAndBigEnough()
  }
}
