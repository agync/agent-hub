package dev.agync.agenthub.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.MainDispatcherRule
import dev.agync.agenthub.data.AppContainer
import dev.agync.agenthub.data.HubClientFactory
import dev.agync.agenthub.data.MemoryStore
import dev.agync.agenthub.data.PairedHub
import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.nav.Navigator
import dev.agync.agenthub.nav.Route
import dev.agync.agenthub.pairing.SeededPairing
import java.util.Locale
import java.util.TimeZone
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

private class SettingsApp(twoHubs: Boolean = false) {
  val clock = Fixtures.clock()
  val hub = SeededHub(clock)
  val platform = FakePlatform()
  val navigator = Navigator()
  val container = AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { hub }, Fixtures.fmt(), "pixel-phone")
  val other = PairedHub("work-lab", "work-lab", "pixel-phone", wire = 2)

  init {
    container.registry.add(Fixtures.hub)
    if (twoHubs) container.registry.add(other)
    container.registry.select(Fixtures.hub.id)
    navigator.push(Route.Settings)
  }
}

/** Settings through the real screens: the alerts switch, and a hub's page with Unpair. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class SettingsFlowsTest {
  private val dispatcher = MainDispatcherRule()
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(dispatcher).around(compose)

  @Before fun locale() {
    Locale.setDefault(Locale.UK)
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  private fun show(app: SettingsApp) = compose.setContent { AppRoot(app.container, app.platform, app.navigator) }

  private fun waitFor(text: String) =
    try {
      compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
      throw AssertionError("no node with '$text'. The screen was:\n" + compose.onRoot().printToString(), e)
    }

  private fun gone(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()

  private val alertsSwitch get() = compose.onNode(hasText("How alerts arrive") and isToggleable())

  @Test fun `how alerts arrive is a switch, and it follows the setting`() {
    val app = SettingsApp()
    // The held sessions follow what is stored, so the platform must find the new value already written.
    var storedWhenAsked: Boolean? = null
    app.platform.onStayConnected = { storedWhenAsked = app.container.prefs.state.value.stayConnected }
    show(app)
    waitFor("How alerts arrive")
    alertsSwitch.assertIsOn()
    alertsSwitch.performClick()
    alertsSwitch.assertIsOff()
    assertEquals(false, storedWhenAsked)
    assertFalse(app.container.prefs.state.value.stayConnected)
    assertEquals(false, app.platform.stay)
    waitFor("Only when you open the app.")
    alertsSwitch.performClick()
    alertsSwitch.assertIsOn()
    assertTrue(app.container.prefs.state.value.stayConnected)
    assertEquals(true, app.platform.stay)
  }
}
