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

  @Test fun `a hub row opens the hub's page, and Use this hub is offered only for a hub that is not current`() {
    val app = SettingsApp(twoHubs = true)
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("work-lab") and hasClickAction()).performClick()
    waitFor("Unpair this phone")
    waitFor("Wire 2")
    waitFor("pixel-phone")
    assertEquals("a tap opens the page and changes nothing else", Fixtures.hub.id, app.container.registry.state.value.currentId)
    compose.onNode(hasText("Use this hub") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { app.container.registry.state.value.currentId == "work-lab" }
    compose.waitUntil(5_000) { gone("Use this hub") }
  }

  @Test fun `the current hub's page has no Use this hub, and says how it is connected`() {
    val app = SettingsApp()
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("home hub") and hasClickAction()).performClick()
    waitFor("Unpair this phone")
    assertTrue(gone("Use this hub"))
    waitFor("Connected")
  }

  @Test fun `Unpair asks first, the hub is asked to remove the phone, and the hub is forgotten`() {
    val app = SettingsApp()
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("home hub") and hasClickAction()).performClick()
    waitFor("Unpair this phone")
    compose.onNode(hasText("Unpair this phone") and hasClickAction()).performClick()
    waitFor("Unpair pixel-phone from home hub?")
    assertEquals("nothing happens before the person confirms", 0, app.hub.unpairCalls)
    compose.onNode(hasText("Unpair") and hasClickAction() and !hasText("Unpair this phone")).performClick()
    waitFor("Connect this phone to your hub")
    assertEquals(1, app.hub.unpairCalls)
    assertTrue(app.container.registry.state.value.hubs.isEmpty())
  }

  @Test fun `Keep leaves the hub paired and the hub unasked`() {
    val app = SettingsApp()
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("home hub") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair this phone") and hasClickAction()).performClick()
    waitFor("Unpair pixel-phone from home hub?")
    compose.onNode(hasText("Keep") and hasClickAction()).performClick()
    compose.waitUntil(5_000) { gone("Unpair pixel-phone from home hub?") }
    assertEquals(0, app.hub.unpairCalls)
    assertEquals(1, app.container.registry.state.value.hubs.size)
  }

  @Test fun `with the hub out of reach Unpair says so and offers to forget on this phone only`() {
    val app = SettingsApp()
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("home hub") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair this phone") and hasClickAction()).performClick()
    waitFor("Unpair pixel-phone from home hub?")
    app.hub.reachable = false
    compose.onNode(hasText("Unpair") and hasClickAction() and !hasText("Unpair this phone")).performClick()
    waitFor("Cannot reach home hub")
    waitFor("keeps this phone's row until you remove it")
    assertEquals("the hub is still paired here", 1, app.container.registry.state.value.hubs.size)
    compose.onNode(hasText("Forget on this phone only") and hasClickAction()).performClick()
    waitFor("Connect this phone to your hub")
    assertTrue(app.container.registry.state.value.hubs.isEmpty())
    assertEquals(0, app.hub.unpairCalls)
  }

  @Test fun `a hub that cannot unpair a phone offers the same way out`() {
    val app = SettingsApp()
    app.hub.refuseUnpair = true
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("home hub") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair this phone") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair") and hasClickAction() and !hasText("Unpair this phone")).performClick()
    waitFor("does not unpair phones from here")
    compose.onNode(hasText("Forget on this phone only") and hasClickAction()).performClick()
    waitFor("Connect this phone to your hub")
    assertTrue(app.container.registry.state.value.hubs.isEmpty())
  }

  @Test fun `forgetting one of two hubs returns to Settings with the other one`() {
    val app = SettingsApp(twoHubs = true)
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("work-lab") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair this phone") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair") and hasClickAction() and !hasText("Unpair this phone")).performClick()
    compose.waitUntil(5_000) { app.container.registry.state.value.hubs.size == 1 }
    waitFor("Pair another hub")
    compose.onNodeWithText("work-lab").assertDoesNotExist()
    assertEquals(Fixtures.hub.id, app.container.registry.state.value.currentId)
  }

  @Test fun `unpairing the current hub while another stays paired lands on Settings with the other one current`() {
    val app = SettingsApp(twoHubs = true)
    show(app)
    waitFor("Pair another hub")
    compose.onNode(hasText("home hub") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair this phone") and hasClickAction()).performClick()
    compose.onNode(hasText("Unpair") and hasClickAction() and !hasText("Unpair this phone")).performClick()
    compose.waitUntil(5_000) { app.container.registry.state.value.hubs.size == 1 }
    waitFor("Pair another hub")
    assertEquals("work-lab", app.container.registry.state.value.currentId)
    compose.onNode(hasText("work-lab") and hasClickAction()).assertExists()
  }
}
