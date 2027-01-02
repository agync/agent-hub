package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.agync.agenthub.data.HubException
import dev.agync.agenthub.data.HubRepository
import dev.agync.agenthub.data.PruneUndo
import dev.agync.agenthub.data.CommentResult
import dev.agync.agenthub.model.ArtifactChanges
import dev.agync.agenthub.model.ArtifactSummary
import dev.agync.agenthub.model.ArtifactVersionInfo
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.Member
import dev.agync.agenthub.model.SessionState
import dev.agync.agenthub.model.SessionSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class ProjectsViewModel(val repo: HubRepository) : ViewModel() {
  val projects = Loader(viewModelScope, repo) { projects() }

  /** Needs-you and can-wait counts by project, from Now's asks: no endpoint of their own. */
  fun waitingByProject(state: dev.agync.agenthub.data.HubState, now: java.time.Instant): Map<String, Pair<Int, Int>> {
    val asks = state.snapshot?.asks.orEmpty().filter { it.waiting && it.project != null }
    val queued = state.outbox.map { it.askId }.toSet()
    return asks.groupBy { it.project!! }.mapValues { (_, list) ->
      val open = list.filter { it.id !in queued }
      val wait = open.count { state.snoozes[it.id]?.isAfter(now) == true }
      (open.size - wait) to wait
    }
  }
}

class ProjectViewModel(val repo: HubRepository, val project: String) : ViewModel() {
  /** Opening a feed moves the hub's cursor to its newest event. A hub that will not say so does not stop the feed. */
  val feed =
    Loader(viewModelScope, repo) {
      feed(project).also { events ->
        events.maxByOrNull { it.at }?.let { newest ->
          val told = try { markFeedSeen(project, newest.id); true } catch (_: HubException.NotAllowed) { true } catch (_: HubException.Unreachable) { false }
          // Reading the feed is seeing what is new in it: the digest's line for the project follows.
          repo.feedOpened(project, newest.at, newest.id, told)
        }
      }
    }
  val sessions = Loader(viewModelScope, repo) { sessions(project) }
  val artifacts = Loader(viewModelScope, repo) { artifacts() }
  val summary = Loader(viewModelScope, repo) { projects().firstOrNull { it.name == project } }

  val sessionFilter = MutableStateFlow(SessionFilter.All)

  fun filtered(all: List<SessionSummary>, f: SessionFilter): List<SessionSummary> =
    when (f) {
      SessionFilter.All -> all
      SessionFilter.Live -> all.filter { it.state == SessionState.Live }
      SessionFilter.Ended -> all.filter { it.state == SessionState.Ended }
    }

  /** Sessions in tree order: each parent followed by its children. */
  fun tree(list: List<SessionSummary>): List<SessionSummary> {
    val roots = list.filter { it.parent == null }.sortedByDescending { it.lastActivity }
    return roots.flatMap { r -> listOf(r) + list.filter { it.parent == r.name }.sortedByDescending { it.lastActivity } } +
      list.filter { s -> s.parent != null && list.none { it.name == s.parent } }
  }
}

enum class SessionFilter { Live, All, Ended }

class SessionViewModel(val repo: HubRepository, val sessionId: String) : ViewModel() {
  val session = Loader(viewModelScope, repo) { session(sessionId) }

  /** What pruning this session can be undone with, while the hub still holds it. */
  val undo = MutableStateFlow<PruneUndo?>(null)

  fun prune() {
    viewModelScope.launch { undo.value = repo.guarded { pruneSession(sessionId) }?.takeIf { it.tokens.isNotEmpty() } }
  }

  fun undoPrune() {
    val u = undo.value ?: return
    undo.value = null
    viewModelScope.launch {
      repo.guarded { undoPrune(u) }
      session.reload()
    }
  }

  fun end() {
    viewModelScope.launch {
      repo.guarded { endSession(sessionId) }
      session.reload()
    }
  }
}

class ArtifactsViewModel(val repo: HubRepository) : ViewModel() {
  val artifacts = Loader(viewModelScope, repo) { artifacts() }
  val filter = MutableStateFlow(ArtifactFilter.All)

  /** The version of each artifact this phone marked read. */
  val reads: StateFlow<Map<String, Int>> = repo.desk.reads.state

