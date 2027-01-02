package dev.agync.agenthub.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.data.ArtifactHandoff
import dev.agync.agenthub.data.Prepared
import dev.agync.agenthub.model.ArtifactChanges
import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.ArtifactText
import dev.agync.agenthub.model.ArtifactVersionInfo
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.Change
import dev.agync.agenthub.model.CommentAnchors
import dev.agync.agenthub.model.ExportTarget
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.Handoff
import dev.agync.agenthub.model.Heading
import dev.agync.agenthub.model.SavedFile
import dev.agync.agenthub.model.SectionChange
import dev.agync.agenthub.model.Selection
import dev.agync.agenthub.ui.FileHandoff
import dev.agync.agenthub.ui.components.HubDialog
import dev.agync.agenthub.ui.components.HubRow
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.SettingsRow
import dev.agync.agenthub.ui.theme.ActionBar
import dev.agync.agenthub.ui.theme.Banner
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubField
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.SectionLabel
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.TextAction
import dev.agync.agenthub.ui.theme.hairlineBottom
import dev.agync.agenthub.ui.theme.hairlineTop
import dev.agync.agenthub.viewmodel.ChangesState
import dev.agync.agenthub.viewmodel.CommentState
import dev.agync.agenthub.viewmodel.Load
import dev.agync.agenthub.viewmodel.ViewerMode
import dev.agync.agenthub.viewmodel.ViewerViewModel
import java.time.Instant

/** One Share or Save the person asked for. [plain] is the text of a protected artifact the reader has already opened. */
data class HandoffRequest(val target: ExportTarget, val handoff: Handoff, val plain: String? = null)

/**
 * Runs one Share or Save: the protected warning first, every time, then the bytes, then the system's own screen. It draws
 * the warning and nothing else.
 */
@Composable
fun HandoffHost(request: HandoffRequest?, handoff: ArtifactHandoff, files: FileHandoff, onDone: () -> Unit, onSaved: (SavedFile) -> Unit, onMessage: (String) -> Unit) {
  if (request == null) return
  val gate = remember(request) { ArtifactExport.gate(request.target, request.handoff) }
  var confirmed by remember(request) { mutableStateOf(gate is ArtifactExport.Gate.Go) }
  if (!confirmed && gate is ArtifactExport.Gate.Warn) {
    HubDialog(gate.warning.title, gate.warning.body, onDone, gate.warning.confirm, { confirmed = true }, filled = false)
    return
  }
  LaunchedEffect(request) {
    when (val p = handoff.prepare(request.target, request.plain)) {
      is Prepared.Ready ->
        when (request.handoff) {
          Handoff.Share -> if (!files.share(p.file)) onMessage("No app could take the file.")
          Handoff.Save -> files.save(p.file) { saved -> if (saved != null) onSaved(saved) }
        }
      Prepared.Locked -> onMessage("Open the artifact and enter the project password first. Then it can be shared.")
      Prepared.Unavailable -> onMessage("Version ${request.target.version} could not be loaded. The hub is out of reach and this phone holds no copy of it.")
    }
    onDone()
  }
}

enum class ViewerSheet { None, Headings, More, Versions, Comments, Compose, Share }

/**
 * The viewer. It opens on the summary: what the agent wrote, what changed since the version this phone last marked
 * read, and where to jump. Reading is the page itself in a sandboxed web view, which keeps its own look, with the
 * bar of what is done with it: headings, a comment, share, more. Protected artifacts ask for the project password
 * before the page.
 */
