package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.ArtifactHandoff
import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.model.ArtifactSummary
import dev.agync.agenthub.model.Selection
import dev.agync.agenthub.model.SavedFile
import dev.agync.agenthub.ui.screens.ArtifactHandoffs
import dev.agync.agenthub.ui.screens.ArtifactsScreen
import dev.agync.agenthub.ui.screens.PageHandle
import dev.agync.agenthub.ui.screens.ViewerScreen
import dev.agync.agenthub.viewmodel.ArtifactsViewModel
import dev.agync.agenthub.viewmodel.ViewerMode
import dev.agync.agenthub.viewmodel.ViewerViewModel
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the page answers when asked for the person's selection. */
private class FakePage(var selected: Selection?) : PageHandle() {
  val jumps = mutableListOf<Pair<String, Int>>()

  override fun selection(done: (Selection?) -> Unit) = done(selected)

  override fun scrollToHeading(text: String, occurrence: Int) { jumps += text to occurrence }
}

/** Reading, sharing, saving and commenting on artifacts, through the real screens and view models against the seeded hub. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ArtifactFlowsTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  private val rig = Fixtures.rig().also { runBlocking { it.repo.refresh() } }
  private val platform = FakePlatform()
  private val fmt = Fixtures.fmt()
  private val messages = mutableListOf<String>()
  private val savedNotes = mutableListOf<SavedFile>()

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

  private fun gone(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()

  private fun handoff() = ArtifactHandoff(rig.repo, { platform.protectedGate.remembered("seeded-hub", it) }, platform.protectedGate::decrypt)

  private fun viewer(id: String, mode: ViewerMode = ViewerMode.Summary, page: PageHandle = FakePage(null)): ViewerViewModel {
    val vm = ViewerViewModel(rig.repo, id)
    vm.mode.value = mode
    compose.setContent { PhoneFrame(false) { ViewerScreen(vm, fmt, Fixtures.now, platform.protectedGate, "seeded-hub", {}, {}, files = platform.files, onMessage = { messages += it }, handle = page) } }
    return vm
  }

  private fun list(): ArtifactsViewModel {
    val vm = ArtifactsViewModel(rig.repo)
    compose.setContent {
      PhoneFrame(false, nav = 2) {
        ArtifactsScreen(vm, fmt, Fixtures.now, "home hub", {}, {}, {}, {}, {}, handoffs = ArtifactHandoffs(handoff(), platform.files, { savedNotes += it }, { messages += it }))
      }
    }
    return vm
  }

  private fun summary(id: String): ArtifactSummary = runBlocking { rig.seeded.artifacts() }.first { it.id == id }

  @Test fun `an artifact opens on its summary, the agent's own words first`() {
    viewer("ar1")
    waitFor("SUMMARY, FROM CLAUDE")
    waitFor("Moves invoice totals into two stored columns")
    compose.onNodeWithText("Read").assertExists()
    compose.onAllNodes(hasText("Read changes")).fetchSemanticsNodes().let { assertTrue("nothing was marked read, so nothing changed", it.isEmpty()) }
  }

  @Test fun `with no description the summary is the opening paragraph, and says so`() {
    viewer("ar5")
    waitFor("OPENING PARAGRAPH")
    waitFor("Upgrade one node at a time.")
  }

  @Test fun `jump to lists the headings of a markdown artifact, and a tap reads from there`() {
    val page = FakePage(null)
    val vm = viewer("ar1", page = page)
    waitFor("JUMP TO")
    compose.onNodeWithText("Steps").performClick()
    compose.waitUntil(5_000) { vm.mode.value == ViewerMode.Reader }
    compose.waitUntil(5_000) { page.jumps.isNotEmpty() }
    assertEquals("Steps" to 0, page.jumps.single())
  }

  @Test fun `an html artifact has no jump list`() {
    viewer("ar2")
    waitFor("SUMMARY, FROM GEMINI")
    assertTrue(gone("JUMP TO"))
  }

  @Test fun `what changed since the version read is on the summary, and Read changes opens it`() {
    rig.repo.desk.reads.markRead("ar1", 2)
    val vm = viewer("ar1")
    vm.show(4)
    waitFor("CHANGED SINCE YOU READ V2")
    waitFor("Schedule")
    waitFor("new section")
    compose.onNodeWithText("Read changes").performClick()
    waitFor("What changed")
    waitFor("Staging on Tuesday, production after a 24 hour soak.")
    waitFor("added")
    waitFor("removed")
  }

  @Test fun `marking a version read is explicit, kept on the phone, and clears the changes`() {
    rig.repo.desk.reads.markRead("ar1", 2)
    val vm = viewer("ar1")
    vm.show(4)
    waitFor("CHANGED SINCE YOU READ V2")
    compose.onNodeWithText("Read changes").performClick()
    compose.onNodeWithText("Mark v4 read").performClick()
    waitFor("SUMMARY, FROM CLAUDE")
    assertEquals(4, rig.repo.desk.reads.lastRead("ar1"))
    assertTrue(gone("CHANGED SINCE YOU READ"))
  }

  @Test fun `scrolling on without marking read does not move the version read`() {
    rig.repo.desk.reads.markRead("ar1", 2)
    viewer("ar1")
    waitFor("Read")
    compose.onNodeWithText("Read").performClick()
    assertEquals(2, rig.repo.desk.reads.lastRead("ar1"))
  }

  @Test fun `Share in the reader hands the version shown to the share sheet, as a named file`() {
    viewer("ar1", ViewerMode.Reader)
    waitFor("Share")
    compose.onNodeWithText("Share").performClick()
    waitFor("Share file")
    compose.onNodeWithText("Share file").performClick()
    compose.waitUntil(5_000) { platform.handedOver.shared.isNotEmpty() }
    val f = platform.handedOver.shared.single()
    assertEquals("migration-plan-v3.md", f.name)
    assertEquals("migration-plan.md, version 3", f.previewTitle)
    assertTrue(f.text.contains("batches of 2,000"))
    assertTrue("an artifact that is not protected is never warned about", gone("without encryption"))
  }

  @Test fun `Save to device is under More, and a save is named in a note that stays until closed`() {
    viewer("ar1", ViewerMode.Reader)
    waitFor("More")
    compose.onNodeWithText("More").performClick()
    compose.onNodeWithText("Save to device").performClick()
    waitFor("migration-plan-v3.md")
    waitFor("Saved")
    assertEquals(listOf("migration-plan-v3.md"), platform.handedOver.saved.map { it.name })
    compose.onNodeWithText("Open").performClick()
    assertEquals(1, platform.handedOver.opened.size)
    compose.onNodeWithText("Show in Files").performClick()
    assertEquals(1, platform.handedOver.shownInFiles)
    compose.onNodeWithContentDescription("Close").performClick()
    assertTrue(gone("Show in Files"))
  }

  @Test fun `backing out of the save screen saves nothing and leaves no note`() {
    platform.handedOver.picks = false
    viewer("ar1", ViewerMode.Reader)
    compose.onNodeWithText("More").performClick()
    compose.onNodeWithText("Save to device").performClick()
    compose.waitForIdle()
    assertTrue(platform.handedOver.saved.isEmpty())
    assertTrue(gone("Show in Files"))
  }

  @Test fun `a list row shares or saves the latest version from its overflow`() {
    list()
    waitFor("migration-plan.md")
    compose.onNodeWithContentDescription("More for migration-plan.md").performClick()
    waitFor("Markdown file, version 4")
    compose.onNodeWithText("Share").performClick()
    compose.waitUntil(5_000) { platform.handedOver.shared.isNotEmpty() }
    assertEquals("migration-plan-v4.md", platform.handedOver.shared.single().name)
    compose.onNodeWithContentDescription("More for migration-plan.md").performClick()
    waitFor("To Downloads")
    compose.onNodeWithText("Save to device").performClick()
    compose.waitUntil(5_000) { savedNotes.isNotEmpty() }
    assertEquals("migration-plan-v4.md", savedNotes.single().name)
  }

  @Test fun `a protected artifact warns before every share, and Cancel shares nothing`() {
    platform.rememberedPassword = SeededHub.PROTECTED_PASSWORD
    list()
    repeat(2) {
      waitFor("q3-roadmap.html")
      compose.onNodeWithContentDescription("More for q3-roadmap.html").performClick()
      compose.onNodeWithText("Share").performClick()
      waitFor("Share without encryption?")
      waitFor("Anyone who gets it can read it")
      compose.onNodeWithText("Cancel").performClick()
      compose.waitForIdle()
    }
    assertTrue(platform.handedOver.shared.isEmpty())
  }

  @Test fun `confirming the warning shares the decrypted text, and the next share warns again`() {
    platform.rememberedPassword = SeededHub.PROTECTED_PASSWORD
    list()
    waitFor("q3-roadmap.html")
    compose.onNodeWithContentDescription("More for q3-roadmap.html").performClick()
    compose.onNodeWithText("Share").performClick()
    compose.onNodeWithText("Share as plain text").performClick()
    compose.waitUntil(5_000) { platform.handedOver.shared.isNotEmpty() }
    val f = platform.handedOver.shared.single()
    assertEquals("q3-roadmap-v2.html", f.name)
    assertFalse(f.text.contains(SeededHub.PROTECTED_CIPHERTEXT))
    compose.onNodeWithContentDescription("More for q3-roadmap.html").performClick()
    compose.onNodeWithText("Share").performClick()
    waitFor("Share without encryption?")
  }

  @Test fun `saving a protected artifact warns too, in its own words`() {
    platform.rememberedPassword = SeededHub.PROTECTED_PASSWORD
    list()
    waitFor("q3-roadmap.html")
    compose.onNodeWithContentDescription("More for q3-roadmap.html").performClick()
    compose.onNodeWithText("Save to device").performClick()
    waitFor("Save without encryption?")
    compose.onNodeWithText("Save as plain text").performClick()
    compose.waitUntil(5_000) { platform.handedOver.saved.isNotEmpty() }
  }

  @Test fun `a protected artifact with no remembered password is not shared, and says to open it first`() {
    list()
    waitFor("q3-roadmap.html")
    compose.onNodeWithContentDescription("More for q3-roadmap.html").performClick()
    compose.onNodeWithText("Share").performClick()
    compose.onNodeWithText("Share as plain text").performClick()
    compose.waitUntil(5_000) { messages.isNotEmpty() }
    assertTrue(messages.single().contains("password"))
    assertTrue(platform.handedOver.shared.isEmpty())
  }

  @Test fun `Changed lists the artifacts with a version newer than the one read`() {
    rig.repo.desk.reads.markRead("ar1", 3)
    rig.repo.desk.reads.markRead("ar5", 2)
    val vm = list()
    waitFor("Changed")
    waitFor("You read v3")
    compose.onNodeWithText("Changed", substring = true).performClick()
    waitFor("migration-plan.md")
    assertTrue(gone("k3s upgrade plan"))
    assertEquals(1, vm.filtered(runBlocking { rig.seeded.artifacts() }, dev.agync.agenthub.viewmodel.ArtifactFilter.Changed).size)
  }

  @Test fun `a comment on the selected passage is posted anchored to the version shown`() {
    viewer("ar1", ViewerMode.Reader, FakePage(Selection("batches of 2,000", "line items in ", " with 200 ms")))
    waitFor("Comment")
    compose.onNodeWithText("Comment").performClick()
    waitFor("Comment on v3")
    waitFor("batches of 2,000")
    compose.onNodeWithContentDescription("Your comment").performTextInput("Why 200 ms?")
    compose.onNodeWithText("Send").performClick()
    compose.waitUntil(5_000) { rig.seeded.posted.isNotEmpty() }
    val sent = rig.seeded.posted.single()
    assertEquals(listOf("ar1", "Why 200 ms?", "batches of 2,000", "3"), sent.take(4))
    compose.waitUntil(5_000) { messages.contains("Comment sent") }
  }

  @Test fun `with nothing selected a comment is on the whole artifact, and says so`() {
    viewer("ar1", ViewerMode.Reader, FakePage(null))
    compose.onNodeWithText("Comment").performClick()
    waitFor("On the whole artifact")
    compose.onNodeWithContentDescription("Your comment").performTextInput("Looks right.")
    compose.onNodeWithText("Send").performClick()
    compose.waitUntil(5_000) { rig.seeded.posted.isNotEmpty() }
    assertNull(rig.seeded.posted.single()[2])
    assertNull(rig.seeded.posted.single()[3])
  }

  @Test fun `Whole artifact drops the anchor`() {
    viewer("ar1", ViewerMode.Reader, FakePage(Selection("two words")))
    compose.onNodeWithText("Comment").performClick()
    waitFor("two words")
    compose.onNodeWithText("Whole artifact").performClick()
    waitFor("On the whole artifact")
  }

  @Test fun `a comment the hub cannot take keeps the text and says nothing was queued`() {
    viewer("ar1", ViewerMode.Reader, FakePage(null))
    waitFor("Comment")
    compose.onNodeWithText("Comment").performClick()
    waitFor("Comment on v3")
    rig.seeded.reachable = false
    compose.onNodeWithContentDescription("Your comment").performTextInput("Hello")
    compose.onNodeWithText("Send").performClick()
    waitFor("Nothing was sent, and nothing is kept to send later")
    assertTrue(rig.seeded.posted.isEmpty())
    assertTrue(rig.repo.state.value.outbox.isEmpty())
  }

  @Test fun `Send stays off until there is something to send`() {
    viewer("ar1", ViewerMode.Reader, FakePage(null))
    compose.onNodeWithText("Comment").performClick()
    waitFor("Comment on v3")
    compose.onNodeWithText("Send").performClick()
    compose.waitForIdle()
    assertTrue(rig.seeded.posted.isEmpty())
  }

  @Test fun `a protected artifact opens on its summary and asks for the password only on Unlock to read`() {
    viewer("ar4")
    waitFor("Unlock to read")
    assertTrue(gone("Password"))
    compose.onNodeWithText("Unlock to read").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Password")).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test fun `after another version of a protected artifact is picked, the page asks for the password again instead of showing the old text`() {
    val vm = viewer("ar4", ViewerMode.Reader)
    waitFor("Decrypt")
    compose.onNodeWithContentDescription("Password").performTextInput(SeededHub.PROTECTED_PASSWORD)
    compose.onNodeWithText("Decrypt").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Decrypt")).fetchSemanticsNodes().isEmpty() }
    vm.show(1)
    waitFor("Decrypt")
    compose.onNodeWithText("Share").assertDoesNotExist()
  }
}
