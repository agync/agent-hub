package dev.agync.agenthub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.agync.agenthub.data.AppContainer
import dev.agync.agenthub.data.Connection
import dev.agync.agenthub.data.DevicePrefs
import dev.agync.agenthub.data.HubRepository
import dev.agync.agenthub.data.UnpairOutcome
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.RowState
import dev.agync.agenthub.nav.Navigator
import dev.agync.agenthub.nav.Route
import dev.agync.agenthub.ui.components.HubDialog
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.HubSnackbar
import dev.agync.agenthub.ui.components.SettingsRow
import dev.agync.agenthub.ui.screens.ArtifactHandoffs
import dev.agync.agenthub.ui.screens.ArtifactsScreen
import dev.agync.agenthub.data.ArtifactHandoff
import dev.agync.agenthub.ui.screens.DigestActions
import dev.agync.agenthub.ui.screens.DigestScreen
import dev.agync.agenthub.ui.screens.SearchScreen
import dev.agync.agenthub.ui.screens.BrainEntryScreen
import dev.agync.agenthub.ui.screens.HubPage
import dev.agync.agenthub.ui.screens.HubScreen
import dev.agync.agenthub.ui.screens.ItemActions
import dev.agync.agenthub.ui.screens.ItemScreen
import dev.agync.agenthub.ui.screens.MemberScreen
import dev.agync.agenthub.ui.screens.NowActions
import dev.agync.agenthub.ui.screens.NowScreen
import dev.agync.agenthub.ui.screens.PairActions
import dev.agync.agenthub.ui.screens.PairScreen
import dev.agync.agenthub.ui.screens.ProjectScreen
import dev.agync.agenthub.ui.screens.ProjectsScreen
import dev.agync.agenthub.ui.screens.ProtectedGate
import dev.agync.agenthub.ui.screens.PublicSharesScreen
import dev.agync.agenthub.ui.screens.QuickSheet
import dev.agync.agenthub.ui.screens.RunActions
import dev.agync.agenthub.ui.screens.RunScreen
import dev.agync.agenthub.ui.screens.deviceWord
import dev.agync.agenthub.ui.screens.SessionScreen
import dev.agync.agenthub.ui.screens.TabletListHeader
import dev.agync.agenthub.ui.screens.SettingsActions
import dev.agync.agenthub.ui.screens.SettingsScreen
import dev.agync.agenthub.ui.screens.StorageScreen
import dev.agync.agenthub.ui.screens.ViewerScreen
import dev.agync.agenthub.ui.screens.VoiceSettingsScreen
import dev.agync.agenthub.ui.screens.WalkActions
import dev.agync.agenthub.ui.screens.WalkScreen
import dev.agync.agenthub.ui.theme.BottomNav
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubTheme
import dev.agync.agenthub.ui.theme.NavItem
import dev.agync.agenthub.ui.theme.NavRail
import dev.agync.agenthub.ui.theme.ThemeMode
import dev.agync.agenthub.ui.theme.clickableRow
import dev.agync.agenthub.ui.theme.hairlineRight
import dev.agync.agenthub.model.SearchKind
import dev.agync.agenthub.model.SessionState
import dev.agync.agenthub.viewmodel.ArtifactsViewModel
import dev.agync.agenthub.viewmodel.BrainEntryViewModel
import dev.agync.agenthub.viewmodel.HubViewModel
import dev.agync.agenthub.viewmodel.ItemEvent
import dev.agync.agenthub.viewmodel.SearchViewModel
import dev.agync.agenthub.viewmodel.Load
import dev.agync.agenthub.viewmodel.ItemUi
import dev.agync.agenthub.viewmodel.ItemViewModel
import dev.agync.agenthub.viewmodel.MemberViewModel
import dev.agync.agenthub.viewmodel.NowEvent
import dev.agync.agenthub.viewmodel.NowViewModel
import dev.agync.agenthub.viewmodel.PairStep
import dev.agync.agenthub.viewmodel.PairViewModel
import dev.agync.agenthub.viewmodel.ProjectViewModel
import dev.agync.agenthub.viewmodel.ProjectsViewModel
import dev.agync.agenthub.viewmodel.PublicSharesViewModel
import dev.agync.agenthub.viewmodel.SessionViewModel
import dev.agync.agenthub.viewmodel.ViewerViewModel
import kotlinx.coroutines.launch

/** What only the host activity can do. Fakes stand in for it in tests. */
interface Platform {
  fun copy(label: String, text: String)

  fun openAppSettings()

  fun openNotificationSettings()

  /** Sends the browser to [url]: a hub's web address with a path. Only called with an http or https address. */
  fun openWebApp(url: String)

  /** Asks for the notification permission. Calls back with the answer. */
  fun requestNotifications(onResult: (Boolean) -> Unit)

  /** The fingerprint prompt. Resolves false on cancel or failure. */
  suspend fun confirmWithFingerprint(reason: String): Boolean

  fun setStayConnected(stay: Boolean)

  /** Asks for the microphone, for walk mode. Calls back with the answer. */
  fun requestMicrophone(onResult: (Boolean) -> Unit)

  /** The phone's speech engines, for walk mode. */
  val voice: dev.agync.agenthub.voice.VoiceKit

  /** Optional downloadable speech model packs for walk mode. */
  val voiceModels: dev.agync.agenthub.data.VoiceModelManager? get() = null

  val protectedGate: ProtectedGate

  /** The share sheet and the save screen, for an artifact as a file. */
  val files: FileHandoff get() = FileHandoff.None

  /** Opens Android's share sheet with plain text (such as a newly created public share URL). */
  fun shareText(title: String, text: String): Boolean = false

  @Composable fun Scanner(onScanned: (String) -> Unit, onDenied: () -> Unit)
}

