package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.MARKDOWN_BODY
import dev.agync.agenthub.model.Nudge
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeReply
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.ui.components.AddedContext
import dev.agync.agenthub.ui.components.MarkdownText
import dev.agync.agenthub.ui.screens.ItemActions
import dev.agync.agenthub.ui.screens.ItemScreen
import dev.agync.agenthub.ui.screens.QuickSheet
import dev.agync.agenthub.ui.screens.RunActions
import dev.agync.agenthub.ui.screens.RunScreen
import dev.agync.agenthub.model.FocusRun
import dev.agync.agenthub.model.RunView
import dev.agync.agenthub.model.SteadyList
import dev.agync.agenthub.viewmodel.ItemViewModel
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

/** Agent-written text on the screens: words and structure, never the symbols an agent typed to get them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class MarkdownRenderTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun locale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private val fmt = Fixtures.fmt()
  private val noItem = ItemActions({}, {}, {}, {}, {}, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {})
  private val noRun = RunActions({}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }, {}, {}, {})

  private fun rigWithBody() = Fixtures.rig().also { it.seeded.addMarkdownAsk(); runBlocking { it.repo.refresh() } }

  /** No symbol of markup is on the screen: not in a text, and not in a description read by TalkBack. */
  private fun assertNoMarkup() {
    for (symbol in listOf("**", "|---|", "`", "| Option")) {
      compose.onAllNodes(hasText(symbol, substring = true)).assertCountEquals(0)
    }
  }

  /** [lead] is false where the screen quotes the first sentence in its "Why you see this" line and shows the rest. */
  private fun assertTheBodyIsRead(lead: Boolean = true) {
    val first = "What: the operator names the node the stall is already on (e.g. to change cards)."
    if (lead) compose.onNodeWithText(first).assertExists() else compose.onNodeWithText("Why you see this: $first").assertExists()
    for (cell in listOf("Option", "Behaviour", "Trade-off", "Allow a same-node card move")) compose.onNodeWithText(cell).assertExists()
    compose.onNodeWithText("Recommend (a).").assertExists()
  }

  @Test fun `a body with bold, a list and a table shows its words and none of its markup`() {
    compose.setContent { PhoneFrame(false) { MarkdownText("**Bold lead**\n\n- first item\n- second item\n\n$TABLE") } }
    compose.onNodeWithText("Bold lead").assertExists()
    compose.onNodeWithText("first item").assertExists()
    compose.onNodeWithText("second item").assertExists()
    for (cell in listOf("Option", "Cost", "Refuse", "Allow")) compose.onNodeWithText(cell).assertExists()
    assertNoMarkup()
  }

  @Test fun `a table is a grid of rows and columns for TalkBack, in row order`() {
    compose.setContent { PhoneFrame(false) { MarkdownText(TABLE) } }
    val tables = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo)).fetchSemanticsNodes()
    assertEquals(1, tables.size)
    val info = tables.single().config[SemanticsProperties.CollectionInfo]
    assertEquals(3, info.rowCount)
    assertEquals(2, info.columnCount)
    val cells = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionItemInfo)).fetchSemanticsNodes()
    val read = cells.sortedWith(compareBy({ it.positionInRoot.y }, { it.positionInRoot.x })).map { it.config[SemanticsProperties.Text].joinToString { t -> t.text } }
    assertEquals(listOf("Option", "Cost", "a", "Refuse", "b", "Allow"), read)
    assertEquals(listOf(0, 0, 1, 1, 2, 2), cells.sortedWith(compareBy({ it.positionInRoot.y }, { it.positionInRoot.x })).map { it.config[SemanticsProperties.CollectionItemInfo].rowIndex })
  }

  @Test fun `a table wider than the screen is still there to scroll to, at 200 percent text`() {
    compose.setContent { PhoneFrame(true, fontScale = 2f) { Box(Modifier.fillMaxSize().padding(16.dp)) { MarkdownText(MARKDOWN_BODY) } } }
    compose.onNodeWithText("Trade-off").assertExists()
    compose.onNodeWithText("Both copies compete for one node's memory, so it's really a replace and usually won't fit").performScrollTo().assertExists()
    assertNoMarkup()
  }

  @Test fun `a long body in a capped view is cut to its lines but all of it is still there for TalkBack`() {
    val long = List(40) { "Line number $it of a long body." }.joinToString("\n\n")
    compose.setContent { PhoneFrame(false) { MarkdownText(long, Modifier.testTag("body"), maxLines = 4) } }
    val px = compose.onNodeWithTag("body").fetchSemanticsNode().size.height
    // Four lines of 16 sp at 1.45 on a 2.625 density screen is about 244 px; forty paragraphs would be thousands.
    assertTrue("cut to about four lines, was $px px", px in 100..300)
    assertEquals(40, compose.onAllNodesWithText("Line number", substring = true).fetchSemanticsNodes().size)
  }

  @Test fun `a body nested 5000 deep draws its words and does not crash`() {
    compose.setContent { PhoneFrame(false) { MarkdownText("> ".repeat(5000) + "deep words\n\n" + "- ".repeat(5000) + "list words") } }
    compose.onNodeWithText("deep words", substring = true).assertExists()
    compose.onNodeWithText("list words", substring = true).assertExists()
  }

  @Test fun `tables over the limits draw without a crash, a wide one as words and a long one cut with a note`() {
    val wide = "|" + List(2_000) { "h$it" }.joinToString("|") + "|\n|" + List(2_000) { "-" }.joinToString("|") + "|\n|" + List(2_000) { "x" }.joinToString("|") + "|\n"
    val long = "|a|b|\n|-|-|\n" + "|1|2|\n".repeat(6_000)
    compose.setContent { PhoneFrame(false) { Box(Modifier.fillMaxSize()) { MarkdownText("$wide\n\n$long") } } }
    compose.onNodeWithText("h0, h1, h2", substring = true).assertExists()
    compose.onNodeWithText("more rows not shown.", substring = true).assertExists()
  }

  @Test fun `code is shown as written and html is shown as text`() {
    compose.setContent { PhoneFrame(false) { MarkdownText("```\nrh rollout --dry-run\n```\n\n<b>not bold</b>") } }
    compose.onNodeWithText("rh rollout --dry-run").assertExists()
    compose.onNodeWithText("<b>not bold</b>").assertExists()
  }

  @Test fun `a link opens its address through the platform and a bad address is only words`() {
    val opened = mutableListOf<String>()
    val handler = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
    compose.setContent { CompositionLocalProvider(LocalUriHandler provides handler) { PhoneFrame(false) { MarkdownText("[the docs](https://example.com/docs)\n\n[the trap](javascript:alert(1))") } } }
    compose.onNodeWithText("the docs").performTouchInput { click(Offset(8f, centerY)) }
    assertEquals(listOf("https://example.com/docs"), opened)
    compose.onNodeWithText("the trap").performTouchInput { click(Offset(8f, centerY)) }
    assertEquals("a javascript address is never opened", 1, opened.size)
  }

  @Test fun `the opened ask shows its body as words`() {
    val rig = rigWithBody()
    val ui = ItemViewModel(rig.repo, "MD1", fmt, rig.clock).ui.value
    compose.setContent { PhoneFrame(false) { ItemScreen(ui, fmt, Fixtures.now, noItem) } }
    assertTheBodyIsRead()
    assertNoMarkup()
  }

  @Test fun `the quick sheet shows the body as words`() {
    val rig = rigWithBody()
    val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == "MD1" }
    compose.setContent { PhoneFrame(true) { QuickSheet(ask, fmt, Fixtures.now, {}, {}, {}, {}) } }
    compose.onNodeWithText("Trade-off").assertExists()
    compose.onNodeWithText("Recommend (a).").assertExists()
    assertNoMarkup()
  }

  @Test fun `a run shows the body as words once its context is open`() {
    val rig = rigWithBody()
    val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == "MD1" }
    val view = SteadyList.arrange(null, rig.repo.state.value, Fixtures.now, fmt.zone, emptyMap()).view
    val waiting = setOf("MD1")
    val rv = RunView.of(FocusRun(listOf(ask), quick = false), view, emptyMap(), waiting)
    compose.setContent { PhoneFrame(false) { RunScreen(rv, fmt, Fixtures.now, noRun, initialContext = true) } }
    assertTheBodyIsRead(lead = false)
    assertNoMarkup()
  }

  @Test fun `what an agent added to an ask is shown as words`() {
    val reply = NudgeReply(Respond.Context, "**Tonight** means `22:00`.\n\n- after the backups\n- before the drain", Fixtures.now, "r1")
    compose.setContent { PhoneFrame(false) { AddedContext("nightly", reply, Nudge("n1", NudgeAsk.Context, null, Fixtures.now, reply = reply), fmt) } }
    compose.onNodeWithText("Tonight means 22:00.").assertExists()
    compose.onNodeWithText("after the backups").assertExists()
    assertNoMarkup()
  }

  @Test fun `the same text is drawn in both themes`() {
    var dark by mutableStateOf(false)
    compose.setContent { PhoneFrame(dark) { MarkdownText(MARKDOWN_BODY) } }
    compose.onNodeWithText("Recommend (a).").assertIsDisplayed()
    dark = true
    compose.waitForIdle()
    compose.onNodeWithText("Recommend (a).").assertIsDisplayed()
    compose.onNodeWithText("Trade-off").assertExists()
  }

  private companion object {
    const val TABLE = "| Option | Cost |\n|---|---|\n| a | Refuse |\n| b | Allow |"
  }
}
