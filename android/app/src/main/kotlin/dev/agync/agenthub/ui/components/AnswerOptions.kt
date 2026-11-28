package dev.agync.agenthub.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.agync.agenthub.model.AnswerOption
import dev.agync.agenthub.ui.theme.ControlShape
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub

/** The mark on the recommended answer: a line star and "rec", read aloud as "Recommended". */
@Composable
fun RecommendedMark(modifier: Modifier = Modifier) {
  val c = Hub.colors
  Row(modifier.clearAndSetSemantics { contentDescription = "Recommended" }, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
    Glyph(G.Star, size = 16.dp, tint = c.accent)
    Text("rec", style = Hub.type.meta.copy(color = c.accent, fontWeight = FontWeight.SemiBold))
  }
}

/** One full-width, at least 48 high answer row. [number] leads it; a recommended row is tinted and carries the mark. */
@Composable
private fun AnswerRow(option: AnswerOption, number: Int?, onClick: () -> Unit, description: String, modifier: Modifier = Modifier, tinted: Boolean = option.recommended) {
  val c = Hub.colors
  Row(
    modifier.fillMaxWidth().heightIn(min = 48.dp)
      .background(if (tinted) c.accentBg else Color.Transparent)
      .semantics { contentDescription = description }
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (number != null) Text("$number", style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.width(16.dp))
    Text(option.label, style = Hub.type.body.copy(color = c.ink, fontWeight = FontWeight.Normal), modifier = Modifier.weight(1f))
    if (option.recommended) RecommendedMark()
  }
}

@Composable
private fun ReplyRow(onClick: () -> Unit, agent: String, modifier: Modifier = Modifier) {
  val c = Hub.colors
  Row(
    modifier.fillMaxWidth().heightIn(min = 48.dp)
      .semantics { contentDescription = "Reply to $agent in my own words" }
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text("Reply in my own words", style = Hub.type.body.copy(color = c.ink), modifier = Modifier.weight(1f))
    Glyph(G.Reply, size = 20.dp, tint = c.ink2)
  }
}

/** A bordered list of answer rows with hairlines between, the reply row last when there is one. */
@Composable
private fun AnswerList(agent: String, options: List<AnswerOption>, numbers: List<Int>?, onAnswer: (String) -> Unit, onReply: (() -> Unit)?, modifier: Modifier = Modifier) {
  val c = Hub.colors
  Column(modifier.fillMaxWidth().border(1.dp, c.lineStrong, ControlShape)) {
    options.forEachIndexed { i, o ->
      val rule = Modifier.drawBehind { if (i > 0) drawLine(c.line, Offset(0f, 0.5f), Offset(size.width, 0.5f), 1.dp.toPx()) }
      AnswerRow(o, numbers?.get(i), { onAnswer(o.value) }, "Answer $agent: ${o.label}", rule)
    }
    if (onReply != null) ReplyRow(onReply, agent, Modifier.drawBehind { if (options.isNotEmpty()) drawLine(c.line, Offset(0f, 0.5f), Offset(size.width, 0.5f), 1.dp.toPx()) })
  }
}

/**
 * The answers on a Now row. With a recommendation: it as one primary button and the rest folded away.
 * Without one: every answer as a row. The reply row comes last either way.
 */
@Composable
fun NowAnswers(agent: String, options: List<AnswerOption>, onAnswer: (String) -> Unit, onReply: () -> Unit, modifier: Modifier = Modifier) {
  val c = Hub.colors
  val rec = options.firstOrNull()?.takeIf { it.recommended }
  var open by rememberSaveable { mutableStateOf(false) }
  Column(modifier.fillMaxWidth().padding(top = 8.dp)) {
    if (rec == null) {
      AnswerList(agent, options, options.indices.map { it + 1 }, onAnswer, onReply)
      return@Column
    }
    Row(
      Modifier.fillMaxWidth().heightIn(min = 52.dp).background(c.accentBg, ControlShape).border(1.dp, c.accent, ControlShape)
        .semantics { contentDescription = "Answer $agent: ${rec.label}" }
        .clickable(role = Role.Button, onClick = { onAnswer(rec.value) })
        .padding(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(rec.label, style = Hub.type.buttonLarge.copy(color = c.ink), modifier = Modifier.weight(1f))
      RecommendedMark()
    }
    val others = options.drop(1)
    val positions = others.indices.map { it + 2 }
    val summary = if (others.size == 1) "1 other answer, or reply" else "${others.size} other answers, or reply"
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
        .clickable(role = Role.Button, onClick = { open = !open })
        .padding(horizontal = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(summary, style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.weight(1f))
      Glyph(if (open) G.ChevU else G.ChevD, size = 20.dp, tint = c.ink2)
    }
    if (open) AnswerList(agent, others, positions, onAnswer, onReply)
  }
}

/** The answers on an opened ask: every option in its given place, the recommended one tinted, then the reply row when there is one. */
@Composable
fun OpenAnswers(agent: String, options: List<AnswerOption>, onAnswer: (String) -> Unit, onReply: (() -> Unit)?, modifier: Modifier = Modifier) {
  AnswerList(agent, options, null, onAnswer, onReply, modifier.padding(bottom = 8.dp))
}