private val tabs =
  listOf(Route.Now to NavItem("Now", G.Now), Route.Projects to NavItem("Projects", G.Folder), Route.Artifacts to NavItem("Artifacts", G.Doc), Route.Hub to NavItem("Hub", G.Hub))

@Composable
fun AppRoot(container: AppContainer, platform: Platform, navigator: Navigator = remember { Navigator() }) {
  val prefs by container.prefs.state.collectAsState()
  val reg by container.registry.state.collectAsState()
  // Pairing registers the hub before it asks how alerts should arrive, so the flow keeps the
  // screen until it says it is done rather than following whether a hub exists.
  var pairing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(container.registry.state.value.current == null) }
  LaunchedEffect(reg.current == null) { if (reg.current == null) pairing = true }
  HubTheme(
    when (prefs.theme) { "light" -> ThemeMode.Light; "dark" -> ThemeMode.Dark; else -> ThemeMode.System },
  ) {
    val current = reg.current
    if (pairing || current == null) {
      PairHost(container, platform, prefs, onDone = { pairing = false }, onClose = if (current != null) ({ pairing = false }) else null)
    } else {
      MainShell(container, container.repository(current), platform, navigator, prefs, onPair = { pairing = true })
    }
  }
}

@Composable
fun PairHost(container: AppContainer, platform: Platform, prefs: DevicePrefs, onDone: () -> Unit, onClose: (() -> Unit)?) {
  val vm: PairViewModel = viewModel(factory = viewModelFactory { initializer { PairViewModel(container.pairing, container.registry, container.prefs, container.deviceName, container.clock) } })
  val step by vm.step.collectAsState()
  val notice by vm.notice.collectAsState()
  OnAppForeground(onLeft = vm::appLeft, onReturned = vm::appReturned)
  LaunchedEffect(step) { if (step is PairStep.Done) { platform.setStayConnected(prefs.stayConnected); onDone() } }
  BackHandler(enabled = onClose != null || step !is PairStep.Welcome) {
    if (step is PairStep.Welcome) onClose?.invoke() else vm.back()
  }
  PairScreen(
    step = step, prefs = prefs, fmt = container.fmt, notice = notice,
    actions = PairActions(
      onStartScan = vm::startScan, onStartManual = vm::startManual, onBack = vm::back, onEditManual = vm::editManual, onSubmitManual = vm::submitManual,
      onName = vm::setDeviceName, onPair = vm::pair, onCancelPairing = vm::cancelPairing, onCheckMatch = vm::checkStringsMatch, onCheckDiffer = vm::checkStringsDiffer, onStayConnected = vm::setStayConnected,
      onAllowNotifications = { platform.requestNotifications(vm::notificationsAnswered) }, onNotNow = vm::skipAlerts,
      onOpenSettings = {
        vm.leavingForSettings()
        if (step is PairStep.Scan) platform.openAppSettings() else platform.openNotificationSettings()
      },
      onPrefs = container.prefs::update, onContinue = vm::continueToAlerts, onStartAgain = vm::startAgain,
    ),
    clock = container.clock,
    scanner = { platform.Scanner(onScanned = vm::scanned, onDenied = vm::cameraDenied) },
  )
}

/**
 * Tells the flow when the app leaves the front and when it comes back. The events replayed as the
 * observer attaches are not a return, so they are skipped.
 */
@Composable
private fun OnAppForeground(onLeft: () -> Unit, onReturned: () -> Unit) {
  val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
  val left by androidx.compose.runtime.rememberUpdatedState(onLeft)
  val returned by androidx.compose.runtime.rememberUpdatedState(onReturned)
  androidx.compose.runtime.DisposableEffect(owner) {
    var attaching = true
    val observer =
      androidx.lifecycle.LifecycleEventObserver { _, event ->
        if (attaching) return@LifecycleEventObserver
        when (event) {
          androidx.lifecycle.Lifecycle.Event.ON_STOP -> left()
          androidx.lifecycle.Lifecycle.Event.ON_START, androidx.lifecycle.Lifecycle.Event.ON_RESUME -> returned()
          else -> Unit
        }
      }
    owner.lifecycle.addObserver(observer)
    attaching = false
    onDispose { owner.lifecycle.removeObserver(observer) }
  }
}

private class Snack(val message: String, val actionLabel: String? = null, val lastsMillis: Long = 5000, val onAction: (() -> Unit)? = null)