  /** The waiting ask that links each artifact, by artifact id: what Waiting on you counts. */
  fun waitingOn(state: dev.agync.agenthub.data.HubState): Map<String, Ask> =
    state.snapshot?.asks.orEmpty().filter { it.waiting && it.receipts.artifact != null }.associateBy { it.receipts.artifact!! }

  fun changed(a: ArtifactSummary, reads: Map<String, Int>): Boolean = reads[a.id]?.let { a.version > it } ?: false

  fun filtered(all: List<ArtifactSummary>, f: ArtifactFilter, reads: Map<String, Int> = this.reads.value, waiting: Set<String> = emptySet()): List<ArtifactSummary> =
    when (f) {
      ArtifactFilter.Changed -> all.filter { changed(it, reads) }
      ArtifactFilter.Waiting -> all.filter { it.id in waiting }
      ArtifactFilter.All -> all
      ArtifactFilter.Live -> all.filter { it.live }
      ArtifactFilter.Protected -> all.filter { it.protected }
    }
}

enum class ArtifactFilter { Changed, Waiting, All, Live, Protected }

/** Where the viewer is: the summary it lands on, the page itself, or what changed since the version last read. */
enum class ViewerMode { Summary, Reader, Changes }

sealed interface ChangesState {
  /** Nothing to compare: no version was marked read, or it is the one shown. */
  data object None : ChangesState

  data object Loading : ChangesState

  data class Ready(val from: Int, val to: Int, val result: ArtifactChanges.Result) : ChangesState

  /** The hub could not give one of the two versions. */
  data object Failed : ChangesState
}

sealed interface CommentState {
  data object Idle : CommentState

  data object Sending : CommentState

  /** [offline] is the hub being out of reach; otherwise it turned the comment down. */
  data class Failed(val offline: Boolean, val detail: String?) : CommentState
}

class ViewerViewModel(val repo: HubRepository, val artifactId: String) : ViewModel() {
  private val shown = MutableStateFlow<Int?>(null)
  private val desk = repo.desk
  val view = Loader(viewModelScope, repo) { desk.open(artifactId, shown.value) }
  val mode = MutableStateFlow(ViewerMode.Summary)

  /** The heading the reader should scroll to once it shows the page, and which of the headings with those words. */
  val pendingJump = MutableStateFlow<Pair<dev.agync.agenthub.model.Heading, Int>?>(null)

  /** The version of this artifact marked read on this phone, or null. */
  val lastRead: StateFlow<Map<String, Int>> = desk.reads.state

  val changes = MutableStateFlow<ChangesState>(ChangesState.None)

  /** The save the person just made, named in a note above the reader until closed. */
  val saved = MutableStateFlow<dev.agync.agenthub.model.SavedFile?>(null)

  val versions = MutableStateFlow<Load<List<ArtifactVersionInfo>>>(Load.Loading)
  val comment = MutableStateFlow<CommentState>(CommentState.Idle)

  /** One key per composed comment, so a send that is tried again is not posted twice. */
  var commentKey: String = java.util.UUID.randomUUID().toString()
    private set

  /** The words the current key was first used for: other words are another comment and get their own key. */
  private var keyedFor: String? = null

  /** The bar says a newer version was published; Show it. */
  fun showLatest() {
    val latest = (view.state.value as? Load.Ready)?.value?.latestVersion ?: return
    show(latest)
  }

  fun show(version: Int) {
    shown.value = version
    changes.value = ChangesState.None
    view.reload()
  }

  fun markRead(version: Int) {
    desk.reads.markRead(artifactId, version)
    changes.value = ChangesState.None
  }

  /** Works out what changed since [from] for the version [v] shows. A newer request replaces an older one. */
  private var comparing: kotlinx.coroutines.Job? = null

  fun compare(v: ArtifactView, from: Int?) {
    comparing?.cancel()
    if (from == null || from >= v.shownVersion || v.sealed != null) { changes.value = ChangesState.None; return }
    val current = changes.value
    if (current is ChangesState.Ready && current.from == from && current.to == v.shownVersion) return
    changes.value = ChangesState.Loading
    comparing = viewModelScope.launch {
      val r = desk.changes(v, from)
      changes.value = if (r == null) ChangesState.Failed else ChangesState.Ready(from, v.shownVersion, r)
    }
  }

  fun loadVersions() {
    viewModelScope.launch {
      val v = desk.versions(artifactId)
      versions.value = if (v == null) Load.Unreachable else Load.Ready(v)
    }
  }

