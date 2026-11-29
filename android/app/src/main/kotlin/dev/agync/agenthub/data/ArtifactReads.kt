package dev.agync.agenthub.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The version of each artifact this phone has marked read. Per phone and per hub, never sent to the hub, and moved
 * only on purpose: scrolling past does not count.
 */
class ArtifactReads(private val store: LocalStore, hubId: String) {
  private val key = "artread.$hubId"
  private val serializer = MapSerializer(String.serializer(), Int.serializer())
  private val _state = MutableStateFlow(load())
  val state: StateFlow<Map<String, Int>> = _state

  fun lastRead(id: String): Int? = _state.value[id]

  /** A version newer than the one read exists. An artifact never marked read has nothing to be newer than. */
  fun changed(id: String, latest: Int): Boolean = lastRead(id)?.let { latest > it } ?: false

  @Synchronized
  fun markRead(id: String, version: Int) {
    if ((_state.value[id] ?: 0) >= version) return
    _state.value = _state.value + (id to version)
    store.put(key, StoreJson.encodeToString(serializer, _state.value))
  }

  private fun load(): Map<String, Int> = store.get(key)?.let { runCatching { StoreJson.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
}
