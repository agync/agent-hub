package dev.agync.agenthub.data

import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.pairing.Pairing
import java.time.Clock

/** Builds the client for a paired hub. The real one speaks Tendril; the seeded one is in memory. */
fun interface HubClientFactory {
  fun create(hub: PairedHub): HubClient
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
) {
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
}
