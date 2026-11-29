package dev.agync.agenthub.tendril

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A hub is dialled on the wire it was paired over, and never on the other. */
class HubDialerTest {
  private class Quiet : TendrilPipe {
    override fun send(bytes: ByteArray) = Unit

    override fun poll(timeoutMillis: Long): String = """{"status":"would_block"}"""

    override fun close() = Unit
  }

  private class Dialer(val v1Fails: Exception? = null, val v2Fails: Exception? = null) : HubDialer {
    val calls = mutableListOf<String>()

    override fun v1(hostId: String): TendrilPipe { calls += "v1:$hostId"; v1Fails?.let { throw it }; return Quiet() }

    override fun v2(hostId: String): TendrilPipe { calls += "v2:$hostId"; v2Fails?.let { throw it }; return Quiet() }
  }

  @Test fun `a wire 1 hub is dialled over Wire v1 only`() {
    val d = Dialer()
    d.open("hub-1", 1)
    assertEquals(listOf("v1:hub-1"), d.calls)
  }

  @Test fun `a wire 2 hub is dialled over Wire v2 only`() {
    val d = Dialer()
    d.open("hub-1", 2)
    assertEquals(listOf("v2:hub-1"), d.calls)
  }

  @Test fun `a wire 2 hub that cannot be reached is not tried over Wire v1`() {
    val d = Dialer(v2Fails = IllegalStateException("no route"))
    assertThrows(IllegalStateException::class.java) { d.open("hub-1", 2) }
    assertEquals(listOf("v2:hub-1"), d.calls)
  }

  @Test fun `a hub stored with an unknown wire is dialled over Wire v1`() {
    val d = Dialer()
    d.open("hub-1", 0)
    assertEquals(listOf("v1:hub-1"), d.calls)
  }
}
