package dev.agync.agenthub.data

import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.ExportFile
import dev.agync.agenthub.model.ExportTarget
import dev.agync.agenthub.model.SealedArtifact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What preparing a Share or a Save came to. */
sealed interface Prepared {
  data class Ready(val file: ExportFile) : Prepared

  /** A protected artifact and no password to open it with: it has to be opened in the reader first. */
  data object Locked : Prepared

  /** The hub could not be reached and the phone holds no copy of that version. */
  data object Unavailable : Prepared
}

/**
 * Gets the bytes of the one version a Share or Save names, from the hub's raw route or the copy the phone kept, and
 * decrypts a protected one on the phone. The system screens come after this and are not here.
 */
class ArtifactHandoff(
  private val repo: HubRepository,
  /** The project password the phone remembers, released by the fingerprint, or null. */
  private val remembered: suspend (project: String) -> String?,
  private val decrypt: suspend (SealedArtifact, String) -> String?,
) {
  /** [plain] is the text the reader already holds for a protected artifact it has opened, so nothing is asked again. */
  suspend fun prepare(target: ExportTarget, plain: String? = null): Prepared {
    if (plain != null) return Prepared.Ready(ArtifactExport.file(target, plain))
    val raw = repo.desk.raw(target) ?: return Prepared.Unavailable
    val text =
      if (target.protected) {
        val sealed = raw.sealed ?: return Prepared.Unavailable
        val password = remembered(target.project) ?: return Prepared.Locked
        // Key stretching takes long enough to freeze the screen on the main thread.
        withContext(Dispatchers.Default) { try { decrypt(sealed, password) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } } ?: return Prepared.Locked
      } else {
        raw.text ?: return Prepared.Unavailable
      }
    return Prepared.Ready(ArtifactExport.file(target, text))
  }
}
