package dev.agync.agenthub.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.agync.agenthub.data.HubException
import dev.agync.agenthub.data.HubRepository
import dev.agync.agenthub.model.CreatePublicShareRequest
import dev.agync.agenthub.model.HubPublicShareSummary
import dev.agync.agenthub.model.IssuedPublicShare
import dev.agync.agenthub.model.PublicShareList
import dev.agync.agenthub.model.PublicSharePolicy
import dev.agync.agenthub.model.PublicSharePreflight
import dev.agync.agenthub.model.PublicShareSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface PublicSharesLoad {
  data object Loading : PublicSharesLoad

  data class Ready(val listing: PublicShareList<HubPublicShareSummary>) : PublicSharesLoad

  /** Older hub that refuses public-share routes on paired phones (`operator_only`). */
  data object Unsupported : PublicSharesLoad

  data object Offline : PublicSharesLoad

  data class Failed(val message: String) : PublicSharesLoad
}

class PublicSharesViewModel(val repo: HubRepository) : ViewModel() {
  private val _state = MutableStateFlow<PublicSharesLoad>(PublicSharesLoad.Loading)
  val state: StateFlow<PublicSharesLoad> = _state

  private val _notice = MutableStateFlow<String?>(null)
  val notice: StateFlow<String?> = _notice

  private val _busy = MutableStateFlow(false)
  val busy: StateFlow<Boolean> = _busy

  init {
    reload()
  }

  fun clearNotice() {
    _notice.value = null
  }

  fun reload() {
    viewModelScope.launch {
      _state.value = PublicSharesLoad.Loading
      fetch()
    }
  }

  private suspend fun fetch() {
    _state.value = try {
      PublicSharesLoad.Ready(repo.client.hubPublicShares())
    } catch (e: HubException.NotAllowed) {
      PublicSharesLoad.Unsupported
    } catch (e: HubException.Unreachable) {
      repo.guard(e)
      PublicSharesLoad.Offline
    } catch (e: HubException.Rejected) {
      PublicSharesLoad.Failed(e.detail ?: "Could not load public shares.")
    } catch (e: HubException.ServerError) {
      PublicSharesLoad.Failed(e.detail ?: "Could not load public shares.")
    } catch (e: HubException) {
      repo.guard(e)
      PublicSharesLoad.Offline
    }
  }

  fun revoke(artifactId: String, shareId: String) = mutate("Could not revoke public link.") {
    repo.client.revokePublicShare(artifactId, shareId)
  }

  fun kick(artifactId: String, shareId: String, deviceId: String) = mutate("Could not kick device.") {
    repo.client.kickPublicShareDevice(artifactId, shareId, deviceId)
  }

  fun revokeAll() = mutate("Could not revoke active public shares.") {
    repo.client.revokeAllPublicShares()
  }

  private fun mutate(fallback: String, call: suspend () -> Unit) {
    if (_busy.value) return
    _busy.value = true
    _notice.value = null
    viewModelScope.launch {
      try {
        call()
        fetch()
      } catch (e: HubException.NotAllowed) {
        _state.value = PublicSharesLoad.Unsupported
      } catch (e: HubException.Unreachable) {
        repo.guard(e)
        _notice.value = "Hub is out of reach."
      } catch (e: HubException.Rejected) {
        _notice.value = e.detail ?: fallback
      } catch (e: HubException.ServerError) {
        _notice.value = e.detail ?: fallback
      } catch (e: HubException) {
        repo.guard(e)
        _notice.value = fallback
      } finally {
        _busy.value = false
      }
    }
  }
}

enum class ShareVersionMode { Latest, Pin }

sealed interface ArtifactShareLoad {
  data object Loading : ArtifactShareLoad

  data class Ready(val listing: PublicShareList<PublicShareSummary>) : ArtifactShareLoad

  data object Unsupported : ArtifactShareLoad

  data object Offline : ArtifactShareLoad

  data class Failed(val message: String) : ArtifactShareLoad
}

data class ArtifactPublicShareUi(
  val load: ArtifactShareLoad = ArtifactShareLoad.Loading,
  val preflight: PublicSharePreflight? = null,
  val preflightLoading: Boolean = false,
  val versionMode: ShareVersionMode = ShareVersionMode.Latest,
  val ttlSecs: Long? = PublicSharePolicy.DEFAULT_TTL_SECS,
  val audience: String = "any",
  val maxDevicesText: String = PublicSharePolicy.DEFAULT_MAX_DEVICES.toString(),
  val label: String = "",
  val acknowledged: Boolean = false,
  val creating: Boolean = false,
  val mutating: Boolean = false,
  val error: String? = null,
  /** Ephemeral one-time reveal held in memory only while the sheet is open. */
  val created: IssuedPublicShare? = null,
)

