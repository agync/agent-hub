package dev.agync.agenthub.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import dev.agync.agenthub.data.ArtifactHandoff
import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.ArtifactSummary
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.CommentAnchors
import dev.agync.agenthub.model.Handoff
import dev.agync.agenthub.model.SavedFile
import dev.agync.agenthub.model.SealedArtifact
import dev.agync.agenthub.model.Selection
import dev.agync.agenthub.tendril.Markdown
import dev.agync.agenthub.ui.FileHandoff
import kotlinx.serialization.json.JsonPrimitive
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.ui.components.HeroNote
import dev.agync.agenthub.ui.components.HubRow
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.SettingsRow
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.Dot
import dev.agync.agenthub.ui.theme.Foot
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Glyph
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubChip
import dev.agync.agenthub.ui.theme.HubField
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.HubSwitch
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.StateWord
import dev.agync.agenthub.ui.theme.TextAction
import dev.agync.agenthub.ui.theme.ToolsRow
import dev.agync.agenthub.ui.theme.hairlineBottom
import dev.agync.agenthub.ui.theme.hairlineTop
import dev.agync.agenthub.ui.theme.switchRow
import dev.agync.agenthub.viewmodel.ArtifactFilter
import dev.agync.agenthub.viewmodel.ArtifactsViewModel
import dev.agync.agenthub.viewmodel.Load
import dev.agync.agenthub.viewmodel.ViewerViewModel
import java.time.Instant

@Composable
fun ArtifactRow(a: ArtifactSummary, fmt: Fmt, now: Instant, read: Int? = null, waiting: Boolean = false, onMore: (() -> Unit)? = null, onClick: () -> Unit) {
  val c = Hub.colors
  Row(Modifier.height(IntrinsicSize.Min)) {
    HubRow(
      Modifier.weight(1f),
      glyph = { Glyph(if (a.protected) G.Lock else G.Doc, tint = c.ink2) },
      trailing = fmt.stamp(a.at, now), onClick = onClick, clickLabel = "Open ${a.name}", wait = waiting,
      head = { Text(a.name, style = Hub.type.bodyStrong.copy(color = c.ink)) },
    ) {
      Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val base = buildList {
          add(a.project); add(a.tool)
          if (a.protected) add("protected") else if (!a.live) add("v${a.version}")
        }.joinToString(" · ")
        Text("$base ·", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
        if (a.live) { StateWord("live", Dot.Live); Text("·", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2)) }
        val tail = buildString {
          append(Fmt.bytes(a.bytes))
          if (a.comments > 0) append(" · ${a.comments} comments")
          if (a.publicSharesCount > 0) append(" · Public")
        }
        Text(tail, style = Hub.type.mono.copy(color = c.ink2))
      }
      if (read != null && read < a.version) Text("You read v$read", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2), modifier = Modifier.padding(top = 2.dp))
    }
    if (onMore != null) Box(Modifier.width(48.dp).fillMaxHeight().hairlineBottom(c.line), contentAlignment = Alignment.TopCenter) {
      HubIconButton(G.Dot3, "More for ${a.name}", onMore, Modifier.padding(top = 4.dp))
    }
  }
}

/** What the artifact list needs from outside the list: how an artifact leaves as a file, and where a message goes. */
class ArtifactHandoffs(
  val handoff: ArtifactHandoff,
  val files: FileHandoff,
  val onSaved: (SavedFile) -> Unit,
  val onMessage: (String) -> Unit,
  /** Opens the artifact in the hub's web app, when the hub said where that is. */
  val onOpenWeb: ((ArtifactSummary) -> Unit)? = null,
  val onCopy: (String, String) -> Unit = { _, _ -> },
  val onShareText: (String, String) -> Boolean = { _, _ -> false },
)

