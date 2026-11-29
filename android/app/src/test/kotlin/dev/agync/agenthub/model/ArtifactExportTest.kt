package dev.agync.agenthub.model

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactExportTest {
  private fun summary(title: String = "Offline answers on the phone", version: Int = 3, kind: ArtifactKind = ArtifactKind.Markdown, protected: Boolean = false) =
    ArtifactSummary("ar1", title, "android-app", "codex", version, 4_000, Instant.parse("2026-11-24T08:10:00Z"), protected = protected, kind = kind)

  @Test fun `the file name is the title in lower case with hyphens, then v and the version`() {
    assertEquals("offline-answers-on-the-phone-v3.md", ArtifactExport.fileName("Offline answers on the phone", 3, ArtifactKind.Markdown))
    assertEquals("billing-svc-2-14-release-notes-v2.html", ArtifactExport.fileName("billing-svc 2.14 release notes", 2, ArtifactKind.Html))
  }

  @Test fun `a title that already ends in the extension does not carry it twice`() {
    assertEquals("migration-plan-v4.md", ArtifactExport.fileName("migration-plan.md", 4, ArtifactKind.Markdown))
    assertEquals("q3-roadmap-v2.html", ArtifactExport.fileName("Q3 Roadmap.HTML", 2, ArtifactKind.Html))
  }

  @Test fun `a title with nothing usable still gets a name, and a name cannot carry a path`() {
    assertEquals("artifact-v1.md", ArtifactExport.fileName("  ...  ", 1, ArtifactKind.Markdown))
    assertEquals("etc-passwd-v1.md", ArtifactExport.fileName("../etc/passwd", 1, ArtifactKind.Markdown))
    assertTrue(ArtifactExport.fileName("x".repeat(500), 1, ArtifactKind.Html).length < 100)
  }

  @Test fun `letters outside ASCII are kept`() {
    assertEquals("übersicht-für-märz-v1.md", ArtifactExport.fileName("Übersicht für März", 1, ArtifactKind.Markdown))
  }

  @Test fun `the hub's kind decides the format and the mime type`() {
    assertEquals(ArtifactKind.Markdown, ArtifactKind.of("markdown"))
    assertEquals(ArtifactKind.Html, ArtifactKind.of("html"))
    assertEquals(ArtifactKind.Html, ArtifactKind.of(null))
    assertEquals("text/markdown", ArtifactKind.Markdown.mime)
    assertEquals("text/html", ArtifactKind.Html.mime)
  }

  @Test fun `a list row shares the latest version, the reader the version it shows`() {
    val s = summary(version = 3)
    assertEquals(3, ArtifactExport.target(s).version)
    assertEquals(2, ArtifactExport.target(s, shown = 2).version)
  }

  @Test fun `the sheet and the preview name the version`() {
    val t = ArtifactExport.target(summary(version = 2, kind = ArtifactKind.Html), shown = null)
    assertEquals("HTML file, version 2", ArtifactExport.menuLine(t))
    assertEquals("Markdown file, version 3", ArtifactExport.menuLine(ArtifactExport.target(summary())))
    assertEquals("Offline answers on the phone, version 3", ArtifactExport.previewTitle(t.copy(title = "Offline answers on the phone", version = 3), note = false))
  }

  @Test fun `a copy kept on the phone says it is the phone's copy`() {
    val t = ArtifactExport.target(summary(version = 1)).copy(fromCache = true)
    assertEquals("Version 1, the copy on this phone", ArtifactExport.saveLine(t))
    assertEquals("To Downloads", ArtifactExport.saveLine(ArtifactExport.target(summary())))
  }

  @Test fun `an artifact that is not protected is never warned about`() {
    val t = ArtifactExport.target(summary())
    assertNull(ArtifactExport.warning(t, Handoff.Share))
    assertEquals(ArtifactExport.Gate.Go, ArtifactExport.gate(t, Handoff.Share))
    assertEquals(ArtifactExport.Gate.Go, ArtifactExport.gate(t, Handoff.Save))
  }

  @Test fun `a protected artifact warns on every share and every save, however often it was confirmed before`() {
    val t = ArtifactExport.target(summary(protected = true))
    repeat(3) {
      val share = ArtifactExport.gate(t, Handoff.Share) as ArtifactExport.Gate.Warn
      assertEquals("Share without encryption?", share.warning.title)
      assertEquals("Share as plain text", share.warning.confirm)
      val save = ArtifactExport.gate(t, Handoff.Save) as ArtifactExport.Gate.Warn
      assertEquals("Save without encryption?", save.warning.title)
      assertEquals("Save as plain text", save.warning.confirm)
    }
  }

  @Test fun `the warning says what leaves the phone, in plain words`() {
    val w = ArtifactExport.warning(ArtifactExport.target(summary(protected = true)), Handoff.Share)!!
    assertTrue(w.body.contains("decrypted"))
    assertTrue(w.body.contains("plain text"))
    assertTrue(w.body.contains("Anyone who gets it can read it"))
    assertFalse(w.body.contains("!"))
  }

  @Test fun `a page that loads something from the hub by a path is found, one that loads nothing or only absolute addresses is not`() {
    assertTrue(ArtifactExport.loadsFromHub("""<img src="/api/v1/artifacts/x/raw">"""))
    assertTrue(ArtifactExport.loadsFromHub("""<img src='chart.png'>"""))
    assertTrue(ArtifactExport.loadsFromHub("""<link rel="stylesheet" href="../assets/site.css">"""))
    assertTrue(ArtifactExport.loadsFromHub("""<div style="background:url(img/bg.png)">x</div>"""))
    assertFalse(ArtifactExport.loadsFromHub("""<img src="data:image/png;base64,AAAA"><a href="/elsewhere">x</a>"""))
    assertFalse(ArtifactExport.loadsFromHub("""<img src="https://example.org/a.png"><script src="//cdn.example/x.js"></script>"""))
    assertFalse(ArtifactExport.loadsFromHub("<p>No assets</p>"))
  }

  @Test fun `the preview title carries the note about images only when the page needs the hub`() {
    val html = ArtifactExport.target(summary(kind = ArtifactKind.Html))
    val withPath = ArtifactExport.file(html, """<img src="a.png">""")
    assertEquals("Offline answers on the phone, version 3. Some images may not show outside the hub", withPath.previewTitle)
    val alone = ArtifactExport.file(html, "<p>x</p>")
    assertEquals("Offline answers on the phone, version 3", alone.previewTitle)
    assertEquals("text/html", alone.mime)
    assertEquals("offline-answers-on-the-phone-v3.html", alone.name)
    val md = ArtifactExport.file(ArtifactExport.target(summary()), "![x](a.png)")
    assertEquals("Offline answers on the phone, version 3", md.previewTitle)
    assertNotNull(md.text)
  }
}