@Composable
fun ViewerScreen(
  vm: ViewerViewModel,
  fmt: Fmt,
  now: Instant,
  gate: ProtectedGate,
  hubId: String,
  onBack: () -> Unit,
  onMore: () -> Unit,
  onUnreachable: () -> Unit = {},
  modifier: Modifier = Modifier,
  askFor: Ask? = null,
  onAnswer: (Ask) -> Unit = {},
  files: FileHandoff = FileHandoff.None,
  onOpenWeb: (() -> Unit)? = null,
  onMessage: (String) -> Unit = {},
  onCopy: (String, String) -> Unit = { _, _ -> },
  onShareText: (String, String) -> Boolean = { _, _ -> false },
  handle: PageHandle = remember { PageHandle() },
  initialSheet: ViewerSheet = ViewerSheet.None,
  initialRequest: HandoffRequest? = null,
  initialSelection: Selection? = null,
) {
  val c = Hub.colors
  val load by vm.view.state.collectAsState()
  val mode by vm.mode.collectAsState()
  val reads by vm.lastRead.collectAsState()
  val changes by vm.changes.collectAsState()
  val saved by vm.saved.collectAsState()
  val v = (load as? Load.Ready)?.value
  val lastRead = reads[vm.artifactId]
  var sheet by rememberSaveable { mutableStateOf(initialSheet) }
  // What a protected artifact opened to belongs to the version it was opened at.
  var plain by remember(v?.summary?.id, v?.shownVersion) { mutableStateOf<String?>(null) }
  var composeSelection by remember { mutableStateOf(initialSelection) }
  var composeText by rememberSaveable { mutableStateOf("") }
  var request by remember { mutableStateOf(initialRequest) }
  val handoff = remember(vm.repo, gate, hubId) { ArtifactHandoff(vm.repo, { gate.remembered(hubId, it) }, gate::decrypt) }
  LaunchedEffect(v?.shownVersion, v?.summary?.id, lastRead) { if (v != null) vm.compare(v, lastRead) }
  BackHandler(enabled = mode != ViewerMode.Summary) { vm.mode.value = ViewerMode.Summary }
  val jump by vm.pendingJump.collectAsState()
  LaunchedEffect(jump, mode) { if (mode == ViewerMode.Reader) jump?.let { handle.scrollToHeading(it.first.text, it.second); vm.pendingJump.value = null } }

  val sealed = v?.sealed != null
  val text = if (sealed) plain else v?.source
  val headings = if (text == null || v == null) emptyList() else ArtifactText.headings(v.kind, text)
  val target = v?.let { ArtifactExport.target(it.summary.copy(kind = it.kind), it.shownVersion, fromCache = it.offline) }
  Box(modifier.fillMaxSize().background(c.bg)) {
  Column(Modifier.fillMaxSize()) {
    when {
      load == Load.Unreachable -> {
        SmallTopBar("", onBack = onBack)
        RetryNote("This artifact could not be loaded.") { vm.view.reload(); onUnreachable() }
      }
      v == null -> SmallTopBar("", onBack = onBack)
      mode == ViewerMode.Summary -> SummaryPane(v, vm, fmt, lastRead, changes, askFor, onAnswer, onBack, onShare = { sheet = ViewerSheet.Share }) { vm.mode.value = it }
      mode == ViewerMode.Changes -> ChangesPane(v, changes, lastRead, askFor, onAnswer, { vm.mode.value = ViewerMode.Summary }, { vm.mode.value = ViewerMode.Reader }) { vm.markRead(v.shownVersion); vm.mode.value = ViewerMode.Summary }
      else -> {
        SmallTopBar(
          v.summary.name,
          subtitle = v.summary.project + " · " + if (sealed) "protected" else "v${v.shownVersion} of ${v.latestVersion} · ${v.summary.tool}",
          onBack = { vm.mode.value = ViewerMode.Summary },
        ) {
          if (!sealed) HubIconButton(G.Comments, "Comments, ${v.comments.size}", { sheet = ViewerSheet.Comments })
        }
        if (v.offline) OfflineNote(v.shownVersion)
        if (!sealed && !v.offline && v.latestVersion > v.shownVersion) {
          Row(Modifier.fillMaxWidth().hairlineTop(c.line).hairlineBottom(c.line).background(c.sunk).heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(G.Refresh, size = 20.dp, tint = c.ink2)
            Text("v${v.latestVersion} published at ${fmt.time(v.latestAt)}", style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.weight(1f).padding(start = 8.dp))
            TextAction("Show v${v.latestVersion}", vm::showLatest)
          }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(c.raised)) {
          if (sealed && plain == null) {
            androidx.compose.runtime.key(v.shownVersion) { ProtectedBody(v, gate, hubId, { plain = it }, handle) }
          } else {
            SandboxedPage(
              v.html.takeIf { !sealed } ?: Unlocked.page(v, plain.orEmpty()),
              handle = handle,
              onCommentSelection =
                if (sealed || v.offline) {
                  null
                } else {
                  ({ finishMode: () -> Unit ->
                    handle.selection { sel ->
                      finishMode()
                      composeSelection = sel
                      sheet = ViewerSheet.Compose
                    }
                  })
                },
            )
          }
        }
        saved?.let { SavedNote(it, { files.open(it) }, files::showInFiles) { vm.saved.value = null } }
        if (!sealed || plain != null) {
          ReaderBar(
            canJump = headings.isNotEmpty(), canComment = !sealed && !v.offline,
            onHeadings = { sheet = ViewerSheet.Headings },
            onComment = { handle.selection { composeSelection = it; sheet = ViewerSheet.Compose } },
            onShare = { sheet = ViewerSheet.Share },
            onMore = { sheet = ViewerSheet.More },
          )
        }
      }
    }
  }
  if (v != null && target != null && sheet == ViewerSheet.Share) {
    ArtifactShareSheet(
      repo = vm.repo,
      artifactId = v.summary.id,
      artifactTitle = v.summary.name,
      shownVersion = v.shownVersion,
      liveDraft = v.summary.live && v.shownVersion == v.latestVersion,
      target = target,
      fmt = fmt,
      now = now,
      onDismiss = { sheet = ViewerSheet.None },
      onShareFile = {
        sheet = ViewerSheet.None
        request = HandoffRequest(target, Handoff.Share, plain)
      },
      onCopy = onCopy,
      onShareText = onShareText,
      onMessage = onMessage,
      onChanged = { vm.view.reload() },
    )
  } else if (v != null && target != null && mode == ViewerMode.Reader) {
    when (sheet) {
      ViewerSheet.None, ViewerSheet.Share -> Unit
      ViewerSheet.Headings ->
        HeadingsSheet(headings, (changes as? ChangesState.Ready)?.result, v.shownVersion, { sheet = ViewerSheet.None }) { h, n ->
          sheet = ViewerSheet.None
          handle.scrollToHeading(h.text, n)
        }
      ViewerSheet.More ->
        HubSheet(null, { sheet = ViewerSheet.None }) {
          SettingsRow(G.Down, "Save to device", detail = AnnotatedString(ArtifactExport.saveLine(target)), onClick = { sheet = ViewerSheet.None; request = HandoffRequest(target, Handoff.Save, plain) })
          if (!sealed) {
            SettingsRow(
              G.Comments, "Comment",
              detail = AnnotatedString(if (v.offline) "Needs the hub, which is out of reach" else "On the passage you selected, or the whole artifact"),
              onClick = if (v.offline) null else ({ sheet = ViewerSheet.None; handle.selection { composeSelection = it; sheet = ViewerSheet.Compose } }),
            )
          }
          SettingsRow(G.History, "Versions", detail = AnnotatedString("v${v.shownVersion} of ${v.latestVersion}"), onClick = if (v.offline) null else ({ vm.loadVersions(); sheet = ViewerSheet.Versions }))
          if (!sealed && v.shownVersion > (lastRead ?: 0)) SettingsRow(G.Check, "Mark v${v.shownVersion} read", onClick = { sheet = ViewerSheet.None; vm.markRead(v.shownVersion) })
          onOpenWeb?.let { open -> SettingsRow(G.Open, "Open in web app", onClick = { sheet = ViewerSheet.None; open() }) }
        }
      ViewerSheet.Versions -> VersionsSheet(vm, v.shownVersion, { sheet = ViewerSheet.None }) { sheet = ViewerSheet.None; vm.show(it) }
      ViewerSheet.Comments -> CommentsPanel(v, fmt, { sheet = ViewerSheet.None }, if (v.offline) null else ({ handle.selection { composeSelection = it; sheet = ViewerSheet.Compose } }))
      ViewerSheet.Compose ->
        CommentComposer(
          vm, v.shownVersion, composeSelection, composeText, { composeText = it }, { composeSelection = null },
          { sheet = ViewerSheet.None }, { composeText = ""; sheet = ViewerSheet.None; onMessage("Comment sent") },
        )
    }
  }
  }
  HandoffHost(request, handoff, files, { request = null }, { vm.saved.value = it }, onMessage)
}

