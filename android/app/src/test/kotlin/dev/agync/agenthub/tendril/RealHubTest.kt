package dev.agync.agenthub.tendril

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.data.HubException
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.pairing.Confirmation
import dev.agync.agenthub.pairing.Handshake
import dev.tendril.TendrilEndpoint
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The app's transport against the real hub binary, with a real Tendril initiator: pair, confirm,
 * `/devices/me`, `/home`, a decision, and unpair. It runs only when `AGENT_HUB_BIN` names a hub
 * binary and the host build of Tendril's JNI library is on `java.library.path` (`make
 * android/test-hub` arranges both); otherwise it is skipped. The hub runs on a free port with a
 * scratch data directory under the build tree, and is stopped by its own handle.
 */
class RealHubTest {
  private val binary = System.getenv("AGENT_HUB_BIN")?.takeIf { File(it).canExecute() }
  private val json = Json { ignoreUnknownKeys = true }
  private val http = OkHttpClient()
  private val jsonType = "application/json".toMediaType()

  private fun freePort(): Int = ServerSocket(0).use { it.localPort }

  private class Hub(val process: Process, val port: Int, val phonesPort: Int, val data: File) {
    fun admin(client: OkHttpClient, method: String, path: String, body: String? = null, sameOrigin: Boolean = false): Pair<Int, String> {
      val req = Request.Builder().url("http://127.0.0.1:$port$path").header("Authorization", "Bearer token")
        .apply { if (sameOrigin) header("Sec-Fetch-Site", "same-origin") }
        .method(method, if (method == "GET") null else (body ?: "{}").toRequestBody("application/json".toMediaType())).build()
      return client.newCall(req).execute().use { it.code to it.body.string() }
    }
  }

  /** `n0` offers Tendril's public relay, which puts the `iroh://v2` hint in the code and needs the network; the default offers none. */
  private val relay = System.getenv("AGENT_HUB_TEST_RELAY") ?: "off"

  /** Set when `AGENT_HUB_BIN` is a hub from before Wire v2: the Wire v2 cases skip, and the typed code must fall back to Wire v1. */
  private val v1OnlyHub = System.getenv("AGENT_HUB_V1_ONLY") != null

  private fun startHub(): Hub {
    val root = File("build/real-hub").also { it.mkdirs() }
    val data = File(root, "data-" + System.nanoTime()).also { it.mkdirs() }
    val port = freePort()
    val phones = freePort()
    require(port != 47318 && port != 47443 && phones != 47318 && phones != 47443)
    val pb = ProcessBuilder(binary, "serve").directory(root)
    pb.environment().putAll(
      mapOf(
        // An absent config file: a machine-wide /etc config would otherwise make the scratch hub exit.
        "HUB_DATA_DIR" to data.absolutePath, "HUB_CONFIG" to File(data, "none.toml").absolutePath, "HUB_BIND" to "127.0.0.1:$port", "HUB_ADMIN_TOKEN" to "token", "HUB_NODE_NAME" to "local",
        "HUB_PHONES_LISTEN" to "127.0.0.1:$phones", "HUB_PHONES_RELAY" to relay,
      ),
    )
    pb.redirectErrorStream(true).redirectOutput(File(root, "hub-$port.log"))
    val hub = Hub(pb.start(), port, phones, data)
    val until = System.currentTimeMillis() + 30_000
    while (System.currentTimeMillis() < until) {
      if (runCatching { hub.admin(http, "GET", "/api/v1/home").first == 200 }.getOrDefault(false)) return hub
      Thread.sleep(300)
    }
    hub.process.destroy()
    fail("the hub did not start")
    error("unreachable")
  }

  private fun obj(s: String): JsonObject = json.parseToJsonElement(s).jsonObject

  /** The phone's wait for the operator, running on its own thread the way the app's does. */
  private class Waiting(private val checked: Semaphore, val result: CompletableFuture<Confirmation>) {
    /** Blocks until the wait has asked the hub [n] more times, so what the hub said to those asks has been read. */
    fun untilChecked(n: Int) = assertTrue("the wait never asked the hub", checked.tryAcquire(n, 60, TimeUnit.SECONDS))
  }

  private fun startWaiting(pairing: TendrilPairing, handshake: Handshake): Waiting {
    val checked = Semaphore(0)
    val result = CompletableFuture<Confirmation>()
    Thread {
      try {
        result.complete(runBlocking { pairing.awaitConfirmation(handshake, null) { checked.release() } })
      } catch (e: Throwable) {
        result.completeExceptionally(e)
      }
    }.also { it.isDaemon = true }.start()
    return Waiting(checked, result)
  }

  private fun devices(hub: Hub): List<JsonObject> =
    obj(hub.admin(http, "GET", "/api/v1/devices", sameOrigin = true).second)["devices"]!!.jsonArray.map { it.jsonObject }

  private fun wireOf(hub: Hub, id: String): Int {
    val all = devices(hub)
    val row = all.singleOrNull { it["id"]!!.jsonPrimitive.content == id } ?: fail("no device $id in $all").let { error("unreachable") }
    return row["wire"]?.jsonPrimitive?.content?.toInt() ?: 1
  }

  /** The hub records a Wire v2 phone a moment after the phone's handshake returns, so this waits for the row. */
  private fun pendingDevice(hub: Hub): JsonObject {
    val until = System.currentTimeMillis() + 10_000
    while (System.currentTimeMillis() < until) {
      devices(hub).singleOrNull { it["state"]!!.jsonPrimitive.content == "pending" }?.let { return it }
      Thread.sleep(100)
    }
    fail("the hub never listed a pending phone")
    error("unreachable")
  }

  @Test fun aPhonePairsThroughTendrilAndTheAppsClientReadsAndDecidesAndIsUnpaired() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      // The operator's side: Add a phone issues a code and its signed URI (from the hub's own web app).
      val (status, issued) = hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true)
      assertEquals(issued, 200, status)
      val uri = obj(issued)["uri"]!!.jsonPrimitive.content

      // The phone's side, through the app's own pairing code and Tendril's real endpoint.
      val ops = LiveOps(endpoint)
      val pairing = TendrilPairing(ops, pollEvery = java.time.Duration.ofMillis(300))
      val offer = pairing.read(uri)!!
      assertEquals("local", offer.hubName)
      assertNotNull("the URI pins the hub by its id", offer.pinnedHostId)
      val handshake = runBlocking { pairing.pair(offer, "Test phone") }
      assertEquals("a pinned scan needs no local confirm", false, handshake.needsLocalConfirm)
      assertEquals(offer.pinnedHostId, handshake.hubId)
      // With no relay the code carries no Wire v2 hint, so the phone pairs over Wire v1, as a phone always did.
      if (relay == "off") assertFalse(offer.servesV2)
      assertEquals(if (offer.servesV2) 2 else 1, handshake.wire)

      // The hub holds the phone pending; the operator compares the check string and confirms it.
      val pending = pendingDevice(hub)
      assertEquals(handshake.checkString, pending["check_string"]!!.jsonPrimitive.content)
      runBlocking { pairing.confirm(handshake) }
      // The phone is already waiting when the operator decides, as it is in the app: the hub tells it, pending, that it is not confirmed yet.
      val waiting = startWaiting(pairing, handshake)
      // A second check proves the first answer left the phone waiting.
      waiting.untilChecked(2)
      assertFalse("a pending phone is not confirmed", waiting.result.isDone)
      val id = pending["id"]!!.jsonPrimitive.content
      val confirmed = hub.admin(http, "POST", "/api/v1/devices/$id/confirm", """{"check_string":"${handshake.checkString}"}""", sameOrigin = true)
      assertEquals(confirmed.second, 200, confirmed.first)
      assertEquals(Confirmation.Confirmed, waiting.result.get(60, TimeUnit.SECONDS))
      runBlocking { pairing.adopt(handshake) }

      // The app's client over the real session.
      val client = TendrilHubClient(HubTransport { EndpointDialer(endpoint).open(handshake.hubId, handshake.wire) }, Fixtures.clock())
      val info = runBlocking { client.info() }
      assertEquals("local", info.name)
      assertTrue(info.version.isNotEmpty())

      // A joining machine asks; the phone sees it as a joining ask and approves it with no token of its own.
      val enrol = http.newCall(
        Request.Builder().url("http://127.0.0.1:${hub.port}/api/v1/enrol")
          .post("""{"member":"studio-mac","display_name":"studio-mac","why":"Design work","agent":"opencode","os":"macOS 15","host":"studio-mac"}""".toRequestBody(jsonType)).build(),
      ).execute().use { it.code }
      assertEquals(202, enrol)
      val snap = runBlocking { client.now() }
      val ask = snap.asks.single { it.kind == AskKind.Joining }
      assertEquals("studio-mac", ask.enrolment!!.memberId)
      assertEquals("Design work", ask.enrolment.reason)
      runBlocking { client.admit(ask.id, true, "studio-mac", emptySet()) }
      val members = obj(hub.admin(http, "GET", "/api/v1/members").second)["members"]!!.jsonArray.map { it.jsonObject }
      assertEquals("active", members.single { it["id"]!!.jsonPrimitive.content == "studio-mac" }["state"]!!.jsonPrimitive.content)

      // The other reads the app makes, against the real handlers.
      assertTrue(runBlocking { client.projects() }.none { it.name.contains("personal") })
      assertTrue(runBlocking { client.storage() }.totalBytes > 0)
      assertTrue(runBlocking { client.members() }.any { it.name == "studio-mac" && !it.pending })

      // A route a phone may not reach is refused as operator_only and is not an error state.
      val refused = runCatching { runBlocking { client.pruneEnded() } }
      assertTrue("prune is allowed; this must not throw NotAllowed", refused.exceptionOrNull() !is HubException.NotAllowed)

      // Unpairing: the hub closes the session; the app's next call is told apart as unpaired.
      assertEquals(200, hub.admin(http, "DELETE", "/api/v1/devices/$id", sameOrigin = true).first)
      var unpaired = false
      for (i in 0 until 20) {
        try {
          runBlocking { client.info() }
        } catch (e: HubException.Unpaired) {
          unpaired = true
          break
        } catch (e: HubException) {
          // A session that ended on the revocation can read as unreachable until the next one is refused.
        }
        Thread.sleep(300)
      }
      assertTrue("the unpaired phone is told apart", unpaired)
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  /** Pairs [endpoint] with [hub] the way the first test does, and returns the app's client and the device id. */
  private fun pairClient(hub: Hub, endpoint: TendrilEndpoint): Pair<TendrilHubClient, String> {
    val issued = hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true)
    assertEquals(issued.second, 200, issued.first)
    val pairing = TendrilPairing(LiveOps(endpoint), pollEvery = java.time.Duration.ofMillis(300))
    val handshake = runBlocking { pairing.pair(pairing.read(obj(issued.second)["uri"]!!.jsonPrimitive.content)!!, "Test phone") }
    val pending = pendingDevice(hub)
    val id = pending["id"]!!.jsonPrimitive.content
    assertEquals(200, hub.admin(http, "POST", "/api/v1/devices/$id/confirm", """{"check_string":"${handshake.checkString}"}""", sameOrigin = true).first)
    assertEquals(Confirmation.Confirmed, runBlocking { pairing.awaitConfirmation(handshake) })
    runBlocking { pairing.adopt(handshake) }
    return TendrilHubClient(HubTransport { EndpointDialer(endpoint).open(handshake.hubId, handshake.wire) }, Fixtures.clock()) to id
  }

  @Test fun aRefusedPhoneStopsAsRefusedWithinSeconds() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val issued = hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true)
      assertEquals(issued.second, 200, issued.first)
      val pairing = TendrilPairing(LiveOps(endpoint), pollEvery = java.time.Duration.ofMillis(300))
      val handshake = runBlocking { pairing.pair(pairing.read(obj(issued.second)["uri"]!!.jsonPrimitive.content)!!, "Refused phone") }
      val waiting = startWaiting(pairing, handshake)
      // The hub's first answer to the waiting phone is the pending refusal: still waiting, not an unpairing.
      waiting.untilChecked(2)
      assertFalse("a pending phone is not refused", waiting.result.isDone)

      val id = pendingDevice(hub)["id"]!!.jsonPrimitive.content
      assertEquals(204, hub.admin(http, "POST", "/api/v1/devices/$id/refuse", sameOrigin = true).first)
      val refusedAt = System.nanoTime()
      assertEquals(Confirmation.Refused, waiting.result.get(30, TimeUnit.SECONDS))
      val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - refusedAt)
      assertTrue("the refusal took ${seconds}s to reach the phone", seconds <= 25)
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  @Test fun aTypedThreeGroupCodeAndAddressPairAndConnectOverWireV2AgainstTheRealHub() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    assumeFalse("the hub predates Wire v2", v1OnlyHub)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val issued = obj(hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true).second)
      val code = issued["code"]!!.jsonPrimitive.content
      assertTrue("the hub issues three groups: $code", Regex("TND-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}").matches(code))
      val pairing = TendrilPairing(LiveOps(endpoint), pollEvery = java.time.Duration.ofMillis(300))
      val offer = pairing.readTyped(code, "127.0.0.1:${hub.phonesPort}")!!
      val handshake = runBlocking { pairing.pair(offer, "Typed phone") }
      assertTrue("a typed pairing has no pin, so the person confirms the check string", handshake.needsLocalConfirm)
      assertEquals("a typed code tries Wire v2 first, and this hub serves it", 2, handshake.wire)
      val pending = pendingDevice(hub)
      assertEquals(handshake.checkString, pending["check_string"]!!.jsonPrimitive.content)
      runBlocking { pairing.confirm(handshake) }
      val waiting = startWaiting(pairing, handshake)
      waiting.untilChecked(2)
      val id = pending["id"]!!.jsonPrimitive.content
      assertEquals(200, hub.admin(http, "POST", "/api/v1/devices/$id/confirm", """{"check_string":"${handshake.checkString}"}""", sameOrigin = true).first)
      assertEquals("the pending phone was told so over Wire v2 until the confirm", Confirmation.Confirmed, waiting.result.get(60, TimeUnit.SECONDS))
      assertEquals(2, wireOf(hub, id))
      runBlocking { pairing.adopt(handshake) }

      // The app dials the hub the way it does for a wire 2 hub: over Wire v2 only.
      val client = TendrilHubClient(HubTransport { EndpointDialer(endpoint).open(handshake.hubId, handshake.wire) }, Fixtures.clock())
      assertEquals("local", runBlocking { client.info() }.name)
      assertEquals("active", devices(hub).single { it["id"]!!.jsonPrimitive.content == id }["state"]!!.jsonPrimitive.content)
      // A Wire v1 dial of the same hub is refused by Tendril, which holds the phone's floor at 2.
      assertTrue("a wire 2 phone is not accepted over Wire v1", runCatching { endpoint.connect(targetHostId = handshake.hubId).use { it.pollEvent(2000) } }.isFailure)

      // The phone unpairs itself: the hub answers, then closes the session, and the row stays as unpaired.
      runBlocking { client.unpairSelf() }
      assertEquals("revoked", devices(hub).single { it["id"]!!.jsonPrimitive.content == id }["state"]!!.jsonPrimitive.content)
      assertTrue("the phone that unpaired itself is told apart", unpaired(client))
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  private fun unpaired(client: TendrilHubClient): Boolean {
    repeat(20) {
      try {
        runBlocking { client.info() }
      } catch (e: HubException.Unpaired) {
        return true
      } catch (e: HubException) {
        // A session that ended on the revocation can read as unreachable until the next one is refused.
      }
      Thread.sleep(300)
    }
    return false
  }

  @Test fun aRefusedWireV2PhoneStopsAsRefusedWithinSeconds() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    assumeFalse("the hub predates Wire v2", v1OnlyHub)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val code = obj(hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true).second)["code"]!!.jsonPrimitive.content
      val pairing = TendrilPairing(LiveOps(endpoint), pollEvery = java.time.Duration.ofMillis(300))
      val handshake = runBlocking { pairing.pair(pairing.readTyped(code, "127.0.0.1:${hub.phonesPort}")!!, "Refused phone") }
      assertEquals(2, handshake.wire)
      runBlocking { pairing.confirm(handshake) }
      val waiting = startWaiting(pairing, handshake)
      // Over Wire v2 the pending refusal comes at the handshake, not as a close: still waiting.
      waiting.untilChecked(2)
      assertFalse("a pending phone is not refused", waiting.result.isDone)

      val id = pendingDevice(hub)["id"]!!.jsonPrimitive.content
      assertEquals(204, hub.admin(http, "POST", "/api/v1/devices/$id/refuse", sameOrigin = true).first)
      assertEquals(Confirmation.Refused, waiting.result.get(30, TimeUnit.SECONDS))
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  @Test fun aTypedCodeFallsBackToWireV1WhenTheHubDoesNotServeWireV2() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    assumeTrue("needs a hub from before Wire v2: set AGENT_HUB_V1_ONLY=1", v1OnlyHub)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val code = obj(hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true).second)["code"]!!.jsonPrimitive.content
      val pairing = TendrilPairing(LiveOps(endpoint), pollEvery = java.time.Duration.ofMillis(300))
      val started = System.nanoTime()
      val handshake = runBlocking { pairing.pair(pairing.readTyped(code, "127.0.0.1:${hub.phonesPort}")!!, "Typed phone") }
      println("typed fallback to Wire v1 took ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)} ms")
      assertEquals("the code was not spent by the failed Wire v2 try", 1, handshake.wire)
      val pending = pendingDevice(hub)
      assertEquals(handshake.checkString, pending["check_string"]!!.jsonPrimitive.content)
      runBlocking { pairing.confirm(handshake) }
      val id = pending["id"]!!.jsonPrimitive.content
      assertEquals(200, hub.admin(http, "POST", "/api/v1/devices/$id/confirm", """{"check_string":"${handshake.checkString}"}""", sameOrigin = true).first)
      assertEquals(Confirmation.Confirmed, runBlocking { pairing.awaitConfirmation(handshake) })
      val client = TendrilHubClient(HubTransport { EndpointDialer(endpoint).open(handshake.hubId, handshake.wire) }, Fixtures.clock())
      assertEquals("local", runBlocking { client.info() }.name)
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  @Test fun aTypedCodeTheHubTurnsDownIsACodeFailureAndNotAnUnreachableHub() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    assumeFalse("a hub that predates Wire v2 closes the first try, which is the case for the second", v1OnlyHub)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val code = obj(hub.admin(http, "POST", "/api/v1/devices/pairing", sameOrigin = true).second)["code"]!!.jsonPrimitive.content
      val wrong = code.dropLast(4) + (if (code.endsWith("ZZZZ")) "YYYY" else "ZZZZ")
      val ops = RecordingOps(LiveOps(endpoint))
      val pairing = TendrilPairing(ops)
      val failure = runCatching { runBlocking { pairing.pair(pairing.readTyped(wrong, "127.0.0.1:${hub.phonesPort}")!!, "Typed phone") } }.exceptionOrNull()
      assertTrue("a wrong code is a code failure: $failure", failure is dev.agync.agenthub.pairing.PairingException.CodeFailed)
      assertEquals("a wrong code is not tried again over Wire v1", listOf("pairV2Initiate"), ops.calls)
      assertTrue("nothing paired", devices(hub).none { it["state"]!!.jsonPrimitive.content == "pending" })
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  @Test fun aTypedCodeAtAnAddressNobodyServesIsUnreachableOnBothWires() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    val endpoint = TendrilEndpoint.create()
    try {
      val ops = RecordingOps(LiveOps(endpoint))
      val pairing = TendrilPairing(ops)
      val failure = runCatching { runBlocking { pairing.pair(pairing.readTyped("TND-AAAA-BBBB-CCCC", "127.0.0.1:${freePort()}")!!, "Typed phone") } }.exceptionOrNull()
      assertTrue("$failure", failure is dev.agync.agenthub.pairing.PairingException.Unreachable)
      assertEquals(listOf("pairV2Initiate", "pairInitiate"), ops.calls)
    } finally {
      endpoint.close()
    }
  }

  @Test fun aScannedCodeWithTheV2HintPairsAndConnectsOverWireV2() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    assumeFalse("the hub predates Wire v2", v1OnlyHub)
    assumeTrue("the hub offers the v2 hint only with the public relay: set AGENT_HUB_TEST_RELAY=n0", relay == "n0")
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val (client, id) = pairClient(hub, endpoint)
      assertEquals(2, wireOf(hub, id))
      assertEquals("local", runBlocking { client.info() }.name)
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  @Test fun aScannedCodeWithNoV2HintPairsAndConnectsOverWireV1() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    assumeTrue("with the public relay the code carries the v2 hint", relay == "off")
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val (client, id) = pairClient(hub, endpoint)
      assertEquals(1, wireOf(hub, id))
      assertEquals("local", runBlocking { client.info() }.name)
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }

  @Test fun anIdeaIsResolvedAndNotedAndAFeedIsMarkedSeenAgainstTheRealHub() {
    assumeTrue("AGENT_HUB_BIN names no hub binary", binary != null)
    val hub = startHub()
    val endpoint = TendrilEndpoint.create()
    try {
      val (client, _) = pairClient(hub, endpoint)
      val project = "checks"
      assertEquals(200, hub.admin(http, "POST", "/api/v1/projects", """{"id":"checks","display_name":"Checks"}""", sameOrigin = true).first)

      // The person captures an idea on the phone; it waits in Needs you as their own.
      runBlocking { client.captureIdea(project, "Try a dark map style", "https://example.org/map") }
      val idea = runBlocking { client.now() }.asks.single { it.kind == AskKind.Idea }
      assertEquals("Try a dark map style", idea.sentence)
      assertEquals("You", idea.agent)
      assertEquals("https://example.org/map", idea.prose)

      // A note keeps it open; resolving takes it out of Needs you and the hub reports it resolved.
      runBlocking { client.replyIdea(idea.id, "Check the contrast first") }
      assertTrue(runBlocking { client.now() }.asks.any { it.id == idea.id && it.waiting })
      runBlocking { client.resolveIdea(idea.id) }
      assertTrue(runBlocking { client.now() }.asks.none { it.id == idea.id })
      assertEquals(dev.agync.agenthub.model.AskStatus.Resolved, runBlocking { client.ask(idea.id) }.status)
      runBlocking { client.resolveIdea(idea.id) }

      // The hub's search finds the idea in the feed.
      val found = runBlocking { client.search("dark") }
      assertTrue(found.hits.any { it.kind == dev.agync.agenthub.model.SearchKind.Feed && it.title == "Try a dark map style" && it.project == "Checks" })

      // Pruning with nothing ended is an empty undo, not an error.
      assertTrue(runBlocking { client.pruneEnded() }.tokens.isEmpty())

      // Opening the project's feed moves the hub's cursor to its newest event.
      val feed = runBlocking { client.feed(project) }
      runBlocking { client.markFeedSeen(project, feed.maxByOrNull { it.at }!!.id) }
    } finally {
      endpoint.close()
      hub.process.destroy()
      hub.process.waitFor(10, TimeUnit.SECONDS)
    }
  }
}

