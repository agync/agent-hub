package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.data.DevicePrefs
import dev.agync.agenthub.data.QueuedDecision
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.NowFilter
import dev.agync.agenthub.model.NudgeWords
import dev.agync.agenthub.model.AskText
import dev.agync.agenthub.model.NowModel
import dev.agync.agenthub.model.RowState
import dev.agync.agenthub.model.SteadyGroup
import dev.agync.agenthub.model.SteadyList
import dev.agync.agenthub.model.SteadyRow
import dev.agync.agenthub.ui.components.AskRow
import dev.agync.agenthub.ui.components.EventRow
import dev.agync.agenthub.ui.components.GlyphList
import dev.agync.agenthub.ui.components.HeroNote
import dev.agync.agenthub.ui.components.HubRow
import dev.agync.agenthub.ui.components.KindMark
import dev.agync.agenthub.ui.components.LedeText
import dev.agync.agenthub.ui.components.QueuedLine
import dev.agync.agenthub.ui.components.SessionRow
import dev.agync.agenthub.ui.components.agentSentence
import dev.agync.agenthub.ui.theme.Banner
import dev.agync.agenthub.ui.theme.statusBarPadding
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.CollapsedBar
import dev.agync.agenthub.ui.theme.Foot
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.StatusPill
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubChip
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.HubSwitcher
import dev.agync.agenthub.ui.theme.SectionLabel
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.TextAction
import dev.agync.agenthub.ui.theme.TitleBlock
import dev.agync.agenthub.ui.theme.ToolsRow
import dev.agync.agenthub.viewmodel.NowScreenKind
import dev.agync.agenthub.viewmodel.NowUi