@Composable
private fun MainShell(container: AppContainer, repo: HubRepository, platform: Platform, nav: Navigator, prefs: DevicePrefs, onPair: () -> Unit) {
  val stack by nav.stack.collectAsState()
  val route = stack.last()
  val state by repo.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var snack by remember { mutableStateOf<Snack?>(null) }
  var dialog by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
  var sheet by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
  val fmt = container.fmt
  val nowVm: NowViewModel = viewModel(key = "now-" + repo.hub.id, factory = viewModelFactory { initializer { NowViewModel(repo, fmt, container.clock) } })
  val nowUi by nowVm.ui.collectAsStateWithLifecycle()
  val badge = nowUi.model.badge
  val device = deviceWord()

  LaunchedEffect(repo.hub.id) {
    repo.refresh()
    nowVm.show()
  }
  LaunchedEffect(repo.hub.id, state.snapshot == null && state.connection is Connection.Online) {
    if (state.snapshot == null && state.connection is Connection.Online) {
      repo.refresh()
      nowVm.show()
    }
  }
  // The steady list keeps its order for as long as Now stays up, and is put together again on coming back to it.
  LaunchedEffect(route == Route.Now) { if (route == Route.Now) nowVm.enteredNow() else nowVm.leftNow() }
  // A held answer is sent as the app leaves the screen, so nothing waits on a stopped app. A rotation is not leaving.
  val activity = androidx.activity.compose.LocalActivity.current
  OnAppForeground(onLeft = { if (activity?.isChangingConfigurations != true) container.flushHeld() }, onReturned = {})
  val currentRoute by androidx.compose.runtime.rememberUpdatedState(route)
  LaunchedEffect(Unit) {
    nowVm.events.collect { e ->
      snack = when (e) {
        // In a run the ask has already moved on, and the snack would sit over the dock; the done screen lists it.
        is NowEvent.Snoozed ->
          if (currentRoute == Route.Run || currentRoute == Route.Walk) snack
          else Snack("Later on this $device, until ${e.until}", "Undo") { nowVm.undoSnooze(e.askId); snack = null }
        is NowEvent.Queued -> Snack(e.what)
        is NowEvent.Refused -> Snack(e.what)
        // On Now the row carries the Undo, and a run has its own bar above the dock.
        is NowEvent.Held ->
          if (currentRoute == Route.Now || currentRoute == Route.Run || currentRoute == Route.Walk) snack
          else Snack(e.message, "Undo", HubRepository.HOLD.toMillis()) { snack = if (nowVm.undo(e.askId)) null else Snack("Already sent. It cannot be taken back.") }
      }
    }
  }
  BackHandler(enabled = stack.size > 1) { nav.pop() }

  /** Runs [action] behind the fingerprint when the person asked for that. */
  fun gated(reason: String, action: () -> Unit) {
    if (!prefs.fingerprintBeforeApproving) action() else scope.launch { if (platform.confirmWithFingerprint(reason)) action() }
  }

  fun onVerb(ask: Ask, verb: String) {
    when (ask.kind) {
      AskKind.Approval -> gated("${verb} ${ask.agent}") { nowVm.decide(ask, verb == "Approve") }
      AskKind.Question -> nowVm.answer(ask, verb)
      AskKind.Joining -> nav.push(Route.Item(ask.id))
      AskKind.Idea -> if (verb == "Resolve") nowVm.resolveIdea(ask) else nowVm.clearIdea(ask)
    }
  }

  fun openQuick(ask: Ask) {
    if (ask.kind != AskKind.Question && ask.kind != AskKind.Approval) {
      nav.push(Route.Item(ask.id))
      return
    }
    sheet = {
      // The sheet shows the ask as it is now, and closes once nothing waits on it.
      val now = nowUi.steady.rows.firstOrNull { it.ask.id == ask.id }
      if (now == null || now.state != RowState.Open) {
        LaunchedEffect(Unit) { sheet = null }
      } else {
        QuickSheet(
          now.ask, fmt, nowUi.now, onDismiss = { sheet = null }, onVerb = { v -> sheet = null; onVerb(ask, v) },
          onOpen = { sheet = null; nav.push(Route.Item(ask.id)) }, onLater = { o -> sheet = null; nowVm.later(ask, o.until) },
          onNudge = { kind, note -> sheet = null; nowVm.nudge(now.ask, kind, note) },
        )
      }
    }
  }

  val nowActions = NowActions(
    onQuick = ::openQuick, onShowNew = nowVm::show, onUndo = { nowVm.undo(it) },
    onStartRun = { quick -> nowVm.startRun(quick); nav.push(Route.Run) },
    onWalk = { nav.push(Route.Walk) },
    onOpenAsk = { nav.push(Route.Item(it.id)) }, onVerb = ::onVerb, onFilter = nowVm::setFilter, onRefresh = nowVm::refresh, onPullRefresh = nowVm::pullToRefresh,
    onSwitchHub = { sheet = { HubSwitchSheet(container, repo.hub.id, { sheet = null }, onPair) } },
    onSearch = { nav.push(Route.Search) },
    onMore = {},
    onSessions = { nav.selectTab(Route.Projects) }, onOpenDigest = { nowVm.openDigest(); nav.push(Route.Digest) }, onCancelQueued = nowVm::cancelQueued,
    onScanFresh = onPair, onPairAgain = onPair, onForget = { container.forget(repo.hub.id) }, onDetails = { snack = Snack("Cannot reach ${repo.hub.name}. Tendril tries every way it knows.") },
    onCopy = { platform.copy("answer", it) }, onOpenSession = { nav.push(Route.Session(it)) },
  )

  BoxWithConstraints(Modifier.fillMaxSize().background(Hub.colors.bg)) {
    val wide = maxWidth >= 840.dp
    // A phone's sheet does not follow the window onto a tablet's list and pane.
    LaunchedEffect(wide) { if (wide) sheet = null }
    val selectedIdx = tabs.indexOfFirst { it.first == nav.tab }
    val items = tabs.map { (_, item) -> if (item.label == "Now") item.copy(badge = badge) else item }
    Row(Modifier.fillMaxSize()) {
      if (wide) Box(Modifier.width(96.dp).fillMaxHeight()) { NavRail(items, selectedIdx, { nav.selectTab(tabs[it].first) }) }
      Column(Modifier.weight(1f)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
          if (wide && route == Route.Now) TabletNow(container, repo, nowVm, nowActions, nav, platform, ::gated)
          else RouteContent(route, container, repo, nowVm, nowActions, nav, platform, prefs, ::gated, { s -> snack = s }, { sheet = it }, { dialog = it }, onPair)
        }
        if (!wide && route.showsNav) BottomNav(items, selectedIdx, { nav.selectTab(tabs[it].first) })
      }
    }
    snack?.let { s ->
      Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = if (route.showsNav && !wide) 76.dp else 12.dp)) {
        HubSnackbar(s.message, actionLabel = s.actionLabel, onAction = s.onAction)
      }
      LaunchedEffect(s) { kotlinx.coroutines.delay(s.lastsMillis); if (snack === s) snack = null }
    }
    sheet?.invoke()
    dialog?.invoke()
  }
}