@Composable
private fun OfflineNote(version: Int) {
  Banner(G.Offline) {
    Text("Offline. This is the copy on this phone: version $version.", style = Hub.type.meta.copy(color = Hub.colors.ink))
  }
}

/** The summary, the changes since the version read, and the places to jump to: where every artifact opens. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.SummaryPane(
  v: ArtifactView, vm: ViewerViewModel, fmt: Fmt, lastRead: Int?, changes: ChangesState, askFor: Ask?, onAnswer: (Ask) -> Unit, onBack: () -> Unit, onShare: () -> Unit, setMode: (ViewerMode) -> Unit,
) {
  val c = Hub.colors
  val sealed = v.sealed != null
  val minutes = if (sealed) 0 else ArtifactText.readMinutes(v.kind, v.source)
  val headings = if (sealed) emptyList() else ArtifactText.headings(v.kind, v.source)
  val written = v.description.trim()
  val opening = if (written.isEmpty() && !sealed) ArtifactText.openingParagraph(v.kind, v.source) else null
  val hasChanges = changes is ChangesState.Ready && changes.result is ArtifactChanges.Result.Changed || changes is ChangesState.Ready && changes.result == ArtifactChanges.Result.LayoutOnly
  val showsChanges = lastRead != null && lastRead < v.shownVersion && !sealed
  SmallTopBar("", subtitle = v.summary.project + " · " + v.summary.tool, onBack = onBack) {
    HubIconButton(G.Share, "Share", onShare)
  }
  if (v.offline) OfflineNote(v.shownVersion)
  Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)) {
      Text(v.summary.name, style = Hub.type.title.copy(color = c.ink))
      val version = if (v.shownVersion == v.latestVersion) "v${v.shownVersion} at ${fmt.time(v.latestAt)}" else "v${v.shownVersion} of ${v.latestVersion}"
      val meta = listOfNotNull(
        v.summary.tool,
        version,
        minutes.takeIf { it > 0 }?.let { "$it min read" },
        "Public".takeIf { v.summary.publicSharesCount > 0 },
      ).joinToString(" · ")
      Text(meta, style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.padding(top = 4.dp))
      if (!showsChanges) v.label?.let { Text("v${v.shownVersion}: \"$it\"", style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(top = 2.dp)) }
    }
    when {
      written.isNotEmpty() -> SummaryText("Summary, from ${v.summary.tool}", written)
      opening != null -> SummaryText("Opening paragraph", opening)
      sealed -> SummaryText("Summary", "This artifact is protected. Its text is readable only after you enter the project password.")
      else -> SummaryText("Summary", "The agent wrote no summary and there is no text to quote.")
    }
    if (showsChanges) {
      SectionLabel("Changed since you read v$lastRead", Modifier.padding(top = 4.dp))
      when (changes) {
        ChangesState.None, ChangesState.Loading -> Note("Comparing v$lastRead with v${v.shownVersion}.")
        ChangesState.Failed -> Note("What changed could not be loaded. Read the whole page instead.")
        is ChangesState.Ready ->
          Column {
            v.label?.let { Note("v${v.shownVersion}: \"$it\"") }
            when (val r = changes.result) {
              ArtifactChanges.Result.Same -> Note("The words are the same as in v$lastRead.")
              ArtifactChanges.Result.LayoutOnly -> Note("Layout changed. The words are the same as in v$lastRead.")
              is ArtifactChanges.Result.Changed -> r.sections.forEach { s -> ChangedRow(s) { setMode(ViewerMode.Changes) } }
            }
          }
      }
    }
    if (headings.isNotEmpty()) {
      SectionLabel("Jump to", Modifier.padding(top = 4.dp))
      headings.forEachIndexed { i, h ->
        if (h.level <= 3) {
          Text(
            h.text, style = Hub.type.body.copy(color = c.ink, fontWeight = if (h.level == 1) FontWeight.SemiBold else FontWeight.Normal), maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().hairlineBottom(c.line).clickable(role = Role.Button, onClickLabel = "Read from ${h.text}") { vm.pendingJump.value = h to occurrence(headings, i); setMode(ViewerMode.Reader) }
              .heightIn(min = 48.dp).padding(start = (16 + (h.level - 1) * 16).dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
          )
        }
      }
    }
  }
  if (askFor != null) Banner(G.Bell, actions = { TextAction("Answer", { onAnswer(askFor) }, color = c.accent) }) {
    Text(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(askFor.agent) }; append(" is waiting on you about this.") }, style = Hub.type.meta.copy(color = c.ink))
    Text(askFor.sentence, style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2), maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
  ActionBar {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (hasChanges) {
        HubButton("Read", { setMode(ViewerMode.Reader) }, Modifier.weight(1f), size = ButtonSize.Large)
        HubButton("Read changes", { setMode(ViewerMode.Changes) }, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large)
      } else {
        HubButton(if (sealed) "Unlock to read" else "Read", { setMode(ViewerMode.Reader) }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = if (sealed) G.Lock else null)
      }
    }
    if (!sealed && v.shownVersion > (lastRead ?: 0)) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TextAction("Mark v${v.shownVersion} read", { vm.markRead(v.shownVersion) }) }
  }
}

/** The nth time [headings] has this heading's words before index [i]: two sections can share a name. */
private fun occurrence(headings: List<Heading>, i: Int) = headings.take(i).count { it.text == headings[i].text }

