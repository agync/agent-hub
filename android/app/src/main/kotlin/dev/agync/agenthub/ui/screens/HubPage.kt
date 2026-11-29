package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.data.PairedHub
import dev.agync.agenthub.data.UnpairOutcome
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.SettingsRow
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.SmallTopBar
import kotlinx.coroutines.launch

/** Where the Unpair sheet stands: closed, asking, waiting on the hub, or the hub did not take it. */
enum class UnpairStep { Closed, Confirm, Working, Unreachable, NotSupported }

/**
 * One paired hub: how it is connected, the phone's name on it, Use this hub when it is not the current one, and Unpair.
 * Unpair deletes nothing on the hub, so it is an ink outline and never the danger tone.
 */
@Composable
fun HubPage(
  hub: PairedHub, current: Boolean, via: String?, onBack: () -> Unit, onUse: () -> Unit,
  onUnpair: suspend () -> UnpairOutcome, onForgetHere: () -> Unit, modifier: Modifier = Modifier, initialStep: UnpairStep = UnpairStep.Closed,
) {
  val c = Hub.colors
  var step by remember { mutableStateOf(initialStep) }
  val scope = rememberCoroutineScope()
  val connection =
    buildString {
      append(if (hub.unpaired) "The hub unpaired this phone" else if (current) (via?.let { "Connected via $it" } ?: "Connected") else "Not the current hub")
      append(" · Wire ${hub.wire}")
    }
  fun unpair() {
    if (step == UnpairStep.Working) return
    step = UnpairStep.Working
    scope.launch {
      step =
        when (onUnpair()) {
          UnpairOutcome.Done -> UnpairStep.Closed
          UnpairOutcome.Unreachable -> UnpairStep.Unreachable
          UnpairOutcome.NotSupported -> UnpairStep.NotSupported
        }
    }
  }
  Box(modifier.fillMaxSize().background(c.bg)) {
    Column(Modifier.fillMaxSize()) {
      SmallTopBar(hub.name, subtitle = if (current) "current hub" else null, onBack = onBack)
      Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        SettingsRow(G.Wifi, "Connection", detail = AnnotatedString(connection))
        SettingsRow(G.Phone, "This phone", detail = AnnotatedString("The hub knows it as ${hub.deviceName}."))
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          if (!current) HubButton("Use this hub", onUse, Modifier.fillMaxWidth(), size = ButtonSize.Large)
          HubButton("Unpair this phone", { step = UnpairStep.Confirm }, Modifier.fillMaxWidth(), size = ButtonSize.Large)
        }
        Text(
          "Unpairing asks ${hub.name} to remove this phone, then forgets the hub here. The hub's asks, artifacts and agents are not touched.",
          style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        )
      }
    }
    when (step) {
      UnpairStep.Closed -> Unit
      UnpairStep.Confirm, UnpairStep.Working ->
        UnpairSheet(
          "Unpair ${hub.deviceName} from ${hub.name}?",
          "${hub.name} will refuse this phone and drop it from its phones. This phone forgets the hub: its cached asks, remembered passwords and alerts. Pairing again needs a new code.",
          "Keep", { step = UnpairStep.Closed }, if (step == UnpairStep.Working) "Unpairing" else "Unpair", ::unpair, busy = step == UnpairStep.Working,
        )
      UnpairStep.Unreachable ->
        UnpairSheet(
          "Cannot reach ${hub.name}",
          "${hub.name} did not hear it, so it keeps this phone's row until you remove it under Settings, Phones in the web app. You can forget the hub on this phone only.",
          "Try again", ::unpair, "Forget on this phone only", { step = UnpairStep.Closed; onForgetHere() }, dismiss = { step = UnpairStep.Closed },
        )
      UnpairStep.NotSupported ->
        UnpairSheet(
          "${hub.name} cannot unpair this phone",
          "It does not unpair phones from here. Update the hub, or forget it on this phone only and remove the row under Settings, Phones in the web app.",
          "Keep", { step = UnpairStep.Closed }, "Forget on this phone only", { step = UnpairStep.Closed; onForgetHere() },
        )
    }
  }
}

@Composable
private fun UnpairSheet(
  title: String, body: String, first: String, onFirst: () -> Unit, second: String, onSecond: () -> Unit, busy: Boolean = false, dismiss: () -> Unit = onFirst,
) {
  HubSheet(title, { if (!busy) dismiss() }) {
    Text(body, style = Hub.type.meta.copy(fontSize = 15.sp, color = Hub.colors.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      HubButton(first, onFirst, Modifier.weight(1f), size = ButtonSize.Large, enabled = !busy)
      HubButton(second, onSecond, Modifier.weight(1f), kind = ButtonKind.Ink, size = ButtonSize.Large, enabled = !busy)
    }
  }
}