@Composable
private fun HubSwitchSheet(container: AppContainer, currentId: String, onClose: () -> Unit, onPair: () -> Unit) {
  val reg by container.registry.state.collectAsState()
  HubSheet("Switch hub", onClose) {
    reg.hubs.forEach { h ->
      SettingsRow(G.Hub, h.name, Modifier.clickableRow { container.registry.select(h.id); onClose() }, detail = androidx.compose.ui.text.AnnotatedString("this phone is ${h.deviceName}"), end = { if (h.id == currentId) dev.agync.agenthub.ui.theme.Glyph(G.Check, description = "Current hub") })
    }
    SettingsRow(G.Plus, "Pair another hub", Modifier.clickableRow { onClose(); onPair() })
  }
}

@Composable
private fun RouteContent(
  route: Route, container: AppContainer, repo: HubRepository, nowVm: NowViewModel, nowActions: NowActions, nav: Navigator, platform: Platform,
  prefs: DevicePrefs, gated: (String, () -> Unit) -> Unit, snack: (Snack?) -> Unit, sheet: ((@Composable () -> Unit)?) -> Unit, dialog: ((@Composable () -> Unit)?) -> Unit, onPair: () -> Unit,
) {
  val fmt = container.fmt
  val state by repo.state.collectAsStateWithLifecycle()
  val nowUi by nowVm.ui.collectAsStateWithLifecycle()
  val now = nowUi.now
  val webUrl = state.snapshot?.info?.webUrl
  /** Opens the hub's web app at [path], when the hub told this phone where it is. */
  fun openWeb(path: String) { if (webUrl != null) platform.openWebApp(webUrl.trimEnd('/') + path) }
  val tick = rememberTicker(nowVm)
  @Suppress("UNUSED_EXPRESSION") tick
  when (route) {
    Route.Now -> NowScreen(nowUi, fmt, nowActions)
    Route.Projects -> {
      val vm: ProjectsViewModel = viewModel(key = "projects-" + repo.hub.id, factory = viewModelFactory { initializer { ProjectsViewModel(repo) } })
      val projects by vm.projects.state.collectAsState()
      ProjectsScreen(projects, state, vm.waitingByProject(state, now), 3, fmt, now, repo.hub.name, nowActions.onSwitchHub, { nav.push(Route.Project(it)) }, nowActions.onSearch, { openWeb("/projects/new") }, vm.projects::reload)
    }
    Route.Artifacts -> {
      val vm: ArtifactsViewModel = viewModel(key = "artifacts-" + repo.hub.id, factory = viewModelFactory { initializer { ArtifactsViewModel(repo) } })
      val handoff = remember(repo, platform) { ArtifactHandoff(repo, { platform.protectedGate.remembered(repo.hub.id, it) }, platform.protectedGate::decrypt) }
      ArtifactsScreen(
        vm, fmt, now, repo.hub.name, nowActions.onSwitchHub, { nav.push(Route.Viewer(it.id)) }, nowActions.onSearch, {}, vm.artifacts::reload,
        waiting = vm.waitingOn(state),
        handoffs = ArtifactHandoffs(
          handoff, platform.files, { saved -> snack(Snack("Saved ${saved.name}", "Open") { platform.files.open(saved) }) }, { snack(Snack(it)) },
          webUrl?.let { { a -> openWeb("/artifacts/" + a.id) } },
          onCopy = platform::copy,
          onShareText = platform::shareText,
        ),
      )
    }
    Route.Hub -> {
      val vm: HubViewModel = viewModel(key = "hub-" + repo.hub.id, factory = viewModelFactory { initializer { HubViewModel(repo) } })
      LaunchedEffect(repo.hub.id) { vm.refreshPublicSharesDetail() }
      HubScreen(
        vm, fmt, now, repo.hub.name, state.snapshot?.info?.version, state.lastVia, nowActions.onSwitchHub, nowActions.onSearch,
        { nav.push(Route.Settings) }, { nav.push(Route.Member(it)) }, { nav.push(Route.Storage) }, { nav.push(Route.Phones) }, webUrl?.let { { openWeb("/") } }, webUrl,
        state.snapshot?.info?.phones?.joinToString(" · ") { if (it.thisPhone) it.name + ", this one" else it.name }.orEmpty(), vm.members::reload,
        onPublicShares = { nav.push(Route.PublicShares) },
      )
    }
    is Route.Item -> ItemRoute(route.askId, container, repo, nav, platform, gated, sheet, heldOrder = nowVm::heldOrder)
    Route.Run -> RunRoute(nowVm, nowUi, fmt, nav, gated, platform)
    Route.Walk -> WalkRoute(container, repo, nowVm, nowUi, prefs, platform, nav, gated)
    Route.Voice -> {
      val models = platform.voiceModels
      val modelsState =
        models?.state?.collectAsStateWithLifecycle()?.value
          ?: dev.agync.agenthub.model.VoiceModelsState()
      val kokoroReady = modelsState.kokoro is dev.agync.agenthub.model.ModelState.Ready
      val tinyAsrReady = modelsState.tinyAsr is dev.agync.agenthub.model.ModelState.Ready
      val voiceInfo = remember(prefs.ttsEngine, prefs.sttEngine, prefs.ttsVoiceId, kokoroReady, tinyAsrReady) {
        platform.voice.info()
      }
      VoiceSettingsScreen(
        voiceInfo, prefs, onBack = { nav.pop() },
        onSpeed = { s -> container.prefs.update { it.copy(voiceSpeed = s) } },
        onSpeaker = { r -> container.prefs.update { it.copy(speakerReads = r.key) } },
        onListenAfter = { v -> container.prefs.update { it.copy(listenAfterReading = v) } },
        modelsState = modelsState,
        onSelectTts = { engine, voiceId -> container.prefs.update { it.copy(ttsEngine = engine.key, ttsVoiceId = voiceId) } },
        onSelectStt = { engine -> container.prefs.update { it.copy(sttEngine = engine.key) } },
        onDownloadModel = { pack -> models?.download(pack) },
        onCancelModel = { pack -> models?.cancel(pack) },
        onDeleteModel = { pack -> models?.delete(pack) },
        onPreviewVoice = { voiceId -> platform.voice.preview("Hello, I will read your asks like this.", prefs.voiceSpeed, voiceId) },
      )
    }
    Route.Digest ->
      DigestScreen(
        nowUi.digest, fmt,
        DigestActions(
          onBack = { nav.pop() }, onSeen = nowVm::markSeen, onSeenAll = nowVm::markAllSeen, onUndo = { nowVm.undoSeen() },
          onShowNew = nowVm::showUpdates, onOpenProject = { nav.push(Route.Project(it)) },
        ),
      )
    is Route.Project -> {
      val vm: ProjectViewModel = viewModel(key = "project-" + route.name, factory = viewModelFactory { initializer { ProjectViewModel(repo, route.name) } })
      ProjectScreen(vm, state, fmt, now, { nav.pop() }, { nav.push(Route.Search) }, { openWeb("/projects/" + route.name + "/wiki") }, { nav.push(Route.Item(it)) }, { nav.push(Route.Session(it)) }, { nav.push(Route.Viewer(it)) }, initialTab = route.tab)
    }
    is Route.Session -> {
      val vm: SessionViewModel = viewModel(key = "session-" + route.id, factory = viewModelFactory { initializer { SessionViewModel(repo, route.id) } })
      val undo by vm.undo.collectAsState()
      val sessionLoad by vm.session.state.collectAsState()
      val shown = (sessionLoad as? Load.Ready)?.value
      LaunchedEffect(undo) {
        if (undo != null) {
          snack(Snack("Pruned ${shown?.name ?: "the session"}", "Undo", 30_000) { vm.undoPrune() })
          nav.pop()
        }
      }
      SessionScreen(vm, fmt, now, { nav.pop() }, {}, { openWeb("/sessions/" + route.id) }, { platform.copy("session id", it) }, {
        dialog {
          if (shown?.state == SessionState.Ended) {
            HubDialog("Prune ${shown.name}?", "Deletes its brain and feed rows. The knowledge base and artifacts stay. You can undo for 30 seconds.", { dialog(null) }, "Prune", { dialog(null); vm.prune() }, destructive = true)
          } else {
            HubDialog("End this session?", "The agent that holds it is told. Its brain stays until you prune it.", { dialog(null) }, "End session", { dialog(null); vm.end() })
          }
        }
      })
    }
    is Route.Viewer -> {
      val vm: ViewerViewModel = viewModel(key = "viewer-" + route.artifactId, factory = viewModelFactory { initializer { ViewerViewModel(repo, route.artifactId) } })
      val linked = state.snapshot?.asks?.firstOrNull { it.waiting && it.receipts.artifact == route.artifactId }
      ViewerScreen(
        vm, fmt, now, platform.protectedGate, repo.hub.id, { nav.pop() }, {},
        askFor = linked, onAnswer = { nav.push(Route.Item(it.id)) }, files = platform.files, onOpenWeb = webUrl?.let { { openWeb("/artifacts/" + route.artifactId) } }, onMessage = { snack(Snack(it)) },
        onCopy = platform::copy,
        onShareText = platform::shareText,
      )
    }
    Route.Search -> {
      val vm: SearchViewModel = viewModel(key = "search-" + repo.hub.id, factory = viewModelFactory { initializer { SearchViewModel(repo) } })
      SearchScreen(vm, fmt, now, { nav.pop() }, { hit ->
        when (hit.kind) {
          SearchKind.Feed -> if (state.snapshot?.asks?.any { it.id == hit.ref } == true) nav.push(Route.Item(hit.ref)) else hit.project?.let { nav.push(Route.Project(it)) }
          SearchKind.Artifact -> nav.push(Route.Viewer(hit.ref))
          SearchKind.Brain -> nav.push(Route.Session(hit.session ?: hit.ref))
          SearchKind.Knowledge -> hit.project?.let { nav.push(Route.Project(it)) }
        }
      })
    }
    is Route.Brain -> {
      val vm: BrainEntryViewModel = viewModel(key = "brain-" + route.session + route.path, factory = viewModelFactory { initializer { BrainEntryViewModel(repo, route.session, route.path) } })
      BrainEntryScreen(vm, { nav.pop() }, { platform.copy("brain entry", it) })
    }
    is Route.Member -> {
      val vm: MemberViewModel = viewModel(key = "member-" + route.name, factory = viewModelFactory { initializer { MemberViewModel(repo, route.name) } })
      MemberScreen(vm, fmt, now, { nav.pop() }, {}, { openWeb("/settings/members") }, { openWeb("/settings/members") }, { openWeb("/settings/members") })
    }
    Route.Settings -> {
      val reg by container.registry.state.collectAsState()
      SettingsScreen(
        reg.hubs, reg.currentId, state.lastVia, emptyMap(), prefs, container.vault.projects(repo.hub.id),
        SettingsActions(
          onBack = { nav.pop() }, onPairAnother = onPair, onOpenHub = { nav.push(Route.HubPage(it.id)) },
          // The service reads the setting, so it is written first.
          onStayConnected = { v -> container.prefs.update { it.copy(stayConnected = v) }; platform.setStayConnected(v) },
          onAlertKinds = platform::openNotificationSettings, onFingerprint = { v -> container.prefs.update { it.copy(fingerprintBeforeApproving = v) } },
          onHideLock = { v -> container.prefs.update { it.copy(hideOnLockScreen = v) } }, onForget = { container.vault.forget(repo.hub.id, it) },
          onTheme = { container.prefs.update { it.copy(theme = when (it.theme) { "system" -> "light"; "light" -> "dark"; else -> "system" }) } },
          onVoice = { nav.push(Route.Voice) },
        ),
      )
    }
    is Route.HubPage -> {
      val reg by container.registry.state.collectAsState()
      val hub = reg.hubs.firstOrNull { it.id == route.hubId }
      // Once the hub is gone: back to Settings when another is paired, else the app asks to pair and Now is where it comes back to.
      fun left() {
        if (nav.current != route) return
        if (container.registry.state.value.hubs.isEmpty()) nav.selectTab(Route.Now) else nav.pop()
      }
      if (hub != null) {
        HubPage(
          hub, hub.id == reg.currentId, state.lastVia.takeIf { hub.id == reg.currentId }, { nav.pop() }, { container.registry.select(hub.id) },
          { container.unpair(hub.id).also { if (it == UnpairOutcome.Done) left() } }, { container.forget(hub.id); left() },
        )
      } else {
        LaunchedEffect(Unit) { left() }
      }
    }
    Route.Storage -> {
      val vm: HubViewModel = viewModel(key = "hub-" + repo.hub.id, factory = viewModelFactory { initializer { HubViewModel(repo) } })
      val undo by vm.undo.collectAsState()
      LaunchedEffect(undo) {
        val u = undo
        if (u == null) snack(null)
        else snack(Snack("Pruned ${u.tokens.size} ended sessions", "Undo", 30_000) { vm.undoPrune() })
      }
      StorageScreen(vm, fmt, { nav.pop() })
    }
    Route.Phones -> PhonesScreen(state.snapshot?.info?.phones.orEmpty(), { nav.pop() }, { openWeb("/settings/phones") })
    Route.PublicShares -> {
      val vm: PublicSharesViewModel = viewModel(key = "pubshares-" + repo.hub.id, factory = viewModelFactory { initializer { PublicSharesViewModel(repo) } })
      PublicSharesScreen(vm, fmt, now, onBack = { nav.pop() }, onOpenArtifact = { nav.push(Route.Viewer(it)) })
    }
    Route.PairAnother -> onPair()
  }
}

