package dev.agync.agenthub.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.model.AgentMarkdown
import dev.agync.agenthub.model.MdAlign
import dev.agync.agenthub.model.MdBlock
import dev.agync.agenthub.model.MdInline
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.PlexMono

/**
 * Agent-written text, drawn as the web app draws it: paragraphs, bold, italic, code, lists, quotes, rules, links and
 * tables. [style] is the body style the caller already used, so type, colour, line height and the font scale are the
 * caller's; headings stay at that size. Raw HTML is shown as text and is never run.
 */
@Composable
fun MarkdownText(source: String, modifier: Modifier = Modifier, style: TextStyle = Hub.type.body.copy(color = Hub.colors.ink), maxLines: Int = Int.MAX_VALUE) {
  val blocks = remember(source) { AgentMarkdown.parse(source) }
  if (blocks.isEmpty()) return
  val body = if (style.color == Color.Unspecified) style.copy(color = Hub.colors.ink) else style
  val cap = if (maxLines == Int.MAX_VALUE) null else with(LocalDensity.current) { (if (body.lineHeight.isSpecified) body.lineHeight else body.fontSize * 1.4f).toPx() * maxLines }
  Column(modifier.clippedTo(cap, with(LocalDensity.current) { body.fontSize.toPx() * 1.6f }), verticalArrangement = Arrangement.spacedBy(with(LocalDensity.current) { (body.fontSize.value * 0.6f).sp.toDp() })) {
    Blocks(blocks, body)
  }
}

/**
 * Holds the column to [cap] pixels of height when it is taller, fading the last [fade] pixels so a cut reads as a cut.
 * What is cut is still there for TalkBack.
 */
private fun Modifier.clippedTo(cap: Float?, fade: Float): Modifier =
  if (cap == null) this
  else
    this.layout { measurable, constraints ->
      val p = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
      layout(p.width, minOf(p.height, cap.toInt())) { p.place(0, 0) }
    }.graphicsLayer { clip = true; compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
      drawContent()
      if (size.height >= cap.toInt() - 1f) drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height), blendMode = BlendMode.DstIn)
    }

@Composable
private fun Blocks(blocks: List<MdBlock>, style: TextStyle) {
  blocks.forEach { Block(it, style) }
}

@Composable
private fun Block(block: MdBlock, style: TextStyle) {
  val c = Hub.colors
  when (block) {
    is MdBlock.Paragraph -> RichText(block.inlines, style)
    is MdBlock.Heading -> RichText(block.inlines, style.copy(fontWeight = FontWeight.SemiBold), Modifier.semantics { heading() })
    is MdBlock.CodeBlock -> CodeBlock(block.text, style)
    is MdBlock.Quote ->
      Column(
        Modifier.fillMaxWidth().drawBehind { drawLine(c.lineStrong, Offset(1.dp.toPx(), 0f), Offset(1.dp.toPx(), size.height), 2.dp.toPx()) }.padding(start = 14.dp),
        verticalArrangement = Arrangement.spacedBy(with(LocalDensity.current) { (style.fontSize.value * 0.6f).sp.toDp() }),
      ) { Blocks(block.blocks, style.copy(color = c.ink2)) }
    is MdBlock.Bullets -> ListBlock(block.items.map { "•" to it }, style, hideMarker = true)
    is MdBlock.Numbered -> ListBlock(block.items.mapIndexed { i, item -> "${block.start + i}." to item }, style, hideMarker = false)
    is MdBlock.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(c.line))
    is MdBlock.Table -> {
      TableBlock(block, style)
      if (block.hidden > 0) BasicText("\u2026 ${block.hidden} more rows not shown.", style = style.copy(color = c.ink2))
    }
  }
}

@Composable
private fun RichText(inlines: List<MdInline>, style: TextStyle, modifier: Modifier = Modifier) {
  val c = Hub.colors
  val handler = LocalUriHandler.current
  val text = remember(inlines, style, c) { inlineText(inlines, style, c.sunk, c.ink) { url -> runCatching { handler.openUri(url) } } }
  BasicText(text, modifier.fillMaxWidth(), style = style)
}

@Composable
private fun CodeBlock(code: String, body: TextStyle) {
  val c = Hub.colors
  BasicText(
    code,
    style = Hub.type.mono.copy(color = body.color, fontSize = body.fontSize * 0.9f, lineHeight = body.fontSize * 1.4f),
    softWrap = false,
    modifier = Modifier.fillMaxWidth().background(c.sunk, RoundedCornerShape(4.dp)).horizontalScroll(rememberScrollState()).padding(12.dp),
  )
}

