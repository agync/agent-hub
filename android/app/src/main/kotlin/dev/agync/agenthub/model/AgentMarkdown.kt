package dev.agync.agenthub.model

import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

/** Inline markdown: what sits inside a paragraph, a heading, a list item or a table cell. */
sealed interface MdInline {
  data class Text(val text: String) : MdInline

  data class Strong(val children: List<MdInline>) : MdInline

  data class Emphasis(val children: List<MdInline>) : MdInline

  data class Strike(val children: List<MdInline>) : MdInline

  data class Code(val text: String) : MdInline

  /** [url] is an address the app opens: http or https only. Any other link is kept as its words. */
  data class Link(val url: String, val children: List<MdInline>) : MdInline
}

/** Block markdown, as the screens draw it. Raw HTML is a paragraph of its own text, never markup. */
sealed interface MdBlock {
  data class Paragraph(val inlines: List<MdInline>) : MdBlock

  /** Drawn at body size; [level] is kept for reading order and for TalkBack's heading navigation. */
  data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock

  data class CodeBlock(val text: String) : MdBlock

  data class Quote(val blocks: List<MdBlock>) : MdBlock

  data class Bullets(val items: List<List<MdBlock>>) : MdBlock

  data class Numbered(val start: Int, val items: List<List<MdBlock>>) : MdBlock

  data object Rule : MdBlock

  /** [align] is one per column. A table has at most [AgentMarkdown.MAX_COLUMNS] columns and [AgentMarkdown.MAX_CELLS] cells; [hidden] is how many rows were left out. */
  data class Table(val header: List<List<MdInline>>, val rows: List<List<List<MdInline>>>, val align: List<MdAlign>, val hidden: Int = 0) : MdBlock
}

enum class MdAlign { Start, Center, End }

/**
 * Agent-written text as the web app reads it: CommonMark with tables on, raw HTML shown as text and never run, a
 * single line break read as a space. [parse] feeds the screens; [plain] is the same words with no markup, for a
 * one-line preview, a notification and speech.
 */
object AgentMarkdown {
  private val parser = Parser.builder().extensions(listOf(TablesExtension.create(), StrikethroughExtension.create())).build()

  private val bareUrl = Regex("""https?://[^\s<>]+""")
  private const val TRAILING = ".,;:!?)]}'\""

  /** The most of a body that is read as markdown: what follows is cut, with a note, so one body cannot hold the phone. */
  const val MAX_SOURCE = 64 * 1024

  /** How deep quotes, lists and emphasis nest in the tree. Below it the rest is its words, so no screen recurses on input it was handed. */
  const val MAX_DEPTH = 8

  /** A table wider than this is read as its words; one with more cells than [MAX_CELLS] loses its last rows, with a note. */
  const val MAX_COLUMNS = 16
  const val MAX_CELLS = 4000

  private val spaces = Regex("""\s+""")

  /** Never throws: a body the parser cannot take is shown as the text it is. */
  fun parse(source: String): List<MdBlock> = parse(source, note = true)

  private fun parse(source: String, note: Boolean): List<MdBlock> {
    if (source.isBlank()) return emptyList()
    return try {
      val cut = cutAt(source)
      val out = blocks(parser.parse(source.substring(0, cut)), 0)
      if (note && cut < source.length) out + MdBlock.Paragraph(listOf(MdInline.Text("\u2026 ${source.length - cut} more characters not shown.")))
      else out
    } catch (_: Throwable) {
      listOf(MdBlock.Paragraph(listOf(MdInline.Text(source.substring(0, cutAt(source))))))
    }
  }

  /** Where a long body is cut: at a line end near the limit, never inside a surrogate pair. */
  private fun cutAt(source: String): Int {
    if (source.length <= MAX_SOURCE) return source.length
    val line = source.lastIndexOf('\n', MAX_SOURCE)
    var cut = if (line > MAX_SOURCE / 2) line else MAX_SOURCE
    if (cut > 0 && source[cut - 1].isHighSurrogate()) cut--
    return cut
  }

  /** [source] with the markup taken out and the words kept, on one line. Never throws; blank in, blank out. */
  fun plain(source: String?): String {
    if (source.isNullOrBlank()) return ""
    return try {
      val out = StringBuilder()
      plain(parse(source, note = false), out)
      out.toString().replace(spaces, " ").trim()
    } catch (_: Throwable) {
      source.substring(0, cutAt(source)).replace(spaces, " ").trim()
    }
  }

