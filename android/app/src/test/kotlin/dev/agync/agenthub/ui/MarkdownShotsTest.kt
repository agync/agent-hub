package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.model.FocusRun
import dev.agync.agenthub.model.RunView
import dev.agync.agenthub.model.SteadyList
import dev.agync.agenthub.ui.screens.ItemActions
import dev.agync.agenthub.ui.screens.ItemScreen
import dev.agync.agenthub.ui.screens.RunActions
import dev.agync.agenthub.ui.screens.RunScreen
import dev.agync.agenthub.viewmodel.ItemViewModel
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
 * An ask whose body is markdown, on its own screen and in a run, light and dark, at 412 wide. With
 * -Proborazzi.test.record=true the images are written to build/screenshots; otherwise the screens are only composed.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class MarkdownShotsTest(private val name: String, private val dark: Boolean) {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun fixLocale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private val fmt = Fixtures.fmt()

  private fun frame(): @Composable () -> Unit {
    val rig = Fixtures.rig().also { it.seeded.addMarkdownAsk(); runBlocking { it.repo.refresh() } }
    return when (name) {
      "ask-open" -> {
        val ui = ItemViewModel(rig.repo, "MD1", fmt, rig.clock).ui.value
        val actions = ItemActions({}, {}, {}, {}, {}, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {})
        val screen: @Composable () -> Unit = { ItemScreen(ui, fmt, Fixtures.now, actions) }
        screen
      }
      else -> {
        val ask = rig.repo.state.value.snapshot!!.asks.first { it.id == "MD1" }
        val view = SteadyList.arrange(null, rig.repo.state.value, Fixtures.now, fmt.zone, emptyMap()).view
        val rv = RunView.of(FocusRun(listOf(ask), quick = false), view, emptyMap(), setOf("MD1"))
        val actions = RunActions({}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }, {}, {}, {})
        val screen: @Composable () -> Unit = { RunScreen(rv, fmt, Fixtures.now, actions, initialContext = true) }
        screen
      }
    }
  }

  @Test fun shot() {
    val content = frame()
    compose.setContent { PhoneFrame(dark, "14:32", 1f, null, 5) { content() } }
    compose.waitForIdle()
    compose.onRoot().captureRoboImage("build/screenshots/markdown-$name-${if (dark) "dark" else "light"}.png")
  }

  companion object {
    @JvmStatic
    @Parameters(name = "{0} dark={1}")
    fun frames(): List<Array<Any>> = listOf("ask-open", "run-context").flatMap { n -> listOf(arrayOf<Any>(n, false), arrayOf<Any>(n, true)) }
  }
}