@Composable
fun ArtifactsScreen(
  vm: ArtifactsViewModel, fmt: Fmt, now: Instant, hubName: String, onSwitchHub: () -> Unit, onOpen: (ArtifactSummary) -> Unit,
  onSearch: () -> Unit, onFilter: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier,
  waiting: Map<String, Ask> = emptyMap(), handoffs: ArtifactHandoffs? = null, initialMenu: ArtifactSummary? = null, initialRequest: HandoffRequest? = null,
) {
  val c = Hub.colors
  val load by vm.artifacts.state.collectAsState()
  val filter by vm.filter.collectAsState()
  val reads by vm.reads.collectAsState()
  val all = (load as? Load.Ready)?.value.orEmpty()
  val today = all.count { java.time.Duration.between(it.at, now).toHours() < 24 }
  var menu by remember { mutableStateOf(initialMenu) }
  var publicShareArtifact by remember { mutableStateOf<ArtifactSummary?>(null) }
  var request by remember { mutableStateOf(initialRequest) }
  val changed = all.count { vm.changed(it, reads) }
  Column(modifier.fillMaxSize().background(c.bg)) {
    TopLevelHeader("Artifacts", if (load is Load.Ready) "${all.size} artifacts · $today changed today" else "", hubName, onSwitchHub) {
      HubIconButton(G.Search, "Search", onSearch)
      HubIconButton(G.Filter, "Filter", onFilter)
    }
    ToolsRow {
      HubChip("Changed", filter == ArtifactFilter.Changed, { vm.filter.value = ArtifactFilter.Changed }, count = changed)
      HubChip("Waiting on you", filter == ArtifactFilter.Waiting, { vm.filter.value = ArtifactFilter.Waiting }, count = all.count { it.id in waiting })
      HubChip("All", filter == ArtifactFilter.All, { vm.filter.value = ArtifactFilter.All }, count = all.size)
      HubChip("Live", filter == ArtifactFilter.Live, { vm.filter.value = ArtifactFilter.Live }, count = all.count { it.live })
      HubChip("Protected", filter == ArtifactFilter.Protected, { vm.filter.value = ArtifactFilter.Protected }, count = all.count { it.protected })
    }
    when (load) {
      Load.Loading -> Unit
      Load.Unreachable -> RetryNote("Artifacts could not be loaded.", onRetry)
      is Load.Ready -> {
        val shown = vm.filtered(all, filter, reads, waiting.keys)
        if (shown.isEmpty()) Text(emptyFilterNote(filter), style = Hub.type.body.copy(color = c.ink2), modifier = Modifier.padding(24.dp))
        LazyColumn(Modifier.weight(1f)) {
          items(shown, key = { it.id }) { a -> ArtifactRow(a, fmt, now, reads[a.id], a.id in waiting, if (handoffs != null) ({ menu = a }) else null) { onOpen(a) } }
        }
      }
    }
  }
  if (handoffs != null) {
    menu?.let { a ->
      val target = ArtifactExport.target(a)
      HubSheet(a.name, { menu = null }) {
        SettingsRow(
          G.Link,
          "Public link",
          detail = AnnotatedString(if (a.publicSharesCount > 0) "${a.publicSharesCount} active" else "Share over Tendril"),
          onClick = { menu = null; publicShareArtifact = a },
        )
        SettingsRow(G.Share, "Share", Modifier.testTag("Share"), detail = AnnotatedString(ArtifactExport.menuLine(target)), onClick = { menu = null; request = HandoffRequest(target, Handoff.Share) })
        SettingsRow(G.Down, "Save to device", Modifier.testTag("Save to device"), detail = AnnotatedString(ArtifactExport.saveLine(target)), onClick = { menu = null; request = HandoffRequest(target, Handoff.Save) })
        handoffs.onOpenWeb?.let { open -> SettingsRow(G.Open, "Open in web app", onClick = { menu = null; open(a) }) }
      }
    }
    publicShareArtifact?.let { a ->
      val target = ArtifactExport.target(a)
      ArtifactShareSheet(
        repo = vm.repo,
        artifactId = a.id,
        artifactTitle = a.name,
        shownVersion = a.version,
        liveDraft = a.live,
        target = target,
        fmt = fmt,
        now = now,
        onDismiss = { publicShareArtifact = null },
        onShareFile = {
          publicShareArtifact = null
          request = HandoffRequest(target, Handoff.Share)
        },
        onCopy = handoffs.onCopy,
        onShareText = handoffs.onShareText,
        onMessage = handoffs.onMessage,
        onChanged = { vm.artifacts.reload() },
      )
    }
    HandoffHost(request, handoffs.handoff, handoffs.files, { request = null }, handoffs.onSaved, handoffs.onMessage)
  }
}

