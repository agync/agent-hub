package dev.agync.agenthub.tendril

import dev.tendril.TendrilRefusedException
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipeSocketTest {
  private class FakePipe : TendrilPipe {
    @Volatile var closed = false
    override fun send(bytes: ByteArray) = Unit
    override fun poll(timeoutMillis: Long): String { Thread.sleep(20); return """{"status":"would_block"}""" }
    override fun close() { closed = true }
  }

  private val watch = object : SessionWatch { override fun ended(reason: EndReason, sawData: Boolean) = Unit }

  @Test fun `a socket closed while its session is still opening closes the session that arrives`() {
    val opening = CountDownLatch(1)
    val release = CountDownLatch(1)
    val pipe = FakePipe()
    val socket = PipeSocket({ opening.countDown(); release.await(5, TimeUnit.SECONDS); pipe }, watch)
    var failure: Throwable? = null
    val connecting = Thread { try { socket.connect(InetSocketAddress.createUnresolved("hub", 80)) } catch (e: Throwable) { failure = e } }
    connecting.start()
    assertTrue(opening.await(5, TimeUnit.SECONDS))
    socket.close()
    release.countDown()
    connecting.join(5_000)
    assertTrue("connect ended with $failure", failure is IOException)
    assertTrue("the session that opened after the cancel was left open", pipe.closed)
  }

  @Test fun `a socket that is not closed keeps its session`() {
    val pipe = FakePipe()
    val socket = PipeSocket({ pipe }, watch)
    socket.connect(InetSocketAddress.createUnresolved("hub", 80))
    assertEquals(false, pipe.closed)
    socket.close()
    assertTrue(pipe.closed)
  }

  private fun reasonOf(pipe: TendrilPipe): EndReason {
    val ended = java.util.concurrent.LinkedBlockingQueue<EndReason>()
    val socket = PipeSocket({ pipe }, object : SessionWatch { override fun ended(reason: EndReason, sawData: Boolean) { ended.put(reason) } })
    socket.connect(InetSocketAddress.createUnresolved("hub", 80))
    try { return ended.poll(5, TimeUnit.SECONDS) ?: error("the session was never reported") } finally { socket.close() }
  }

  private fun closing(event: String) = object : TendrilPipe {
    override fun send(bytes: ByteArray) = Unit
    override fun poll(timeoutMillis: Long) = event
    override fun close() = Unit
  }

  @Test fun `a close is told apart by the refusal it carries`() {
    assertEquals(EndReason.RefusedRevoked, reasonOf(closing("""{"event":"closed","code":4001,"refusal":"revoked"}""")))
    assertEquals(EndReason.RefusedPending, reasonOf(closing("""{"event":"closed","code":4004,"refusal":"pending"}""")))
    assertEquals(EndReason.Revoked, reasonOf(closing("""{"event":"closed","code":4001,"reason":"unpaired"}""")))
    assertEquals(EndReason.Revoked, reasonOf(closing("""{"event":"closed","code":4001,"refusal":null}""")))
    assertEquals(EndReason.Closed, reasonOf(closing("""{"event":"closed","code":4004,"reason":"x"}""")))
    assertEquals(EndReason.Closed, reasonOf(closing("""{"event":"closed","code":1000}""")))
    assertEquals(EndReason.Closed, reasonOf(closing("""{"event":"closed","code":4400,"refusal":"other"}""")))
  }

  @Test fun `a refusal that fails the send is reported once, though the close event follows`() {
    val reported = java.util.concurrent.LinkedBlockingQueue<EndReason>()
    val sendFailed = CountDownLatch(1)
    val pipe = object : TendrilPipe {
      override fun send(bytes: ByteArray) { sendFailed.countDown(); throw TendrilRefusedException("revoked", 4001, "refused by peer (revoked)") }
      override fun poll(timeoutMillis: Long): String =
        if (sendFailed.await(timeoutMillis, TimeUnit.MILLISECONDS)) """{"event":"closed","code":4001,"refusal":"revoked"}""" else """{"status":"would_block"}"""
      override fun close() = Unit
    }
    val socket = PipeSocket({ pipe }, object : SessionWatch { override fun ended(reason: EndReason, sawData: Boolean) { reported.put(reason) } })
    socket.connect(InetSocketAddress.createUnresolved("hub", 80))
    assertTrue(runCatching { socket.getOutputStream().write(byteArrayOf(1)) }.exceptionOrNull() is IOException)
    // The input ends only after the reader thread has seen the close event and reported or skipped it.
    assertEquals(-1, socket.getInputStream().read())
    socket.close()
    assertEquals(listOf(EndReason.RefusedRevoked), reported.toList())
  }

  @Test fun `a session refused at the handshake is reported as the refusal it was`() {
    for ((reason, expected) in listOf("pending" to EndReason.RefusedPending, "revoked" to EndReason.RefusedRevoked)) {
      val seen = java.util.concurrent.LinkedBlockingQueue<EndReason>()
      val watch = object : SessionWatch { override fun ended(reason: EndReason, sawData: Boolean) { seen.put(reason) } }
      val socket = PipeSocket({ throw TendrilRefusedException(reason, 4001, "refused by peer ($reason)") }, watch)
      try { socket.connect(InetSocketAddress.createUnresolved("hub", 80)) } catch (_: IOException) {}
      assertEquals(reason, expected, seen.poll(5, TimeUnit.SECONDS))
    }
  }

  @Test fun `a session that fails to open for another reason reports nothing`() {
    val seen = java.util.concurrent.LinkedBlockingQueue<EndReason>()
    val watch = object : SessionWatch { override fun ended(reason: EndReason, sawData: Boolean) { seen.put(reason) } }
    for (e in listOf(TendrilRefusedException("other", 0, "refused"), IllegalStateException("tendril ffi error (-6): transport stream closed"))) {
      val socket = PipeSocket({ throw e }, watch)
      try { socket.connect(InetSocketAddress.createUnresolved("hub", 80)) } catch (_: IOException) {}
    }
    assertEquals(null, seen.poll(300, TimeUnit.MILLISECONDS))
  }
}