@Composable
private fun rememberTicker(vm: NowViewModel): Int {
  var minute by remember { mutableStateOf(0) }
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  // The minute hand runs only while the app is on screen, and catches up the moment it comes back.
  LaunchedEffect(lifecycle) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      vm.tickClock()
      while (true) {
        kotlinx.coroutines.delay(60_000)
        vm.tickClock()
        minute++
      }
    }
  }
  return minute
}

@Composable
private fun ItemRoute(
  askId: String, container: AppContainer, repo: HubRepository, nav: Navigator, platform: Platform, gated: (String, () -> Unit) -> Unit, sheet: ((@Composable () -> Unit)?) -> Unit,
  wide: Boolean = false, heldOrder: () -> List<String> = { emptyList() },
) {
  val vm: ItemViewModel = viewModel(key = "item-$askId", factory = viewModelFactory { initializer { ItemViewModel(repo, askId, container.fmt, container.clock, heldOrder) } })
  val ui by vm.ui.collectAsState()
  val clipboard = platform
  var noteVersion by remember { mutableIntStateOf(0) }
  var notice by remember { mutableStateOf<String?>(null) }
  var followedUp by remember { mutableIntStateOf(0) }
  var failures by remember { mutableIntStateOf(0) }
  LaunchedEffect(vm) {
    vm.events.collect { e ->
      when (e) {
        is ItemEvent.Done -> if (e.nextAskId != null) nav.replace(Route.Item(e.nextAskId)) else nav.pop()
        ItemEvent.Noted -> noteVersion++
        is ItemEvent.FollowedUp -> { notice = null; followedUp++ }
        is ItemEvent.Failed -> { notice = e.message; failures++ }
        else -> Unit
      }
    }
  }
  val ask = (ui as? ItemUi.Open)?.ask
  ItemScreen(
    ui, container.fmt, container.clock.instant(),
    ItemActions(
      onBack = { nav.pop() }, onMore = { sheet { HubSheet(null, { sheet(null) }) { SettingsRow(G.Copy, "Copy the event id", Modifier.clickableRow { ask?.receipts?.eventId?.let { clipboard.copy("event id", it) }; sheet(null) }) } } },
      onAnswer = vm::answer, onApprove = { note -> gated("Approve ${ask?.agent.orEmpty()}") { vm.decide(true, note) } }, onDecline = { note -> gated("Decline ${ask?.agent.orEmpty()}") { vm.decide(false, note) } },
      onAdmit = { ok, name, grants -> if (ok) gated("Approve ${ask?.agent.orEmpty()}") { vm.admit(true, name, grants) } else vm.admit(false, name, grants) },
      onSnooze = vm::snooze, onDiscard = { vm.discardQueued(); nav.pop() }, onEdit = { vm.discardQueued() },
      onNext = { nav.pop() }, onOpenSession = { nav.push(Route.Session(it)) }, onOpenArtifact = { nav.push(Route.Viewer("ar1")) }, onCopy = { clipboard.copy("copied", it) },
      onResolve = vm::resolveIdea, onClear = vm::clearIdea, onNote = vm::replyIdea,
      onOpenBrain = { session, key -> nav.push(Route.Brain(session, dev.agync.agenthub.model.BrainPath.of(key))) },
      onFollowUp = vm::followUp, onDropFollowUp = vm::dropFollowUp, onFollowUpOpened = { notice = null },
      onNudge = vm::nudge,
    ),
    wide = wide, noteVersion = noteVersion, notice = notice, followedUp = followedUp, failures = failures,
  )
}

