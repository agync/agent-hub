package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.ArtifactChanges
import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.Selection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opening, sharing, comparing and commenting on artifacts against the seeded hub, with the hub going away in the middle. */
class ArtifactDeskTest {
  private fun rig() = Fixtures.rig().also { runBlocking { it.repo.refresh() } }

  private val r = rig()
  private val desk get() = r.repo.desk

  private fun handoff(remembered: String? = null) =
    ArtifactHandoff(r.repo, { remembered }, { sealed, pw -> runCatching { dev.agync.agenthub.crypto.ArtifactCrypto.decrypt(pw, sealed.envelope, sealed.ciphertext) }.getOrNull() })

  private fun target(id: String, shown: Int? = null) = ArtifactExport.target(runBlocking { r.seeded.artifacts() }.first { it.id == id }, shown)

  @Test fun `a markdown artifact is shared as its source at the version the sheet names`() = runBlocking {
    val t = target("ar1", shown = 3)
    val ready = handoff().prepare(t) as Prepared.Ready
    assertEquals("migration-plan-v3.md", ready.file.name)
    assertEquals("text/markdown", ready.file.mime)
    assertEquals("migration-plan.md, version 3", ready.file.previewTitle)
    assertTrue(ready.file.text.startsWith("# Migration plan: invoice totals"))
    assertTrue(ready.file.text.contains("batches of 2,000"))
    assertFalse("v3 has no schedule", ready.file.text.contains("## Schedule"))
  }

  @Test fun `the latest version is what a list row shares`() = runBlocking {
    val ready = handoff().prepare(target("ar1")) as Prepared.Ready
    assertEquals("migration-plan-v4.md", ready.file.name)
    assertTrue(ready.file.text.contains("## Schedule"))
  }

  @Test fun `a protected artifact with no remembered password stays locked and nothing leaves`() = runBlocking {
    assertEquals(Prepared.Locked, handoff(remembered = null).prepare(target("ar4")))
  }

  @Test fun `key stretching runs off the thread that asked, so a share never freezes the screen`() = runBlocking {
    var ranOn = ""
    val h = ArtifactHandoff(r.repo, { SeededHub.PROTECTED_PASSWORD }, { sealed, pw -> ranOn = Thread.currentThread().name; dev.agync.agenthub.crypto.ArtifactCrypto.decrypt(pw, sealed.envelope, sealed.ciphertext) })
    h.prepare(target("ar4"))
    assertTrue("ran on $ranOn", ranOn.startsWith("DefaultDispatcher"))
  }

  @Test fun `an envelope the phone cannot read is locked, not a crash`() = runBlocking {
    val h = ArtifactHandoff(r.repo, { "pw" }, { _, _ -> throw dev.agync.agenthub.crypto.UnsupportedEnvelope() })
    assertEquals(Prepared.Locked, h.prepare(target("ar4")))
  }

  @Test fun `a wrong remembered password also stays locked`() = runBlocking {
    assertEquals(Prepared.Locked, handoff(remembered = "not it").prepare(target("ar4")))
  }

  @Test fun `with the project password a protected artifact is decrypted on the phone before it is shared`() = runBlocking {
    val ready = handoff(remembered = SeededHub.PROTECTED_PASSWORD).prepare(target("ar4")) as Prepared.Ready
    assertEquals("q3-roadmap-v2.html", ready.file.name)
    assertFalse("the ciphertext was not shared", ready.file.text.contains(SeededHub.PROTECTED_CIPHERTEXT))
    assertTrue(ready.file.text.isNotBlank())
  }

  @Test fun `text the reader already holds for a protected artifact is used without asking for a password`() = runBlocking {
    val ready = handoff(remembered = null).prepare(target("ar4"), plain = "<p>already open</p>") as Prepared.Ready
    assertEquals("<p>already open</p>", ready.file.text)
  }

  @Test fun `with the hub gone and no copy, there is nothing to share`() = runBlocking {
    val t = target("ar1")
    r.seeded.reachable = false
    assertEquals(Prepared.Unavailable, handoff().prepare(t))
  }

  @Test fun `opening an artifact keeps a copy, and with the hub gone the copy opens marked offline`() = runBlocking {
    val online = desk.open("ar1", 3)
    assertFalse(online.offline)
    r.seeded.reachable = false
    val offline = desk.open("ar1", null)
    assertTrue(offline.offline)
    assertEquals(3, offline.shownVersion)
    assertEquals(online.source, offline.source)
    assertTrue(offline.html.contains("<h2>"))
  }