private fun emptyFilterNote(f: ArtifactFilter) =
  when (f) {
    ArtifactFilter.Changed -> "Nothing has a version newer than the one you marked read. Open an artifact and mark a version read to follow it here."
    ArtifactFilter.Waiting -> "No artifact has an ask waiting on you."
    else -> "Nothing here."
  }

/**
 * What the reader asks of the page it shows. The page answers; nothing of the app is handed to it: there is no
 * JavaScript interface, and what is asked is a fixed script whose answer is read back by the app.
 */
open class PageHandle {
  internal var view: WebView? = null
  private var heading: Pair<String, Int>? = null

  /** The words the person selected in the page, with the words around them, or null when nothing is selected. */
  open fun selection(done: (Selection?) -> Unit) {
    val v = view ?: return done(null)
    v.evaluateJavascript(CommentAnchors.SELECTION_SCRIPT) { done(CommentAnchors.parseSelection(it)) }
  }

  /** Scrolls to the [occurrence]th heading that reads [text], once the page has loaded. */
  open fun scrollToHeading(text: String, occurrence: Int) {
    heading = text to occurrence
    if (view?.progress == 100) applyHeading()
  }

  internal fun applyHeading() {
    val (text, occurrence) = heading ?: return
    heading = null
    val clean = "[*_`]"
    view?.evaluateJavascript(
      "(function(){var norm=function(t){return t.replace(/$clean/g,'').replace(/\\s+/g,' ').trim()};var want=norm(${JsonPrimitive(text)});var n=$occurrence;" +
        "var hs=document.querySelectorAll('h1,h2,h3,h4,h5,h6');for(var i=0;i<hs.length;i++){if(norm(hs[i].textContent)===want){if(n===0){hs[i].scrollIntoView();return;}n--;}}})()",
      null,
    )
  }
}

internal const val COMMENT_MENU_ID = 0x43_4f_4d_4d
internal val DEFAULT_KEPT_TITLES: Set<String> = setOf("copy", "select all")

private fun normalizeTitle(title: CharSequence, locale: Locale): String =
  title.toString().trim().lowercase(locale)

private fun normalizeMenuTitles(titles: Iterable<String>): Set<String> = buildSet {
  for (title in titles) {
    val root = normalizeTitle(title, Locale.ROOT)
    if (root.isEmpty()) continue
    add(root)
    add(normalizeTitle(title, Locale.getDefault()))
  }
}

private fun keptSelectionTitles(context: Context): Set<String> =
  normalizeMenuTitles(
    DEFAULT_KEPT_TITLES +
      context.getString(android.R.string.copy) +
      context.getString(android.R.string.selectAll),
  )

