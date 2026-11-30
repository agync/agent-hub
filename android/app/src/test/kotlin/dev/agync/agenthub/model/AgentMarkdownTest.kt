package dev.agync.agenthub.model

import dev.agync.agenthub.data.MARKDOWN_BODY
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMarkdownTest {
  private fun t(s: String) = MdInline.Text(s)

  @Test fun `a paragraph keeps bold, italic and code as inline parts`() {
    val b = AgentMarkdown.parse("**What:** a *very* `rh rollout` step")
    assertEquals(
      listOf(MdBlock.Paragraph(listOf(MdInline.Strong(listOf(t("What:"))), t(" a "), MdInline.Emphasis(listOf(t("very"))), t(" "), MdInline.Code("rh rollout"), t(" step")))),
      b,
    )
  }

  @Test fun `a single line break reads as a space, as it does on the web`() {
    assertEquals(listOf(MdBlock.Paragraph(listOf(t("one two")))), AgentMarkdown.parse("one\ntwo"))
  }

  @Test fun `bullet and numbered lists keep their items and the number the list starts at`() {
    val b = AgentMarkdown.parse("- one\n- two\n\n3. three\n4. four")
    assertEquals(MdBlock.Bullets(listOf(listOf(MdBlock.Paragraph(listOf(t("one")))), listOf(MdBlock.Paragraph(listOf(t("two")))))), b[0])
    assertEquals(MdBlock.Numbered(3, listOf(listOf(MdBlock.Paragraph(listOf(t("three")))), listOf(MdBlock.Paragraph(listOf(t("four")))))), b[1])
  }

  @Test fun `a nested list stays inside its item`() {
    val b = AgentMarkdown.parse("- outer\n  - inner") as List<*>
    val item = (b[0] as MdBlock.Bullets).items.single()
    assertTrue(item[0] is MdBlock.Paragraph)
    assertTrue(item[1] is MdBlock.Bullets)
  }

  @Test fun `headings keep their level and fenced code keeps its lines`() {
    val b = AgentMarkdown.parse("## Plan\n\n```sh\nrh rollout\n  --dry-run\n```")
    assertEquals(MdBlock.Heading(2, listOf(t("Plan"))), b[0])
    assertEquals(MdBlock.CodeBlock("rh rollout\n  --dry-run"), b[1])
  }

  @Test fun `quotes and rules are blocks`() {
    val b = AgentMarkdown.parse("> said so\n\n---\n\nafter")
    assertEquals(MdBlock.Quote(listOf(MdBlock.Paragraph(listOf(t("said so"))))), b[0])
    assertEquals(MdBlock.Rule, b[1])
  }

  @Test fun `a table keeps its header, rows and column alignment`() {
    val b = AgentMarkdown.parse("| Option | Cost |\n|:--|--:|\n| a | 1 |\n| b | 2 |")
    val table = b.single() as MdBlock.Table
    assertEquals(listOf(listOf(t("Option")), listOf(t("Cost"))), table.header)
    assertEquals(listOf(listOf(listOf(t("a")), listOf(t("1"))), listOf(listOf(t("b")), listOf(t("2")))), table.rows)
    assertEquals(listOf(MdAlign.Start, MdAlign.End), table.align)
  }

  @Test fun `a short table row is padded to the header's columns`() {
    val table = AgentMarkdown.parse("| a | b | c |\n|---|---|---|\n| 1 |").single() as MdBlock.Table
    assertEquals(3, table.rows.single().size)
  }

  @Test fun `raw html is text and is never markup`() {
    val b = AgentMarkdown.parse("<script>alert(1)</script>\n\nsee <b>this</b> now")
    assertEquals(MdBlock.Paragraph(listOf(t("<script>alert(1)</script>"))), b[0])
    assertEquals(MdBlock.Paragraph(listOf(t("see <b>this</b> now"))), b[1])
  }

  @Test fun `only an http or https link is a link`() {
    val b = AgentMarkdown.parse("[docs](https://example.com/a) and [bad](javascript:alert(1)) and [file](file:///etc/passwd)")
    val inlines = (b.single() as MdBlock.Paragraph).inlines
    assertEquals(MdInline.Link("https://example.com/a", listOf(t("docs"))), inlines[0])
    assertTrue("the other two are words, not links", inlines.drop(1).none { it is MdInline.Link })
    assertEquals("docs and bad and file", AgentMarkdown.plain("[docs](https://example.com/a) and [bad](javascript:alert(1)) and [file](file:///etc/passwd)"))
  }

  @Test fun `a bare address becomes a link without the stop that ends the sentence`() {
    val p = AgentMarkdown.parse("See https://example.com/pr/212, then reply.").single() as MdBlock.Paragraph
    assertEquals(listOf(t("See "), MdInline.Link("https://example.com/pr/212", listOf(t("https://example.com/pr/212"))), t(", then reply.")), p.inlines)
  }

  @Test fun `an image is its alt text`() {
    assertEquals("a chart", AgentMarkdown.plain("![a chart](https://example.com/c.png)"))
  }

  @Test fun `blank text parses to nothing`() {
    assertTrue(AgentMarkdown.parse("  \n ").isEmpty())
    assertEquals("", AgentMarkdown.plain(null))
  }

  // plain

  @Test fun `plain keeps the words and drops the markup of an agent's body`() {
    val p = AgentMarkdown.plain(MARKDOWN_BODY)
    assertFalse(p, "**" in p || "|" in p || "---" in p || "`" in p)
    assertTrue(p, p.startsWith("What: the operator names the node the stall is already on (e.g. to change cards)."))
    assertTrue(p, "rh rollout" in p && "Trade-off" in p && p.endsWith("Recommend (a)."))
  }

  @Test fun `plain reads a table a row at a time`() {
    assertEquals("Option, Cost. a, 1. b, 2.", AgentMarkdown.plain("| Option | Cost |\n|---|---|\n| a | 1 |\n| b | 2 |"))
  }

  @Test fun `plain leaves ordinary words alone`() {
    for (s in listOf("Cut 1.4 today?", "#1780 stall move, Q10/10: --to equal to the source node", "Rotate snake_case_name now", "Is 2 * 3 ok?", "Ask <agent> first")) {
      assertEquals(s, AgentMarkdown.plain(s))
    }
  }

  @Test fun `a heading or a label does not run into the sentence after it`() {
    assertEquals("Summary. The stall cannot move. Pick a.", AgentMarkdown.plain("**Summary**\n\nThe stall cannot move. Pick a."))
    assertEquals("The stall cannot move. Pick a.", AgentMarkdown.afterLead("**Summary**\n\nThe stall cannot move. Pick a."))
  }

  @Test fun `strikethrough is struck on screen and plain in words`() {
    assertEquals(listOf(MdBlock.Paragraph(listOf(t("was "), MdInline.Strike(listOf(t("a"))), t(" now b")))), AgentMarkdown.parse("was ~~a~~ now b"))
    assertEquals("was a now b", AgentMarkdown.plain("was ~~a~~ now b"))
  }

  @Test fun `a summary is plain text, so only bold, code and link marks come out of it`() {
    assertEquals("Delete __pycache__ dirs?", AgentMarkdown.title("Delete __pycache__ dirs?"))
    assertEquals("> 80% disk on node-a: prune?", AgentMarkdown.title("> 80% disk on node-a: prune?"))
    assertEquals("# of retries doubled", AgentMarkdown.title("# of retries doubled"))
    assertEquals("Is 2*3*4 = 24?", AgentMarkdown.title("Is 2*3*4 = 24?"))
    assertEquals("Use rh rollout or place, see docs", AgentMarkdown.title("Use `rh rollout` or **place**, see [docs](https://example.com/d)"))
  }

  @Test fun `an address in brackets keeps its own closing bracket`() {
    val p = AgentMarkdown.parse("See (https://en.wikipedia.org/wiki/Foo_(bar)) now").single() as MdBlock.Paragraph
    assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", p.inlines.filterIsInstance<MdInline.Link>().single().url)
  }

  @Test fun `plain keeps the number of a numbered item and drops a bullet`() {
    assertEquals("1. Drain. 2. Upgrade", AgentMarkdown.plain("1. Drain\n2. Upgrade"))
    assertEquals("Drain. Upgrade", AgentMarkdown.plain("- Drain\n- Upgrade"))
  }

  // sentences

  @Test fun `the first sentence is not cut at an abbreviation`() {
    assertEquals("What: the operator names the node (e.g. to change cards).", AgentMarkdown.firstSentence("**What:** the operator names the node (e.g. to change cards). Then more."))
    assertEquals("What: the operator names the node (e.g. to change cards)", AgentMarkdown.lead("**What:** the operator names the node (e.g. to change cards). Then more."))
    assertNull(AgentMarkdown.lead("   "))
  }

  @Test fun `what follows the lead is the rest of a one paragraph body`() {
    assertEquals("Second part.", AgentMarkdown.afterLead("First part. Second part."))
    assertNull(AgentMarkdown.afterLead("Only one sentence."))
  }

  @Test fun `a one sentence first paragraph is the lead and the other blocks are the rest`() {
    val rest = MARKDOWN_BODY.substringAfter("\n\n")
    assertEquals(rest, AgentMarkdown.afterLead(MARKDOWN_BODY))
    assertEquals("Second paragraph here.", AgentMarkdown.afterLead("One sentence.\n\nSecond paragraph here."))
  }

  @Test fun `a lead that is more than one sentence, or is cut inside a span, keeps the whole body`() {
    val two = "First. Second.\n\nThird."
    assertEquals(two, AgentMarkdown.afterLead(two))
    assertEquals("**Note. Read** this. Then that.", AgentMarkdown.afterLead("**Note. Read** this. Then that."))
    assertEquals("*Heads up. This is risky.* Proceed?", AgentMarkdown.afterLead("*Heads up. This is risky.* Proceed?"))
    assertEquals(MARKDOWN_BODY.length > 0, AgentMarkdown.afterLead("# Plan\n\nDo it.") != null)
  }

  // where the words are used

  private fun ask(prose: String?, sentence: String = "Cut 1.4 today?", kind: AskKind = AskKind.Question) =
    Ask("a1", kind, "claude", sentence, prose = prose, askedAt = Instant.EPOCH)

  @Test fun `a one line preview has no markup`() {
    val a = ask(MARKDOWN_BODY, sentence = "Use `rh rollout` or **place**?")
    assertEquals("asks: Use rh rollout or place?", AskText.rowTail(a))
    assertEquals("asks: Delete __pycache__ dirs?", AskText.rowTail(ask(null, "Delete __pycache__ dirs?")))
    assertEquals("asks “Use rh rollout or place?”", AskText.ledeTail(a))
    assertEquals("Why you see this: What: the operator names the node the stall is already on (e.g. to change cards).", AskText.why(a))
  }

  @Test fun `the context of a markdown body is what the why line has not quoted, whole blocks only`() {
    assertEquals(MARKDOWN_BODY.substringAfter("\n\n"), AskText.contextAfterWhy(ask(MARKDOWN_BODY)))
  }

  @Test fun `a notification shows words, not markup`() {
    val approval = ask("**Applies** migration `0042` to staging.", "Run the migration", AskKind.Approval)
    assertEquals("Run the migration. Applies migration 0042 to staging.", AskText.notificationBody(approval))
    val replied = ask(null).copy(
      waitingOn = WaitingOn.Human,
      nudge = Nudge("n1", NudgeAsk.Context, null, Instant.EPOCH, reply = NudgeReply(Respond.Context, "**Tonight** means `22:00`.", Instant.EPOCH, "r1")),
    )
    assertEquals("claude: Tonight means 22:00.", AskText.notificationBody(replied))
  }

  @Test fun `speech says words and never a symbol`() {
    val spoken = Readout.spoken("**Recommend (a).** Use `rh rollout` | not _that_.")
    assertFalse(spoken, listOf("*", "`", "|", "_").any { it in spoken })
    assertEquals("Recommend (a). Use rh rollout not that.", spoken)
  }

  @Test fun `walk mode reads a bold lead as its words`() {
    val a = ask("**Recommend (a).** Because it is clear.")
    val p = Readout.phrases(a, ReadMode.Everything, false, ZoneOffset.UTC, Instant.EPOCH).map { it.text }
    assertEquals("Recommend (a).", p[1])
    assertTrue(p.none { "*" in it })
  }

  @Test fun `walk mode sends a table to the screen instead of reading pipes`() {
    assertEquals("it has a table that does not read well aloud", Readout.needsScreen(ask(MARKDOWN_BODY)))
  }

  @Test fun `more context is spoken without markup`() {
    val spoken = Readout.context(ask("Short lead. **Bold** detail with `code`."))
    assertEquals("Bold detail with code.", spoken)
    assertEquals("Option, Behaviour, Trade-off. a, Refuse; point at rh rollout (same cards, new spec) or rh model place --device (other cards), Clear; a move is always between nodes. b, Allow a same-node card move, Both copies compete for one node's memory, so it's really a replace and usually won't fit. Recommend (a).", Readout.context(ask(MARKDOWN_BODY)))
  }

  @Test fun `a nudge held quotes the ask without markup`() {
    assertEquals("Asked claude for more on “Use rh rollout?”", NudgeWords.held("claude", NudgeAsk.Context, "Use `rh rollout`?"))
  }

  // hostile input: an agent body is whatever an agent wrote

  private fun depth(blocks: List<MdBlock>): Int =
    1 + (blocks.maxOfOrNull { b ->
      when (b) {
        is MdBlock.Quote -> depth(b.blocks)
        is MdBlock.Bullets -> b.items.maxOfOrNull { depth(it) } ?: 0
        is MdBlock.Numbered -> b.items.maxOfOrNull { depth(it) } ?: 0
        else -> 0
      }
    } ?: 0)

  private fun inlineDepth(i: List<MdInline>): Int =
    1 + (i.maxOfOrNull { n ->
      when (n) {
        is MdInline.Strong -> inlineDepth(n.children)
        is MdInline.Emphasis -> inlineDepth(n.children)
        is MdInline.Strike -> inlineDepth(n.children)
        is MdInline.Link -> inlineDepth(n.children)
        else -> 0
      }
    } ?: 0)

  /** Runs [body] on a thread with a small stack, so a function that recurses once per level of input fails here, not on a phone. */
  private fun <T> onSmallStack(body: () -> T): T {
    var result: Result<T>? = null
    val t = Thread(null, { result = runCatching(body) }, "small-stack", 512L * 1024)
    t.start()
    t.join(30_000)
    return result!!.getOrThrow()
  }

  private fun assertQuick(limitMs: Long, body: () -> Unit) {
    val took = kotlin.system.measureTimeMillis(body)
    assertTrue("took $took ms", took < limitMs)
  }

  @Test fun `5000 nested quotes parse to a shallow tree and keep their words`() {
    val src = "> ".repeat(5000) + "deep words"
    assertQuick(5_000) {
      val blocks = onSmallStack { AgentMarkdown.parse(src) }
      assertTrue("depth ${depth(blocks)}", depth(blocks) <= AgentMarkdown.MAX_DEPTH + 2)
      assertTrue(blocks.first() is MdBlock.Quote)
      // The parser itself stops nesting at a hundred or so; the rest of the marks are its words.
      assertTrue(onSmallStack { AgentMarkdown.plain(src) }.endsWith("deep words"))
    }
  }

  @Test fun `5000 nested list levels parse to a shallow tree and keep their words`() {
    val src = "- ".repeat(5000) + "deep words"
    assertQuick(5_000) {
      val blocks = onSmallStack { AgentMarkdown.parse(src) }
      assertTrue("depth ${depth(blocks)}", depth(blocks) <= AgentMarkdown.MAX_DEPTH + 2)
      assertTrue(blocks.first() is MdBlock.Bullets)
      // The parser itself stops nesting at a hundred or so; the rest of the marks are its words.
      assertTrue(onSmallStack { AgentMarkdown.plain(src) }.endsWith("deep words"))
    }
  }

  @Test fun `5000 nested emphasis marks parse to a shallow tree and keep their words`() {
    for (src in listOf("**a ".repeat(2500) + "deep" + " b**".repeat(2500), "*".repeat(5000) + "deep" + "*".repeat(5000), "**_".repeat(2000) + "deep" + "_**".repeat(2000))) {
      assertQuick(5_000) {
        val blocks = onSmallStack { AgentMarkdown.parse(src) }
        val inlines = (blocks.first() as MdBlock.Paragraph).inlines
        assertTrue("depth ${inlineDepth(inlines)}", inlineDepth(inlines) <= AgentMarkdown.MAX_DEPTH + 2)
        assertTrue(onSmallStack { AgentMarkdown.plain(src) }.contains("deep"))
      }
    }
  }

  @Test fun `a body of a megabyte is cut with a note and read in bounded time`() {
    val src = "word ".repeat(210_000)
    assertQuick(5_000) {
      val blocks = onSmallStack { AgentMarkdown.parse(src) }
      val note = (blocks.last() as MdBlock.Paragraph).inlines.single() as MdInline.Text
      assertTrue(note.text, note.text.endsWith("more characters not shown."))
      val plain = AgentMarkdown.plain(src)
      assertTrue("plain is ${plain.length} long", plain.length <= AgentMarkdown.MAX_SOURCE)
      assertTrue(plain.startsWith("word word"))
    }
  }

  @Test fun `a megabyte of nesting is cut and read in bounded time`() {
    val src = "> ".repeat(500_000) + "deep"
    assertQuick(10_000) {
      assertTrue(AgentMarkdown.parse(src).isNotEmpty())
      assertTrue(AgentMarkdown.plain(src).isNotEmpty())
    }
  }

  @Test fun `a long summary and a long body in a preview never throw`() {
    val long = "**a** `b` ".repeat(100_000)
    assertQuick(5_000) {
      assertTrue(AgentMarkdown.title(long).length <= 4096)
      assertTrue(AskText.rowTail(ask(long, long)).isNotEmpty())
      assertTrue(AskText.why(ask(long)).isNotEmpty())
    }
  }

  private fun table(columns: Int, rows: Int, width: Int = columns): String =
    "|" + List(columns) { "h$it" }.joinToString("|") + "|\n|" + List(columns) { "---" }.joinToString("|") + "|\n" +
      List(rows) { r -> "|" + List(width) { "c$r" }.joinToString("|") + "|\n" }.joinToString("")

  @Test fun `a table with 15000 or 20000 columns is read as its words, not laid out`() {
    for (n in listOf(15_000, 20_000)) {
      val src = "|" + List(n) { "h" }.joinToString("|") + "|\n|" + List(n) { "-" }.joinToString("|") + "|\n"
      assertQuick(5_000) {
        val blocks = onSmallStack { AgentMarkdown.parse(src) }
        assertTrue(blocks.isNotEmpty())
        assertTrue("n=$n", blocks.none { it is MdBlock.Table })
        assertTrue(onSmallStack { AgentMarkdown.plain(src) }.isNotEmpty())
      }
    }
    val fits = "|" + List(15_000) { "h" }.joinToString("|") + "|\n|" + List(15_000) { "-" }.joinToString("|") + "|\n"
    assertTrue(AgentMarkdown.plain(fits).startsWith("h, h, h"))
  }

  @Test fun `a table of 5000 rows and 50 columns is read as its words, cut at the source limit`() {
    val src = table(50, 5000)
    assertQuick(5_000) {
      val blocks = onSmallStack { AgentMarkdown.parse(src) }
      assertTrue(blocks.none { it is MdBlock.Table })
      assertTrue(onSmallStack { AgentMarkdown.plain(src) }.length <= 2 * AgentMarkdown.MAX_SOURCE)
    }
  }

  @Test fun `a table with few columns and thousands of rows keeps its first rows and says how many are left`() {
    val src = table(16, 600)
    val blocks = onSmallStack { AgentMarkdown.parse(src) }
    val t = blocks.filterIsInstance<MdBlock.Table>().single()
    assertTrue("cells ${(t.rows.size + 1) * t.header.size}", (t.rows.size + 1) * t.header.size <= AgentMarkdown.MAX_CELLS)
    assertEquals(600 - t.rows.size, t.hidden)
    assertTrue(t.hidden > 0)
    assertTrue(t.rows.all { it.size == 16 })
  }

  @Test fun `a table of one column and sixteen thousand rows is bounded`() {
    val src = "|h|\n|-|\n" + "|x|\n".repeat(16_000)
    assertQuick(5_000) {
      val t = onSmallStack { AgentMarkdown.parse(src) }.filterIsInstance<MdBlock.Table>().single()
      assertTrue(t.rows.size + 1 <= AgentMarkdown.MAX_CELLS)
      assertTrue(t.hidden > 0)
    }
  }

  @Test fun `a table inside the limits is kept whole`() {
    val t = AgentMarkdown.parse(table(5, 20)).single() as MdBlock.Table
    assertEquals(20, t.rows.size)
    assertEquals(0, t.hidden)
  }
}
