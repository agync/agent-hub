package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.AnswerOptions
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskText
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.LaterOption
import dev.agync.agenthub.model.LaterTimes
import dev.agync.agenthub.model.NowBuilder
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.AddedContext
import dev.agync.agenthub.ui.components.NotReadyRows
import dev.agync.agenthub.ui.components.OpenAnswers
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.StatusPill
import dev.agync.agenthub.ui.theme.TextAction
import java.time.Instant

/**
 * One ask opened in place, over the list. The same layers as the opened ask: where it is from, its kind and
 * deadline, the question, why it is here, then the answers. Tapping an answer sends it. The list behind stays
 * where it was, and swiping the sheet down closes it without answering.
 */
@Composable
fun QuickSheet(
  ask: Ask,
  fmt: Fmt,
  now: Instant,
  onDismiss: () -> Unit,
  onVerb: (String) -> Unit,
  onOpen: () -> Unit,
  onLater: (LaterOption) -> Unit,
  modifier: Modifier = Modifier,
  initialLater: Boolean = false,
  /** Asks the agent about the ask: what to ask and the note, if any. The sheet closes after. */
  onNudge: (NudgeAsk, String?) -> Unit = { _, _ -> },
  initialNudge: Boolean = false,
) {
  // The sheet holds one thing at a time: the ask, the Later picker or the Ask for more form. Each swaps the content; none opens a second sheet.
  var mode by rememberSaveable(ask.id) { mutableStateOf(if (initialLater) SheetMode.Later else if (initialNudge) SheetMode.Nudge else SheetMode.Ask) }
  val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
  HubSheet(
    null, onDismiss,
    modifier.testTag("Quick sheet").semantics { paneTitle = when (mode) { SheetMode.Later -> "Later"; SheetMode.Nudge -> "Ask ${ask.agent} for more"; SheetMode.Ask -> ask.sentence } },
  ) {
    Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState())) {
      when (mode) {
        SheetMode.Later -> LaterPicker(ask, fmt, now, onLater) { mode = SheetMode.Ask }
        SheetMode.Nudge -> NudgeForm(ask.agent, ask.sentence, { mode = SheetMode.Ask }) { note -> onNudge(NudgeAsk.Context, note) }
        SheetMode.Ask -> Layers(ask, fmt, onVerb, onOpen, { onNudge(NudgeAsk.Relevance, null) }, { mode = SheetMode.Nudge }) { mode = SheetMode.Later }
      }
    }
  }
}

private enum class SheetMode { Ask, Later, Nudge }

@Composable
private fun Layers(ask: Ask, fmt: Fmt, onVerb: (String) -> Unit, onOpen: () -> Unit, onRelevance: () -> Unit, onMore: () -> Unit, onLater: () -> Unit) {
  val c = Hub.colors
  val reply = ask.reply
  val where = listOfNotNull(ask.project, ask.tool, ask.machine).joinToString(" · ")
  Text(listOf(ask.agent, where).filter { it.isNotEmpty() }.joinToString(" · "), style = Hub.type.mono.copy(color = c.ink3), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
  val deadline = ask.deadline?.let { "due ${fmt.time(it)}" }
  Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(listOfNotNull(AskText.kindLabel(ask.kind), deadline).joinToString(" · "), style = Hub.type.metaStrong.copy(fontSize = 13.sp, color = c.ink2), modifier = Modifier.weight(1f, fill = false))
    if (reply != null) StatusPill(NudgeWords.updated(reply, fmt))
  }
  Text(ask.sentence, style = Hub.type.itemTitle.copy(fontSize = 20.sp, lineHeight = 27.sp, color = c.ink), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
  AskText.reLine(ask)?.let { Text(it, style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp)) }
  Text(AskText.why(ask), style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
  val body = AskText.contextAfterWhy(ask)
  if (body != null) {
    Text(
      if (ask.kind == AskKind.Approval) "What approving does, as ${ask.agent} wrote it" else "Context",
      style = Hub.type.label.copy(color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp),
    )
    Text(body, style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink), maxLines = 8, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
  }
  if (reply != null) AddedContext(ask.agent, reply, ask.nudge, fmt, Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp))
  Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
    when (ask.kind) {
      AskKind.Question -> OpenAnswers(ask.agent, AnswerOptions.of(NowBuilder.verbs(ask)), onVerb, onOpen)
      else ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          NowBuilder.verbs(ask).forEachIndexed { i, v ->
            val primary = ask.kind == AskKind.Approval && i == 0
            HubButton(
              v, { onVerb(v) }, Modifier.weight(1f), kind = if (primary) ButtonKind.Primary else ButtonKind.Default, size = ButtonSize.Large,
              contentDescription = if (ask.kind == AskKind.Approval) "$v ${ask.agent}: ${ask.sentence}" else "$v the idea: ${ask.sentence}",
            )
          }
        }
    }
  }
  if (ask.canNudge) NotReadyRows(ask.agent, ask.sentence, onRelevance, onMore)
  Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
    TextAction("Later", onLater)
    TextAction("Open", onOpen)
  }
}

@Composable
internal fun LaterPicker(ask: Ask, fmt: Fmt, now: Instant, onLater: (LaterOption) -> Unit, onCancel: () -> Unit) {
  val c = Hub.colors
  Text("Later, on this phone", style = Hub.type.section.copy(color = c.ink), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 4.dp))
  Text(
    "It stays where it is, marked Later, and moves to Can wait when the list is next put together. It comes back by itself. Other devices still show it. The agent keeps waiting.",
    style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
  )
  LaterTimes.options(ask, now, fmt.zone).forEach { o ->
    val sameDay = fmt.day(o.until) == fmt.day(now)
    val at = if (sameDay) fmt.time(o.until) else "${fmt.day(o.until)}, ${fmt.time(o.until)}"
    Row(
      Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = null, onClick = { onLater(o) }).padding(horizontal = 24.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f)) {
        Text(o.label, style = Hub.type.body.copy(fontWeight = FontWeight.Medium, color = c.ink))
        if (o.afterDeadline) Text("after it declines itself", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
      }
      if (o.default) Text("Default", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
      Text(at, style = Hub.type.mono.copy(color = c.ink2))
    }
  }
  Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { TextAction("Cancel", onCancel) }
}