/** Keeps the floating selection bar focused on Comment, Copy, and Select all when commenting is enabled. */
internal class SelectionActionModeCallback(
  private val delegate: ActionMode.Callback,
  keptTitles: Set<String> = DEFAULT_KEPT_TITLES,
  private val commentHandler: () -> ((onDone: () -> Unit) -> Unit)?,
) : ActionMode.Callback {
  private val normalizedKeptTitles = normalizeMenuTitles(keptTitles)

  override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
    val created = delegate.onCreateActionMode(mode, menu)
    if (created) updateMenu(menu)
    return created
  }

  override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
    val changedByDelegate = delegate.onPrepareActionMode(mode, menu)
    val changedByUs = updateMenu(menu)
    return changedByDelegate || changedByUs
  }

  override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
    if (item.itemId == COMMENT_MENU_ID) {
      val handler = commentHandler() ?: return false
      handler { mode.finish() }
      return true
    }
    return delegate.onActionItemClicked(mode, item)
  }

  override fun onDestroyActionMode(mode: ActionMode) {
    delegate.onDestroyActionMode(mode)
  }

  private fun updateMenu(menu: Menu): Boolean {
    if (commentHandler() == null) {
      if (menu.findItem(COMMENT_MENU_ID) != null) {
        menu.removeItem(COMMENT_MENU_ID)
        return true
      }
      return false
    }
    var changed = false
    val keptIds = mutableSetOf(COMMENT_MENU_ID)
    for (i in 0 until menu.size()) {
      val item = menu.getItem(i)
      if (isKeptItem(item)) keptIds += item.itemId
    }
    val removeIds = mutableListOf<Int>()
    for (i in 0 until menu.size()) {
      val item = menu.getItem(i)
      if (isKeptItem(item)) continue
      if (item.itemId !in keptIds) {
        removeIds += item.itemId
      } else if (item.isVisible) {
        item.setVisible(false)
        changed = true
      }
    }
    for (id in removeIds) {
      menu.removeItem(id)
      changed = true
    }
    val existing = menu.findItem(COMMENT_MENU_ID)
    if (existing == null) {
      val item = menu.add(Menu.NONE, COMMENT_MENU_ID, 0, "Comment")
      item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
      changed = true
    } else {
      existing.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
    }
    return changed
  }

  private fun isKeptItem(item: MenuItem): Boolean {
    val id = item.itemId
    if (id == COMMENT_MENU_ID || id == android.R.id.copy || id == android.R.id.selectAll) return true
    val rawTitle = item.title ?: return false
    val root = normalizeTitle(rawTitle, Locale.ROOT)
    if (root.isEmpty()) return false
    return root in normalizedKeptTitles || normalizeTitle(rawTitle, Locale.getDefault()) in normalizedKeptTitles
  }
}

/** Preserves [ActionMode.Callback2.onGetContentRect] so floating selection menus stay anchored to the highlight. */
internal class SelectionActionModeCallback2(
  private val delegate: ActionMode.Callback2,
  keptTitles: Set<String> = DEFAULT_KEPT_TITLES,
  commentHandler: () -> ((onDone: () -> Unit) -> Unit)?,
) : ActionMode.Callback2() {
  private val inner = SelectionActionModeCallback(delegate, keptTitles, commentHandler)

  override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = inner.onCreateActionMode(mode, menu)

  override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = inner.onPrepareActionMode(mode, menu)

  override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = inner.onActionItemClicked(mode, item)

  override fun onDestroyActionMode(mode: ActionMode) {
    inner.onDestroyActionMode(mode)
  }

  override fun onGetContentRect(mode: ActionMode?, view: View?, outRect: Rect?) {
    delegate.onGetContentRect(mode, view, outRect)
  }
}

internal class ReaderWebView(context: Context) : WebView(context) {
  var onCommentSelection: ((onDone: () -> Unit) -> Unit)? = null

  override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =
    super.startActionMode(callback?.let(::wrapCallback))

  override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
    super.startActionMode(callback?.let(::wrapCallback), type)

  internal fun wrapCallback(callback: ActionMode.Callback): ActionMode.Callback {
    if (callback is SelectionActionModeCallback || callback is SelectionActionModeCallback2) return callback
    val keptTitles = keptSelectionTitles(context)
    return if (callback is ActionMode.Callback2) {
      SelectionActionModeCallback2(callback, keptTitles) { onCommentSelection }
    } else {
      SelectionActionModeCallback(callback, keptTitles) { onCommentSelection }
    }
  }
}

/** The page in a web view that can load nothing from the network and exposes nothing of the app. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SandboxedPage(
  html: String,
  modifier: Modifier = Modifier,
  handle: PageHandle? = null,
  onCommentSelection: ((onDone: () -> Unit) -> Unit)? = null,
) {
  if (LocalInspectionMode.current) {
    Box(modifier.fillMaxSize())
    return
  }
  AndroidView(
    modifier = modifier.fillMaxSize(),
    factory = { ctx ->
      ReaderWebView(ctx).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.domStorageEnabled = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        webViewClient = object : WebViewClient() {
          override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

          override fun onPageFinished(view: WebView?, url: String?) { handle?.applyHeading() }
        }
        handle?.view = this
      }
    },
    update = {
      handle?.view = it
      it.onCommentSelection = onCommentSelection
      loadIfChanged(it, html)
    },
    onRelease = {
      it.onCommentSelection = null
      if (handle?.view === it) handle.view = null
    },
  )
}

/** Loads [html] only when it differs from what the view shows: a recomposition must not reload the page and lose its scroll. */
internal fun loadIfChanged(view: WebView, html: String): Boolean {
  if (view.tag == html) return false
  view.tag = html
  view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
  return true
}