/** What Now does with a tap, supplied by the host so a fingerprint or a tablet pane can sit in between. */
data class NowActions(
  val onOpenAsk: (Ask) -> Unit,
  val onVerb: (Ask, String) -> Unit,
  val onFilter: (NowFilter) -> Unit,
  val onRefresh: () -> Unit,
  val onSwitchHub: () -> Unit,
  val onSearch: () -> Unit,
  val onMore: () -> Unit,
  val onSessions: () -> Unit,
  /** Opens the digest of what is new, one line per project. */
  val onOpenDigest: () -> Unit,
  val onCancelQueued: (String) -> Unit,
  val onScanFresh: () -> Unit,
  val onPairAgain: () -> Unit,
  val onDetails: () -> Unit,
  val onCopy: (String) -> Unit,
  val onOpenSession: (String) -> Unit,
  /** Removes a hub that no longer accepts this phone, with everything this phone kept for it. */
  val onForget: () -> Unit = {},
  /** Opens an ask in a sheet over the list. Null where the ask is read in a pane beside it. */
  val onQuick: ((Ask) -> Unit)? = null,
  /** Puts the order together again with the asks that arrived since the list opened. */
  val onShowNew: () -> Unit = {},
  /** Pull to refresh. Fetches and puts the order together again, which a plain refresh does not. */
  val onPullRefresh: () -> Unit = onRefresh,
  /** Takes back an answer still held on this phone. */
  val onUndo: (String) -> Unit = {},
  /** Starts a focus run: the quick ones when true. Null where no run is offered, as in a tablet's list. */
  val onStartRun: ((Boolean) -> Unit)? = null,
  /** Starts walk mode: the run read aloud. Null where no run is offered. */
  val onWalk: (() -> Unit)? = null,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NowScreen(ui: NowUi, fmt: Fmt, actions: NowActions, modifier: Modifier = Modifier, refreshing: Boolean = false, selectedAskId: String? = null, bar: Boolean = true, initialScrollIndex: Int = 0) {
  val c = Hub.colors
  when (val k = ui.kind) {
    is NowScreenKind.Unreachable -> UnreachableScreen(ui, k, actions)
    is NowScreenKind.Unpaired -> UnpairedScreen(ui, k, actions)
    is NowScreenKind.TooOld -> TooOldScreen(ui, k, actions)
    is NowScreenKind.Loading -> LoadingScreen(ui, actions, bar)
    else -> {
      val state = rememberLazyListState(initialFirstVisibleItemIndex = initialScrollIndex)
      val collapsed by remember { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 120 } }
      Column(modifier.fillMaxSize().background(c.bg)) {
        if (bar) {
          if (collapsed) {
            CollapsedBar("Now") {
              HubIconButton(G.Search, "Search", actions.onSearch)
            }
          } else {
            Row(Modifier.fillMaxWidth().statusBarPadding().padding(horizontal = 4.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
              HubSwitcher(ui.hubName, actions.onSwitchHub)
              Box(Modifier.weight(1f))
              HubIconButton(G.Search, "Search", actions.onSearch)
            }
          }
        }
        // The list moves down as it is pulled, so the indicator has its own room above it and never covers the chips.
        val pull = rememberPullToRefreshState()
        PullToRefreshBox(
          refreshing, actions.onPullRefresh, Modifier.weight(1f), state = pull,
          indicator = { PullToRefreshDefaults.Indicator(pull, refreshing, Modifier.align(Alignment.TopCenter)) },
        ) {
          Box(Modifier.fillMaxSize().graphicsLayer { translationY = pull.distanceFraction * PULL_THRESHOLD.toPx() }) {
            NowList(ui, fmt, actions, state, selectedAskId, showTitle = bar)
          }
        }
      }
    }
  }
}

/** The list pane's header on a tablet: the hub switcher and search, no large title. */
@Composable
fun TabletListHeader(hubName: String, onSwitchHub: () -> Unit, onSearch: () -> Unit) {
  Row(Modifier.fillMaxWidth().statusBarPadding().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    HubSwitcher(hubName, onSwitchHub)
    Box(Modifier.weight(1f))
    HubIconButton(G.Search, "Search", onSearch)
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowList(ui: NowUi, fmt: Fmt, actions: NowActions, state: LazyListState, selectedAskId: String?, showTitle: Boolean = true) {
  val m = ui.model
  val c = Hub.colors
  val all = ui.filter == NowFilter.All
  val steady = ui.steady
  val showSteady = all || ui.filter == NowFilter.NeedsYou
  var expanded by rememberSaveable { mutableStateOf(false) }
  val heldIds = steady.rows.mapTo(HashSet()) { it.ask.id }
  val later = if (showSteady) m.canWait.filter { it.id !in heldIds } else m.canWait
  val toSend = if (showSteady) m.waitingToSend.filter { it.queued.askId !in heldIds } else m.waitingToSend
  LazyColumn(Modifier.fillMaxSize(), state = state) {
    if (showTitle) item(key = "title") { TitleBlock("Now", ui.meta) }
    if (ui.offlineBanner != null) {
      item(key = "banner") {
        Banner(G.Offline, actions = {
          TextAction("Try again", actions.onRefresh)
          TextAction("Details", actions.onDetails)
        }) { Text(boldLead(ui.offlineBanner, "Cannot reach ${ui.hubName}.", c), style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 21.sp, color = c.ink)) }
      }
    }
    stickyHeader(key = "tools") {
      ToolsRow(Modifier.background(c.bg)) {
        HubChip("All", ui.filter == NowFilter.All, { actions.onFilter(NowFilter.All) }, count = m.allCount)
        HubChip("Needs you", ui.filter == NowFilter.NeedsYou, { actions.onFilter(NowFilter.NeedsYou) }, count = m.needsYou.size, countAccent = true)
        if (ui.sinceLabel == "Waiting to send") HubChip("Waiting to send", ui.filter == NowFilter.WaitingToSend, { actions.onFilter(NowFilter.WaitingToSend) }, count = m.waitingToSend.size)
      }
    }
    if (all && ui.offlineBanner == null) item(key = "lede") { LedeText(SteadyList.lede(steady)) }
    val offer = ui.offer
    if (showSteady && offer != null && actions.onStartRun != null) item(key = "run-offer") { RunOfferCard(offer, actions.onStartRun, actions.onWalk) }
    if (all && steady.open == 0 && steady.fresh.isEmpty() && steady.rows.isEmpty() && ui.offlineBanner == null) {
      item(key = "empty-help") {
        Text(
          "When an agent asks a question or wants a decision, it lands here and on your phone's shade. You can leave the app closed.",
          style = Hub.type.body.copy(fontSize = 15.sp, lineHeight = 23.sp, color = c.ink2), modifier = Modifier.padding(horizontal = 16.dp),
        )
      }
    }
    if (showSteady && steady.rows.isNotEmpty()) {
      val shown = steady.visible(expanded)
      var group: SteadyGroup? = null
      for (row in shown) {
        if (row.group != group) {
          group = row.group
          val inGroup = row.group
          val waiting = steady.rows.count { it.group == inGroup && it.state is RowState.Open }
          item(key = "group-" + inGroup) { SectionLabel(inGroup.label, count = waiting.takeIf { it > 0 }, accent = waiting > 0) }
        }
        item(key = "ask-" + row.ask.id) {
          HeldRow(row, fmt, ui, actions, selectedAskId)
        }
      }
      if (steady.rows.size > shown.size) {
        item(key = "more") { TextAction("Show ${steady.rows.size - shown.size} more", { expanded = true }, Modifier.padding(start = 4.dp)) }
      }
    }
    if (showSteady && steady.fresh.isNotEmpty()) {
      item(key = "new") { NewAsks(steady.fresh.size, actions.onShowNew) }
    }
    if ((all || ui.filter == NowFilter.NeedsYou) && later.isNotEmpty()) {
      item(key = "wait-label") { SectionLabel("Can wait", count = later.size) }
      items(later, key = { "wait-" + it.id }) { ask ->
        if (ask.waitingOnAgent) AgentWaitingRow(ask, fmt, ui, actions, selectedAskId)
        else AskRow(ask, fmt.stamp(ask.askedAt, ui.now), { openAsk(actions, ask) }, { v -> actions.onVerb(ask, v) }, selected = ask.id == selectedAskId, glyphOverride = G.Clock, sub = "Later on this ${deviceWord()}, until ${ui.snoozeUntil(ask, fmt)}")
      }
    }
    if ((all || ui.filter == NowFilter.WaitingToSend) && toSend.isNotEmpty()) {
      item(key = "send-label") { SectionLabel("Waiting to send", count = toSend.size) }
      items(toSend, key = { "send-" + it.queued.askId }) { row ->
        QueuedAskRow(row.queued, row.ask, fmt, ui, actions)
      }
    }
    if (all && m.live.isNotEmpty()) {
      item(key = "live-label") { SectionLabel("Live", count = m.live.count { it.parent == null }, endText = "Sessions", onEnd = actions.onSessions) }
      items(m.live, key = { "live-" + it.id }) { s -> SessionRow(s, ui.now, fmt, onClick = { actions.onOpenSession(s.id) }) }
    }
    if (all && ui.offlineBanner == null && ui.digestNow.projects > 0) {
      item(key = "digest-label") { SectionLabel("Since you looked", endText = "Open digest", onEnd = actions.onOpenDigest) }
      item(key = "digest") {
        HubRow(
          glyph = { Glyph(G.Stack, tint = c.ink2) },
          onClick = actions.onOpenDigest,
          clickLabel = "Open the digest",
          head = {
            Column {
              Text(ui.digestNow.lede, style = Hub.type.body.copy(color = c.ink))
              Text("None of them need you", style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp))
            }
          },
        )
      }
    }
    if (all && steady.rows.isEmpty() && steady.fresh.isEmpty() && m.answeredToday.isNotEmpty()) {
      item(key = "earlier-label") { SectionLabel("Earlier today") }
      items(m.answeredToday, key = { "done-" + it.id }) { e -> EventRow(e, fmt.stamp(e.at, ui.now)) }
    }
    if (ui.refused.isNotEmpty() && all) {
      item(key = "refused-label") { SectionLabel("Not sent", count = ui.refused.size) }
      items(ui.refused, key = { "refused-" + it.askId }) { q -> NotSentRow(q, fmt, actions) }
    }
    item(key = "end") { Box(Modifier.padding(bottom = 24.dp)) }
  }
}

/** A tap on a row: the sheet over the list where there is one, otherwise the ask itself. */
private fun openAsk(actions: NowActions, ask: Ask) = actions.onQuick?.invoke(ask) ?: actions.onOpenAsk(ask)

/**
 * One row of the steady list. Whatever it says, it keeps the height it had while it was open, so the rows
 * below it do not move when it is answered.
 */
@Composable
private fun HeldRow(row: SteadyRow, fmt: Fmt, ui: NowUi, actions: NowActions, selectedAskId: String?) {
  val ask = row.ask
  val density = LocalDensity.current
  var openHeight by remember(ask.id) { mutableIntStateOf(0) }
  val open = row.state is RowState.Open
  val keep = if (!open && openHeight > 0) Modifier.heightIn(min = with(density) { openHeight.toDp() }) else Modifier
  Box(Modifier.onSizeChanged { if (open) openHeight = it.height }.then(keep)) {
    val clock = fmt.stamp(ask.askedAt, ui.now)
    when (val st = row.state) {
      RowState.Open ->
        AskRow(
          ask, clock, { openAsk(actions, ask) }, { v -> actions.onVerb(ask, v) }, selected = ask.id == selectedAskId, receipts = receiptsLine(ask, fmt, ui, row.group),
          updated = ask.reply?.let { NudgeWords.updated(it, fmt) }, updatedLine = ask.reply?.let { NudgeWords.replied(ask.agent, it) },
          note = if (ui.offlineBanner != null && ask.kind == dev.agync.agenthub.model.AskKind.Approval) "A decision waits on this phone until the hub is back. If the ask closes first, it is not sent and you are told." else null,
        )
      is RowState.Later ->
        AskRow(ask, clock, { openAsk(actions, ask) }, { v -> actions.onVerb(ask, v) }, selected = ask.id == selectedAskId, glyphOverride = G.Clock, sub = "Later on this ${deviceWord()}, until ${fmt.time(st.until)}")
      RowState.Queued -> ui.unsent.firstOrNull { it.askId == ask.id }?.let { QueuedAskRow(it, ask, fmt, ui, actions) }
      is RowState.Answered -> AnsweredRow(ask, st.sent, clock, fmt)
      is RowState.Holding -> AnsweredRow(ask, st.sent, clock, fmt) { HubButton("Undo", { actions.onUndo(ask.id) }, Modifier.padding(top = 8.dp), contentDescription = if (st.sent.nudge) "Undo asking ${ask.agent}" else "Undo the answer to ${ask.agent}") }
      is RowState.Asked -> AskedRow(ask, st.nudge, clock, fmt, { actions.onOpenAsk(ask) })
    }
  }
}

/** What is left of an ask once it no longer waits: the same sentence, and what this phone sent. A nudge held on the phone says what was asked, not "Sent". */
@Composable
private fun AnsweredRow(ask: Ask, sent: dev.agync.agenthub.model.Sent?, clock: String, fmt: Fmt, verb: (@Composable () -> Unit)? = null) {
  val c = Hub.colors
  HubRow(
    glyph = { if (sent?.nudge == true) KindMark(ask.kind, accent = false) else Glyph(G.Check, tint = c.ink2) },
    trailing = clock,
    head = {
      Column {
        Text(agentSentence(ask.agent, dev.agync.agenthub.model.AskText.rowTail(ask), c), style = Hub.type.body.copy(color = c.ink2))
        QueuedLine(
          if (sent == null) "No longer waits on you" else if (sent.nudge) "${sent.label} · ${fmt.time(sent.at)}" else "Sent: ${sent.label} · ${fmt.time(sent.at)}",
          Modifier.padding(top = 8.dp), glyph = if (sent?.nudge == true) G.Queue else G.Check,
        )
      }
    },
    content = verb,
  )
}

/** A row the person asked the agent about, kept where it was until Now is put together again: what was asked and when. */
@Composable
private fun AskedRow(ask: Ask, nudge: dev.agync.agenthub.model.Nudge, clock: String, fmt: Fmt, onOpen: () -> Unit) {
  val c = Hub.colors
  HubRow(
    glyph = { KindMark(ask.kind, accent = false) },
    trailing = clock,
    onClick = onOpen,
    clickLabel = "Open ${ask.agent}",
    head = {
      Column {
        Text(agentSentence(ask.agent, dev.agync.agenthub.model.AskText.rowTail(ask), c), style = Hub.type.body.copy(color = c.ink2))
        QueuedLine("${NudgeWords.label(nudge.ask)} · ${fmt.time(nudge.at)}", Modifier.padding(top = 8.dp))
      }
    },
  )
}

/**
 * An ask waiting on its agent, under Can wait: the neutral pill with a hollow dot and the words "Waiting on <agent>", then
 * when it was asked and given. It has no verbs; the row opens the ask, which can still be answered.
 */
@Composable
private fun AgentWaitingRow(ask: Ask, fmt: Fmt, ui: NowUi, actions: NowActions, selectedAskId: String?) {
  val c = Hub.colors
  val nudge = ask.nudge
  HubRow(
    glyph = { KindMark(ask.kind, accent = false) },
    trailing = fmt.stamp(ask.askedAt, ui.now),
    selected = ask.id == selectedAskId,
    onClick = { actions.onOpenAsk(ask) },
    clickLabel = "Open ${ask.agent}",
    head = {
      Column {
        Text(agentSentence(ask.agent, dev.agync.agenthub.model.AskText.rowTail(ask), c), style = Hub.type.body.copy(color = c.ink))
        AskText.reLine(ask)?.let { Text(it, style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(top = 2.dp)) }
        StatusPill("Waiting on ${ask.agent}", Modifier.padding(top = 6.dp), neutral = true)
        if (nudge != null) Text(NudgeWords.asked(nudge, fmt), style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(top = 4.dp))
      }
    },
  )
}

/**
 * The offer of a focus run, above the list: how many asks and about how long, in minutes. The quick ones are the
 * filled choice when some asks are not quick; otherwise the one choice takes them all.
 */
@Composable
private fun RunOfferCard(offer: dev.agync.agenthub.model.RunOffer, onStart: (Boolean) -> Unit, onWalk: (() -> Unit)?) {
  val c = Hub.colors
  val count = offer.all.size
  val some = offer.quick.isNotEmpty() && offer.quick.size < offer.waiting
  val first = if (offer.waiting > count) "the first $count" else if (count == 1) "1 ask" else "$count asks"
  Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
    Text("Start a run", style = Hub.type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = c.ink))
    Text(
      "One ask at a time, ${first}, about ${offer.allMinutes} min. You can stop after any of them.",
      style = Hub.type.meta.copy(fontSize = 15.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp),
    )
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (some) {
        val q = offer.quick.size
        HubButton(
          if (q == 1) "The quick one, 1 min" else "$q quick ones, ${offer.quickMinutes} min", { onStart(true) }, Modifier.weight(1f), kind = ButtonKind.Primary,
          contentDescription = "Start a run of the ${if (q == 1) "quick one" else "$q quick ones"}, about ${offer.quickMinutes} min",
        )
        HubButton("All $count, ${offer.allMinutes} min", { onStart(false) }, Modifier.weight(1f), contentDescription = "Start a run of $first, about ${offer.allMinutes} min")
      } else {
        HubButton(
          if (count == 1) "Start, about ${offer.allMinutes} min" else "Start $count, about ${offer.allMinutes} min", { onStart(false) }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary,
          contentDescription = "Start a run of $first, about ${offer.allMinutes} min",
        )
      }
    }
    if (onWalk != null) {
      HubButton("Walk mode: read aloud", onWalk, Modifier.fillMaxWidth().padding(top = 4.dp), kind = ButtonKind.Text, glyph = G.Head, contentDescription = "Walk mode: read the asks aloud and answer by voice")
    }
  }
}