@Composable
private fun RunRoute(nowVm: NowViewModel, nowUi: dev.agync.agenthub.viewmodel.NowUi, fmt: dev.agync.agenthub.model.Fmt, nav: Navigator, gated: (String, () -> Unit) -> Unit, platform: Platform) {
  val view = nowUi.run
  fun leave() {
    nowVm.closeRun()
    nav.pop()
  }
  // The back gesture ends a run where it is, as the close glyph does; on the done screen it goes back to Now.
  BackHandler { if (view?.done == null) nowVm.endRun() else leave() }
  if (view == null) {
    // The run has only just started and the screen state has yet to catch up, or there is no run to show.
    LaunchedEffect(Unit) { if (!nowVm.inRun() && nav.current == Route.Run) nav.pop() }
    return
  }
  RunScreen(
    view, fmt, nowUi.now,
    RunActions(
      onClose = nowVm::endRun,
      onAnswer = nowVm::runAnswer,
      onDecide = { ask, approve, note -> gated("${if (approve) "Approve" else "Decline"} ${ask.agent}") { nowVm.runDecide(ask, approve, note) } },
      onLater = { ask, o -> nowVm.runLater(ask, o.until) },
      onUndo = { nowVm.undo(it) },
      onDone = ::leave,
      onKeepGoing = nowVm::keepGoing,
      onAnswerPile = { asks, label -> nowVm.runAnswerPile(asks, label) },
      onFollowUp = nowVm::followUp,
      onNudge = nowVm::runNudge,
      onCopy = { platform.copy("added context", it) },
    ),
  )
}