internal object Unlocked {
  /** The page for text a protected artifact opened to: Markdown is rendered here, as it is for one that is not protected. */
  fun page(v: ArtifactView, plain: String): String = if (v.kind == ArtifactKind.Markdown) Markdown.page(v.summary.name, plain) else plain
}

/** What the locked screen needs from outside: the stored password and the fingerprint prompt. */
interface ProtectedGate {
  /** The remembered password for [project], released by the fingerprint, or null. */
  suspend fun remembered(hubId: String, project: String): String?

  suspend fun remember(hubId: String, project: String, password: String)

  /** Opens the protected artifact with [password]. Returns the page, or null when the password is wrong. */
  suspend fun open(view: ArtifactView, password: String): String?

  /** Decrypts [sealed] with [password], or null when the password is wrong. */
  suspend fun decrypt(sealed: SealedArtifact, password: String): String?
}

@Composable
internal fun ProtectedBody(v: ArtifactView, gate: ProtectedGate, hubId: String, onOpened: (String) -> Unit, handle: PageHandle? = null) {
  val c = Hub.colors
  var password by rememberSaveable { mutableStateOf("") }
  var show by rememberSaveable { mutableStateOf(false) }
  var remember by rememberSaveable { mutableStateOf(true) }
  var html by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
  val opened = androidx.compose.runtime.rememberUpdatedState(onOpened)
  var wrong by rememberSaveable { mutableStateOf(false) }
  var working by rememberSaveable { mutableStateOf(false) }
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val project = v.summary.project
  androidx.compose.runtime.LaunchedEffect(v.summary.id) {
    gate.remembered(hubId, project)?.let { pw -> withContext(Dispatchers.Default) { gate.open(v, pw) }?.let { html = it; opened.value(it) } }
  }
  val page = html
  if (page != null) {
    Box(Modifier.fillMaxSize().background(c.raised)) { SandboxedPage(Unlocked.page(v, page), handle = handle) }
    return
  }
  Column(Modifier.fillMaxSize().hairlineTop(c.line)) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
      HeroNote("This artifact is encrypted", glyph = G.Lock, topPadding = 32.dp, paragraphs = listOf(androidx.compose.ui.text.AnnotatedString("The hub holds only ciphertext. Enter the $project password to decrypt it on this phone.")))
      Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp)) {
        Text("Password", style = Hub.type.meta.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = c.ink2), modifier = Modifier.padding(bottom = 6.dp))
        HubField(
          password, { password = it; wrong = false }, Modifier.fillMaxWidth(), description = "Password",
          secure = true, revealed = show,
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
          trailing = { HubIconButton(if (show) G.EyeOff else G.Eye, if (show) "Hide the password" else "Show the password", { show = !show }) },
        )
        if (wrong) Text("That password did not open it.", style = Hub.type.meta.copy(color = c.ink), modifier = Modifier.padding(top = 6.dp))
      }
      SettingsRow(
        G.Finger, "Remember for $project on this phone", Modifier.padding(top = 16.dp).hairlineTop(c.line).switchRow(remember) { remember = it },
        detail = androidx.compose.ui.text.AnnotatedString("Kept in this phone's keystore behind your fingerprint, never sent to the hub. Opens every protected artifact in $project, as the web app does."),
        end = { HubSwitch(remember, null) },
      )
    }
    Foot {
      HubButton("Decrypt", {
        working = true
        scope.launch {
          // Key stretching takes long enough to freeze the screen on the main thread.
          val opened = withContext(Dispatchers.Default) { gate.open(v, password) }
          working = false
          if (opened == null) wrong = true else { if (remember) gate.remember(hubId, project, password); html = opened; onOpened(opened) }
        }
      }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, size = ButtonSize.Large, enabled = password.isNotEmpty() && !working)
    }
  }
}