  fun postComment(text: String, selection: dev.agync.agenthub.model.Selection?, onPosted: () -> Unit) {
    val v = (view.state.value as? Load.Ready)?.value ?: return
    if (comment.value == CommentState.Sending) return
    val words = text.trim()
    if (keyedFor != null && keyedFor != words) commentKey = java.util.UUID.randomUUID().toString()
    keyedFor = words
    comment.value = CommentState.Sending
    viewModelScope.launch {
      when (val r = desk.comment(artifactId, text, selection, v.shownVersion, commentKey)) {
        is CommentResult.Posted -> {
          commentKey = java.util.UUID.randomUUID().toString()
          keyedFor = null
          comment.value = CommentState.Idle
          view.reload()
          onPosted()
        }
        CommentResult.Offline -> comment.value = CommentState.Failed(true, null)
        is CommentResult.Refused -> comment.value = CommentState.Failed(false, r.detail)
      }
    }
  }

  fun clearCommentError() {
    if (comment.value is CommentState.Failed) comment.value = CommentState.Idle
  }
}

class HubViewModel(val repo: HubRepository) : ViewModel() {
  val members = Loader(viewModelScope, repo) { members() }
  val storage = Loader(viewModelScope, repo) { storage() }

  private val _publicSharesDetail = MutableStateFlow("")
  val publicSharesDetail: StateFlow<String> = _publicSharesDetail

  init {
    refreshPublicSharesDetail()
  }

  fun refreshPublicSharesDetail() {
    viewModelScope.launch {
      _publicSharesDetail.value = try {
        val listing = repo.client.hubPublicShares()
        if (!listing.enabled || !listing.available) {
          "Unavailable"
        } else {
          val cap = listing.maxActive.takeIf { it > 0 } ?: dev.agync.agenthub.model.PublicSharePolicy.MAX_ACTIVE_DEFAULT
          "${listing.activeTotal} of $cap active"
        }
      } catch (_: HubException) {
        ""
      }
    }
  }

  /** What the last prune can be undone with, while the hub still holds it. */
  val undo = MutableStateFlow<PruneUndo?>(null)

  fun prune() {
    viewModelScope.launch {
      undo.value = repo.guarded { pruneEnded() }?.takeIf { it.tokens.isNotEmpty() }
      storage.reload()
    }
  }

  fun undoPrune() {
    val u = undo.value ?: return
    undo.value = null
    viewModelScope.launch {
      repo.guarded { undoPrune(u) }
      storage.reload()
    }
  }
}

class MemberViewModel(repo: HubRepository, val name: String) : ViewModel() {
  val members = Loader(viewModelScope, repo) { members() }

  fun find(all: List<Member>): Member? = all.firstOrNull { it.name == name }
}

/** The hub's answer to one brain read: the entry, or nothing there. */
class BrainRead(val entry: dev.agync.agenthub.model.BrainEntry?)

class BrainEntryViewModel(val repo: HubRepository, val session: String, val path: String) : ViewModel() {
  val entry = Loader(viewModelScope, repo) { BrainRead(brainEntry(session, path)) }
}

sealed interface SearchState {
  /** Nothing asked yet. */
  data object Idle : SearchState

  data object Searching : SearchState

  data class Found(val query: String, val results: dev.agync.agenthub.model.SearchResults) : SearchState

  /** The hub did not answer. */
  data class Failed(val query: String) : SearchState
}

class SearchViewModel(val repo: HubRepository) : ViewModel() {
  val query = MutableStateFlow("")
  val kind = MutableStateFlow<dev.agync.agenthub.model.SearchKind?>(null)
  private val _state = MutableStateFlow<SearchState>(SearchState.Idle)
  val state: StateFlow<SearchState> = _state

  fun setQuery(q: String) {
    query.value = q
  }

  fun setKind(k: dev.agync.agenthub.model.SearchKind?) {
    kind.value = k
  }

  /** Runs the search on the keyboard's search key. An empty query clears the results. */
  fun submit() {
    val q = query.value.trim()
    if (q.isEmpty()) {
      _state.value = SearchState.Idle
      return
    }
    _state.value = SearchState.Searching
    kind.value = null
    viewModelScope.launch {
      val r = repo.guarded { search(q) }
      _state.value = if (r == null) SearchState.Failed(q) else SearchState.Found(q, r)
    }
  }
}
