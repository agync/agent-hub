package dev.agync.agenthub.model

import java.text.Normalizer

/** What an artifact is written in. Markdown goes out as its `.md` source, HTML as one `.html` file. */
enum class ArtifactKind(val ext: String, val mime: String, val noun: String) {
  Markdown("md", "text/markdown", "Markdown file"),
  Html("html", "text/html", "HTML file");

  companion object {
    fun of(raw: String?): ArtifactKind = if (raw.equals("markdown", ignoreCase = true)) Markdown else Html
  }
}

/** The two ways an artifact leaves the app as a file. */
enum class Handoff { Share, Save }

/** One version of one artifact, named by what the sheet shows, and nothing else. */
data class ExportTarget(
  val id: String,
  val title: String,
  val kind: ArtifactKind,
  val version: Int,
  val project: String,
  val protected: Boolean,
  /** The bytes come from the copy this phone kept, not from the hub. */
  val fromCache: Boolean = false,
)

/** The file that is handed over. [previewTitle] is what the system's share sheet shows above the file. */
data class ExportFile(val name: String, val mime: String, val previewTitle: String, val text: String)

/** A file the person saved with the system save screen. [uri] is the document the picker made. */
data class SavedFile(val name: String, val uri: String, val mime: String)

data class ProtectedWarning(val title: String, val body: String, val confirm: String)

/**
 * Naming, version choice and the protected warning for Share and Save to device. Pure: the bytes and the
 * system screens are somewhere else.
 */
object ArtifactExport {
  private const val SLUG_MAX = 80
  const val IMAGES_NOTE = "Some images may not show outside the hub"

  /** A list row names the latest version; the reader names the one it shows. */
  fun target(summary: ArtifactSummary, shown: Int? = null, fromCache: Boolean = false) =
    ExportTarget(summary.id, summary.name, summary.kind, shown ?: summary.version, summary.project, summary.protected, fromCache)

  /** The title in lower case with hyphens, then `-v` and the version. */
  fun fileName(title: String, version: Int, kind: ArtifactKind): String {
    val base = title.trim().let { if (it.endsWith("." + kind.ext, ignoreCase = true)) it.dropLast(kind.ext.length + 1) else it }
    val slug = StringBuilder()
    var gap = false
    for (ch in Normalizer.normalize(base, Normalizer.Form.NFC).lowercase()) {
      if (ch.isLetterOrDigit()) {
        if (gap && slug.isNotEmpty()) slug.append('-')
        slug.append(ch)
        gap = false
      } else {
        gap = true
      }
    }
    return "${slug.toString().take(SLUG_MAX).trimEnd('-').ifEmpty { "artifact" }}-v$version.${kind.ext}"
  }

  fun previewTitle(t: ExportTarget, note: Boolean): String = "${t.title}, version ${t.version}" + if (note) ". $IMAGES_NOTE" else ""

  /** The line under Share: what you get. */
  fun menuLine(t: ExportTarget): String = "${t.kind.noun}, version ${t.version}"

  /** The line under Save to device. A copy kept on the phone says so. */
  fun saveLine(t: ExportTarget): String = if (t.fromCache) "Version ${t.version}, the copy on this phone" else "To Downloads"

  fun warning(t: ExportTarget, handoff: Handoff): ProtectedWarning? {
    if (!t.protected) return null
    val verb = if (handoff == Handoff.Share) "Share" else "Save"
    val lower = verb.lowercase()
    return ProtectedWarning(
      title = "$verb without encryption?",
      body = "This artifact is protected. On this phone it is decrypted so you can read it.\nThe file you $lower is plain text. Anyone who gets it can read it.",
      confirm = "$verb as plain text",
    )
  }

  sealed interface Gate {
    data object Go : Gate

    data class Warn(val warning: ProtectedWarning) : Gate
  }

  /** Whether to go on or stop at the warning. It holds no memory, so a protected artifact warns every time. */
  fun gate(t: ExportTarget, handoff: Handoff): Gate = warning(t, handoff)?.let { Gate.Warn(it) } ?: Gate.Go

  private val srcAttr = Regex("""\bsrc\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
  private val linkHref = Regex("""<link\b[^>]*\bhref\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
  private val cssUrl = Regex("""url\(\s*["']?([^)"']*)""", RegexOption.IGNORE_CASE)
  private val absolute = Regex("""^\s*(?:[a-z][a-z0-9+.-]*:|//|#|$)""", RegexOption.IGNORE_CASE)

  /** Whether the page loads anything from the hub by a path, which cannot work once the file is alone. */
  fun loadsFromHub(html: String): Boolean = listOf(srcAttr, linkHref, cssUrl).any { re -> re.findAll(html).any { !absolute.containsMatchIn(it.groupValues[1]) } }

  fun file(t: ExportTarget, text: String): ExportFile =
    ExportFile(fileName(t.title, t.version, t.kind), t.kind.mime, previewTitle(t, note = t.kind == ArtifactKind.Html && loadsFromHub(text)), text)
}
