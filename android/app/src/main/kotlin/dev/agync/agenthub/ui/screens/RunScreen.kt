package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import dev.agync.agenthub.model.AnswerOptions
import dev.agync.agenthub.model.AgentMarkdown
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskText
import dev.agync.agenthub.data.SendResult
import dev.agync.agenthub.model.FollowBar
import dev.agync.agenthub.model.FollowTarget
import dev.agync.agenthub.model.FollowUps
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.LaterOption
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.Pile
import dev.agync.agenthub.model.RunDone
import dev.agync.agenthub.model.RunView
import dev.agync.agenthub.model.UndoBar
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.HubSnackbar
import dev.agync.agenthub.ui.components.KindMark
import dev.agync.agenthub.ui.components.AddedContext
import dev.agync.agenthub.ui.components.MarkdownText
import dev.agync.agenthub.ui.components.NotReadyRows
import dev.agync.agenthub.ui.components.OpenAnswers
import dev.agync.agenthub.ui.components.PileOffer
import dev.agync.agenthub.ui.components.PileSheet
import dev.agync.agenthub.ui.theme.ActionBar
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.ControlShape
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubField
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.SectionLabel
import dev.agync.agenthub.ui.theme.StatusPill
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.TextAction
import kotlinx.coroutines.launch
import java.time.Instant

/** What the run does with a tap, supplied by the host so the fingerprint can sit in front of an approval. */
data class RunActions(
  val onClose: () -> Unit,
  val onAnswer: (Ask, String) -> Unit,
  val onDecide: (Ask, Boolean, String?) -> Unit,
  val onLater: (Ask, LaterOption) -> Unit,
  val onUndo: (String) -> Unit,
  val onDone: () -> Unit,
  val onKeepGoing: () -> Unit,
  /** A pile answered with one choice: the asks left ticked, and the option's label. */
  val onAnswerPile: (List<Ask>, String) -> Unit = { _, _ -> },
  /** Sends a follow-up on an answer the run sent: the ask, the text and the key. */
  val onFollowUp: suspend (Ask, String, String) -> SendResult = { _, _, _ -> SendResult.Failed },
  /** Asks the agent about the ask instead of answering it: what to ask, and the note, if any. Held with an Undo like an answer. */
  val onNudge: (Ask, NudgeAsk, String?) -> Unit = { _, _, _ -> },
  /** Copies what an agent added to an ask. */
  val onCopy: (String) -> Unit = {},
)

/**
 * The focus run: one ask to a screen, in layers, with the agent's pick ready to send from the dock, and a planned
 * stop at the end. Every send waits on the phone with an Undo before it goes.
 */