/**
 * Walk mode over the focus run. The voice layer is made here and goes with the screen: leaving it, or the app
 * stopping, ends walk mode and lets go of the speech engine and the recogniser. The screen stays on while it reads.
 */
@Composable
private fun WalkRoute(
  container: AppContainer, repo: HubRepository, nowVm: NowViewModel, nowUi: dev.agync.agenthub.viewmodel.NowUi, prefs: DevicePrefs, platform: Platform, nav: Navigator,
  gated: (String, () -> Unit) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var started by remember { mutableStateOf(false) }
  // Confidential projects are read as "an ask in a confidential project". Until the list is known, every ask is.
  var confidential by remember { mutableStateOf<Set<String>?>(null) }
  var projectsKnown by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    confidential = repo.guarded { projects() }?.filter { it.confidential }?.flatMap { listOf(it.name, it.id) }?.toSet()
    projectsKnown = true
  }
  val host = remember {
    object : dev.agync.agenthub.voice.WalkHost {
      override fun startRun(): Boolean = nowVm.startWalk().also { started = it }

      override fun answer(ask: Ask, option: dev.agync.agenthub.model.AnswerOption) = nowVm.runAnswer(ask, option.value)

      override fun answerPile(asks: List<Ask>, label: String) { nowVm.runAnswerPile(asks, label) }

      override fun decide(ask: Ask, approve: Boolean, note: String?) = gated("${if (approve) "Approve" else "Decline"} ${ask.agent}") { nowVm.runDecide(ask, approve, note) }

      override fun later(ask: Ask) = nowVm.runLater(ask, container.clock.instant().plus(HubRepository.SNOOZE))

      override fun nudge(ask: Ask, kind: dev.agync.agenthub.model.NudgeAsk) = nowVm.runNudge(ask, kind, null)

      override fun skip(ask: Ask) = nowVm.runSkip(ask)

      override fun undo(): Boolean = nowVm.undoLatest()

      override fun endRun() = nowVm.endRun()

      override fun remember(reads: dev.agync.agenthub.model.SpeakerReads) = container.prefs.update { it.copy(speakerReads = reads.key) }

      override fun askForMic(onResult: (Boolean) -> Unit) = platform.requestMicrophone(onResult)
    }
  }
  val controller = remember {
    dev.agync.agenthub.voice.WalkController(
      dev.agync.agenthub.model.WalkMachine(
        dev.agync.agenthub.model.SpeakerReads.of(prefs.speakerReads), prefs.listenAfterReading, firstCheck = !prefs.walkPrivacyShown, zone = container.fmt.zone, now = container.clock::instant,
      ),
      platform.voice, host, scope, prefs.voiceSpeed,
    )
  }
  val walk by controller.state.collectAsState()
  val level by controller.level.collectAsState()
  val run = nowUi.run
  fun leave() {
    controller.close()
    if (started) nowVm.closeRun()
    nav.pop()
  }
  fun isConfidential(ask: Ask): Boolean = confidential?.contains(ask.project) ?: true
  val offer = nowUi.offer
  LaunchedEffect(Unit) { controller.on { open(offer != null, platform.voice.micAllowed()) } }
  LaunchedEffect(offer != null) { if (offer != null) controller.warmUp() }
  LaunchedEffect(walk.phase == dev.agync.agenthub.model.WalkPhase.Checked && walk.firstCheck) {
    if (walk.phase == dev.agync.agenthub.model.WalkPhase.Checked && walk.firstCheck) container.prefs.update { it.copy(walkPrivacyShown = true) }
  }
  LaunchedEffect(walk.phase, walk.mode, offer?.all?.firstOrNull()?.id, projectsKnown) {
    val preparing =
      walk.phase == dev.agync.agenthub.model.WalkPhase.Checking ||
        walk.phase is dev.agync.agenthub.model.WalkPhase.SpeakerQuestion ||
        walk.phase == dev.agync.agenthub.model.WalkPhase.Checked
    if (preparing && projectsKnown && offer != null && walk.mode != dev.agync.agenthub.model.ReadMode.Captions) {
      val first = offer.all.firstOrNull() ?: return@LaunchedEffect
      val firstPile = dev.agync.agenthub.model.Piles.offer(first, offer.all, nowUi.now)
      controller.prepare(controller.previewPhrases(first, confidential = isConfidential(first), pile = firstPile))
    }
  }
  LaunchedEffect(started, run?.nextAsk?.id, walk.mode, projectsKnown) {
    if (started && run != null && projectsKnown && walk.mode != dev.agync.agenthub.model.ReadMode.Captions) {
      val next = run.nextAsk ?: return@LaunchedEffect
      controller.prepare(controller.previewPhrases(next, confidential = isConfidential(next), pile = run.nextPile))
    }
  }
  val current = run?.current?.takeIf { started }
  LaunchedEffect(current?.id, projectsKnown) {
    if (current != null && projectsKnown) {
      val asks = run.run.asks
      controller.on { shown(current, isConfidential(current), last = asks.lastOrNull()?.id == current.id, pile = run.pile) }
    }
  }
  LaunchedEffect(started && run?.done != null) { if (started && run?.done != null) controller.on { runDone() } }
  androidx.compose.runtime.DisposableEffect(Unit) { onDispose { controller.close() } }
  OnAppForeground(onLeft = { controller.on { end() } }, onReturned = {})
  val reading = walk.phase is dev.agync.agenthub.model.WalkPhase.Reading || walk.phase is dev.agync.agenthub.model.WalkPhase.Listening ||
    walk.phase is dev.agync.agenthub.model.WalkPhase.Confirm || walk.phase == dev.agync.agenthub.model.WalkPhase.Paused
  val view = androidx.compose.ui.platform.LocalView.current
  androidx.compose.runtime.DisposableEffect(reading) {
    view.keepScreenOn = reading
    onDispose { view.keepScreenOn = false }
  }
  val beforeStart = !started || walk.phase == dev.agync.agenthub.model.WalkPhase.Ended || walk.phase == dev.agync.agenthub.model.WalkPhase.Empty
  BackHandler { if (beforeStart) leave() else controller.on { end() } }
  WalkScreen(
    walk, run, nowUi.offer?.all?.size ?: 0, level,
    WalkActions(
      onLeave = ::leave,
      onEnd = { controller.on { end() } },
      onAllowMic = { controller.on { allowMic() } },
      onButtonsOnly = { controller.on { micAnswered(false) } },
      onSelectSpeaker = { r -> controller.on { selectSpeaker(r) } },
      onConfirmSpeaker = { controller.on { confirmSpeaker() } },
      onKeepSpeaker = { controller.on { keepSpeaker() } },
      onChange = { controller.on { change() } },
      onCheckAgain = { controller.on { checkAgain() } },
      onStart = { other -> controller.on { start(other = other) } },
      onButtons = { controller.on { start(buttons = true) } },
      onType = { controller.on { start(typing = true) } },
      onTalk = { controller.on { talk() } },
      onLetGo = { controller.on { letGo() } },
      onSend = { controller.on { sendPicked() } },
      onCancel = { controller.on { cancel() } },
      onAnswer = { o -> controller.on { tapped(o) } },
      onDecide = { approve -> controller.on { tappedDecision(approve) } },
      onReply = { text -> controller.on { tapped(dev.agync.agenthub.model.AnswerOption(text, text, false)) } },
      onPause = { controller.on { pause() } },
      onResume = { controller.on { resume() } },
      onAgain = { controller.on { again() } },
      onLater = { controller.on { later() } },
      onNudge = { kind -> controller.on { nudged(kind) } },
      onFixWord = { i, w -> controller.on { fixWord(i, w) } },
      // Taken back from the end screen, the answer stays unsent and walk mode stays ended: the ask waits on Now.
      onUndo = { id -> if (nowVm.undo(id) && walk.phase == dev.agync.agenthub.model.WalkPhase.Ended) nowVm.endRun() },
      onPile = { asks, label ->
        val ids = asks.mapTo(HashSet()) { it.id }
        val ends = run?.run?.let { r -> r.asks.all { it.id in r.outcomes || it.id in ids } } ?: false
        controller.on { pileTapped(asks, label, ends) }
      },
      onOpenAsk = { ask -> controller.close(); nowVm.closeRun(); nav.replace(Route.Item(ask.id)) },
    ),
  )
}