/** The line under the list that holds asks which arrived since it opened. */
@Composable
private fun NewAsks(count: Int, onShow: () -> Unit) {
  val c = Hub.colors
  Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(if (count == 1) "1 new ask arrived" else "$count new asks arrived", style = Hub.type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = c.ink))
      Text(if (count == 1) "It waits here until you show it." else "They wait here until you show them.", style = Hub.type.meta.copy(color = c.ink2))
    }
    HubButton("Show", onShow, contentDescription = if (count == 1) "Show the new ask" else "Show the $count new asks")
  }
}

private fun NowUi.snoozeUntil(ask: Ask, fmt: Fmt): String = fmt.time(snoozes[ask.id] ?: now)

private fun receiptsLine(ask: Ask, fmt: Fmt, ui: NowUi, group: SteadyGroup): String? {
  val e = ask.enrolment
  val parts =
    if (e != null) listOfNotNull(e.firstAgent, e.system, e.from)
    else listOfNotNull(ask.tool, ask.machine, ask.project, ask.deadline?.let { "due ${fmt.time(it)}" }, if (group == SteadyGroup.NeedsReading) SteadyList.readTime(ask) else null)
  return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun QueuedAskRow(q: QueuedDecision, ask: Ask?, fmt: Fmt, ui: NowUi, actions: NowActions) {
  val c = Hub.colors
  HubRow(
    glyph = { Text(if (ask?.kind == dev.agync.agenthub.model.AskKind.Approval) "!" else "?", style = Hub.type.mono.copy(fontSize = 18.sp, color = c.ink2)) },
    trailing = ask?.let { fmt.stamp(it.askedAt, ui.now) },
    onClick = ask?.let { a -> { actions.onOpenAsk(a) } },
    head = {
      Column {
        Text(agentSentence(q.agent, ask?.let { dev.agync.agenthub.model.AskText.rowTail(it) } ?: "asks: ${q.sentence}", c), style = Hub.type.body.copy(color = c.ink))
        QueuedLine("Your answer, ${fmt.time(q.queuedAt)}: ${q.display}", Modifier.padding(top = 8.dp))
      }
    },
  ) {
    HubButton("Cancel answer", { actions.onCancelQueued(q.askId) }, Modifier.padding(top = 8.dp), size = ButtonSize.Small)
  }
}

@Composable
internal fun NotSentRow(q: QueuedDecision, fmt: Fmt, actions: NowActions) {
  val c = Hub.colors
  HubRow(
    glyph = { Text("?", style = Hub.type.mono.copy(fontSize = 18.sp, color = c.ink2)) },
    head = {
      Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
          Text(buildAnnotatedStringTo(q.agent, fmt.time(q.queuedAt), c), style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink))
          Text(q.display, style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(top = 2.dp))
        }
        HubIconButton(G.Copy, "Copy the answer", { actions.onCopy(q.display) }, glyphSize = 20.dp, modifier = Modifier.offset(x = 12.dp, y = (-12).dp))
      }
    },
    trailing = null,
  ) {}
}

