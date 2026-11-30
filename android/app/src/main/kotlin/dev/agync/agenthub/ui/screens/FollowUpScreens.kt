package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.FollowUps
import dev.agync.agenthub.model.SessionNote
import dev.agync.agenthub.model.ThreadRow
import dev.agync.agenthub.ui.components.HubRow
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubField
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.SectionLabel
import dev.agync.agenthub.ui.theme.TextAction

/** The ask's thread, in time order: who, when, and where each follow-up stands. A linked ask is set in under its own answer. */
@Composable
fun ThreadSection(rows: List<ThreadRow>, onCopy: (String) -> Unit, onDrop: (String) -> Unit, modifier: Modifier = Modifier) {
  if (rows.isEmpty()) return
  val c = Hub.colors
  Column(modifier.fillMaxWidth()) {
    SectionLabel("Thread", topPadding = 20.dp)
    rows.forEach { r ->
      HubRow(
        modifier = (if (r.nested) Modifier.background(c.sunk) else Modifier).let { m ->
          if (r.mark == "↷" || r.mark == "→") m.drawBehind { drawLine(c.lineStrong, Offset(1.dp.toPx(), 0f), Offset(1.dp.toPx(), size.height), 2.dp.toPx()) } else m
        },
        glyph = { Text(r.mark, style = Hub.type.mono.copy(fontSize = 18.sp, color = c.ink2)) },
        trailing = r.at,
        leadingInset = if (r.nested) 16.dp else 0.dp,
        verticalPadding = 12.dp,
        head = {
          Text(
            buildAnnotatedString {
              withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.ink)) { append(r.who) }
              append(": ${r.text}")
            },
            style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink),
          )
        },
        content = r.status?.let { status ->
          {
            Column {
              Text(status, style = Hub.type.meta.copy(fontSize = 13.sp, color = if (r.accent) c.accent else c.ink2), modifier = Modifier.padding(top = 2.dp))
              if (r.pendingKey != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  if ((r.copyText ?: r.text).isNotBlank()) HubIconButton(G.Copy, if (r.mark == "→") "Copy your message to the agent" else "Copy your follow-up", { onCopy(r.copyText ?: r.text) }, glyphSize = 20.dp)
                  TextAction(if (status.startsWith("Not sent")) "Discard" else "Cancel", { onDrop(r.pendingKey) })
                }
              }
            }
          }
        },
      )
    }
  }
}

/**
 * The follow-up composer. It quotes the question and what the agent was told last, takes a message, and says plainly
 * that the recorded answer does not change. The key is made once per sheet, so a send that may have landed is safe to repeat.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowUpSheet(
  agent: String,
  quote: Pair<String, String>,
  decision: Boolean,
  session: SessionNote?,
  failures: Int,
  onDismiss: () -> Unit,
  onSend: (String, String) -> Unit,
  error: String? = null,
) {
  val c = Hub.colors
  var text by rememberSaveable { mutableStateOf("") }
  val key = rememberSaveable { java.util.UUID.randomUUID().toString() }
  var sending by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(failures) { sending = false }
  val starters = listOf(if (decision) "Change my decision" else "Change my answer", "Add a condition", "Wait first")
  HubSheet("Follow up", onDismiss) {
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Column(
        Modifier.fillMaxWidth().drawBehind { drawLine(c.lineStrong, Offset(1.dp.toPx(), 0f), Offset(1.dp.toPx(), size.height), 2.dp.toPx()) }.padding(start = 14.dp),
      ) {
        Text(quote.first, style = Hub.type.body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.ink))
        if (quote.second.isNotEmpty()) Text(quote.second, style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp))
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        starters.forEach { s ->
          HubButton(s, { if (!text.startsWith("$s:")) text = (if (text.isBlank()) "$s: " else "$s: $text").take(FollowUps.MAX) }, size = ButtonSize.Normal)
        }
      }
      HubField(
        text, { text = it.take(FollowUps.MAX) }, Modifier.fillMaxWidth(), hint = "Tell $agent what to do instead", singleLine = false, minHeight = 96.dp,
        description = "Follow up to $agent",
      )
      Text(
        "A message to $agent. The recorded answer does not change. " + if (session?.ended == true) "${session.name} has ended, so it gets this when it resumes." else "The hub hands it to $agent when it next checks in.",
        style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2),
      )
      if (error != null) Text(error, style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink))
      HubButton(
        if (sending) "Sending" else "Send follow-up", { sending = true; onSend(text.trim(), key) }, Modifier.fillMaxWidth().widthIn(max = 640.dp),
        kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Send, enabled = text.isNotBlank() && !sending,
      )
    }
  }
}
