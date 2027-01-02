package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.model.HygieneFinding
import dev.agync.agenthub.ui.screens.PageHandle
import dev.agync.agenthub.ui.screens.PublicSharesScreen
import dev.agync.agenthub.ui.screens.ViewerScreen
import dev.agync.agenthub.viewmodel.PublicSharesViewModel
import dev.agync.agenthub.viewmodel.ViewerMode
import dev.agync.agenthub.viewmodel.ViewerViewModel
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

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PublicSharesFlowsTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  private val rig = Fixtures.rig().also { runBlocking { it.repo.refresh() } }
  private val platform = FakePlatform()
  private val fmt = Fixtures.fmt()
  private val messages = mutableListOf<String>()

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

  private fun openShareSheet(id: String) {
    val vm = ViewerViewModel(rig.repo, id)
    vm.mode.value = ViewerMode.Reader
    compose.setContent {
      PhoneFrame(false) {
        ViewerScreen(
          vm, fmt, Fixtures.now, platform.protectedGate, "seeded-hub", {}, {},
          files = platform.files,
          onMessage = { messages += it },
          onCopy = platform::copy,
          onShareText = platform::shareText,
          handle = object : PageHandle() {},
        )
      }
    }
    waitFor("Share")
    compose.onNodeWithText("Share").performClick()
    waitFor("PUBLIC LINK (TENDRIL)")
  }

  @Test fun `creating a public link uses defaults and supports copy, OS share, QR, and revoke confirmation`() {
    openShareSheet("ar1")
    waitFor("Create public link")
    compose.onNodeWithText("Create public link").performScrollTo().performClick()
    waitFor("Public link ready")
    waitFor("Shown once. This hub does not store the link secret.")
    compose.onNodeWithContentDescription("Public share link as a QR picture").assertExists()

    val req = rig.seeded.lastCreatePublicShareRequests.single()
    assertEquals("ar1", req.first)
    assertEquals(null, req.second.pinVersion)
    assertEquals(604_800L, req.second.ttlSecs)
    assertEquals("any", req.second.audience)

    compose.onNodeWithContentDescription("Copy public link").performScrollTo().performClick()
    assertEquals(1, platform.copied.size)
    assertTrue(platform.copied.single().second.startsWith("https://hub.agync.dev/open#tendril://share"))

    compose.onNodeWithContentDescription("Share public link").performScrollTo().performClick()
    assertEquals(1, platform.sharedText.size)
    assertTrue(platform.sharedText.single().second.startsWith("https://hub.agync.dev/open#tendril://share"))

    compose.assertEveryControlIsNamedAndBigEnough()

    compose.onNodeWithText("Revoke").performScrollTo().performClick()
    waitFor("Revoke this public link?")
    compose.onNodeWithText("Keep").performClick()
    waitFor("ACTIVE PUBLIC LINKS")

    compose.onNodeWithText("Revoke").performScrollTo().performClick()
    waitFor("Revoke this public link?")
    compose.onNode(
      hasText("Revoke") and hasClickAction() and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Revoke this public link?")),
    ).performClick()
    compose.waitUntil(5_000) { gone("ACTIVE PUBLIC LINKS") }
  }

  @Test fun `preflight findings block creation until acknowledged and reset when switching version mode`() {
    rig.seeded.preflightFindings["ar1"] = listOf(HygieneFinding("home_path", 7, "/home/<user>/notes"))
    openShareSheet("ar1")
    waitFor("Check before sharing publicly")
    waitFor("/home/<user>/notes")
    compose.onNodeWithText("Create public link").performScrollTo().assertIsNotEnabled()

    compose.onNodeWithText("I checked these items and want to share publicly").performScrollTo().performClick()
    compose.onNodeWithText("Create public link").performScrollTo().assertIsEnabled()

    compose.onNodeWithText("Pin to v3").performScrollTo().performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Create public link").performScrollTo().assertIsNotEnabled()
  }

  @Test fun `limited devices validates cap and sends claim audience`() {
    openShareSheet("ar1")
    waitFor("Limited devices")
    compose.onNodeWithText("Limited devices").performScrollTo().performClick()
    waitFor("Device limit (1 to 16)")
    compose.onNodeWithContentDescription("Device limit").performScrollTo().performTextClearance()
    compose.onNodeWithContentDescription("Device limit").performTextInput("20")
    compose.onNodeWithText("Create public link").performScrollTo().performClick()
    waitFor("Device limit must be between 1 and 16.")
    assertTrue(rig.seeded.lastCreatePublicShareRequests.isEmpty())

    compose.onNodeWithContentDescription("Device limit").performScrollTo().performTextClearance()
    compose.onNodeWithContentDescription("Device limit").performTextInput("5")
    compose.onNodeWithText("Create public link").performScrollTo().performClick()
    waitFor("Public link ready")
    val req = rig.seeded.lastCreatePublicShareRequests.single().second
    assertEquals("claim", req.audience)
    assertEquals(5, req.maxDevices)
  }

  @Test fun `older hub shows upgrade message and keeps Share file working`() {
    rig.seeded.refusePublicShares = true
    openShareSheet("ar1")
    waitFor("Update your hub to create and manage public links")
    compose.onNodeWithText("Share file").performScrollTo().performClick()
    compose.waitUntil(5_000) { platform.handedOver.shared.isNotEmpty() }
    assertEquals("migration-plan-v3.md", platform.handedOver.shared.single().name)
  }

  @Test fun `Hub Public shares screen lists shares, kicks a device, opens artifact, and revokes all`() {
    val opened = mutableListOf<String>()
    val vm = PublicSharesViewModel(rig.repo)
    compose.setContent {
      PhoneFrame(false) {
        PublicSharesScreen(vm, fmt, Fixtures.now, onBack = {}, onOpenArtifact = { opened += it })
      }
    }
    waitFor("1 of 64 active")
    waitFor("Backup report")
    waitFor("review-laptop")
    compose.assertEveryControlIsNamedAndBigEnough()

    compose.onNodeWithText("Backup report").performClick()
    assertEquals(listOf("ar2"), opened)

    compose.onNodeWithText("Kick").performClick()
    waitFor("Kick review-laptop?")
    compose.onNode(
      hasText("Kick") and hasClickAction() and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Kick review-laptop?")),
    ).performClick()
    waitFor("kicked")

    compose.onNodeWithText("Revoke all").performClick()
    waitFor("Revoke all 1 active public share?")
    compose.onNode(
      hasText("Revoke all") and hasClickAction() and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Revoke all 1 active public share?")),
    ).performClick()
    waitFor("0 of 64 active")
  }
}