private fun buildAnnotatedStringTo(agent: String, time: String, c: dev.agync.agenthub.ui.theme.HubColors): AnnotatedString =
  androidx.compose.ui.text.buildAnnotatedString {
    append("To ")
    withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = c.ink)) { append(agent) }
    append(", $time")
  }

private fun boldLead(text: String, lead: String, c: dev.agync.agenthub.ui.theme.HubColors): AnnotatedString =
  androidx.compose.ui.text.buildAnnotatedString {
    if (text.startsWith(lead)) {
      withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(lead) }
      append(text.removePrefix(lead))
    } else append(text)
    @Suppress("UNUSED_EXPRESSION") c
  }

@Composable
private fun SwitcherBar(hubName: String, actions: NowActions) {
  Row(Modifier.fillMaxWidth().statusBarPadding().padding(horizontal = 4.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
    HubSwitcher(hubName, actions.onSwitchHub)
    Box(Modifier.weight(1f))
    HubIconButton(G.Search, "Search", actions.onSearch)
  }
}

/** The hub has not answered yet, so there is nothing true to say about what waits. */
@Composable
private fun LoadingScreen(ui: NowUi, actions: NowActions, bar: Boolean) {
  Column(Modifier.fillMaxSize().background(Hub.colors.bg)) {
    if (bar) SwitcherBar(ui.hubName, actions)
    TitleBlock("Now", "Reaching ${ui.hubName}")
  }
}

@Composable
private fun UnreachableScreen(ui: NowUi, k: NowScreenKind.Unreachable, actions: NowActions) {
  val c = Hub.colors
  Column(Modifier.fillMaxSize().background(c.bg)) {
    SwitcherBar(ui.hubName, actions)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
      HeroNote(
        "Cannot reach ${ui.hubName}", glyph = G.Offline, topPadding = 16.dp,
        paragraphs = listOf(AnnotatedString("This phone tried every way it knows to reach the hub at ${k.attemptedAt}, and none answered." + (k.lastConnected?.let { " Last connected $it." } ?: ""))),
      )
      Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
        SectionLabel("Things to check", Modifier.padding(0.dp), topPadding = 0.dp)
      }
      GlyphList(
        listOf(
          G.Wifi to AnnotatedString("Is this phone online? Wi-Fi or mobile data is enough."),
          G.Hub to AnnotatedString("Is the hub running? On the node, the service should be active."),
          G.Swap to AnnotatedString("Did the hub move to another network? Scan a fresh code from the hub's Settings, Phones, Add a phone. This phone stays paired and keeps its place."),
        ),
      )
      if (ui.unsent.isNotEmpty()) {
        SectionLabel("Waiting to send", count = ui.unsent.size)
        ui.unsent.forEach { q -> NotSentRow(q, Fmt(), actions) }
      }
    }
    Foot {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HubButton("Scan a fresh code", actions.onScanFresh, Modifier.weight(1f), size = ButtonSize.Large, glyph = G.Qr)
        HubButton("Try again", actions.onRefresh, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Refresh)
      }
    }
  }
}

