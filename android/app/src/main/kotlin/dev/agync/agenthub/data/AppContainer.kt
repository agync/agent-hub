package dev.agync.agenthub.data

import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.pairing.Pairing
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Builds the client for a paired hub. The real one speaks Tendril; the seeded one is in memory. */
fun interface HubClientFactory {
  fun create(hub: PairedHub): HubClient
}

/** How asking a hub to unpair this phone ended. */
enum class UnpairOutcome {
  Done,

  /** The hub could not be reached, or failed on its side. */
  Unreachable,

  /** The hub answered and turned the call away, as a hub from before phones could unpair themselves does. */
  NotSupported,
}

/** The app's graph, built by hand: few enough pieces that a framework would only hide them. */
class AppContainer(
  val clock: Clock,
  val store: LocalStore,
  val pairing: Pairing,
  private val clients: HubClientFactory,
  val fmt: Fmt = Fmt(),
  val deviceName: String = "my-phone",
  val vault: PasswordVault = MemoryPasswordVault(),
  private val wipe: (PairedHub) -> Unit = {},
  /** How long an answer waits on the phone before it is sent. The app uses [HubRepository.HOLD]. */
  private val holdWindow: java.time.Duration = HubRepository.HOLD,
  /** Where the phone keeps the last version of each artifact it opened. */
  private val copies: ArtifactCopies = MemoryArtifactCopies(),
  /** The longest [unpair] waits on the hub. */
  private val unpairWait: java.time.Duration = java.time.Duration.ofSeconds(10),
) {
  private val unpairScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  // Pairing a hub again brings a new identity: the repository built on the old one (a closed endpoint, a stuck unpaired
  // transport) is dropped with its files, so the next one is built on the new.
  val registry = HubRegistry(store, onReplaced = { hub -> dropRepository(hub.id); wipe(hub) })
  val prefs = PrefsRepository(store)
  private val repos = HashMap<String, HubRepository>()

  @Synchronized
  fun repository(hub: PairedHub): HubRepository =
    repos.getOrPut(hub.id) {
      HubRepository(
        hub, clients.create(hub), store, clock,
        onUnpaired = { id -> vault.forgetHub(id); copies.forget(id); registry.markUnpaired(id) },
        onActive = registry::markActive,
        holdWindow = holdWindow,
        copies = copies,
      )
    }

  @Synchronized
  private fun dropRepository(hubId: String) {
    copies.forget(hubId)
    repos.remove(hubId)?.close()
  }

  /** Sends every held answer of every hub now: the app is leaving the screen. */
  @Synchronized
  fun flushHeld() = repos.values.forEach { it.flushHeld() }

  fun currentRepository(): HubRepository? = registry.state.value.current?.let(::repository)

  @Synchronized
  fun forget(hubId: String) {
    repos.remove(hubId)?.close(discard = true)
    copies.forget(hubId)
    store.put("artread.$hubId", null)
    vault.forgetHub(hubId)
    registry.state.value.hubs.firstOrNull { it.id == hubId }?.let(wipe)
    registry.remove(hubId)
  }

  /**
   * Asks the hub to unpair this phone, then forgets it as [forget] does. A hub that cannot be asked is not forgotten:
   * the caller says so and offers [forget] as a choice. A hub that already refuses this phone counts as unpaired, and
   * so does one that answers, after a call it did not hear back from, that it no longer accepts this phone.
   * The wait is bounded by [unpairWait], so a dead session cannot hold the person on the screen.
   */
  suspend fun unpair(hubId: String): UnpairOutcome {
    val hub = registry.state.value.hubs.firstOrNull { it.id == hubId } ?: return UnpairOutcome.Done
    if (!hub.unpaired) {
      val client = repository(hub).client
      val call = unpairScope.async { askToUnpair(client) }
      val outcome = withTimeoutOrNull(unpairWait.toMillis()) { call.await() } ?: UnpairOutcome.Unreachable
      if (outcome != UnpairOutcome.Done) return outcome
    }
    forget(hubId)
    return UnpairOutcome.Done
  }

  private suspend fun askToUnpair(client: HubClient): UnpairOutcome =
    try {
      client.unpairSelf()
      UnpairOutcome.Done
    } catch (_: HubException.Unpaired) {
      UnpairOutcome.Done
    } catch (e: HubException.Rejected) {
      // The hub says it is already unpaired: a second tap, or a call that landed and was asked again.
      if (e.status == 409) UnpairOutcome.Done else UnpairOutcome.NotSupported
    } catch (_: HubException.TooOld) {
      UnpairOutcome.NotSupported
    } catch (_: HubException.NotAllowed) {
      UnpairOutcome.NotSupported
    } catch (_: HubException) {
      // The reply may have been lost after the hub acted, so ask once whether it still accepts this phone.
      try {
        client.info()
        UnpairOutcome.Unreachable
      } catch (_: HubException.Unpaired) {
        UnpairOutcome.Done
      } catch (_: HubException) {
        UnpairOutcome.Unreachable
      }
    }
}