@Composable
private fun TabletNow(container: AppContainer, repo: HubRepository, nowVm: NowViewModel, nowActions: NowActions, nav: Navigator, platform: Platform, gated: (String, () -> Unit) -> Unit) {
  val ui by nowVm.ui.collectAsStateWithLifecycle()
  var selected by remember { mutableStateOf<String?>(null) }
  val first = ui.steady.rows.firstOrNull { it.state is RowState.Open }?.ask?.id ?: ui.model.needsYou.firstOrNull()?.id ?: ui.model.canWait.firstOrNull()?.id
  val shown = selected ?: first
  Row(Modifier.fillMaxSize()) {
    Column(Modifier.width(420.dp).fillMaxHeight().hairlineRight(Hub.colors.line)) {
      TabletListHeader(ui.hubName, nowActions.onSwitchHub, nowActions.onSearch)
      NowScreen(ui, container.fmt, nowActions.copy(onOpenAsk = { selected = it.id }, onQuick = null, onStartRun = null), selectedAskId = shown, bar = false, modifier = Modifier.weight(1f))
    }
    Box(Modifier.weight(1f).fillMaxHeight()) {
      if (shown != null) ItemRoute(shown, container, repo, nav, platform, gated, {}, wide = true, heldOrder = nowVm::heldOrder)
      else Text("Nothing waits on you.", style = Hub.type.body.copy(color = Hub.colors.ink2), modifier = Modifier.padding(32.dp))
    }
  }
}

@Composable
private fun PhonesScreen(phones: List<dev.agync.agenthub.model.PhoneDevice>, onBack: () -> Unit, onOpenWeb: () -> Unit) {
  val c = Hub.colors
  Column(Modifier.fillMaxSize().background(c.bg)) {
    dev.agync.agenthub.ui.theme.SmallTopBar("Phones", onBack = onBack)
    phones.forEach { p -> SettingsRow(G.Phone, p.name, detail = androidx.compose.ui.text.AnnotatedString(if (p.thisPhone) "This phone" else "Paired")) }
    Text("Phones are added and removed in the hub's web app.", style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(16.dp))
  }
}