@Composable
private fun SummaryText(label: String, text: String) {
  val c = Hub.colors
  var expanded by rememberSaveable(text) { mutableStateOf(false) }
  var overflows by remember(text) { mutableStateOf(false) }
  SectionLabel(label, Modifier.padding(top = 4.dp))
  Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp).hairlineBottom(c.line)) {
    Text(
      text, style = Hub.type.body.copy(color = c.ink), maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
      onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
      modifier = Modifier.widthIn(max = 640.dp),
    )
    if (overflows || expanded) TextAction(if (expanded) "Less" else "More", { expanded = !expanded }, Modifier.padding(start = 0.dp))
  }
}

@Composable
private fun Note(text: String) {
  Text(text, style = Hub.type.meta.copy(color = Hub.colors.ink2), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp))
}

@Composable
private fun ChangedRow(s: SectionChange, onClick: () -> Unit) {
  val c = Hub.colors
  Column(Modifier.fillMaxWidth().hairlineBottom(c.line).clickable(role = Role.Button, onClickLabel = "Read what changed", onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp)) {
    Text(s.heading ?: "Before the first heading", style = Hub.type.bodyStrong.copy(color = c.ink))
    Text(s.summary, style = Hub.type.meta.copy(color = c.ink2))
  }
}

/** What changed since the version read: added text has a wash and the word "added", removed text is struck through and says "removed". */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ChangesPane(
  v: ArtifactView, changes: ChangesState, lastRead: Int?, askFor: Ask?, onAnswer: (Ask) -> Unit, onBack: () -> Unit, onReadAll: () -> Unit, onMarkRead: () -> Unit,
) {
  val c = Hub.colors
  SmallTopBar("What changed", subtitle = "v${lastRead ?: "?"} to v${v.shownVersion}", onBack = onBack)
  Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
    when (changes) {
      ChangesState.None, ChangesState.Loading -> Note("Comparing the two versions.")
      ChangesState.Failed -> Note("What changed could not be loaded. Read the whole page instead.")
      is ChangesState.Ready ->
        when (val r = changes.result) {
          ArtifactChanges.Result.Same -> Note("The words are the same as in v${changes.from}.")
          ArtifactChanges.Result.LayoutOnly -> Note("Layout changed. The words are the same as in v${changes.from}.")
          is ArtifactChanges.Result.Changed -> {
            r.sections.forEach { s ->
              SectionLabel(s.heading ?: "Before the first heading", note = s.summary, topPadding = 16.dp)
              s.lines.forEach { line ->
                val added = line.kind == Change.Added
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                  Text(if (added) "added" else "removed", style = Hub.type.monoSmall.copy(color = c.ink2, fontWeight = FontWeight.Medium), modifier = Modifier.width(56.dp).padding(top = 6.dp))
                  Text(
                    line.text,
                    style = Hub.type.body.copy(fontSize = 15.sp, color = if (added) c.ink else c.ink2, textDecoration = if (added) null else TextDecoration.LineThrough),
                    modifier = Modifier.weight(1f).background(if (added) c.accentBg else c.sunk).padding(horizontal = 8.dp, vertical = 6.dp),
                  )
                }
              }
            }
            Note("Added text has a wash and removed text is struck through. Each change also carries its word.")
          }
        }
    }
  }
  if (askFor != null) Banner(G.Bell, actions = { TextAction("Answer", { onAnswer(askFor) }, color = c.accent) }) {
    Text("${askFor.agent} is waiting on you about this.", style = Hub.type.meta.copy(color = c.ink))
  }
  ActionBar {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      HubButton("Read it all", onReadAll, Modifier.weight(1f), size = ButtonSize.Large)
      HubButton("Mark v${v.shownVersion} read", onMarkRead, Modifier.weight(1f), kind = ButtonKind.Primary, size = ButtonSize.Large)
    }
  }
}