  /**
   * A one-line summary as words. A summary is plain text on the web, so only the marks an agent is known to put in one
   * are taken out (bold, code and a link's address), and a name like `__init__` or a line starting `# of` is left alone.
   */
  fun title(source: String?): String =
    try {
      titleOf(source.orEmpty().take(MAX_TITLE))
    } catch (_: Throwable) {
      source.orEmpty().take(MAX_TITLE).replace(spaces, " ").trim()
    }

  /** A summary is a line or two. The marks are looked for in no more than this, so one cannot make a pattern run long. */
  private const val MAX_TITLE = 4096

  private fun titleOf(source: String): String =
    source.replace(Regex("""\*\*(\S(?:.*?\S)?)\*\*"""), "$1").replace(Regex("""`([^`\n]+)`"""), "$1")
      .replace(Regex("""\[([^\]\n]+)]\((?:https?://|/)[^)\s]*\)"""), "$1").replace(spaces, " ").trim()

  /** The first sentence of [text] as words, stop kept, with "e.g." and "i.e." not ending it. Null when there is none. */
  fun firstSentence(text: String?): String? = plain(text).split(sentenceEnd).first().takeIf { it.isNotEmpty() }

  /** What [text] says before its first full stop, as words and without the stop: the line that says why a body matters. */
  fun lead(text: String?): String? = plain(text).split(fullStop).first().trim().trimEnd('.').takeIf { it.isNotEmpty() }

  /**
   * What follows [lead] in a body of one paragraph. A body of several blocks, or a stop that falls inside bold, code or a
   * link, gives the whole body back, since cutting there would cut a table, a list or half of a span.
   */
  fun afterLead(body: String): String? {
    val blocks = parse(body)
    if (blocks.firstOrNull() !is MdBlock.Paragraph) return body
    if (blocks.size > 1) {
      // The first paragraph is the lead when it is one sentence: what follows it is the rest.
      val chunk = body.substringBefore("\n\n", "")
      val words = plain(chunk)
      return if (chunk.isNotEmpty() && words.isNotEmpty() && firstSentence(chunk) == words) body.substring(chunk.length).trim().takeIf { it.isNotEmpty() } else body
    }
    val stop = fullStop.find(body) ?: return null
    val head = body.substring(0, stop.range.first)
    val open = listOf("**", "__", "`", "*", "_").any { (head.split(it).size - 1) % 2 == 1 } || head.count { it == '[' } != head.count { it == ']' }
    if (open) return body
    return body.substring(stop.range.last + 1).trim().takeIf { it.isNotEmpty() }
  }

  private val sentenceEnd = Regex("""(?<!\be\.g\.)(?<!\bi\.e\.)(?<=[.!?])\s+""")
  private val fullStop = Regex("""(?<!\be\.g)(?<!\bi\.e)\.\s+""")

  private fun blocks(parent: Node, depth: Int): List<MdBlock> {
    if (depth > MAX_DEPTH) return flat(parent).let { if (it.isEmpty()) emptyList() else listOf(MdBlock.Paragraph(listOf(MdInline.Text(it)))) }
    val out = mutableListOf<MdBlock>()
    var n = parent.firstChild
    while (n != null) {
      block(n, depth)?.let { out += it }
      n = n.next
    }
    return out
  }

  /** The words under [root], read without recursion, for a subtree nested deeper than the tree goes. */
  private fun flat(root: Node): String {
    val out = StringBuilder()
    var n = root.firstChild
    while (n != null) {
      when (n) {
        is org.commonmark.node.Text -> out.append(n.literal)
        is Code -> out.append(n.literal)
        is HtmlInline -> out.append(n.literal)
        is HtmlBlock -> out.append(n.literal).append(' ')
        is FencedCodeBlock -> out.append(n.literal).append(' ')
        is IndentedCodeBlock -> out.append(n.literal).append(' ')
        is SoftLineBreak, is HardLineBreak -> out.append(' ')
        is org.commonmark.node.Block -> out.append(' ')
        else -> Unit
      }
      var next: Node? = n.firstChild
      if (next == null) {
        var up: Node? = n
        while (up != null && up !== root && up.next == null) up = up.parent
        next = if (up == null || up === root) null else up.next
      }
      n = next
    }
    return out.toString().replace(spaces, " ").trim()
  }