/** A [LiveOps] that records which pairing calls the app made, in order. */
class RecordingOps(private val inner: LiveOps) : TendrilOps by inner {
  val calls = java.util.concurrent.CopyOnWriteArrayList<String>()

  override fun pairV2Initiate(endpoint: String, code: String, deviceName: String): String { calls += "pairV2Initiate"; return inner.pairV2Initiate(endpoint, code, deviceName) }

  override fun pairInitiate(endpoint: String, code: String, deviceName: String): String { calls += "pairInitiate"; return inner.pairInitiate(endpoint, code, deviceName) }
}

/** [TendrilOps] over a live endpoint: the real calls the app makes, with the state directory left to the caller. */
class LiveOps(private val endpoint: TendrilEndpoint) : TendrilOps {
  override fun pairUri(uri: String, deviceName: String): String = endpoint.pairUri(uri, deviceName = deviceName)

  override fun pairV2Uri(uri: String, deviceName: String): String = endpoint.pairV2Uri(uri, deviceName = deviceName)

  override fun pairInitiate(endpoint: String, code: String, deviceName: String): String = this.endpoint.pairInitiate(endpoint = endpoint, code = code, deviceName = deviceName)

  override fun pairV2Initiate(endpoint: String, code: String, deviceName: String): String = this.endpoint.pairV2Initiate(endpoint = endpoint, code = code, deviceName = deviceName)

  override fun confirmPeer(peerId: String, sas: String?) = endpoint.confirmPeer(peerId, sas)

  override fun revokePeer(peerId: String) = endpoint.revokePeer(peerId)

  override fun setPeerRoutes(peerId: String, routes: List<String>) = endpoint.setPeerRoutes(peerId, routes)

  override fun standing(hostId: String, wire: Int): Standing {
    val probe = WaitProbe { EndpointDialer(endpoint).open(hostId, wire) }
    return try {
      probe.standing()
    } finally {
      probe.close()
    }
  }

  override val stateDir: String? = null

  override fun adopt() = Unit

  override fun discard() = Unit
}
