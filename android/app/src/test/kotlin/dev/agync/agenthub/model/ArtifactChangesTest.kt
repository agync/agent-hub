package dev.agync.agenthub.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactChangesTest {
  private val v2 =
    """
    # Offline answers

    ## 1. Goal

    An answer given without a connection is never lost.

    ## 2. Offline queue

    An answer given offline is held on the phone.

    The queue sends oldest first.

    ## 4. Open questions

    Should the queue have a limit?
    """.trimIndent()

  private val v3 =
    """
    # Offline answers

    ## 1. Goal

    An answer given without a connection is never lost.

    ## 2. Offline queue

    An answer given offline is held on the phone.

    The phone holds at most 50 answers.

    When the hub is back, the queue sends oldest first.

    ## 3. Refusals

    The hub can refuse a late answer.
    """.trimIndent()

  @Test fun `headings of a markdown artifact come in order with their level`() {
    assertEquals(
      listOf(Heading(1, "Offline answers"), Heading(2, "1. Goal"), Heading(2, "2. Offline queue"), Heading(2, "4. Open questions")),
      ArtifactText.headings(ArtifactKind.Markdown, v2),
    )
  }

  @Test fun `a heading inside a code fence is not a heading`() {
    val md = "# Real\n\n```\n# not a heading\n```\n\n## Also real\n"
    assertEquals(listOf("Real", "Also real"), ArtifactText.headings(ArtifactKind.Markdown, md).map { it.text })
  }

  @Test fun `an html artifact has no jump list, since it keeps its own look`() {
    assertEquals(emptyList<Heading>(), ArtifactText.headings(ArtifactKind.Html, "<h1>Title</h1><h2>Part</h2>"))
  }

  @Test fun `markdown changes are grouped by the section they sit in, added and removed`() {
    val c = ArtifactChanges.between(ArtifactKind.Markdown, v2, v3) as ArtifactChanges.Result.Changed
    assertEquals(listOf("2. Offline queue", "3. Refusals", "4. Open questions"), c.sections.map { it.heading })
    val queue = c.sections.first { it.heading == "2. Offline queue" }
    assertEquals(
      listOf(ChangeLine(Change.Removed, "The queue sends oldest first."), ChangeLine(Change.Added, "The phone holds at most 50 answers."), ChangeLine(Change.Added, "When the hub is back, the queue sends oldest first.")),
      queue.lines,
    )
    assertEquals(false, c.sections.first { it.heading == "3. Refusals" }.removed)
    assertTrue(c.sections.first { it.heading == "4. Open questions" }.removed)
  }

  @Test fun `a section says in words how much changed`() {
    val c = ArtifactChanges.between(ArtifactKind.Markdown, v2, v3) as ArtifactChanges.Result.Changed
    assertEquals("1 removed, 2 added", c.sections.first { it.heading == "2. Offline queue" }.summary)
    assertEquals("new section", c.sections.first { it.heading == "3. Refusals" }.summary)
    assertEquals("section removed", c.sections.first { it.heading == "4. Open questions" }.summary)
    val swapped = ArtifactChanges.between(ArtifactKind.Markdown, "# T\n\n## A\n\nOne.\n\nTwo.\n", "# T\n\n## A\n\nOne again.\n\nTwo again.\n") as ArtifactChanges.Result.Changed
    assertEquals("2 paragraphs changed", swapped.sections.single().summary)
  }

  @Test fun `the same text is no change, and reflowed whitespace is not a change`() {
    assertEquals(ArtifactChanges.Result.Same, ArtifactChanges.between(ArtifactKind.Markdown, v2, v2))
    assertEquals(ArtifactChanges.Result.Same, ArtifactChanges.between(ArtifactKind.Markdown, "A  long\nline.", "A long line."))
  }

  @Test fun `an html artifact is compared as its text with the tags removed`() {
    val a = "<html><head><style>p{color:red}</style></head><body><h1>Report</h1><p>All <b>fine</b>.</p><script>x()</script></body></html>"
    val b = "<html><head><style>p{color:blue}</style></head><body><h1>Report</h1><p>All <b>fine</b>.</p><p>One disk &amp; one fan failed.</p></body></html>"
    val c = ArtifactChanges.between(ArtifactKind.Html, a, b) as ArtifactChanges.Result.Changed
    assertEquals(listOf("Report"), c.sections.map { it.heading })
    assertEquals(listOf(ChangeLine(Change.Added, "One disk & one fan failed.")), c.sections.single().lines)
  }

  @Test fun `a change only in markup is reported as a layout change`() {
    val a = "<body><p>Same words</p></body>"
    val b = "<body><div class=\"card\"><p>Same words</p></div></body>"
    assertEquals(ArtifactChanges.Result.LayoutOnly, ArtifactChanges.between(ArtifactKind.Html, a, b))
  }

  @Test fun `text before the first heading is its own section`() {
    val c = ArtifactChanges.between(ArtifactKind.Markdown, "Intro.\n\n# A\n\nx\n", "Intro changed.\n\n# A\n\nx\n") as ArtifactChanges.Result.Changed
    assertNull(c.sections.single().heading)
  }

  @Test fun `reading time rounds up from the word count`() {
    assertEquals(1, ArtifactText.readMinutes(ArtifactKind.Markdown, "one two three"))
    assertEquals(6, ArtifactText.readMinutes(ArtifactKind.Markdown, List(1100) { "word" }.joinToString(" ")))
    assertEquals(0, ArtifactText.readMinutes(ArtifactKind.Markdown, ""))
  }

  @Test fun `the opening paragraph is the first block of text that is not a heading`() {
    assertEquals("An answer given without a connection is never lost.", ArtifactText.openingParagraph(ArtifactKind.Markdown, v2))
    assertEquals("Hello there.", ArtifactText.openingParagraph(ArtifactKind.Html, "<html><body><h1>T</h1><p>Hello <i>there</i>.</p></body></html>"))
    assertNull(ArtifactText.openingParagraph(ArtifactKind.Markdown, "# Only a heading\n"))
    assertFalse(ArtifactText.openingParagraph(ArtifactKind.Markdown, "x ".repeat(2000))!!.length > 400)
  }
}
