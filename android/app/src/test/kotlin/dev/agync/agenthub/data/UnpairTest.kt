package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.pairing.SeededPairing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unpairing a hub from the phone: the hub is asked first, and what the phone kept goes only when it has been, or by choice. */
class UnpairTest {
  private val clock = Fixtures.clock()
  private val hub = SeededHub(clock)
  private val vault = MemoryPasswordVault()
  private val container = AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { hub }, Fixtures.fmt(), "pixel-phone", vault = vault)

  init {
    container.registry.add(Fixtures.hub)
    vault.add(Fixtures.hub.id, "space-a")
  }

  @Test fun `the hub is asked to unpair the phone, then the phone forgets it`() {
    assertEquals(UnpairOutcome.Done, runBlocking { container.unpair(Fixtures.hub.id) })
    assertEquals(1, hub.unpairCalls)
    assertTrue(container.registry.state.value.hubs.isEmpty())
    assertTrue(vault.projects(Fixtures.hub.id).isEmpty())
  }

  @Test fun `a hub out of reach is not forgotten, and says it could not be asked`() {
    hub.reachable = false
    assertEquals(UnpairOutcome.Unreachable, runBlocking { container.unpair(Fixtures.hub.id) })
    assertEquals(1, container.registry.state.value.hubs.size)
    assertEquals(listOf("space-a"), vault.projects(Fixtures.hub.id))
  }

  @Test fun `a hub that turns the call away is not forgotten either`() {
    hub.refuseUnpair = true
    assertEquals(UnpairOutcome.NotSupported, runBlocking { container.unpair(Fixtures.hub.id) })
    assertEquals(1, container.registry.state.value.hubs.size)
  }

  @Test fun `a hub that already refuses the phone counts as unpaired`() {
    hub.revoked = true
    assertEquals(UnpairOutcome.Done, runBlocking { container.unpair(Fixtures.hub.id) })
    assertTrue(container.registry.state.value.hubs.isEmpty())
  }

  @Test fun `a hub the hub itself unpaired is forgotten without asking`() {
    container.registry.markUnpaired(Fixtures.hub.id)
    assertEquals(UnpairOutcome.Done, runBlocking { container.unpair(Fixtures.hub.id) })
    assertEquals(0, hub.unpairCalls)
    assertTrue(container.registry.state.value.hubs.isEmpty())
  }

  @Test fun `forgetting on this phone only never asks the hub`() {
    container.forget(Fixtures.hub.id)
    assertEquals(0, hub.unpairCalls)
    assertTrue(container.registry.state.value.hubs.isEmpty())
  }

  private fun containerOver(client: HubClient, wait: java.time.Duration = java.time.Duration.ofSeconds(10)) =
    AppContainer(clock, MemoryStore(), SeededPairing(clock, 0, 0), HubClientFactory { client }, Fixtures.fmt(), "pixel-phone", vault = vault, unpairWait = wait)
      .also { it.registry.add(Fixtures.hub) }

  @Test fun `a hub that says it is already unpaired, as a second tap would hear, counts as done`() {
    val c = containerOver(object : HubClient by hub { override suspend fun unpairSelf() { throw HubException.Rejected(409, "already unpaired") } })
    assertEquals(UnpairOutcome.Done, runBlocking { c.unpair(Fixtures.hub.id) })
    assertTrue(c.registry.state.value.hubs.isEmpty())
  }

  @Test fun `a reply that was lost after the hub acted is told from a hub that never heard`() {
    val lost = containerOver(
      object : HubClient by hub {
        override suspend fun unpairSelf() { throw HubException.Unreachable("the session closed") }
        override suspend fun info(): dev.agync.agenthub.model.HubInfo { throw HubException.Unpaired() }
      },
    )
    assertEquals(UnpairOutcome.Done, runBlocking { lost.unpair(Fixtures.hub.id) })
    val dead = containerOver(object : HubClient by hub { override suspend fun unpairSelf() { throw HubException.Unreachable("no route") }; override suspend fun info(): dev.agync.agenthub.model.HubInfo { throw HubException.Unreachable("no route") } })
    assertEquals(UnpairOutcome.Unreachable, runBlocking { dead.unpair(Fixtures.hub.id) })
    assertEquals(1, dead.registry.state.value.hubs.size)
  }

  @Test fun `a call that never returns ends as unreachable inside the wait`() {
    val c = containerOver(object : HubClient by hub { override suspend fun unpairSelf() { kotlinx.coroutines.delay(60_000) } }, java.time.Duration.ofMillis(150))
    assertEquals(UnpairOutcome.Unreachable, runBlocking { c.unpair(Fixtures.hub.id) })
    assertEquals(1, c.registry.state.value.hubs.size)
  }
}