  private fun block(n: Node, depth: Int): MdBlock? =
    when (n) {
      is Paragraph -> MdBlock.Paragraph(inlines(n, depth))
      is Heading -> MdBlock.Heading(n.level, inlines(n, depth))
      is FencedCodeBlock -> MdBlock.CodeBlock(n.literal.trimEnd('\n'))
      is IndentedCodeBlock -> MdBlock.CodeBlock(n.literal.trimEnd('\n'))
      is BlockQuote -> MdBlock.Quote(blocks(n, depth + 1))
      is BulletList -> MdBlock.Bullets(items(n, depth + 1))
      is OrderedList -> MdBlock.Numbered(n.markerStartNumber ?: 1, items(n, depth + 1))
      is ThematicBreak -> MdBlock.Rule
      is HtmlBlock -> n.literal.trim().takeIf { it.isNotEmpty() }?.let { MdBlock.Paragraph(listOf(MdInline.Text(it))) }
      is TableBlock -> table(n, depth)
      else -> null
    }

  private fun items(list: Node, depth: Int): List<List<MdBlock>> {
    val out = mutableListOf<List<MdBlock>>()
    var n = list.firstChild
    while (n != null) {
      if (n is ListItem) out += blocks(n, depth)
      n = n.next
    }
    return out
  }

  private fun table(t: TableBlock, depth: Int): MdBlock? {
    val head = generateSequence(t.firstChild) { it.next }.firstOrNull { it is TableHead } ?: return null
    val headRow = head.firstChild as? TableRow ?: return null
    val headCells = generateSequence(headRow.firstChild) { it.next }.filterIsInstance<TableCell>().take(MAX_COLUMNS + 1).toList()
    if (headCells.isEmpty()) return null
    // Too many columns to lay out side by side: the table is its words, a row to a line.
    if (headCells.size > MAX_COLUMNS) return wordsOfTable(t, depth)
    val width = headCells.size
    val header = headCells.map { inlines(it, depth) }
    val align = headCells.map { alignOf(it.alignment) }
    val rows = mutableListOf<List<List<MdInline>>>()
    var hidden = 0
    val room = (MAX_CELLS / width - 1).coerceAtLeast(1)
    for (section in generateSequence(t.firstChild) { it.next }.filterIsInstance<TableBody>()) {
      for (row in generateSequence(section.firstChild) { it.next }.filterIsInstance<TableRow>()) {
        if (rows.size >= room) { hidden++; continue }
        // A short row is padded and a long one cut, so every row has the header's columns.
        val cells = generateSequence(row.firstChild) { it.next }.filterIsInstance<TableCell>().take(width).map { inlines(it, depth) }.toList()
        rows += List(width) { cells.getOrElse(it) { emptyList() } }
      }
    }
    return MdBlock.Table(header, rows, align, hidden)
  }

  /** A table too wide to lay out, as one paragraph of its words: a row to a line, cells separated by commas. */
  private fun wordsOfTable(t: TableBlock, depth: Int): MdBlock? {
    val lines = StringBuilder()
    for (section in generateSequence(t.firstChild) { it.next }) {
      for (row in generateSequence(section.firstChild) { it.next }.filterIsInstance<TableRow>()) {
        val cells = generateSequence(row.firstChild) { it.next }.filterIsInstance<TableCell>().map { textOf(inlines(it, depth)).trim() }.filter { it.isNotEmpty() }
        if (lines.isNotEmpty()) lines.append('\n')
        lines.append(cells.joinToString(", "))
      }
    }
    return lines.toString().takeIf { it.isNotBlank() }?.let { MdBlock.Paragraph(listOf(MdInline.Text(it))) }
  }

  private fun alignOf(a: TableCell.Alignment?): MdAlign =
    when (a) {
      TableCell.Alignment.CENTER -> MdAlign.Center
      TableCell.Alignment.RIGHT -> MdAlign.End
      else -> MdAlign.Start
    }

  private fun inlines(parent: Node, depth: Int): List<MdInline> {
    if (depth > MAX_DEPTH) return flat(parent).let { if (it.isEmpty()) emptyList() else listOf(MdInline.Text(it)) }
    val out = mutableListOf<MdInline>()
    var n = parent.firstChild
    while (n != null) {
      inline(n, out, depth)
      n = n.next
    }
    return merge(out)
  }

