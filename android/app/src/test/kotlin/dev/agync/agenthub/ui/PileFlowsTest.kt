package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.AppContainer
import dev.agync.agenthub.data.HubClientFactory
import dev.agync.agenthub.data.MemoryStore
import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Receipts
import dev.agync.agenthub.nav.Navigator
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

/** The seeded hub with three same-shaped questions from docs-writer, so a run of five reaches a pile on its third ask. */
private class PileApp(hold: Duration = Duration.ofMillis(200)) {
  val clock = Fixtures.clock()
  val hub = SeededHub(clock)
  val platform = FakePlatform()
  val navigator = Navigator()
  val container = AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { hub }, Fixtures.fmt(), "pixel-phone", holdWindow = hold)

  init {
    listOf("P1" to 30L, "P2" to 20L, "P3" to 10L).forEach { (id, minutes) ->
      hub.post(
        Ask(
          id, AskKind.Question, "docs-writer", "Publish $id now?", prose = "The page is built and checked. It goes live on the docs site.", project = "docs-site", tool = "claude",
          askedAt = Fixtures.now.minusSeconds(minutes * 60), answers = listOf("Publish (recommended)", "Hold", "Later"), receipts = Receipts(session = "docs-writer-s"),
        ),
      )
    }
    container.registry.add(Fixtures.hub)
  }

  val repo get() = container.repository(Fixtures.hub)
}

/** A pile offered inside a run, driven through the real screens against the seeded hub. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PileFlowsTest {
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

  private fun waitForDesc(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node described '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun status(app: PileApp, id: String) = runBlocking { app.hub.ask(id) }.status

  /** A run of the five asks Now offers, brought to the first of the pile by answering the two before it. */
  private fun runToPile(app: PileApp) {
    compose.setContent { AppRoot(app.container, app.platform, app.navigator) }
    waitForDesc("Now, 7 need you")
    compose.onNode(hasText("All 5", substring = true) and hasClickAction()).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("Run")).fetchSemanticsNodes().isNotEmpty() }
    waitFor("1 of 5")
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("2 of 5")
    compose.onNodeWithContentDescription("Send Reference, recommended").performClick()
    waitFor("3 of 5")
  }

  private fun openPile() {
    compose.onNodeWithContentDescription("Answer 3 questions from docs-writer together").performClick()
    waitFor("docs-site · 3 questions")
  }

  @Test fun `an approval is never offered a pile, and the question before the pile is not either`() {
    val app = PileApp(Duration.ofMinutes(1))
    compose.setContent { AppRoot(app.container, app.platform, app.navigator) }
    waitForDesc("Now, 7 need you")
    compose.onNode(hasText("All 5", substring = true) and hasClickAction()).performClick()
    waitFor("1 of 5")
    compose.onNodeWithText("Can answer together").assertDoesNotExist()
    compose.onNodeWithContentDescription("Approve feat-invoices: Run the migration on staging").performClick()
    waitFor("2 of 5")
    compose.onNodeWithText("Can answer together").assertDoesNotExist()
  }

  @Test fun `the offer names why, and the sheet lists every ask with its question, all included`() {
    val app = PileApp(Duration.ofMinutes(1))
    runToPile(app)
    waitFor("Can answer together")
    waitFor("docs-writer has 3 questions with the same answers. The same one is recommended.")
    openPile()
    listOf("P1", "P2", "P3").forEach { compose.onNode(hasText("Publish $it now?") and isToggleable()).assertExists() }
    waitFor("INCLUDED 3 OF 3")
    waitForDesc("Send to 3 of 3 asks from docs-writer: Publish, recommended")
    assertTrue("opening the pile sends nothing", app.repo.state.value.held.keys.none { it.startsWith("P") })
  }

  @Test fun `an ask left out is not answered, and Send says how many go`() {
    val app = PileApp()
    runToPile(app)
    openPile()
    compose.onNode(hasText("Publish P2 now?") and isToggleable()).performClick()
    waitFor("INCLUDED 2 OF 3")
    compose.onNodeWithContentDescription("Send to 2 of 3 asks from docs-writer: Publish, recommended").performClick()
    waitFor("Sent to docs-writer: 2 answers, Publish")
    compose.waitUntil(5_000) { status(app, "P1") == AskStatus.Answered && status(app, "P3") == AskStatus.Answered }
    assertEquals("the ask left out is still waiting", AskStatus.Waiting, status(app, "P2"))
    assertEquals("answered docs-writer: Publish (recommended)", runBlocking { app.hub.ask("P1") }.decidedWith)
    waitFor("Publish P2 now?")
  }

  @Test fun `Undo all takes back every answer of the pile before any leaves the phone`() {
    val app = PileApp(Duration.ofMinutes(1))
    runToPile(app)
    openPile()
    compose.onNodeWithContentDescription("Send to 3 of 3 asks from docs-writer: Publish, recommended").performClick()
    waitFor("Sent to docs-writer: 3 answers, Publish")
    assertEquals(setOf("7HQ2KD", "DS5REF", "P1", "P2", "P3"), app.repo.state.value.held.keys)
    waitFor("5 done in 3 decisions. You can stop here.")
    compose.onNode(hasText("Undo all") and hasClickAction()).performClick()
    waitFor("3 of 5")
    compose.onNodeWithText("Sent to docs-writer: 3 answers, Publish").assertDoesNotExist()
    assertEquals(setOf("7HQ2KD", "DS5REF"), app.repo.state.value.held.keys)
    listOf("P1", "P2", "P3").forEach { assertEquals(AskStatus.Waiting, status(app, it)) }
    waitFor("Can answer together")
  }

  @Test fun `cancelling the sheet sends nothing and the ask stays on screen`() {
    val app = PileApp(Duration.ofMinutes(1))
    runToPile(app)
    openPile()
    compose.onNodeWithContentDescription("Cancel, nothing is sent").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("3 of 5").assertExists()
    assertTrue(app.repo.state.value.held.keys.none { it.startsWith("P") })
  }

  @Test fun `with every ask left out Send cannot be tapped`() {
    val app = PileApp(Duration.ofMinutes(1))
    runToPile(app)
    openPile()
    listOf("P1", "P2", "P3").forEach { compose.onNode(hasText("Publish $it now?") and isToggleable()).performClick() }
    waitFor("INCLUDED 0 OF 3")
    waitFor("Tick an ask")
    compose.onNode(hasText("Tick an ask") and hasClickAction()).assertIsNotEnabled().performClick()
    assertTrue(app.repo.state.value.held.keys.none { it.startsWith("P") })
  }

  @Test fun `in the pile every control is named and at least 48 by 48`() {
    val app = PileApp(Duration.ofMinutes(1))
    runToPile(app)
    compose.assertEveryControlIsNamedAndBigEnough()
    openPile()
    compose.assertEveryControlIsNamedAndBigEnough()
  }
}
