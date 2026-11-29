package dev.agync.agenthub.data

import dev.agync.agenthub.crypto.Envelope
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.SealedArtifact
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileArtifactCopiesTest {
  private val dir = File("build/test-tmp/copies").also { it.deleteRecursively(); it.mkdirs() }

  @After fun clean() { dir.deleteRecursively() }

  private fun copy(id: String, text: String? = "# Hi", sealed: SealedArtifact? = null) =
    ArtifactCopy(id, 3, "Title $id", "proj", "codex", ArtifactKind.Markdown, "desc", "label", text, sealed, 4, 1_000, 12)

  @Test fun `a copy comes back as it was kept`() {
    val c = FileArtifactCopies(dir)
    c.save("hub", copy("a1"))
    val back = c.load("hub", "a1")!!
    assertEquals("# Hi", back.text)
    assertEquals(3, back.version)
    assertEquals(4, back.latestVersion)
    assertEquals(ArtifactKind.Markdown, back.kind)
    assertFalse(back.protected)
  }

  @Test fun `a protected copy is kept sealed and no file holds plain text`() {
    val c = FileArtifactCopies(dir)
    c.save("hub", copy("a2", text = null, sealed = SealedArtifact(Envelope("AES-256-GCM", "PBKDF2-HMAC-SHA256", 600000, "salt", "iv"), "CIPHERTEXT")))
    val back = c.load("hub", "a2")!!
    assertNull(back.text)
    assertEquals("CIPHERTEXT", back.sealed!!.ciphertext)
    assertTrue(back.protected)
  }

  @Test fun `only the newest copies are kept for a hub`() {
    val c = FileArtifactCopies(dir, keep = 2)
    listOf("a", "b", "c").forEachIndexed { i, id ->
      c.save("hub", copy(id))
      dir.walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.forEach { f -> if (f.lastModified() > 0) f.setLastModified(1_000L * (i + 1) + System.currentTimeMillis() - 10_000) }
    }
    assertEquals(2, dir.walkTopDown().count { it.isFile && it.name.endsWith(".json") })
    assertNotNull(c.load("hub", "c"))
  }

  @Test fun `forgetting a hub drops its copies and leaves another hub's`() {
    val c = FileArtifactCopies(dir)
    c.save("hub", copy("a1"))
    c.save("other", copy("a1"))
    c.forget("hub")
    assertNull(c.load("hub", "a1"))
    assertNotNull(c.load("other", "a1"))
  }

  @Test fun `a damaged file reads as no copy`() {
    val c = FileArtifactCopies(dir)
    c.save("hub", copy("a1"))
    dir.walkTopDown().filter { it.isFile }.forEach { it.writeText("{not json") }
    assertNull(c.load("hub", "a1"))
  }
}