  private fun inline(n: Node, out: MutableList<MdInline>, depth: Int) {
    when (n) {
      is org.commonmark.node.Text -> linked(n.literal, out)
      is SoftLineBreak, is HardLineBreak -> out += MdInline.Text(" ")
      is StrongEmphasis -> out += MdInline.Strong(inlines(n, depth + 1))
      is Strikethrough -> out += MdInline.Strike(inlines(n, depth + 1))
      is Emphasis -> out += MdInline.Emphasis(inlines(n, depth + 1))
      is Code -> out += MdInline.Code(n.literal)
      is Link -> {
        val kids = inlinesNoLinks(n, depth + 1)
        val url = n.destination?.trim().orEmpty()
        if (openable(url)) out += MdInline.Link(url, kids) else out += kids
      }
      // An image cannot load here: its alt text stands for it.
      is Image -> out += MdInline.Text(textOf(inlines(n, depth + 1)))
      is HtmlInline -> out += MdInline.Text(n.literal)
      else -> Unit
    }
  }

  /** The words of a link's label, with no link inside it, since a link does not nest. */
  private fun inlinesNoLinks(parent: Node, depth: Int): List<MdInline> = inlines(parent, depth).map(::unlink)

  private fun unlink(i: MdInline): MdInline =
    when (i) {
      is MdInline.Link -> MdInline.Text(textOf(i.children))
      is MdInline.Strong -> MdInline.Strong(i.children.map(::unlink))
      is MdInline.Emphasis -> MdInline.Emphasis(i.children.map(::unlink))
      is MdInline.Strike -> MdInline.Strike(i.children.map(::unlink))
      else -> i
    }

  /** Splits a run of words into text and the web addresses in it, which read as links on the web too. */
  private fun linked(text: String, out: MutableList<MdInline>) {
    var from = 0
    for (m in bareUrl.findAll(text)) {
      var url = m.value
      while (url.isNotEmpty() && url.last() in TRAILING && !(url.last() == ')' && url.count { it == '(' } >= url.count { it == ')' })) url = url.dropLast(1)
      if (!openable(url)) continue
      if (m.range.first > from) out += MdInline.Text(text.substring(from, m.range.first))
      out += MdInline.Link(url, listOf(MdInline.Text(url)))
      from = m.range.first + url.length
    }
    if (from < text.length) out += MdInline.Text(text.substring(from))
  }

  private fun openable(url: String): Boolean = WebAddress.parse(url) != null

  /** Adjacent text runs become one, so the tree reads the way the source does. */
  private fun merge(parts: List<MdInline>): List<MdInline> {
    val out = mutableListOf<MdInline>()
    for (p in parts) {
      val last = out.lastOrNull()
      if (p is MdInline.Text && last is MdInline.Text) out[out.lastIndex] = MdInline.Text(last.text + p.text) else out += p
    }
    return out
  }

  private fun textOf(parts: List<MdInline>): String =
    parts.joinToString("") {
      when (it) {
        is MdInline.Text -> it.text
        is MdInline.Code -> it.text
        is MdInline.Strong -> textOf(it.children)
        is MdInline.Emphasis -> textOf(it.children)
        is MdInline.Strike -> textOf(it.children)
        is MdInline.Link -> textOf(it.children)
      }
    }

  private fun plain(blocks: List<MdBlock>, out: StringBuilder) {
    for (b in blocks) {
      when (b) {
        is MdBlock.Paragraph -> { gap(out); out.append(textOf(b.inlines)) }
        is MdBlock.Heading -> { gap(out); out.append(textOf(b.inlines)) }
        is MdBlock.CodeBlock -> { gap(out); out.append(b.text) }
        is MdBlock.Quote -> plain(b.blocks, out)
        is MdBlock.Bullets -> b.items.forEach { plain(it, out) }
        is MdBlock.Numbered -> b.items.forEachIndexed { i, item -> gap(out); out.append(b.start + i).append(". "); plain(item, out) }
        is MdBlock.Rule -> Unit
        is MdBlock.Table -> {
          gap(out)
          out.append(rowWords(b.header)).append(". ")
          b.rows.forEach { out.append(rowWords(it)).append(". ") }
        }
      }
    }
  }

  /** Between two blocks: a stop, unless the first already ends in one, so a heading or a label never runs into the sentence after it. */
  private fun gap(out: StringBuilder) {
    if (out.isEmpty()) return
    val last = out.trimEnd().lastOrNull() ?: return
    if (last !in ".!?:;,") out.append('.')
    out.append(' ')
  }

  /** One table row as words: its cells, in order, separated by commas, so a table reads a row at a time. */
  private fun rowWords(cells: List<List<MdInline>>): String = cells.map { textOf(it).trim() }.filter { it.isNotEmpty() }.joinToString(", ")
}