@Composable
fun RunScreen(
  view: RunView, fmt: Fmt, now: Instant, actions: RunActions, modifier: Modifier = Modifier, initialLater: Boolean = false, initialContext: Boolean = false,
  initialPile: Boolean = false, initialLeft: Set<String> = emptySet(), initialNudge: Boolean = false,
) {
  val c = Hub.colors
  var following by rememberSaveable { mutableStateOf<String?>(null) }
  var failures by rememberSaveable { mutableStateOf(0) }
  var error by rememberSaveable { mutableStateOf<String?>(null) }
  // The ask whose Sent bar was dismissed, by hand or by time. The next answer is a different ask and brings its own bar.
  var dismissedFollow by rememberSaveable { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val open = { id: String -> error = null; following = id }
  Box(modifier.fillMaxSize().background(c.bg).testTag("Run")) {
    val done = view.done
    val ask = view.current
    if (done != null) DoneScreen(done, view.undo, view.follow, view.targets, open, fmt, now, actions)
    else if (ask != null) AskScreen(ask, view.position, view.undo, view.follow?.takeIf { it.target.ask.id != dismissedFollow }, open, { dismissedFollow = it }, fmt, now, actions, initialLater, initialContext, hint = view.run.outcomes.isEmpty(), pile = view.pile, initialPile = initialPile, initialLeft = initialLeft, initialNudge = initialNudge)
    view.targets[following]?.let { t ->
      FollowUpSheet(
        t.ask.agent, FollowUps.quoteSent(t.ask, t.label, t.at, fmt), t.ask.kind == AskKind.Approval, null, failures, { following = null },
        { body, key ->
          scope.launch {
            when (val r = actions.onFollowUp(t.ask, body, key)) {
              SendResult.Sent, SendResult.Queued -> following = null
              is SendResult.Rejected -> { error = r.detail?.let { "The hub did not take it: $it" } ?: "The hub did not accept that."; failures++ }
              else -> { error = "The hub could not take that. Try again."; failures++ }
            }
          }
        },
        error = error,
      )
    }
  }
}

/** "Today, 18:00", "Thu 26 Nov, 09:00" or "No deadline": a time and words, never a countdown. */
fun deadlineWords(ask: Ask, fmt: Fmt, now: Instant): String {
  val d = ask.deadline ?: return "No deadline"
  return if (fmt.day(d) == fmt.day(now)) "Today, ${fmt.time(d)}" else "${fmt.day(d)}, ${fmt.time(d)}"
}

private fun sentences(text: String): String {
  val n = AgentMarkdown.plain(text).split(Regex("""(?<=[.!?])\s+""")).count { it.isNotBlank() }
  return if (n == 1) "1 sentence" else "$n sentences"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskScreen(
  ask: Ask, position: String, undo: UndoBar?, follow: FollowBar?, onFollow: (String) -> Unit, onDismissFollow: (String) -> Unit, fmt: Fmt, now: Instant, a: RunActions, initialLater: Boolean, initialContext: Boolean, hint: Boolean,
  pile: Pile?, initialPile: Boolean, initialLeft: Set<String>, initialNudge: Boolean,
) {
  val c = Hub.colors
  var nudging by rememberSaveable(ask.id) { mutableStateOf(initialNudge) }
  var pileOpen by rememberSaveable(ask.id) { mutableStateOf(initialPile) }
  var later by rememberSaveable(ask.id) { mutableStateOf(initialLater) }
  // What an agent added opens the Context by itself, once per reply.
  val agentReply = ask.reply
  val added = agentReply?.takeIf { it.respond == Respond.Context }
  var contextOpen by rememberSaveable(ask.id, agentReply?.eventId) { mutableStateOf(initialContext || added != null) }
  var replying by rememberSaveable(ask.id) { mutableStateOf(false) }
  var reply by rememberSaveable(ask.id) { mutableStateOf("") }
  var note by rememberSaveable(ask.id) { mutableStateOf("") }
  val replyFocus = remember { FocusRequester() }
  val options = AnswerOptions.of(ask.answers)
  val pick = options.firstOrNull()?.takeIf { it.recommended && ask.kind == AskKind.Question }
  val sendPick by rememberUpdatedState(pick?.let { p -> { a.onAnswer(ask, p.value) } })
  val swipe = 96.dp
  Column(Modifier.fillMaxSize()) {
    SmallTopBar(position, titleMuted = true, onBack = a.onClose, backDescription = "End the run", leadGlyph = G.Close)
    Column(
      Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).pointerInput(ask.id) {
        // Swipe right sends the pick, left is Later. A swipe never sends what is not shown as the pick.
        var dx = 0f
        detectHorizontalDragGestures(
          onDragStart = { dx = 0f },
          onDragEnd = {
            if (dx > swipe.toPx()) sendPick?.invoke() else if (dx < -swipe.toPx()) later = true
            dx = 0f
          },
        ) { _, d -> dx += d }
      },
    ) {
      val where = listOfNotNull(ask.project, ask.agent, ask.tool).joinToString(" · ")
      Text(where, style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
      Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        KindMark(ask.kind, accent = false)
        Text("${AskText.kindLabel(ask.kind)} · ${deadlineWords(ask, fmt, now)}", style = Hub.type.metaStrong.copy(fontSize = 13.sp, color = c.ink2), modifier = Modifier.weight(1f, fill = false))
        if (agentReply != null) StatusPill(NudgeWords.updated(agentReply, fmt))
      }
      Text(ask.sentence, style = Hub.type.itemTitle.copy(fontSize = 24.sp, lineHeight = 31.sp, color = c.ink), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp))
      AskText.reLine(ask)?.let { Text(it, style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink2), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 4.dp)) }
      Text(AskText.why(ask), style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink2), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp))
      val body = AskText.contextAfterWhy(ask)
      if (body != null && ask.kind == AskKind.Approval) {
        Text("What approving does, as ${ask.tool ?: ask.agent} wrote it", style = Hub.type.label.copy(color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
        MarkdownText(body, Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 4.dp), Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink))
        if (added != null) AddedContext(ask.agent, added, ask.nudge, fmt, Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp), a.onCopy)
      } else if (body != null || added != null) {
        Row(
          Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp)
            .semantics { stateDescription = if (contextOpen) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button, onClick = { contextOpen = !contextOpen })
            .padding(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Context", style = Hub.type.body.copy(fontWeight = FontWeight.Medium, color = c.ink))
          Text(listOfNotNull(body?.let(::sentences), if (added != null) "${if (body != null) "+ " else ""}1 added" else null).joinToString(" "), style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.weight(1f))
          Glyph(if (contextOpen) G.ChevU else G.ChevD, size = 20.dp, tint = c.ink2)
        }
        if (contextOpen) {
          if (body != null) MarkdownText(body, Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, bottom = 4.dp), Hub.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.ink))
          if (added != null) AddedContext(ask.agent, added, ask.nudge, fmt, Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), a.onCopy)
        }
      }
      if (agentReply?.respond == Respond.Relevant) AddedContext(ask.agent, agentReply, ask.nudge, fmt, Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp), a.onCopy)
      if (ask.kind == AskKind.Question) {
        OpenAnswers(ask.agent, options, { v -> a.onAnswer(ask, v) }, { replying = true }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).widthIn(max = 640.dp))
        if (replying) {
          Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            HubField(
              reply, { reply = it }, Modifier.weight(1f), hint = "Your answer", description = "Reply to ${ask.agent}", focus = replyFocus,
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), onAction = { if (reply.isNotBlank()) a.onAnswer(ask, reply.trim()) },
            )
            Box(Modifier.size(52.dp).border(1.dp, c.lineStrong, ControlShape), contentAlignment = Alignment.Center) {
              HubIconButton(G.Send, "Send reply to ${ask.agent}", { if (reply.isNotBlank()) a.onAnswer(ask, reply.trim()) })
            }
          }
          androidx.compose.runtime.LaunchedEffect(Unit) { replyFocus.requestFocus() }
        }
      } else {
        HubField(
          note, { note = it }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp), hint = "Note for ${ask.tool ?: ask.agent}, optional",
          textStyle = Hub.type.meta.copy(fontSize = 15.sp), minHeight = 48.dp, description = "Note for ${ask.agent}",
        )
      }
      if (pile != null) PileOffer(pile, { pileOpen = true }, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).widthIn(max = 640.dp))
      if (ask.canNudge) NotReadyRows(ask.agent, ask.sentence, { a.onNudge(ask, NudgeAsk.Relevance, null) }, { nudging = true }, Modifier.widthIn(max = 640.dp))
      // The swipes are named once, on the run's first screen; the buttons do the same on every one.
      if (hint) {
        Text(
          if (pick != null) "Swipe right to send the pick, left for Later." else "Swipe left for Later.",
          style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )
      }
      Box(Modifier.padding(bottom = 16.dp))
    }
    if (undo != null) UndoLine(undo, a.onUndo)
    else if (follow != null) FollowLine(follow, covered = replying || WindowInsets.isImeVisible, onFollow, onDismissFollow)
    ActionBar {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubButton("Later", { later = true }, size = ButtonSize.Large, contentDescription = "Later, on this phone")
        if (ask.kind == AskKind.Approval) {
          HubButton("Decline", { a.onDecide(ask, false, note) }, Modifier.weight(1f), size = ButtonSize.Large, contentDescription = "Decline ${ask.agent}: ${ask.sentence}")
          HubButton("Approve", { a.onDecide(ask, true, note) }, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, contentDescription = "Approve ${ask.agent}: ${ask.sentence}")
        } else if (pick != null) {
          HubButton(
            "Send: ${pick.label}", { a.onAnswer(ask, pick.value) }, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Star,
            contentDescription = "Send ${pick.label}, recommended",
          )
        } else {
          HubButton("Pick an answer", {}, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, enabled = false)
        }
      }
    }
  }
  if (later) {
    HubSheet(null, { later = false }) {
      LaterPicker(ask, fmt, now, { o -> later = false; a.onLater(ask, o) }) { later = false }
    }
  }
  if (nudging) NudgeSheet(ask.agent, ask.sentence, { nudging = false }) { note -> nudging = false; a.onNudge(ask, NudgeAsk.Context, note) }
  if (pileOpen && pile != null) PileSheet(pile, { asks, label -> pileOpen = false; a.onAnswerPile(asks, label) }, { pileOpen = false }, initialLeft = initialLeft)
}

