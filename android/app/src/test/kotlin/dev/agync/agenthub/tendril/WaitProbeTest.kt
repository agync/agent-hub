package dev.agync.agenthub.tendril

import dev.tendril.TendrilRefusedException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The confirmation wait reads what the hub's Tendril host says to a phone it has not admitted. */
class WaitProbeTest {
  /** A session that ends the way a refused one does: the close event, or a failing send, or both. */
  private class RefusedPipe(private val event: String?, private val sendFails: TendrilRefusedException? = null) : TendrilPipe {
    override fun send(bytes: ByteArray) { sendFails?.let { throw it } }

    override fun poll(timeoutMillis: Long): String = event ?: run { Thread.sleep(minOf(timeoutMillis, 20)); """{"status":"would_block"}""" }

    override fun close() = Unit
  }

  private var probe: WaitProbe? = null

  @After fun stop() { probe?.close() }

  private fun standings(times: Int = 3, pipe: () -> TendrilPipe): List<Standing> {
    val p = WaitProbe(pipe).also { probe = it }
    return List(times) { p.standing() }
  }

  private fun refused(reason: String, code: Int) = TendrilRefusedException(reason, code, "refused by peer ($reason)")

  private fun closed(code: Int, refusal: String? = null) =
    if (refusal == null) """{"event":"closed","code":$code,"reason":"x"}""" else """{"event":"closed","code":$code,"reason":"x","refusal":"$refusal"}"""

  @Test fun `a 4001 close with no refusal during the wait keeps waiting`() {
    val s = standings { RefusedPipe(closed(4001)) }
    assertTrue("no refusal came, so the phone is still waiting: $s", s.all { it == Standing.Pending })
  }

  @Test fun `a close that is neither pending nor revoked keeps waiting`() {
    assertTrue(standings { RefusedPipe(closed(1000)) }.all { it == Standing.Pending })
    assertTrue(standings { RefusedPipe(closed(4400, "other")) }.all { it == Standing.Pending })
  }

  @Test fun `a session that cannot open keeps waiting`() {
    assertTrue(standings { throw java.io.IOException("no route") }.all { it == Standing.Pending })
    assertTrue(standings { throw IllegalStateException("handshake dropped") }.all { it == Standing.Pending })
  }

  @Test fun `a failed cold dial during the wait is attempted only once per poll`() {
    var attempts = 0
    val s = standings(times = 2) {
      attempts++
      throw java.io.IOException("no route")
    }
    assertTrue(s.all { it == Standing.Pending })
    assertEquals(2, attempts)
  }

  @Test fun `a pending refusal is a wait, not an unpairing`() {
    assertTrue(standings { RefusedPipe(closed(4004, "pending")) }.all { it == Standing.Pending })
    assertTrue(standings { RefusedPipe(null, refused("pending", 4004)) }.all { it == Standing.Pending })
  }

  @Test fun `a revoked refusal ends the wait as refused`() {
    assertEquals(Standing.Refused, standings(1) { RefusedPipe(closed(4001, "revoked")) }.single())
    assertEquals(Standing.Refused, standings(1) { RefusedPipe(null, refused("revoked", 4001)) }.single())
  }

  @Test fun `once refused the wait stays refused, though the host sends one refusal and drops the rest`() {
    var opened = 0
    val s = standings(5) {
      if (opened++ == 0) RefusedPipe(null, refused("revoked", 4001)) else RefusedPipe("""{"status":"eof"}""")
    }
    assertEquals(List(5) { Standing.Refused }, s)
  }

  @Test fun `a Wire v2 hub that refuses the handshake as pending keeps the wait going`() {
    val s = standings { throw refused("pending", 4004) }
    assertTrue("a pending refusal at the handshake is a wait: $s", s.all { it == Standing.Pending })
  }

  @Test fun `a Wire v2 hub that refuses the handshake as revoked ends the wait as refused`() {
    assertEquals(Standing.Refused, standings(1) { throw refused("revoked", 4001) }.single())
  }

  @Test fun `a refusal of another kind at the handshake keeps the wait going`() {
    assertTrue(standings { throw TendrilRefusedException("other", 4400, "refused by peer (other)") }.all { it == Standing.Pending })
  }

  @Test fun `once a Wire v2 hub has refused, the wait stays refused over later sessions that cannot open`() {
    var opened = 0
    val s = standings(4) { if (opened++ == 0) throw refused("revoked", 4001) else throw IllegalStateException("handshake dropped") }
    assertEquals(List(4) { Standing.Refused }, s)
  }
}
