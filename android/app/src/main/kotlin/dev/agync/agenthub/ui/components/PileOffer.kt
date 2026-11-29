package dev.agync.agenthub.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.Pile
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.ControlShape
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubCheckbox
import dev.agync.agenthub.ui.theme.HubRadio
import dev.agync.agenthub.ui.theme.hairlineTop

/**
 * The offer to answer a pile together, shown on one of its asks in a run. It states why the asks are one pile and
 * opens the sheet; nothing is sent from here. [big] is walk mode's size: a short line and a 64 dp button.
 */
@Composable
fun PileOffer(pile: Pile, onOpen: () -> Unit, modifier: Modifier = Modifier, big: Boolean = false) {
  val c = Hub.colors
  Column(modifier.fillMaxWidth().background(c.sunk, ControlShape).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("Can answer together", style = Hub.type.label.copy(color = c.ink2), modifier = Modifier.semantics { heading() })
    Text(
      "${pile.agent} has ${pile.size} questions with the same answers. " + if (pile.pick != null) "The same one is recommended." else "None is recommended.",
      style = Hub.type.body.copy(fontSize = if (big) 16.sp else 15.sp, lineHeight = 22.sp, color = c.ink),
    )
    HubButton(
      "Answer ${pile.size} together", onOpen, Modifier.fillMaxWidth().padding(top = 8.dp), size = if (big) ButtonSize.Walk else ButtonSize.Large,
      contentDescription = "Answer ${pile.size} questions from ${pile.agent} together",
    )
  }
}

private val ids = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

/**
 * The pile opened: every ask it covers with its question, a tick on each, the shared answers, and one Send that says
 * how many it answers. Nothing is sent until Send is tapped; each answer then waits the hold window, with Undo all.
 */
@Composable
fun PileSheet(pile: Pile, onSend: (List<Ask>, String) -> Unit, onDismiss: () -> Unit, big: Boolean = false, initialLeft: Set<String> = emptySet()) {
  val c = Hub.colors
  var left by rememberSaveable(stateSaver = ids) { mutableStateOf(initialLeft) }
  var chosen by rememberSaveable { mutableStateOf(pile.pick?.label) }
  val included = pile.asks.filter { it.id !in left }
  val rowMin = if (big) 64.dp else 56.dp
  val answerMin = if (big) 64.dp else 52.dp
  HubSheet("${pile.project ?: pile.agent} · ${pile.size} questions", onDismiss) {
    // The header and the Send row keep 260 dp, so Send stays reachable in landscape; the answers scroll above it.
    BoxWithConstraints {
    Column(Modifier.heightIn(max = minOf(maxHeight * 0.62f, maxHeight - 260.dp).coerceAtLeast(120.dp)).verticalScroll(rememberScrollState())) {
      Text(
        "${pile.agent} asks these. One choice goes to every ask ticked. To reply in your own words, leave an ask out and open it on its own.",
        style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp),
      )
      Text("INCLUDED ${included.size} OF ${pile.size}", style = Hub.type.label.copy(color = c.ink3), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp).semantics { heading() })
      pile.asks.forEachIndexed { i, ask ->
        val on = ask.id !in left
        Row(
          Modifier.fillMaxWidth().then(if (i > 0) Modifier.hairlineTop(c.line) else Modifier).heightIn(min = rowMin)
            .toggleable(on, role = Role.Checkbox) { now -> left = if (now) left - ask.id else left + ask.id }
            .semantics { stateDescription = if (on) "Included" else "Left out" }
            .padding(horizontal = 24.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          HubCheckbox(on)
          Text(ask.sentence, style = Hub.type.body.copy(fontSize = if (big) 18.sp else 16.sp, color = if (on) c.ink else c.ink3), modifier = Modifier.weight(1f))
        }
      }
      Text("ANSWERS", style = Hub.type.label.copy(color = c.ink3), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp).semantics { heading() })
      Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().border(1.dp, c.lineStrong, ControlShape)) {
        pile.options.forEachIndexed { i, o ->
          val selected = chosen == o.label
          Row(
            Modifier.fillMaxWidth().then(if (i > 0) Modifier.hairlineTop(c.line) else Modifier).heightIn(min = answerMin)
              .background(if (o.recommended) c.accentBg else androidx.compose.ui.graphics.Color.Transparent)
              .selectable(selected, role = Role.RadioButton, onClick = { chosen = o.label })
              .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
          ) {
            HubRadio(selected)
            Text(o.label, style = Hub.type.body.copy(fontSize = if (big) 18.sp else 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = c.ink), modifier = Modifier.weight(1f))
            if (o.recommended) RecommendedMark()
          }
        }
      }
      Text("Each answer waits 5 seconds on this phone. Undo all takes back every one.", style = Hub.type.meta.copy(fontSize = 14.sp, color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 8.dp))
    }
    }
    val label = chosen
    val picked = pile.options.firstOrNull { it.label == label }
    val ready = picked != null && included.isNotEmpty()
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      HubButton("Cancel", onDismiss, size = if (big) ButtonSize.Walk else ButtonSize.Large, contentDescription = "Cancel, nothing is sent")
      HubButton(
        if (ready) "Send to ${included.size}: ${picked.label}" else if (picked != null) "Tick an ask" else "Pick an answer", { if (ready) onSend(included, picked.label) }, Modifier.weight(1f),
        kind = ButtonKind.Primary, size = if (big) ButtonSize.Walk else ButtonSize.Large, glyph = if (picked?.recommended == true) G.Star else null, enabled = ready,
        contentDescription = if (ready) "Send to ${included.size} of ${pile.size} asks from ${pile.agent}: ${picked.label}${if (picked.recommended) ", recommended" else ""}" else null,
      )
    }
  }
}