/** The answer still held on the phone, with its Undo, above the dock. The words do not count down. */
@Composable
private fun UndoLine(undo: UndoBar, onUndo: (String) -> Unit) {
  Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
    HubSnackbar(undo.message, actionLabel = undo.actionLabel, onAction = { onUndo(undo.askId) })
  }
}

/** How long the Sent bar stays before it goes by itself. */
private const val SENT_BAR_MILLIS = 6_000L

/**
 * The last answer sent, with Follow up, where the undo bar was: one line above the dock, so the dock stays as it is.
 * It goes after [SENT_BAR_MILLIS] (longer when the system asks for more time), on a swipe or on the close glyph, and it is not drawn while the reply composer or the
 * keyboard is open ([covered]); its time starts again once they close. It does not animate, so reduced motion changes
 * nothing. Follow up stays on the done screen's list.
 */
@Composable
private fun FollowLine(follow: FollowBar, covered: Boolean, onFollow: (String) -> Unit, onDismiss: (String) -> Unit) {
  val id = follow.target.ask.id
  // The system's "Time to take action" can lengthen it: the bar holds a control.
  val millis = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(SENT_BAR_MILLIS, containsIcons = true, containsText = true, containsControls = true) ?: SENT_BAR_MILLIS
  LaunchedEffect(id, covered) {
    if (!covered) {
      delay(millis)
      onDismiss(id)
    }
  }
  if (covered) return
  var drag by remember(id) { mutableFloatStateOf(0f) }
  Box(
    Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("Sent bar").offset { IntOffset(drag.roundToInt(), 0) }
      .pointerInput(id) {
        detectHorizontalDragGestures(
          onDragEnd = { if (abs(drag) > size.width / 4f) onDismiss(id) else drag = 0f },
          onDragCancel = { drag = 0f },
        ) { _, dx -> drag += dx }
      },
  ) {
    HubSnackbar(follow.message, actionLabel = "Follow up", onAction = { onFollow(id) }, onDismiss = { onDismiss(id) })
  }
}