/**
 * State and calls for the Public link (Tendril) section of the artifact Share sheet.
 * Created URLs live only in memory and are cleared when the sheet closes or the share is revoked.
 */
class ArtifactPublicShareController(
  private val repo: HubRepository,
  private val scope: CoroutineScope,
  private val artifactId: String,
  private val shownVersion: Int,
  private val liveDraft: Boolean,
  private val onChanged: () -> Unit = {},
) {
  private val _ui = MutableStateFlow(ArtifactPublicShareUi())
  val ui: StateFlow<ArtifactPublicShareUi> = _ui

  private var seq = 0

  init {
    reloadAll()
  }

  private fun effectiveMode(mode: ShareVersionMode): ShareVersionMode =
    if (liveDraft && mode == ShareVersionMode.Pin) ShareVersionMode.Latest else mode

  private fun preflightVersion(mode: ShareVersionMode): Int? =
    if (effectiveMode(mode) == ShareVersionMode.Pin) shownVersion else null

  fun setVersionMode(mode: ShareVersionMode) {
    val next = effectiveMode(mode)
    if (next == _ui.value.versionMode) return
    _ui.update { it.copy(versionMode = next, acknowledged = false, error = null) }
    refreshPreflight()
  }

  fun setTtl(ttlSecs: Long?) {
    _ui.update { it.copy(ttlSecs = ttlSecs, error = null) }
  }

  fun setAudience(audience: String) {
    val normalized = if (audience == "claim") "claim" else "any"
    _ui.update { it.copy(audience = normalized, error = null) }
  }

  fun setMaxDevicesText(text: String) {
    _ui.update { it.copy(maxDevicesText = text, error = null) }
  }

  fun setLabel(text: String) {
    _ui.update { it.copy(label = text, error = null) }
  }

  fun setAcknowledged(checked: Boolean) {
    _ui.update { it.copy(acknowledged = checked) }
  }

  fun reloadAll() {
    val callSeq = ++seq
    _ui.update { it.copy(load = ArtifactShareLoad.Loading, preflight = null, preflightLoading = false, error = null) }
    scope.launch {
      val listing = try {
        repo.client.artifactPublicShares(artifactId)
      } catch (_: HubException.NotAllowed) {
        if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Unsupported) }
        return@launch
      } catch (e: HubException.Unreachable) {
        repo.guard(e)
        if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Offline) }
        return@launch
      } catch (e: HubException.Rejected) {
        if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Failed(e.detail ?: "Could not load public shares.")) }
        return@launch
      } catch (e: HubException.ServerError) {
        if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Failed(e.detail ?: "Could not load public shares.")) }
        return@launch
      } catch (e: HubException) {
        repo.guard(e)
        if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Offline) }
        return@launch
      }
      if (callSeq != seq) return@launch
      _ui.update { it.copy(load = ArtifactShareLoad.Ready(listing)) }
      if (listing.enabled && listing.available) {
        fetchPreflight(callSeq)
      }
    }
  }

  private fun refreshPreflight() {
    val callSeq = ++seq
    scope.launch { fetchPreflight(callSeq) }
  }

  private suspend fun fetchPreflight(callSeq: Int) {
    val mode = _ui.value.versionMode
    _ui.update { it.copy(preflight = null, preflightLoading = true, error = null) }
    try {
      val result = repo.client.publicSharePreflight(artifactId, preflightVersion(mode))
      if (callSeq == seq) _ui.update { it.copy(preflight = result, preflightLoading = false) }
    } catch (_: HubException.NotAllowed) {
      if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Unsupported, preflightLoading = false) }
    } catch (e: HubException.Unreachable) {
      repo.guard(e)
      if (callSeq == seq) _ui.update { it.copy(preflightLoading = false, error = "Could not run pre-share check. The hub is out of reach.") }
    } catch (e: HubException.Rejected) {
      if (callSeq == seq) _ui.update { it.copy(preflightLoading = false, error = e.detail ?: "Could not run pre-share check.") }
    } catch (e: HubException.ServerError) {
      if (callSeq == seq) _ui.update { it.copy(preflightLoading = false, error = e.detail ?: "Could not run pre-share check.") }
    } catch (e: HubException) {
      repo.guard(e)
      if (callSeq == seq) _ui.update { it.copy(preflightLoading = false, error = "Could not run pre-share check.") }
    }
  }

  fun create() {
    val s = _ui.value
    val preflight = s.preflight
    if (s.creating || preflight == null || !preflight.eligible) return
    if (preflight.findings.isNotEmpty() && !s.acknowledged) return
    val trimmedLabel = s.label.trim()
    PublicSharePolicy.validateLabel(trimmedLabel)?.let { msg ->
      _ui.update { it.copy(error = msg) }
      return
    }
    val maxDevices = if (s.audience == "claim") {
      PublicSharePolicy.validateMaxDevices(s.maxDevicesText) ?: run {
        _ui.update { it.copy(error = "Device limit must be between 1 and ${PublicSharePolicy.MAX_DEVICES_CAP}.") }
        return
      }
    } else {
      null
    }
    val request = CreatePublicShareRequest(
      pinVersion = preflightVersion(s.versionMode),
      ttlSecs = s.ttlSecs,
      audience = s.audience,
      maxDevices = maxDevices,
      label = trimmedLabel.takeIf { it.isNotEmpty() },
    )
    _ui.update { it.copy(creating = true, error = null) }
    scope.launch {
      try {
        val issued = repo.client.createPublicShare(artifactId, request)
        _ui.update {
          it.copy(
            creating = false,
            created = issued,
            label = "",
            acknowledged = false,
            error = null,
          )
        }
        reloadListOnly()
        onChanged()
      } catch (_: HubException.NotAllowed) {
        _ui.update { it.copy(creating = false, load = ArtifactShareLoad.Unsupported) }
      } catch (e: HubException.Unreachable) {
        repo.guard(e)
        _ui.update { it.copy(creating = false, error = "Could not create public link. The hub is out of reach.") }
      } catch (e: HubException.Rejected) {
        _ui.update { it.copy(creating = false, error = e.detail ?: "Could not create public link.") }
      } catch (e: HubException.ServerError) {
        _ui.update { it.copy(creating = false, error = e.detail ?: "Could not create public link.") }
      } catch (e: HubException) {
        repo.guard(e)
        _ui.update { it.copy(creating = false, error = "Could not create public link.") }
      }
    }
  }

  private suspend fun reloadListOnly() {
    val callSeq = ++seq
    val listing = runCatching { repo.client.artifactPublicShares(artifactId) }.getOrNull() ?: return
    if (callSeq == seq) _ui.update { it.copy(load = ArtifactShareLoad.Ready(listing)) }
  }

  fun revoke(shareId: String) {
    if (_ui.value.mutating) return
    _ui.update { it.copy(mutating = true, error = null) }
    scope.launch {
      try {
        repo.client.revokePublicShare(artifactId, shareId)
        _ui.update { s ->
          s.copy(
            mutating = false,
            created = s.created?.takeIf { it.shareId != shareId },
          )
        }
        reloadAll()
        onChanged()
      } catch (_: HubException.NotAllowed) {
        _ui.update { it.copy(mutating = false, load = ArtifactShareLoad.Unsupported) }
      } catch (e: HubException.Unreachable) {
        repo.guard(e)
        _ui.update { it.copy(mutating = false, error = "Could not revoke public link. The hub is out of reach.") }
      } catch (e: HubException.Rejected) {
        _ui.update { it.copy(mutating = false, error = e.detail ?: "Could not revoke public link.") }
      } catch (e: HubException.ServerError) {
        _ui.update { it.copy(mutating = false, error = e.detail ?: "Could not revoke public link.") }
      } catch (e: HubException) {
        repo.guard(e)
        _ui.update { it.copy(mutating = false, error = "Could not revoke public link.") }
      }
    }
  }

  fun kick(shareId: String, deviceId: String) {
    if (_ui.value.mutating) return
    _ui.update { it.copy(mutating = true, error = null) }
    scope.launch {
      try {
        repo.client.kickPublicShareDevice(artifactId, shareId, deviceId)
        _ui.update { it.copy(mutating = false) }
        reloadListOnly()
        onChanged()
      } catch (_: HubException.NotAllowed) {
        _ui.update { it.copy(mutating = false, load = ArtifactShareLoad.Unsupported) }
      } catch (e: HubException.Unreachable) {
        repo.guard(e)
        _ui.update { it.copy(mutating = false, error = "Could not kick device. The hub is out of reach.") }
      } catch (e: HubException.Rejected) {
        _ui.update { it.copy(mutating = false, error = e.detail ?: "Could not kick device.") }
      } catch (e: HubException.ServerError) {
        _ui.update { it.copy(mutating = false, error = e.detail ?: "Could not kick device.") }
      } catch (e: HubException) {
        repo.guard(e)
        _ui.update { it.copy(mutating = false, error = "Could not kick device.") }
      }
    }
  }
}