/** The bar under the page: headings, a comment, share and more, each a 56 high cell with its word. */
@Composable
private fun ReaderBar(canJump: Boolean, canComment: Boolean, onHeadings: () -> Unit, onComment: () -> Unit, onShare: () -> Unit, onMore: () -> Unit) {
  val c = Hub.colors
  Row(Modifier.fillMaxWidth().background(c.bg).hairlineTop(c.line).windowInsetsPaddingNav()) {
    if (canJump) BarCell(G.Heads, "Headings", onHeadings)
    if (canComment) BarCell(G.Comments, "Comment", onComment)
    BarCell(G.Share, "Share", onShare)
    BarCell(G.Dot3, "More", onMore)
  }
}

@Composable
private fun Modifier.windowInsetsPaddingNav(): Modifier = this.windowInsetsPadding(WindowInsets.navigationBars)

@Composable
private fun androidx.compose.foundation.layout.RowScope.BarCell(glyph: String, label: String, onClick: () -> Unit) {
  val c = Hub.colors
  Column(
    Modifier.weight(1f).heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Glyph(glyph, size = 22.dp, tint = c.ink)
    Text(label, style = Hub.type.monoSmall.copy(color = c.ink2, fontWeight = FontWeight.Medium))
  }
}

@Composable
private fun HeadingsSheet(headings: List<Heading>, changes: ArtifactChanges.Result?, shown: Int, onDismiss: () -> Unit, onJump: (Heading, Int) -> Unit) {
  val c = Hub.colors
  val changed = (changes as? ArtifactChanges.Result.Changed)?.sections?.mapNotNull { it.heading }?.toSet().orEmpty()
  HubSheet("Jump to", onDismiss) {
    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
      headings.forEachIndexed { i, h ->
        Row(
          Modifier.fillMaxWidth().hairlineBottom(c.line).clickable(role = Role.Button, onClickLabel = "Jump to ${h.text}") { onJump(h, occurrence(headings, i)) }.heightIn(min = 48.dp)
            .padding(start = (24 + (h.level - 1) * 16).dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
          verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(h.text, style = Hub.type.body.copy(color = c.ink, fontWeight = if (h.level == 1) FontWeight.SemiBold else FontWeight.Normal), modifier = Modifier.weight(1f))
          if (h.text in changed) Text("Changed in v$shown", style = Hub.type.monoSmall.copy(color = c.accent, fontWeight = FontWeight.Medium))
        }
      }
    }
  }
}

