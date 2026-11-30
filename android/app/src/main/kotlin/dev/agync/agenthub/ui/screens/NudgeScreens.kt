package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubField

/** The three lines that start a question. Each adds a line to the field; none is chosen for the person. */
private val STARTERS = listOf("What changes between the options?", "Show the numbers", "Why now?")

/**
 * The Ask for more form: the ask quoted, what happens, starters, one optional field and two buttons. It draws its own
 * title, so a sheet can swap to it as it does for Later. Nothing is sent until the filled button is tapped, and
 * [onSend] gets the note or null.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NudgeForm(agent: String, sentence: String, onCancel: () -> Unit, onSend: (String?) -> Unit) {
  val c = Hub.colors
  var text by rememberSaveable { mutableStateOf("") }
  Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Ask $agent for more", style = Hub.type.section.copy(color = c.ink), modifier = Modifier.padding(top = 8.dp))
    Column(Modifier.fillMaxWidth().drawBehind { drawLine(c.lineStrong, Offset(1.dp.toPx(), 0f), Offset(1.dp.toPx(), size.height), 2.dp.toPx()) }.padding(start = 14.dp)) {
      Text(sentence, style = Hub.type.body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.ink))
      Text("The ask stays open. You can still answer it.", style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      STARTERS.forEach { s ->
        HubButton(s, { if (s !in text.lines()) text = (if (text.isBlank()) s else text.trimEnd() + "\n" + s).take(NudgeWords.MAX) }, size = ButtonSize.Normal)
      }
    }
    HubField(
      text, { text = it.take(NudgeWords.MAX) }, Modifier.fillMaxWidth(), hint = "What do you need to know?", singleLine = false, minHeight = 96.dp,
      description = "What do you need to know?",
    )
    Text("Optional. It gets this on its next hub call.", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
    Row(Modifier.fillMaxWidth().widthIn(max = 640.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      HubButton("Cancel", onCancel, Modifier.weight(1f), size = ButtonSize.Large)
      HubButton("Ask for more", { onSend(text.trim().ifEmpty { null }) }, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large)
    }
  }
}

/** The Ask for more form as its own sheet, in the slot the Follow up sheet uses over a run and an opened ask. */
@Composable
fun NudgeSheet(agent: String, sentence: String, onDismiss: () -> Unit, onSend: (String?) -> Unit) {
  HubSheet(null, onDismiss, Modifier.semantics { paneTitle = "Ask $agent for more" }) { NudgeForm(agent, sentence, onDismiss, onSend) }
}