@Composable
private fun UnpairedScreen(ui: NowUi, k: NowScreenKind.Unpaired, actions: NowActions) {
  val c = Hub.colors
  val fmt = remember { Fmt() }
  Column(Modifier.fillMaxSize().background(c.bg)) {
    SwitcherBar(ui.hubName, actions)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
      HeroNote(
        "This phone was unpaired", glyph = G.Key, topPadding = 16.dp,
        paragraphs = listOf(
          AnnotatedString("${ui.hubName} no longer accepts ${k.deviceName}. It was removed under the hub's Settings, Phones."),
          AnnotatedString("What this phone kept for ${ui.hubName} is cleared: its cached asks and remembered passwords."),
        ),
      )
      Row(Modifier.padding(start = 12.dp)) { TextAction("Forget this hub", actions.onForget) }
      val unsent = ui.unsent + ui.refused
      if (unsent.isNotEmpty()) {
        SectionLabel("Not sent", Modifier.padding(top = 4.dp), count = unsent.size, topPadding = 24.dp)
        unsent.forEach { q -> NotSentRow(q, fmt, actions) }
      }
    }
    Foot {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HubButton("Switch hub", actions.onSwitchHub, Modifier.weight(1f), size = ButtonSize.Large)
        HubButton("Pair again", actions.onPairAgain, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Qr)
      }
    }
  }
}

