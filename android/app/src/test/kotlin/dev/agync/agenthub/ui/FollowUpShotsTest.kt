package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.model.DigestBuilder
import dev.agync.agenthub.model.FocusRun
import dev.agync.agenthub.model.FollowUps
import dev.agync.agenthub.model.RunView
import dev.agync.agenthub.model.Sent
import dev.agync.agenthub.model.SteadyList
import dev.agync.agenthub.model.NowBuilder
import dev.agync.agenthub.ui.screens.FollowUpSheet
import dev.agync.agenthub.ui.screens.ItemActions
import dev.agync.agenthub.ui.screens.ItemScreen
import dev.agync.agenthub.ui.screens.NowActions
import dev.agync.agenthub.ui.screens.NowScreen
import dev.agync.agenthub.ui.screens.RunActions
import dev.agync.agenthub.ui.screens.RunScreen
import dev.agync.agenthub.viewmodel.ItemUi
import dev.agync.agenthub.viewmodel.ItemViewModel
import dev.agync.agenthub.viewmodel.NowScreenKind
import dev.agync.agenthub.viewmodel.NowViewModel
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
 * The follow-up screens, light and dark, at 412 wide. With -Proborazzi.test.record=true the images are written to
 * build/screenshots; otherwise the screens are only composed, which still proves each one draws.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class FollowUpShotsTest(private val name: String, private val dark: Boolean) {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun fixLocale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private val fmt = Fixtures.fmt()
  private val noItem = ItemActions({}, {}, {}, {}, {}, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {})
  private val noNow = NowActions({}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
  private val noRun = RunActions({}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }, {}, {}, {})

  private fun rig() = Fixtures.rig().also { runBlocking { it.repo.refresh() } }

  private fun item(rig: Fixtures.Rig, id: String): ItemUi = ItemViewModel(rig.repo, id, fmt, rig.clock).ui.value

  private fun screen(c: @Composable () -> Unit): @Composable () -> Unit = c

  private fun frame(): @Composable () -> Unit {
    val rig = rig()
    return when (name) {
      "answered-from-phone" -> {
        runBlocking { rig.seeded.answer("9MX4TB", "Yes, tonight"); rig.repo.refresh() }
        rig.repo.markSent("9MX4TB", "Yes, tonight")
        screen { ItemScreen(item(rig, "9MX4TB"), fmt, Fixtures.now, noItem) }
      }
      "answered-thread" -> screen { ItemScreen(item(rig, "RL14"), fmt, Fixtures.now, noItem) }
      "answered-composer" -> {
        val ui = item(rig, "RL14") as ItemUi.Resolved
        screen {
          ItemScreen(ui, fmt, Fixtures.now, noItem)
          FollowUpSheet(ui.ask.agent, ui.quote, false, ui.session, 0, {}, { _, _ -> })
        }
      }
      "linked-open" -> {
        rig.seeded.addLinkedAsk()
        runBlocking { rig.repo.refresh() }
        screen { ItemScreen(item(rig, "RL16"), fmt, Fixtures.now, noItem) }
      }
      "now-linked" -> {
        rig.seeded.addLinkedAsk()
        runBlocking { rig.repo.refresh() }
        rig.repo.unsnooze("DS5REF")
        val state = rig.repo.state.value
        val view = SteadyList.arrange(null, state, Fixtures.now, fmt.zone, emptyMap()).view
        val ui =
          NowViewModel(rig.repo, fmt, rig.clock).ui.value.copy(
            kind = NowScreenKind.Content, meta = "Tue 24 Nov · 2 live · synced 14:32", lastVia = "LAN", model = NowBuilder.build(state, Fixtures.now, fmt), steady = view,
            offer = FocusRun.offer(view), digest = DigestBuilder.arrange(null, state).view, digestNow = DigestBuilder.arrange(null, state).view,
          )
        screen { NowScreen(ui, fmt, noNow, initialScrollIndex = 9) }
      }
      "run-follow", "run-done-follow" -> {
        rig.repo.unsnooze("DS5REF")
        val asks = rig.repo.state.value.snapshot!!.asks.associateBy { it.id }
        val sent = mapOf("7HQ2KD" to Sent("Approved", Fixtures.now.minusSeconds(40)))
        val state = rig.repo.state.value.copy(sent = sent)
        val before = SteadyList.arrange(null, state, Fixtures.now, fmt.zone, emptyMap())
        val waiting = asks.values.filter { it.waiting }.mapTo(HashSet()) { it.id }
        var run = FocusRun.start(FocusRun.offer(before.view)!!, quick = false).answered("7HQ2KD", "Approved", waiting)
        if (name == "run-done-follow") run = run.end()
        val view = SteadyList.arrange(before.hold, state, Fixtures.now, fmt.zone, sent).view
        val rv = RunView.of(run, view, emptyMap(), waiting, sent = sent)
        screen { RunScreen(rv, fmt, Fixtures.now, noRun) }
      }
      else -> error(name)
    }
  }

  @Test fun shot() {
    val content = frame()
    val nav = if (name == "now-linked") 0 else null
    compose.setContent { PhoneFrame(dark, "14:32", 1f, nav, 5) { content() } }
    compose.waitForIdle()
    compose.onRoot().captureRoboImage("build/screenshots/followup-$name-${if (dark) "dark" else "light"}.png")
  }

  companion object {
    @JvmStatic
    @Parameters(name = "{0} dark={1}")
    fun frames(): List<Array<Any>> =
      listOf("answered-from-phone", "answered-thread", "answered-composer", "linked-open", "now-linked", "run-follow", "run-done-follow").flatMap { n -> listOf(arrayOf<Any>(n, false), arrayOf<Any>(n, true)) }
  }
}