@Composable
private fun VersionsSheet(vm: ViewerViewModel, shown: Int, onDismiss: () -> Unit, onShow: (Int) -> Unit) {
  val c = Hub.colors
  val versions by vm.versions.collectAsState()
  val fmt = remember { Fmt() }
  HubSheet("Versions", onDismiss) {
    when (val l = versions) {
      Load.Loading -> Note("Loading the versions.")
      Load.Unreachable -> Note("The versions could not be loaded.")
      is Load.Ready ->
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
          l.value.sortedByDescending(ArtifactVersionInfo::version).forEach { info ->
            Column(
              Modifier.fillMaxWidth().hairlineBottom(c.line).clickable(role = Role.Button, onClickLabel = "Show v${info.version}") { onShow(info.version) }.heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 8.dp),
            ) {
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("v${info.version}", style = Hub.type.mono.copy(color = c.ink, fontWeight = FontWeight.Medium))
                Text(info.label ?: "No label", style = Hub.type.body.copy(color = if (info.label == null) c.ink2 else c.ink), modifier = Modifier.weight(1f))
                if (info.version == shown) Text("shown", style = Hub.type.monoSmall.copy(color = c.accent, fontWeight = FontWeight.Medium))
              }
              Text(listOfNotNull(info.by, info.at?.let { fmt.date(it) + " " + fmt.time(it) }).joinToString(" · "), style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
            }
          }
        }
    }
  }
}

