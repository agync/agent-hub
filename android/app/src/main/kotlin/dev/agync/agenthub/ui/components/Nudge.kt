package dev.agync.agenthub.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.Nudge
import dev.agync.agenthub.model.NudgeReply
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.SectionLabel

/**
 * The "Not ready to answer" group under an ask's answers (an approval's, under its note): two 48 dp rows in one glyph
 * column, never mixed with the answers. Each is one tap: Still relevant? asks the agent at once (through the undo hold),
 * and Ask for more context opens the one sheet that takes a note. Neither answers the ask.
 */
@Composable
fun NotReadyRows(agent: String, sentence: String, onRelevance: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
  val c = Hub.colors
  Column(modifier.fillMaxWidth()) {
    SectionLabel("Not ready to answer", topPadding = 20.dp, rule = false)
    NotReadyRow("Still relevant?", "asks the agent", "Ask $agent if this still matters: $sentence", onRelevance, glyph = { Text("?", style = Hub.type.mono.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = c.ink2)) })
    NotReadyRow(
      "Ask for more context", null, "Ask $agent for more context: $sentence", onMore, Modifier.drawBehind { drawLine(c.line, Offset(0f, 0.5f), Offset(size.width, 0.5f), 1.dp.toPx()) },
      glyph = { Glyph(G.Plus, size = 20.dp, tint = c.ink2) }, end = { Glyph(G.ChevR, size = 20.dp, tint = c.ink2) },
    )
  }
}

@Composable
private fun NotReadyRow(
  label: String, hint: String?, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, glyph: @Composable () -> Unit, end: (@Composable () -> Unit)? = null,
) {
  val c = Hub.colors
  Row(
    modifier.fillMaxWidth().heightIn(min = 48.dp)
      .semantics { contentDescription = description }
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { glyph() }
    Text(label, style = Hub.type.body.copy(color = c.ink), modifier = Modifier.weight(1f))
    if (hint != null) Text(hint, style = Hub.type.meta.copy(color = c.ink2))
    end?.invoke()
  }
}

/**
 * What an agent added to an ask, in place: behind a 2 dp rule, labelled with who and when in words (never colour alone),
 * and with what the person asked above it. A reply that only says the ask still matters reads the same way.
 */
@Composable
fun AddedContext(agent: String, reply: NudgeReply, asked: Nudge?, fmt: Fmt, modifier: Modifier = Modifier, onCopy: ((String) -> Unit)? = null) {
  val c = Hub.colors
  val context = reply.respond == Respond.Context
  val label = if (context) "Added by $agent · ${fmt.time(reply.at)}" else "Still relevant, says $agent · ${fmt.time(reply.at)}"
  Column(
    modifier.fillMaxWidth().drawBehind { drawLine(c.lineStrong, Offset(1.dp.toPx(), 0f), Offset(1.dp.toPx(), size.height), 2.dp.toPx()) }.padding(start = 14.dp, top = 2.dp, bottom = 2.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(label, style = Hub.type.label.copy(color = c.ink2), modifier = Modifier.weight(1f))
      // The copy control sits on the row that holds the string.
      if (onCopy != null && !reply.body.isNullOrBlank()) HubIconButton(G.Copy, "Copy what $agent added", { onCopy(reply.body) }, glyphSize = 20.dp)
    }
    reply.body?.takeIf { it.isNotBlank() }?.let { MarkdownText(it, style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink)) }
    asked?.note?.takeIf { it.isNotBlank() }?.let { Text("You asked: $it · ${fmt.time(asked.at)}", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2)) }
  }
}