  @Test fun `an offline copy is shared and saved as the version it is`() = runBlocking {
    desk.open("ar1", 3)
    val t = target("ar1", shown = 3).copy(fromCache = true)
    val older = target("ar1", shown = 2)
    r.seeded.reachable = false
    val ready = handoff().prepare(t) as Prepared.Ready
    assertEquals("migration-plan-v3.md", ready.file.name)
    assertEquals("Version 3, the copy on this phone", ArtifactExport.saveLine(t))
    assertEquals(Prepared.Unavailable, handoff().prepare(older))
  }

  @Test fun `with the hub gone and no copy, opening says the hub could not be reached`() {
    r.seeded.reachable = false
    org.junit.Assert.assertThrows(HubException.Unreachable::class.java) { runBlocking { desk.open("ar1", null) } }
  }

  @Test fun `a protected artifact is kept sealed, never as plain text`() = runBlocking {
    val files = MemoryArtifactCopies()
    val own = Fixtures.Rig().let { HubRepository(Fixtures.hub, it.seeded, it.store, it.clock, copies = files) }
    own.refresh()
    own.desk.open("ar4", null)
    val copy = files.load(Fixtures.hub.id, "ar4")!!
    assertNull(copy.text)
    assertNotNull(copy.sealed)
  }

  @Test fun `what changed is the section by section difference between the version read and the one shown`() = runBlocking {
    val view = desk.open("ar1", 4)
    val res = desk.changes(view, from = 3) as ArtifactChanges.Result.Changed
    assertEquals(listOf("Rollback", "Schedule", "Open questions"), res.sections.map { it.heading })
    assertEquals("new section", res.sections[1].summary)
    assertEquals("section removed", res.sections[2].summary)
  }

  @Test fun `nothing is compared when no version was read, or the one shown is the one read`() = runBlocking {
    val view = desk.open("ar1", 4)
    assertNull(desk.changes(view, from = 4))
    assertNull(desk.changes(desk.open("ar4", null), from = 1))
  }

  @Test fun `a comment on a selection is sent anchored to the version shown`() = runBlocking {
    val res = desk.comment("ar1", "  Why 200 ms?  ", Selection("batches of 2,000", "line items in ", " , with"), 3, "key-1") as CommentResult.Posted
    assertEquals("Why 200 ms?", res.comment.text)
    assertEquals(listOf("ar1", "Why 200 ms?", "batches of 2,000", "3", "key-1"), r.seeded.posted.single())
    assertTrue(desk.open("ar1", 3).comments.any { it.text == "Why 200 ms?" })
  }

  @Test fun `a comment with no selection is on the whole artifact`() = runBlocking {
    desk.comment("ar1", "Looks right.", null, 3, "key-2")
    assertEquals(listOf("ar1", "Looks right.", null, null, "key-2"), r.seeded.posted.single())
  }

  @Test fun `an empty comment is not sent`() = runBlocking {
    assertTrue(desk.comment("ar1", "   ", null, 3, "k") is CommentResult.Refused)
    assertTrue(r.seeded.posted.isEmpty())
  }

  @Test fun `a hub that cannot be reached sends nothing and queues nothing`() = runBlocking {
    r.seeded.reachable = false
    assertEquals(CommentResult.Offline, desk.comment("ar1", "hello", null, 3, "k"))
    assertTrue(r.repo.state.value.outbox.isEmpty())
  }

  @Test fun `a hub that does not take comments from a phone says so`() = runBlocking {
    r.seeded.refuseComments = true
    assertTrue(desk.comment("ar1", "hello", null, 3, "k") is CommentResult.Refused)
  }

  @Test fun `the versions are read oldest first`() = runBlocking {
    val v = desk.versions("ar1")!!
    assertEquals(listOf(1, 2, 3, 4), v.map { it.version })
    assertEquals("schedule added", v.last().label)
  }

  @Test fun `kind comes through the list`() = runBlocking {
    val all = r.seeded.artifacts()
    assertEquals(ArtifactKind.Markdown, all.first { it.id == "ar1" }.kind)
    assertEquals(ArtifactKind.Html, all.first { it.id == "ar2" }.kind)
  }
}
