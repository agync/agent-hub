package dev.agync.agenthub.data

import dev.agync.agenthub.model.ArtifactChanges
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.ArtifactSummary
import dev.agync.agenthub.model.ArtifactVersionInfo
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.model.ArtifactComment
import dev.agync.agenthub.model.CommentAnchors
import dev.agync.agenthub.model.ExportTarget
import dev.agync.agenthub.model.RawArtifact
import dev.agync.agenthub.model.Selection
import dev.agync.agenthub.tendril.Markdown
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What posting a comment came to. */
sealed interface CommentResult {
  data class Posted(val comment: ArtifactComment) : CommentResult

  /** The hub could not be reached. Nothing was sent, and nothing is queued: comments are written while connected. */
  data object Offline : CommentResult

  /** The hub does not take comments from this phone, or turned this one down. */
  data class Refused(val detail: String?) : CommentResult
}

/**
 * Everything a phone does with an artifact beyond listing it: opening it with a copy to fall back on, the version
 * history, the bytes of one version, what changed since the last version read, and comments. It sits on a
 * [HubRepository] for the connection and keeps what the phone has read.
 */
class ArtifactDesk(private val repo: HubRepository, store: LocalStore, private val copies: ArtifactCopies) {
  val reads = ArtifactReads(store, repo.hub.id)

  /** The artifact as the hub has it, kept as the phone's copy; or that copy, marked offline, when the hub cannot be reached. */
  suspend fun open(id: String, version: Int?): ArtifactView {
    try {
      val view = repo.client.artifact(id, version)
      withContext(Dispatchers.IO) { keep(view) }
      return view
    } catch (e: HubException.Unreachable) {
      repo.guard(e)
      val copy = copies.load(repo.hub.id, id)?.takeIf { version == null || it.version == version } ?: throw e
      return offlineView(copy)
    }
  }

  private fun keep(v: ArtifactView) {
    if (v.offline) return
    val sealed = v.sealed
    if (sealed == null && v.source.isEmpty()) return
    copies.save(
      repo.hub.id,
      ArtifactCopy(
        v.summary.id, v.shownVersion, v.summary.name, v.summary.project, v.summary.tool, v.kind, v.description, v.label,
        if (sealed == null) v.source else null, sealed, v.latestVersion, v.latestAt.toEpochMilli(), v.summary.bytes,
      ),
    )
  }

  private fun offlineView(c: ArtifactCopy): ArtifactView {
    val summary =
      ArtifactSummary(c.id, c.title, c.project, c.tool, c.latestVersion, c.bytes, c.latestAt, protected = c.protected, kind = c.kind, description = c.description, label = c.label)
    val page = c.text?.let { if (c.kind == ArtifactKind.Markdown) Markdown.page(c.title, it) else it }.orEmpty()
    return ArtifactView(summary, c.version, c.latestVersion, c.latestAt, page, emptyList(), c.sealed, c.kind, c.description, c.label, c.text.orEmpty(), offline = true)
  }

  /** Whether the phone holds a copy of this version, which is what a Share or Save falls back to. */
  fun hasCopy(id: String, version: Int): Boolean = copies.load(repo.hub.id, id)?.version == version

  suspend fun versions(id: String): List<ArtifactVersionInfo>? = repo.guarded { artifactVersions(id) }

  /** The bytes of the version [t] names: the hub's raw route, or the phone's copy when the hub cannot be reached. */
  suspend fun raw(t: ExportTarget): RawArtifact? {
    repo.guarded { artifactRaw(t.id, t.version, t.protected) }?.let { return it }
    val c = copies.load(repo.hub.id, t.id)?.takeIf { it.version == t.version } ?: return null
    return RawArtifact(c.text, c.sealed)
  }

  /**
   * What changed between the version last read and the one shown, worked out here from the text of both. Null when
   * either could not be fetched; a protected artifact has no text to compare.
   */
  suspend fun changes(view: ArtifactView, from: Int): ArtifactChanges.Result? {
    if (view.sealed != null || from >= view.shownVersion) return null
    val old = repo.guarded { artifactRaw(view.summary.id, from, false) }?.text ?: return null
    val new = view.source.ifEmpty { repo.guarded { artifactRaw(view.summary.id, view.shownVersion, false) }?.text ?: return null }
    return withContext(Dispatchers.Default) { ArtifactChanges.between(view.kind, old, new) }
  }

  suspend fun comment(artifactId: String, text: String, selection: Selection?, version: Int, key: String): CommentResult {
    val body = CommentAnchors.body(text) ?: return CommentResult.Refused("empty")
    val anchor = CommentAnchors.text(selection)
    return try {
      CommentResult.Posted(repo.client.postArtifactComment(artifactId, body, anchor, anchor?.let { version }, key))
    } catch (e: HubException.Unreachable) {
      repo.guard(e)
      CommentResult.Offline
    } catch (e: HubException.Rejected) {
      CommentResult.Refused(e.detail)
    } catch (e: HubException.NotAllowed) {
      CommentResult.Refused("not for a phone")
    } catch (e: HubException.ServerError) {
      CommentResult.Refused("the hub had a problem")
    } catch (e: HubException) {
      repo.guard(e)
      CommentResult.Refused(null)
    }
  }

  fun forgetCopies() = copies.forget(repo.hub.id)
}