@Composable
private fun ListBlock(items: List<Pair<String, List<MdBlock>>>, style: TextStyle, hideMarker: Boolean) {
  Column(verticalArrangement = Arrangement.spacedBy(with(LocalDensity.current) { (style.fontSize.value * 0.3f).sp.toDp() })) {
    items.forEach { (marker, blocks) ->
      // An item of words reads as one stop; one that holds a table or a list keeps their own stops.
      val words = blocks.all { it is MdBlock.Paragraph || it is MdBlock.Heading }
      Row(Modifier.fillMaxWidth().let { if (words) it.semantics(mergeDescendants = true) {} else it }) {
        val mark = Modifier.widthIn(min = 24.dp)
        BasicText(marker, if (hideMarker) mark.clearAndSetSemantics {} else mark, style = style)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(with(LocalDensity.current) { (style.fontSize.value * 0.3f).sp.toDp() })) { Blocks(blocks, style) }
      }
    }
  }
}

/** A table as a grid that scrolls sideways when it is wider than the screen: a header row, then a rule under every row. */
@Composable
private fun TableBlock(table: MdBlock.Table, style: TextStyle) {
  val c = Hub.colors
  val handler = LocalUriHandler.current
  val rows = listOf(table.header) + table.rows
  val columns = table.header.size
  val cap = with(LocalDensity.current) { 240.dp.roundToPx() }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val viewport = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
    Layout(
      modifier = Modifier.horizontalScroll(rememberScrollState()).semantics { collectionInfo = CollectionInfo(rows.size, columns) },
      content = {
        rows.forEachIndexed { r, row ->
          row.forEachIndexed { col, cell ->
            val header = r == 0
            val cellStyle = if (header) style.copy(fontWeight = FontWeight.SemiBold) else style
            val align = table.align.getOrElse(col) { MdAlign.Start }
            val text = remember(cell, cellStyle, c) { inlineText(cell, cellStyle, c.sunk, c.ink) { url -> runCatching { handler.openUri(url) } } }
            BasicText(
              text,
              Modifier.padding(start = if (col == 0) 0.dp else 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                .semantics { collectionItemInfo = CollectionItemInfo(r, 1, col, 1) },
              style = cellStyle.copy(textAlign = when (align) { MdAlign.Start -> TextAlign.Start; MdAlign.Center -> TextAlign.Center; MdAlign.End -> TextAlign.End }),
            )
          }
        }
        rows.indices.forEach { r ->
          Box(Modifier.background(if (r == 0) c.lineStrong else c.line).clearAndSetSemantics {})
        }
      },
    ) { measurables, _ ->
      val cells = measurables.take(rows.size * columns)
      val rules = measurables.drop(rows.size * columns)
      val natural = IntArray(columns) { col -> rows.indices.maxOf { r -> cells[r * columns + col].maxIntrinsicWidth(0).coerceAtMost(cap) } }
      val sum = natural.sum().coerceAtLeast(1)
      val spare = (viewport - sum).coerceAtLeast(0)
      val widths = IntArray(columns) { natural[it] + (spare.toLong() * natural[it] / sum).toInt() }
      val placeables = cells.mapIndexed { i, m -> m.measure(Constraints.fixedWidth(widths[i % columns])) }
      val heights = IntArray(rows.size) { r -> (0 until columns).maxOf { col -> placeables[r * columns + col].height } }
      val width = widths.sum()
      val ruleHeight = 1.dp.roundToPx()
      val rulePlaceables = rules.map { it.measure(Constraints.fixed(width, ruleHeight)) }
      layout(width, heights.sum()) {
        var y = 0
        for (r in rows.indices) {
          var x = 0
          for (col in 0 until columns) {
            placeables[r * columns + col].placeRelative(x, y)
            x += widths[col]
          }
          y += heights[r]
          rulePlaceables[r].placeRelative(0, y - ruleHeight)
        }
      }
    }
  }
}

/**
 * The words of [inlines] with their styling. Code is mono on the sunk tone, a link is underlined and opens through
 * [open], which only ever sees an http or https address.
 */
internal fun inlineText(inlines: List<MdInline>, style: TextStyle, codeBackground: Color, linkColor: Color, open: (String) -> Unit): AnnotatedString =
  buildAnnotatedString { append(inlines, style, codeBackground, linkColor, open) }

private fun AnnotatedString.Builder.append(inlines: List<MdInline>, style: TextStyle, codeBackground: Color, linkColor: Color, open: (String) -> Unit) {
  for (i in inlines) {
    when (i) {
      is MdInline.Text -> append(i.text)
      is MdInline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(i.children, style, codeBackground, linkColor, open) }
      is MdInline.Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(i.children, style, codeBackground, linkColor, open) }
      is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(i.children, style, codeBackground, linkColor, open) }
      is MdInline.Code -> withStyle(SpanStyle(fontFamily = PlexMono, fontSize = style.fontSize * 0.9f, background = codeBackground)) { append(i.text) }
      is MdInline.Link ->
        withLink(LinkAnnotation.Url(i.url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))) { open((it as LinkAnnotation.Url).url) }) {
          append(i.children, style, codeBackground, linkColor, open)
        }
    }
  }
}
