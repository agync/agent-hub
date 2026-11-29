package dev.agync.agenthub.data

import dev.agync.agenthub.crypto.Envelope
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.SealedArtifact
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import kotlinx.serialization.Serializable

/**
 * The last version of an artifact this phone opened, kept so it can be read, shared and saved with the hub out of
 * reach. A protected artifact is kept sealed: the phone never writes its plain text anywhere.
 */
data class ArtifactCopy(
  val id: String,
  val version: Int,
  val title: String,
  val project: String,
  val tool: String,
  val kind: ArtifactKind,
  val description: String,
  val label: String?,
  /** The version's text, or null when it is protected and kept sealed. */
  val text: String?,
  val sealed: SealedArtifact?,
  /** The newest version the hub had when this was kept, and when it was published. */
  val latestVersion: Int,
  val latestAtEpochMilli: Long,
  val bytes: Long,
) {
  val protected: Boolean get() = sealed != null
  val latestAt: Instant get() = Instant.ofEpochMilli(latestAtEpochMilli)
}

interface ArtifactCopies {
  fun save(hubId: String, copy: ArtifactCopy)

  fun load(hubId: String, id: String): ArtifactCopy?

  /** Drops what was kept for a hub that was forgotten or paired again. */
  fun forget(hubId: String)
}

class MemoryArtifactCopies : ArtifactCopies {
  private val map = java.util.concurrent.ConcurrentHashMap<String, ArtifactCopy>()

  override fun save(hubId: String, copy: ArtifactCopy) { map["$hubId/${copy.id}"] = copy }

  override fun load(hubId: String, id: String): ArtifactCopy? = map["$hubId/$id"]

  override fun forget(hubId: String) { map.keys.filter { it.startsWith("$hubId/") }.forEach(map::remove) }
}

@Serializable
private class StoredCopy(
  val id: String, val version: Int, val title: String, val project: String, val tool: String, val kind: String,
  val description: String, val label: String?, val text: String?, val envelope: Envelope?, val ciphertext: String?,
  val latestVersion: Int, val latestAt: Long, val bytes: Long,
)

/** Copies as files under the app's private storage, newest [keep] per hub. */
class FileArtifactCopies(private val dir: File, private val keep: Int = 30) : ArtifactCopies {
  private fun name(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

  private fun hubDir(hubId: String) = File(dir, name(hubId))

  @Synchronized
  override fun save(hubId: String, copy: ArtifactCopy) {
    val d = hubDir(hubId).also { it.mkdirs() }
    val stored = StoredCopy(copy.id, copy.version, copy.title, copy.project, copy.tool, copy.kind.name, copy.description, copy.label, copy.text, copy.sealed?.envelope, copy.sealed?.ciphertext, copy.latestVersion, copy.latestAtEpochMilli, copy.bytes)
    val target = File(d, name(copy.id) + ".json")
    val temp = File(d, target.name + ".tmp")
    temp.writeText(StoreJson.encodeToString(StoredCopy.serializer(), stored))
    if (!temp.renameTo(target)) { target.delete(); temp.renameTo(target) }
    d.listFiles { f -> f.name.endsWith(".json") }?.sortedByDescending { it.lastModified() }?.drop(keep)?.forEach { it.delete() }
  }

  @Synchronized
  override fun load(hubId: String, id: String): ArtifactCopy? =
    runCatching {
      val s = StoreJson.decodeFromString(StoredCopy.serializer(), File(hubDir(hubId), name(id) + ".json").readText())
      ArtifactCopy(
        s.id, s.version, s.title, s.project, s.tool, ArtifactKind.valueOf(s.kind), s.description, s.label, s.text,
        if (s.envelope != null && s.ciphertext != null) SealedArtifact(s.envelope, s.ciphertext) else null, s.latestVersion, s.latestAt, s.bytes,
      )
    }.getOrNull()

  @Synchronized
  override fun forget(hubId: String) { hubDir(hubId).deleteRecursively() }
}
