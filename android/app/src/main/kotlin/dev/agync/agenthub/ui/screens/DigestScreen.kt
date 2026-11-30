package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.AgentMarkdown
import dev.agync.agenthub.model.DigestBuilder
import dev.agync.agenthub.model.DigestRow
import dev.agync.agenthub.model.DigestView
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.ui.components.HubRow
import dev.agync.agenthub.ui.components.HubSnackbar
import dev.agync.agenthub.ui.components.agentSentence
import dev.agync.agenthub.ui.theme.ActionBar
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.TextAction
import java.time.Instant

/** What the digest does with a tap, supplied by the host. */
data class DigestActions(
  val onBack: () -> Unit,
  val onSeen: (String) -> Unit,
  val onSeenAll: () -> Unit,
  val onUndo: () -> Unit,
  /** Puts the digest together again with the updates that arrived since it opened. */
  val onShowNew: () -> Unit,
  /** Opens the project's feed, where an update is. */
  val onOpenProject: (String) -> Unit,
)

/**
 * "Since you looked": one line per project with what is new in it, put together on the phone. A line opens to its
 * updates, and a check marks the project seen. A line marked seen keeps its place and height until the screen is left,
 * so nothing moves under the thumb. Nothing here is an ask: asks are on Now.
 */
@Composable
fun DigestScreen(view: DigestView, fmt: Fmt, actions: DigestActions, modifier: Modifier = Modifier, initialOpen: Set<String> = emptySet()) {
  val c = Hub.colors
  Column(modifier.fillMaxSize().background(c.bg).testTag("Digest")) {
    SmallTopBar("Since you looked", onBack = actions.onBack)
    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
      val since = view.since?.let { "Since ${fmt.time(it)} · " }.orEmpty()
      if (view.rows.isNotEmpty()) item(key = "meta") { Text("$since${view.ledeAtOpen}. None need you.", style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) }
      items(view.rows, key = { "line-" + it.line.project }) { row -> DigestLineRow(row, fmt, actions, row.line.project in initialOpen) }
      if (view.fresh > 0) item(key = "new") { NewUpdates(view.fresh, actions.onShowNew) }
      if (view.projects == 0) {
        item(key = "calm") {
          Column(Modifier.padding(start = 16.dp, end = 16.dp, top = if (view.rows.isEmpty()) 8.dp else 24.dp)) {
            Text("You are up to date.", style = Hub.type.itemTitle.copy(fontSize = 24.sp, lineHeight = 31.sp, color = c.ink))
            val seen = view.markedAt?.let { "Seen at ${fmt.time(it)}. " }.orEmpty()
            Text("${seen}New updates collect here, grouped by project.", style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(top = 8.dp))
          }
        }
      }
      item(key = "foot") { Text("Asks are never here. They are on Now.", style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp)) }
    }
    if (view.undoing > 0) {
      Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        HubSnackbar(if (view.undoing == 1) "1 project marked seen" else "${view.undoing} projects marked seen", actionLabel = "Undo", onAction = actions.onUndo)
      }
    }
    ActionBar {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (view.projects > 0) {
          HubButton(
            if (view.projects == 1) "Mark seen" else "Mark all ${view.projects} seen", actions.onSeenAll, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large,
            contentDescription = if (view.projects == 1) "Mark the project seen" else "Mark all ${view.projects} projects seen",
          )
        } else {
          HubButton("Back to Now", actions.onBack, Modifier.weight(1f), size = ButtonSize.Large)
        }
      }
    }
  }
}

/** One project. Open, it opens to its updates; seen, it keeps the height it had so the lines below stay where they were. */
@Composable
private fun DigestLineRow(row: DigestRow, fmt: Fmt, actions: DigestActions, initialOpen: Boolean) {
  val c = Hub.colors
  val line = row.line
  val density = LocalDensity.current
  var open by rememberSaveable(line.project) { mutableStateOf(initialOpen) }
  var all by rememberSaveable(line.project) { mutableStateOf(false) }
  var height by rememberSaveable(line.project) { mutableIntStateOf(0) }
  val keep = if (row.seen && height > 0) Modifier.heightIn(min = with(density) { height.toDp() }) else Modifier
  Box(Modifier.onSizeChanged { if (!row.seen) height = it.height }) {
    if (row.seen) {
      HubRow(
        modifier = keep,
        glyph = { Glyph(G.Check, tint = c.ink2) },
        head = {
          Column {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
              Text(line.project, style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = c.ink2), modifier = Modifier.weight(1f, fill = false))
              Text(line.count.toString(), style = Hub.type.mono.copy(color = c.ink2))
            }
            Text("Seen", style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp))
          }
        },
      )
    } else {
      HubRow(
        glyph = { Glyph(if (open) G.ChevD else G.ChevR, tint = c.ink2) },
        onClick = { open = !open },
        clickLabel = if (open) "Hide the updates in ${line.project}" else "Show the updates in ${line.project}",
        head = {
          Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(line.project, style = Hub.type.body.copy(fontWeight = FontWeight.SemiBold, color = c.ink), modifier = Modifier.weight(1f, fill = false))
                Text(line.count.toString(), style = Hub.type.mono.copy(color = c.ink2))
              }
              if (!open) Text(line.summary, style = Hub.type.meta.copy(fontSize = 15.sp, lineHeight = 21.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp))
            }
            HubIconButton(G.Check, "Mark ${line.project} seen", { actions.onSeen(line.project) }, Modifier.offset(x = 12.dp, y = (-12).dp))
          }
        },
        content = if (open) {
          {
            Column(Modifier.padding(top = 4.dp)) {
              val shown = if (all) line.events else line.events.take(DigestBuilder.SHOWN)
              shown.forEach { e ->
                Row(
                  Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open ${line.project}") { actions.onOpenProject(line.project) }.padding(vertical = 8.dp),
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  Text(fmt.time(e.at), style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.width(48.dp).padding(top = 2.dp))
                  Text(agentSentence(e.who, AgentMarkdown.title(e.text), c), style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 21.sp, color = c.ink), modifier = Modifier.weight(1f))
                }
              }
              if (!all && line.events.size > shown.size) TextAction("Show ${line.events.size - shown.size} more", { all = true }, Modifier.offset(x = (-12).dp))
            }
          }
        } else null,
      )
    }
  }
}

/** The line under the digest that holds updates which arrived since it opened. */
@Composable
private fun NewUpdates(count: Int, onShow: () -> Unit) {
  val c = Hub.colors
  Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(if (count == 1) "1 new update arrived" else "$count new updates arrived", style = Hub.type.body.copy(fontWeight = FontWeight.Medium, color = c.ink))
      Text(if (count == 1) "It waits here until you show it." else "They wait here until you show them.", style = Hub.type.meta.copy(color = c.ink2))
    }
    HubButton("Show", onShow, contentDescription = if (count == 1) "Show the new update" else "Show the $count new updates")
  }
}