@Composable
private fun DoneScreen(done: RunDone, undo: UndoBar?, follow: FollowBar?, targets: Map<String, FollowTarget>, onFollow: (String) -> Unit, fmt: Fmt, now: Instant, a: RunActions) {
  val c = Hub.colors
  Column(Modifier.fillMaxSize()) {
    SmallTopBar("Run done", titleMuted = true, onBack = a.onDone, backDescription = "Back to Now", leadGlyph = G.Close)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
      Text(done.headline, style = Hub.type.itemTitle.copy(fontSize = 24.sp, lineHeight = 31.sp, color = c.ink), modifier = Modifier.widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp))
      Text(done.dueLine, style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
      if (done.newAsks > 0) {
        Text(
          if (done.newAsks == 1) "1 new ask arrived. It waits on Now." else "${done.newAsks} new asks arrived. They wait on Now.",
          style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
        )
      }
      if (done.answered.isNotEmpty()) {
        SectionLabel("You answered", count = done.answered.size)
        done.answered.forEach { (ask, label) ->
          Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
              Text(ask.sentence, style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2))
              Text(label, style = Hub.type.body.copy(fontWeight = FontWeight.Medium, color = c.ink), modifier = Modifier.padding(top = 2.dp))
            }
            if (ask.id in targets) TextAction("Follow up", { onFollow(ask.id) }, Modifier.semantics { contentDescription = "Follow up to ${ask.agent}: ${ask.sentence}" })
          }
        }
      }
      if (done.asked.isNotEmpty()) {
        SectionLabel("Asked the agent", count = done.asked.size)
        done.asked.forEach { (ask, line) ->
          Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
            Text(ask.sentence, style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2))
            Text(line, style = Hub.type.body.copy(fontWeight = FontWeight.Medium, color = c.ink), modifier = Modifier.padding(top = 2.dp))
          }
        }
      }
      if (done.left.isNotEmpty()) {
        SectionLabel("Left", count = done.left.size)
        done.left.forEach { ask ->
          Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.TopCenter) { KindMark(ask.kind, accent = false) }
            Column(Modifier.weight(1f)) {
              Text(ask.sentence, style = Hub.type.body.copy(color = c.ink))
              Text(deadlineWords(ask, fmt, now), style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(top = 2.dp))
            }
          }
        }
      }
      Box(Modifier.padding(bottom = 16.dp))
    }
    if (undo != null) UndoLine(undo, a.onUndo)
    ActionBar {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HubButton("Done", a.onDone, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, contentDescription = "Done, back to Now")
        val more = done.more
        if (more != null) {
          val n = more.all.size
          HubButton("Keep going: $n more, about ${more.allMinutes} min", a.onKeepGoing, Modifier.weight(1f), size = ButtonSize.Large)
        }
      }
    }
  }
}
