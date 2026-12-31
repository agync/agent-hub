package dev.agync.agenthub.tendril

import dev.agync.agenthub.pairing.PairingException
import dev.tendril.TendrilPairingException
import dev.tendril.TendrilRefusedException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeOps(var hostId: String = "hub-1", var hostConfirmed: Boolean = true) : TendrilOps {
  val calls = mutableListOf<String>()

  private fun result() = """{"host_id":"$hostId","sas":"k7m2 qwxa 4fbn r3td","host_confirmed":$hostConfirmed,"provider":"direct"}"""

  var lastUri: String? = null

  override fun pairUri(uri: String, deviceName: String): String { calls += "pairUri"; lastUri = uri; return result() }

  override fun pairInitiate(endpoint: String, code: String, deviceName: String): String { calls += "pairInitiate"; return result() }

  /** What the Wire v2 calls do instead of answering, when a test wants them to fail. */
  var v2Failure: Exception? = null

  override fun pairV2Uri(uri: String, deviceName: String): String { calls += "pairV2Uri"; lastUri = uri; v2Failure?.let { throw it }; return result() }

  var duringV2Initiate: () -> Unit = {}

  override fun pairV2Initiate(endpoint: String, code: String, deviceName: String): String { calls += "pairV2Initiate"; duringV2Initiate(); v2Failure?.let { throw it }; return result() }

  override fun confirmPeer(peerId: String, sas: String?) { calls += "confirm:$peerId" }

  override fun revokePeer(peerId: String) { calls += "revoke:$peerId" }

  override fun setPeerRoutes(peerId: String, routes: List<String>) { calls += "routes:$peerId:${routes.joinToString()}" }

  var standings: ArrayDeque<Standing> = ArrayDeque()

  var onStanding: () -> Unit = {}

  val askedOver = mutableListOf<Int>()

  override fun standing(hostId: String, wire: Int): Standing { askedOver += wire; onStanding(); return standings.removeFirstOrNull() ?: Standing.Pending }

  override val stateDir: String? = "dir-1"

  override fun adopt() { calls += "adopt" }

  override fun discard() { calls += "discard" }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TendrilPairingTest {
  @Test fun `a typed code never reaches confirmPeer during pair`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    assertTrue(h.needsLocalConfirm)
    assertEquals(listOf("pairV2Initiate"), ops.calls)
  }

  @Test fun `confirming a typed code happens only when asked, and abort revokes the pending peer`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    p.abort(h)
    assertEquals(listOf("pairV2Initiate", "revoke:hub-1", "discard"), ops.calls)
    assertFalse(ops.calls.any { it.startsWith("confirm") })
    p.confirm(h)
    assertTrue(ops.calls.contains("confirm:hub-1"))
    assertTrue(ops.calls.contains("routes:hub-1:hub.example.ts.net"))
    assertEquals("dir-1", h.stateDir)
  }

  @Test fun `a scanned code that pins the host is verified and needs no local confirm`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val offer = p.read("tendril://pair?v=1&host=home-lab&id=hub-1&code=TND-AAAA-BBBB&k=AA&sh=AA")!!
    assertEquals("hub-1", offer.pinnedHostId)
    assertEquals("home-lab", offer.hubName)
    val h = p.pair(offer, "pixel-phone")
    assertFalse(h.needsLocalConfirm)
    assertEquals("LAN", h.via)
    assertEquals(listOf("pairUri"), ops.calls)
  }

  @Test fun `a scanned code with a different host id fails closed and drops the peer`() = runTest {
    val ops = FakeOps(hostId = "someone-else")
    val p = TendrilPairing(ops)
    val offer = p.read("tendril://pair?v=1&host=home-lab&id=hub-1&k=AA&sh=AA")!!
    assertThrows(PairingException.KeyMismatch::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
    assertEquals(listOf("pairUri", "revoke:someone-else", "discard"), ops.calls)
  }

  @Test fun `a scanned pin Tendril did not verify fails closed`() = runTest {
    val ops = FakeOps(hostConfirmed = false)
    val p = TendrilPairing(ops)
    val offer = p.read("tendril://pair?v=1&host=home-lab&id=hub-1&k=AA&sh=AA")!!
    assertThrows(PairingException.KeyMismatch::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
    assertTrue(ops.calls.none { it.startsWith("confirm") })
  }

  @Test fun `a scanned code that names no host pins nothing and asks the person`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val offer = p.read("tendril://pair?v=1&k=AA&sh=AA")!!
    assertNull(offer.pinnedHostId)
    assertTrue(p.pair(offer, "pixel-phone").needsLocalConfirm)
  }

  @Test fun `only tendril pairing URIs are read`() {
    assertNull(TendrilPairing(FakeOps()).read("https://example.org"))
  }

  @Test fun `confirming a pinned scan calls nothing, because the pin already verified the hub`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val h = p.pair(p.read("tendril://pair?v=1&host=home-lab&id=hub-1&k=AA&sh=AA")!!, "pixel-phone")
    p.confirm(h)
    assertEquals(listOf("pairUri"), ops.calls)
  }

  @Test fun `a typed code is always three groups, and a two-group one is not accepted`() {
    val p = TendrilPairing(FakeOps())
    assertTrue(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net") != null)
    assertEquals(null, p.readTyped("TND-4F9K-22XQ", "hub.example.ts.net"))
    assertEquals(null, p.readTyped("TND-4F9K-22XQ-8N3P-9ZZZ", "hub.example.ts.net"))
  }

  /** A clock that reads the test's virtual time, so the wait's deadline and its delays agree. */
  private fun kotlinx.coroutines.test.TestScope.clock() = object : java.time.Clock() {
    override fun getZone() = java.time.ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?) = this
    override fun instant(): java.time.Instant = java.time.Instant.ofEpochMilli(testScheduler.currentTime)
  }

  private fun kotlinx.coroutines.test.TestScope.io() = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)

  @Test fun `the hub is asked every two seconds for five minutes, then every five, until the time is up`() = runTest {
    val ops = FakeOps()
    val asked = mutableListOf<Long>()
    ops.onStanding = { asked += testScheduler.currentTime }
    val p = TendrilPairing(ops, clock(), io = io())
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    assertEquals(dev.agync.agenthub.pairing.Confirmation.TimedOut, p.awaitConfirmation(h))
    val expected = (0L..300_000L step 2_000L) + (305_000L until 900_000L step 5_000L)
    assertEquals(expected, asked)
  }

  @Test fun `the wait ends as soon as the hub confirms`() = runTest {
    val ops = FakeOps()
    ops.standings.addLast(Standing.Pending)
    ops.standings.addLast(Standing.Pending)
    ops.standings.addLast(Standing.Active)
    val checked = mutableListOf<Long>()
    val p = TendrilPairing(ops, clock(), io = io())
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    assertEquals(dev.agync.agenthub.pairing.Confirmation.Confirmed, p.awaitConfirmation(h, null) { checked += it.toEpochMilli() })
    assertEquals(listOf(0L, 2_000L, 4_000L), checked)
  }

  @Test fun `a nudge asks the hub at once, then the schedule carries on from there`() = runTest {
    val ops = FakeOps()
    val asked = mutableListOf<Long>()
    ops.onStanding = { asked += testScheduler.currentTime }
    ops.standings.addLast(Standing.Pending)
    ops.standings.addLast(Standing.Pending)
    ops.standings.addLast(Standing.Active)
    val p = TendrilPairing(ops, clock(), io = io())
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    val nudge = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    val result = async { p.awaitConfirmation(h, nudge) }
    runCurrent()
    advanceTimeBy(500)
    nudge.trySend(Unit)
    runCurrent()
    assertEquals(listOf(0L, 500L), asked)
    assertEquals(dev.agync.agenthub.pairing.Confirmation.Confirmed, result.await())
    assertEquals(listOf(0L, 500L, 2_500L), asked)
  }

  @Test fun `the pairing stays open for fifteen minutes unless told otherwise`() {
    assertEquals(java.time.Duration.ofMinutes(15), TendrilPairing(FakeOps()).confirmWindow)
  }

  @Test fun `a hub that turns the phone away ends the wait as refused, at once`() = runTest {
    val ops = FakeOps()
    ops.standings.addLast(Standing.Pending)
    ops.standings.addLast(Standing.Refused)
    val p = TendrilPairing(ops, clock())
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    assertEquals(dev.agync.agenthub.pairing.Confirmation.Refused, p.awaitConfirmation(h))
  }

  @Test fun `a wait nobody answers times out after the allowed time`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops, clock(), confirmTimeout = java.time.Duration.ofMinutes(2))
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    assertEquals(dev.agync.agenthub.pairing.Confirmation.TimedOut, p.awaitConfirmation(h))
  }

  @Test fun `the scanned string reaches Tendril exactly as it was read`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val scanned = "tendril://pair?v=1&host=home%2Dlab&id=hub-1&k=AA%3D%3D&sh=AA&ep=direct%3A10.0.0.2%3A48732"
    val offer = p.read(scanned)!!
    assertEquals(scanned, offer.raw)
    p.pair(offer, "pixel-phone")
    assertEquals(scanned, ops.lastUri)
    assertNull("a string with stray whitespace is not what the hub showed", p.read(" $scanned\n"))
  }

  private val hint = "iroh%3A%2F%2Fv2%3Frelay%3Dhttps%253A%252F%252Frelay.example%252F"

  private fun uri(vararg hints: String) = "tendril://pair?v=1&host=home-lab&id=hub-1&k=AA&sh=AA&ep=" + hints.joinToString(",")

  @Test fun `a scanned code that carries the v2 hint pairs over Wire v2`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val offer = p.read(uri("direct%3A10.0.0.2%3A48732", hint))!!
    assertTrue(offer.servesV2)
    val h = p.pair(offer, "pixel-phone")
    assertEquals(listOf("pairV2Uri"), ops.calls)
    assertEquals(2, h.wire)
  }

  @Test fun `a scanned code without the v2 hint pairs over Wire v1`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val offer = p.read(uri("direct%3A10.0.0.2%3A48732", "iroh%3A%2F%2F5f2c9e%3Frelay%3Dhttps%253A%252F%252Frelay.example%252F"))!!
    assertFalse(offer.servesV2)
    val h = p.pair(offer, "pixel-phone")
    assertEquals(listOf("pairUri"), ops.calls)
    assertEquals(1, h.wire)
    assertFalse("a code with no endpoints at all is a v1 code", p.read("tendril://pair?v=1&host=home-lab&id=hub-1&k=AA&sh=AA")!!.servesV2)
  }

  @Test fun `only the iroh v2 hint counts, not a node id that happens to start with v2`() {
    val p = TendrilPairing(FakeOps())
    assertFalse(p.read(uri("iroh%3A%2F%2Fv2abc%3Frelay%3Dx"))!!.servesV2)
    assertFalse(p.read(uri("direct%3A10.0.0.2%3A48732%3Fnote%3Diroh%3A%2F%2Fv2"))!!.servesV2)
    assertTrue(p.read(uri("iroh%3A%2F%2Fv2"))!!.servesV2)
  }

  @Test fun `a scanned v2 code that fails is not tried again over Wire v1`() = runTest {
    val ops = FakeOps().also { it.v2Failure = IllegalStateException("connection timed out") }
    val p = TendrilPairing(ops)
    val offer = p.read(uri(hint))!!
    assertThrows(PairingException.Unreachable::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
    assertEquals(listOf("pairV2Uri"), ops.calls)
  }

  @Test fun `a typed code tries Wire v2 first`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
    assertEquals(listOf("pairV2Initiate"), ops.calls)
    assertEquals(2, h.wire)
    assertTrue("a typed code still pins nothing", h.needsLocalConfirm)
  }

  @Test fun `a typed code falls back to Wire v1 when Wire v2 cannot be reached`() = runTest {
    for (reason in listOf(
      "tendril ffi error (-6): transport i/o failed: Connection refused (os error 111)",
      "tendril ffi error (-6): transport stream closed",
      "tendril ffi error (-6): operation timed out: pre-auth v2 pairing handshake timed out",
      "tendril ffi error (-6): transport i/o failed: No route to host (os error 113)",
    )) {
      val ops = FakeOps().also { it.v2Failure = IllegalStateException(reason) }
      val h = TendrilPairing(ops).pair(TendrilPairing(ops).readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
      assertEquals(reason, listOf("pairV2Initiate", "pairInitiate"), ops.calls)
      assertEquals(reason, 1, h.wire)
    }
  }

  @Test fun `a typed code never falls back to Wire v1 after the hub turned the code down`() = runTest {
    for (reason in listOf(
      "tendril ffi error (-6): core protocol error: PAKE pairing authentication failed",
      "tendril ffi error (-6): unauthorized",
      "tendril ffi error (-6): pairing code invalid",
      "tendril ffi error (-6): pairing code expired",
      "tendril ffi error (-6): pairing code burned after maximum failed attempts",
      // Not on the list of transport failures, so not a reason to try again.
      "tendril ffi error (-6): protocol error: invalid tcp endpoint <redacted>: invalid socket address syntax",
      "tendril ffi error (-6): operation timed out: relay dial timed out",
      "tendril ffi error (-6): core protocol error: unexpected message in pairing handshake",
      "tendril ffi error (-6): something a later Tendril says",
      "tendril ffi error (-6): pairing path disallowed: direct",
      "tendril ffi error (-6): protocol violation: unexpected frame",
      "tendril ffi error (-6): noise protocol error: decrypt",
      "tendril ffi error (-6): peer refused the session: not allowed",
      "",
    )) {
      val ops = FakeOps().also { it.v2Failure = IllegalStateException(reason) }
      val p = TendrilPairing(ops)
      val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
      assertThrows(reason, PairingException::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
      assertEquals(reason, listOf("pairV2Initiate"), ops.calls)
    }
  }

  @Test fun `a typed code the hub answered with a code failure is reported as one, not as an unreachable hub`() = runTest {
    for (reason in listOf("tendril ffi error (-6): core protocol error: PAKE pairing authentication failed", "tendril ffi error (-6): unauthorized")) {
      val ops = FakeOps().also { it.v2Failure = IllegalStateException(reason) }
      val p = TendrilPairing(ops)
      val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
      assertThrows(reason, PairingException.CodeFailed::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
    }
  }

  @Test fun `a person who cancels during the Wire v2 try gets no Wire v1 try`() = runTest {
    val ops = FakeOps().also { it.v2Failure = IllegalStateException("tendril ffi error (-6): transport stream closed") }
    val p = TendrilPairing(ops)
    val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
    lateinit var job: kotlinx.coroutines.Job
    ops.duringV2Initiate = { job.cancel() }
    job = launch { p.pair(offer, "pixel-phone") }
    job.join()
    assertTrue(job.isCancelled)
    assertEquals(listOf("pairV2Initiate"), ops.calls)
  }

  @Test fun `a pairing that finishes after the person cancelled leaves no peer and no directory behind`() = runTest {
    val ops = FakeOps()
    val p = TendrilPairing(ops)
    val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
    lateinit var job: kotlinx.coroutines.Job
    ops.duringV2Initiate = { job.cancel() }
    job = launch { p.pair(offer, "pixel-phone") }
    job.join()
    assertTrue(job.isCancelled)
    assertEquals(listOf("pairV2Initiate", "revoke:hub-1", "discard"), ops.calls)
  }

  @Test fun `a typed code the hub refused is never tried over Wire v1`() = runTest {
    for (reason in listOf("pending", "revoked", "other")) {
      val ops = FakeOps().also { it.v2Failure = TendrilRefusedException(reason, 4001, "tendril ffi error (-6): transport stream closed") }
      val p = TendrilPairing(ops)
      val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
      assertThrows(reason, PairingException::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
      assertEquals(reason, listOf("pairV2Initiate"), ops.calls)
    }
  }

  @Test fun `a coded pairing failure is classified by code, not message text, and never falls back to Wire v1`() = runTest {
    for (code in listOf(
      "pairing_auth_failed",
      "pairing_code_invalid",
      "pairing_code_expired",
      "pairing_code_burned",
      "pairing_sas_mismatch",
      "pairing_sas_required",
      "invalid_pairing_uri",
      "incomplete_pin",
    )) {
      val ops = FakeOps().also { it.v2Failure = TendrilPairingException(code, "transport stream closed") }
      val p = TendrilPairing(ops)
      val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
      assertThrows(code, PairingException.CodeFailed::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
      assertEquals(code, listOf("pairV2Initiate"), ops.calls)
    }
    val protocol = FakeOps().also { it.v2Failure = TendrilPairingException("protocol_violation", "invalid tcp endpoint <redacted>") }
    val p = TendrilPairing(protocol)
    val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
    assertThrows(PairingException.Unreachable::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
    assertEquals(listOf("pairV2Initiate"), protocol.calls)
  }

  @Test fun `a coded transport failure falls back to Wire v1 only for the known Wire v2 absences`() = runTest {
    for ((code, reason) in listOf(
      "io" to "tendril ffi error (-6): transport i/o failed: Connection refused (os error 111)",
      "closed" to "tendril ffi error (-6): transport stream closed",
      "timeout" to "tendril ffi error (-6): operation timed out: pre-auth v2 pairing handshake timed out",
    )) {
      val ops = FakeOps().also { it.v2Failure = TendrilPairingException(code, reason) }
      val p = TendrilPairing(ops)
      val h = p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone")
      assertEquals("$code: $reason", listOf("pairV2Initiate", "pairInitiate"), ops.calls)
      assertEquals("$code: $reason", 1, h.wire)
    }
    val relayTimeout = FakeOps().also { it.v2Failure = TendrilPairingException("timeout", "tendril ffi error (-6): operation timed out: relay dial timed out") }
    val p = TendrilPairing(relayTimeout)
    val offer = p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!
    assertThrows(PairingException.Unreachable::class.java) { kotlinx.coroutines.runBlocking { p.pair(offer, "pixel-phone") } }
    assertEquals(listOf("pairV2Initiate"), relayTimeout.calls)
  }

  @Test fun `when both wires cannot be reached the person hears the hub is unreachable`() = runTest {
    val ops = object : TendrilOps by FakeOps() {
      override fun pairV2Initiate(endpoint: String, code: String, deviceName: String): String = throw IllegalStateException("tendril ffi error (-6): operation timed out: pre-auth v2 pairing handshake timed out")

      override fun pairInitiate(endpoint: String, code: String, deviceName: String): String = throw IllegalStateException("tendril ffi error (-6): transport i/o failed: Connection refused (os error 111)")
    }
    val tried = mutableListOf<String>()
    val p = TendrilPairing(object : TendrilOps by ops {
      override fun pairV2Initiate(endpoint: String, code: String, deviceName: String): String { tried += "v2"; return ops.pairV2Initiate(endpoint, code, deviceName) }

      override fun pairInitiate(endpoint: String, code: String, deviceName: String): String { tried += "v1"; return ops.pairInitiate(endpoint, code, deviceName) }
    })
    assertThrows(PairingException.Unreachable::class.java) { kotlinx.coroutines.runBlocking { p.pair(p.readTyped("TND-4F9K-22XQ-8N3P", "hub.example.ts.net")!!, "pixel-phone") } }
    assertEquals(listOf("v2", "v1"), tried)
  }

  @Test fun `the wait asks the hub over the wire the phone paired on`() = runTest {
    for ((wire, offer) in listOf(2 to uri(hint), 1 to uri())) {
      val ops = FakeOps()
      ops.standings.addLast(Standing.Active)
      val p = TendrilPairing(ops, clock(), io = io())
      val h = p.pair(p.read(offer)!!, "pixel-phone")
      assertEquals(wire, h.wire)
      assertEquals(dev.agync.agenthub.pairing.Confirmation.Confirmed, p.awaitConfirmation(h))
      assertEquals(listOf(wire), ops.askedOver)
    }
  }
}