@Composable
private fun TooOldScreen(ui: NowUi, k: NowScreenKind.TooOld, actions: NowActions) {
  val c = Hub.colors
  Column(Modifier.fillMaxSize().background(c.bg)) {
    SwitcherBar(ui.hubName, actions)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
      HeroNote(
        "${ui.hubName} needs an update", glyph = G.Refresh, topPadding = 16.dp,
        paragraphs = listOf(AnnotatedString("This phone is paired and can reach the hub, but the hub is older than this app can read. Update the hub on its node; this phone connects by itself once it is done.")),
      )
      dev.agync.agenthub.ui.components.FactList(
        buildList {
          add("Hub runs" to { dev.agync.agenthub.ui.components.FactValue(k.hubVersion) })
          add("App needs" to { dev.agync.agenthub.ui.components.FactValue(k.needs, suffix = "or later") })
          if (k.via != null) add("Connected" to { dev.agync.agenthub.ui.components.FactValue("via ${k.via}", sans = true) })
        },
        Modifier.padding(top = 24.dp), labelWidth = 120.dp,
      )
    }
    Foot {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HubButton("Switch hub", actions.onSwitchHub, Modifier.weight(1f), size = ButtonSize.Large)
        HubButton("Check again", actions.onRefresh, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Refresh)
      }
    }
  }
}

/** How far the list travels at a full pull: the indicator's own threshold. */
private val PULL_THRESHOLD = PullToRefreshDefaults.PositionalThreshold
