package dev.agync.agenthub.model

data class Heading(val level: Int, val text: String)

enum class Change { Added, Removed }

data class ChangeLine(val kind: Change, val text: String)

/** The changes inside one section. [heading] is null for the text before the first heading. */
data class SectionChange(val heading: String?, val level: Int, val lines: List<ChangeLine>, val isNew: Boolean = false, val removed: Boolean = false) {
  val summary: String
    get() {
      if (isNew) return "new section"
      if (removed) return "section removed"
      val added = lines.count { it.kind == Change.Added }
      val gone = lines.count { it.kind == Change.Removed }
      if (added > 0 && added == gone) return if (added == 1) "1 paragraph changed" else "$added paragraphs changed"
      return listOfNotNull(gone.takeIf { it > 0 }?.let { "$it removed" }, added.takeIf { it > 0 }?.let { "$it added" }).joinToString(", ")
    }
}

/** A paragraph-sized piece of an artifact's text. [level] is above zero for a heading. */
internal data class Block(val text: String, val level: Int = 0)

/**
 * The text of an artifact as the phone reads it: blocks of words, with Markdown by its source and HTML with its tags
 * removed. Nothing here runs a page.
 */
object ArtifactText {
  private val atx = Regex("""^ {0,3}(#{1,6})\s+(.*?)\s*#*\s*$""")
  private val fence = Regex("""^ {0,3}(```|~~~)""")
  private const val BREAK = ''
  private const val HEAD = ''
  private val ws = Regex("""\s+""")

  internal fun blocks(kind: ArtifactKind, source: String): List<Block> = if (kind == ArtifactKind.Markdown) markdown(source) else html(source)

  private fun markdown(source: String): List<Block> {
    val out = ArrayList<Block>()
    val cur = ArrayList<String>()
    var fenced = false
    fun flush() {
      if (cur.isNotEmpty()) out += Block(cur.joinToString(" ").replace(ws, " ").trim())
      cur.clear()
    }
    for (line in source.lines()) {
      if (fence.containsMatchIn(line)) { fenced = !fenced; cur += line; continue }
      if (fenced) { cur += line; continue }
      val h = atx.matchEntire(line)
      when {
        h != null -> { flush(); out += Block(h.groupValues[2].trim(), h.groupValues[1].length) }
        line.isBlank() -> flush()
        else -> cur += line
      }
    }
    flush()
    return out.filter { it.text.isNotEmpty() }
  }

