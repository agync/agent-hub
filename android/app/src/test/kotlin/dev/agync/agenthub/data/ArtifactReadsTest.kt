package dev.agync.agenthub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtifactReadsTest {
  @Test fun `nothing is read until it is marked`() {
    val r = ArtifactReads(MemoryStore(), "hub-1")
    assertNull(r.lastRead("a1"))
    assertEquals(emptyMap<String, Int>(), r.state.value)
  }

  @Test fun `marking a version read is kept per phone and survives a restart`() {
    val store = MemoryStore()
    ArtifactReads(store, "hub-1").markRead("a1", 3)
    assertEquals(3, ArtifactReads(store, "hub-1").lastRead("a1"))
  }

  @Test fun `an older mark does not move the last read version back`() {
    val r = ArtifactReads(MemoryStore(), "hub-1")
    r.markRead("a1", 3)
    r.markRead("a1", 2)
    assertEquals(3, r.lastRead("a1"))
  }

  @Test fun `two hubs keep their own`() {
    val store = MemoryStore()
    ArtifactReads(store, "hub-1").markRead("a1", 3)
    assertNull(ArtifactReads(store, "hub-2").lastRead("a1"))
  }

  @Test fun `an artifact is changed only when a version newer than the one read exists`() {
    val r = ArtifactReads(MemoryStore(), "hub-1")
    r.markRead("a1", 2)
    assertEquals(true, r.changed("a1", 3))
    assertEquals(false, r.changed("a1", 2))
    assertEquals(false, r.changed("never-read", 5))
  }

  @Test fun `a damaged store reads as nothing read`() {
    val store = MemoryStore().also { it.put("artread.hub-1", "{not json") }
    assertNull(ArtifactReads(store, "hub-1").lastRead("a1"))
  }
}