@Composable
private fun CommentsPanel(v: ArtifactView, fmt: Fmt, onClose: () -> Unit, onAdd: (() -> Unit)?) {
  val c = Hub.colors
  HubSheet("Comments", onClose) {
    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
      if (v.comments.isEmpty()) Note("No comments yet.")
      v.comments.forEach { cm ->
        Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
          Text("${cm.by} · ${fmt.time(cm.at)}" + if (cm.resolved) " · done" else "", style = Hub.type.mono.copy(color = c.ink2))
          cm.anchorText?.let { Text("\"$it\"", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
          Text(cm.text, style = Hub.type.body.copy(fontSize = 15.sp, color = c.ink), modifier = Modifier.padding(top = 4.dp))
        }
      }
      Text("Reply and resolve in the web app.", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp))
    }
    if (onAdd != null) HubButton("Comment", onAdd, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Comments)
  }
}

/** Writes a comment on the passage selected in the page, or on the whole artifact. A comment needs the hub: it is never queued. */
@Composable
private fun CommentComposer(
  vm: ViewerViewModel, version: Int, selection: Selection?, text: String, onText: (String) -> Unit, onDropAnchor: () -> Unit, onClose: () -> Unit, onSent: () -> Unit,
) {
  val c = Hub.colors
  val state by vm.comment.collectAsState()
  HubSheet("Comment on v$version", { vm.clearCommentError(); onClose() }) {
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      if (selection != null) {
        Row(verticalAlignment = Alignment.Top) {
          Text("On \"${selection.quote.take(200)}\"", style = Hub.type.meta.copy(color = c.ink2), maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(top = 12.dp))
          TextAction("Whole artifact", onDropAnchor)
        }
      } else {
        Text("On the whole artifact. To anchor it to a passage, select the words in the page first.", style = Hub.type.meta.copy(color = c.ink2))
      }
      HubField(text, onText, Modifier.fillMaxWidth(), hint = "Your comment", singleLine = false, minHeight = 96.dp, description = "Your comment")
      (state as? CommentState.Failed)?.let {
        Text(
          if (it.offline) "The hub is out of reach. Nothing was sent, and nothing is kept to send later." else "The hub did not take the comment" + (it.detail?.let { d -> ": $d" } ?: "") + ".",
          style = Hub.type.meta.copy(color = c.ink),
        )
      }
      HubButton(
        if (state == CommentState.Sending) "Sending" else "Send", { vm.postComment(text, selection, onSent) }, Modifier.fillMaxWidth(),
        kind = ButtonKind.Primary, size = ButtonSize.Large, glyph = G.Send, enabled = text.isNotBlank() && state != CommentState.Sending,
      )
    }
  }
}

/** The note after a save: the file's name, Open and Show in Files. It stays until closed, so an interruption does not lose it. */
@Composable
private fun SavedNote(saved: SavedFile, onOpen: () -> Unit, onShow: () -> Unit, onClose: () -> Unit) {
  val c = Hub.colors
  Column(Modifier.fillMaxWidth().background(c.sunk).hairlineTop(c.line).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Glyph(G.Check, tint = c.ink, modifier = Modifier.padding(top = 4.dp))
      Column(Modifier.weight(1f)) {
        Text("Saved", style = Hub.type.bodyStrong.copy(color = c.ink))
        Text(saved.name, style = Hub.type.mono.copy(color = c.ink2), modifier = Modifier.semantics { contentDescription = "Saved as ${saved.name}" })
      }
      HubIconButton(G.Close, "Close", onClose)
    }
    Row { TextAction("Open", onOpen); TextAction("Show in Files", onShow) }
  }
}