  private val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
  private val dropped = Regex("<(script|style|head|noscript|template)\\b.*?</\\1\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
  private val heading = Regex("<h([1-6])\\b[^>]*>(.*?)</h\\1\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
  private val boundary =
    Regex("</?(?:p|div|li|ul|ol|tr|td|th|table|section|article|header|footer|blockquote|pre|br|hr|figure|figcaption|main|nav|aside|details|summary|dl|dt|dd|h[1-6])\\b[^>]*>", RegexOption.IGNORE_CASE)
  private val tag = Regex("<[^>]*>")
  private val numeric = Regex("&#(x?)([0-9a-fA-F]+);")

  private fun html(source: String): List<Block> {
    var s = comment.replace(source, " ")
    s = dropped.replace(s, " ")
    s = heading.replace(s) { m -> "$BREAK$HEAD${m.groupValues[1]}${m.groupValues[2]}$BREAK" }
    s = boundary.replace(s, BREAK.toString())
    s = tag.replace(s, "")
    s = entities(s)
    return s.split(BREAK).mapNotNull { raw ->
      val t = raw.replace(ws, " ").trim()
      when {
        t.isEmpty() -> null
        t[0] == HEAD && t.length > 2 -> Block(t.substring(2).trim(), t[1] - '0').takeIf { it.text.isNotEmpty() }
        else -> Block(t)
      }
    }
  }

  private fun entities(text: String): String =
    numeric.replace(text) { m ->
      val cp = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
      if (cp == null || cp !in 1..0x10FFFF) "" else String(Character.toChars(cp))
    }.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

  /** The headings to jump to. Only Markdown has them: an HTML artifact keeps its own look and its own navigation. */
  fun headings(kind: ArtifactKind, source: String): List<Heading> =
    if (kind != ArtifactKind.Markdown) emptyList() else markdown(source).filter { it.level > 0 }.map { Heading(it.level, it.text) }

  fun readMinutes(kind: ArtifactKind, source: String): Int {
    val words = blocks(kind, source).sumOf { b -> b.text.split(' ').count { it.isNotEmpty() } }
    return (words + 199) / 200
  }

  /** The first paragraph that is not a heading, a code fence, a table or a tag: the summary when the agent wrote none. */
  fun openingParagraph(kind: ArtifactKind, source: String): String? {
    val b = blocks(kind, source).firstOrNull { it.level == 0 && !it.text.startsWith("```") && !it.text.startsWith("~~~") && !it.text.startsWith("|") && !it.text.startsWith("<") } ?: return null
    if (b.text.length <= 300) return b.text
    return b.text.take(300).substringBeforeLast(' ', b.text.take(300)).trimEnd() + "…"
  }
}

/** What changed between two versions of an artifact, worked out on the phone from their text. */
object ArtifactChanges {
  sealed interface Result {
    data object Same : Result

    /** The words are the same and the markup is not: a change the phone cannot place. */
    data object LayoutOnly : Result

    data class Changed(val sections: List<SectionChange>) : Result
  }

  private class Section(val heading: String?, val level: Int, val key: String, val body: MutableList<String> = ArrayList())

  private fun sections(blocks: List<Block>): List<Section> {
    val out = ArrayList<Section>()
    val seen = HashMap<String, Int>()
    var cur: Section? = null
    for (b in blocks) {
      if (b.level > 0) {
        val n = seen.merge(b.text, 1, Int::plus)!!
        cur = Section(b.text, b.level, "${b.text}#$n").also(out::add)
      } else {
        val s = cur ?: Section(null, 0, "#preamble").also { out.add(it); cur = it }
        s.body += b.text
      }
    }
    return out
  }

  fun between(kind: ArtifactKind, old: String, new: String): Result {
    if (old == new) return Result.Same
    val a = sections(ArtifactText.blocks(kind, old))
    val b = sections(ArtifactText.blocks(kind, new))
    val oldByKey = a.associateBy { it.key }
    val newKeys = b.mapTo(HashSet()) { it.key }
    val changes = ArrayList<SectionChange>()
    for (s in b) {
      val before = oldByKey[s.key]
      if (before == null) {
        if (s.heading != null || s.body.isNotEmpty()) changes += SectionChange(s.heading, s.level, s.body.map { ChangeLine(Change.Added, it) }, isNew = true)
        continue
      }
      val lines = diff(before.body, s.body)
      if (lines.isNotEmpty()) changes += SectionChange(s.heading, s.level, lines)
    }
    for (s in a) if (s.key !in newKeys) changes += SectionChange(s.heading, s.level, s.body.map { ChangeLine(Change.Removed, it) }, removed = true)
    if (changes.isEmpty()) return if (kind == ArtifactKind.Html) Result.LayoutOnly else Result.Same
    return Result.Changed(changes)
  }

  private const val CELL_LIMIT = 4_000_000

  /** Lines removed from [old] and added in [new], in reading order, by the longest common run of paragraphs. */
  private fun diff(old: List<String>, new: List<String>): List<ChangeLine> {
    var head = 0
    while (head < old.size && head < new.size && old[head] == new[head]) head++
    var tail = 0
    while (tail < old.size - head && tail < new.size - head && old[old.size - 1 - tail] == new[new.size - 1 - tail]) tail++
    val x = old.subList(head, old.size - tail)
    val y = new.subList(head, new.size - tail)
    if (x.isEmpty() && y.isEmpty()) return emptyList()
    if (x.size.toLong() * y.size > CELL_LIMIT) return x.map { ChangeLine(Change.Removed, it) } + y.map { ChangeLine(Change.Added, it) }
    val t = Array(x.size + 1) { IntArray(y.size + 1) }
    for (i in x.size - 1 downTo 0) for (j in y.size - 1 downTo 0) t[i][j] = if (x[i] == y[j]) t[i + 1][j + 1] + 1 else maxOf(t[i + 1][j], t[i][j + 1])
    val out = ArrayList<ChangeLine>()
    var i = 0
    var j = 0
    while (i < x.size || j < y.size) {
      when {
        i < x.size && j < y.size && x[i] == y[j] -> { i++; j++ }
        i < x.size && (j == y.size || t[i + 1][j] >= t[i][j + 1]) -> out += ChangeLine(Change.Removed, x[i++])
        else -> out += ChangeLine(Change.Added, y[j++])
      }
    }
    return out
  }
}
