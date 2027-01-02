package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.HygieneFinding
import dev.agync.agenthub.ui.screens.ArtifactShareSheet
import dev.agync.agenthub.ui.screens.PublicSharesScreen
import dev.agync.agenthub.viewmodel.PublicSharesViewModel
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Light, dark, and largest-text (200%) screenshots for the Android public share sheet and
 * Hub > Public shares screen.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PublicSharesShotsTest(private val name: String, private val dark: Boolean, private val fontScale: Float) {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun fixLocale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private val fmt = Fixtures.fmt()

  private fun waitFor(text: String) =
    compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

  @Test fun shot() {
    val rig = Fixtures.rig().also { runBlocking { it.repo.refresh() } }
    val art = runBlocking { rig.seeded.artifacts() }.first { it.id == "ar2" }
    val content: @Composable () -> Unit = when (name) {
      "share-sheet-form" -> {
        rig.seeded.preflightFindings["ar2"] = listOf(HygieneFinding("home_path", 14, "path=/home/<user>/backups"))
        val c: @Composable () -> Unit = {
          ArtifactShareSheet(
            repo = rig.repo,
            artifactId = art.id,
            artifactTitle = art.name,
            shownVersion = art.version,
            liveDraft = false,
            target = ArtifactExport.target(art),
            fmt = fmt,
            now = Fixtures.now,
            onDismiss = {},
            onShareFile = {},
            onCopy = { _, _ -> },
            onShareText = { _, _ -> true },
            onMessage = {},
          )
        }
        c
      }
      "share-sheet-created" -> {
        val c: @Composable () -> Unit = {
          ArtifactShareSheet(
            repo = rig.repo,
            artifactId = art.id,
            artifactTitle = art.name,
            shownVersion = art.version,
            liveDraft = false,
            target = ArtifactExport.target(art),
            fmt = fmt,
            now = Fixtures.now,
            onDismiss = {},
            onShareFile = {},
            onCopy = { _, _ -> },
            onShareText = { _, _ -> true },
            onMessage = {},
          )
        }
        c
      }
      "hub-public-shares" -> {
        val vm = PublicSharesViewModel(rig.repo)
        val c: @Composable () -> Unit = {
          PublicSharesScreen(vm, fmt, Fixtures.now, onBack = {}, onOpenArtifact = {})
        }
        c
      }
      else -> error(name)
    }

    compose.setContent { PhoneFrame(dark = dark, fontScale = fontScale) { content() } }
    when (name) {
      "share-sheet-form" -> waitFor("Check before sharing publicly")
      "share-sheet-created" -> {
        waitFor("Create public link")
        compose.onNode(hasText("Create public link")).performScrollTo().performClick()
        waitFor("Public link ready")
      }
      "hub-public-shares" -> waitFor("1 of 64 active")
    }
    compose.waitForIdle()
    val suffix = buildString {
      append(if (dark) "dark" else "light")
      if (fontScale > 1f) append("-large")
    }
    compose.onRoot().captureRoboImage("build/screenshots/pubshares-$name-$suffix.png")
  }

  companion object {
    @JvmStatic
    @Parameters(name = "{0} dark={1} scale={2}")
    fun frames(): List<Array<Any>> = listOf(
      arrayOf("share-sheet-form", false, 1f),
      arrayOf("share-sheet-form", true, 1f),
      arrayOf("share-sheet-form", false, 2f),
      arrayOf("share-sheet-created", false, 1f),
      arrayOf("share-sheet-created", true, 1f),
      arrayOf("hub-public-shares", false, 1f),
      arrayOf("hub-public-shares", true, 1f),
      arrayOf("hub-public-shares", false, 2f),
    )
  }
}
