package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.HubPublicShareSummary
import dev.agync.agenthub.model.PublicSharePolicy
import dev.agync.agenthub.ui.components.HubDialog
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.Dot
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.SectionLabel
import dev.agync.agenthub.ui.theme.SmallTopBar
import dev.agync.agenthub.ui.theme.StateWord
import dev.agync.agenthub.ui.theme.hairlineBottom
import dev.agync.agenthub.viewmodel.PublicSharesLoad
import dev.agync.agenthub.viewmodel.PublicSharesViewModel
import java.time.Instant

private sealed interface HubShareConfirm {
  data class Revoke(val artifactId: String, val shareId: String, val title: String) : HubShareConfirm

  data class Kick(val artifactId: String, val shareId: String, val deviceId: String, val deviceName: String) : HubShareConfirm

  data class RevokeAll(val count: Int) : HubShareConfirm
}

/** Hub > Public shares: lists all public Tendril links across projects with Kick, Revoke, and Revoke all. */
@Composable
fun PublicSharesScreen(
  vm: PublicSharesViewModel,
  fmt: Fmt,
  now: Instant,
  onBack: () -> Unit,
  onOpenArtifact: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val c = Hub.colors
  val load by vm.state.collectAsState()
  val notice by vm.notice.collectAsState()
  var confirm by remember { mutableStateOf<HubShareConfirm?>(null) }

  val ready = load as? PublicSharesLoad.Ready
  val subtitle = ready?.listing?.let {
    val cap = it.maxActive.takeIf { m -> m > 0 } ?: PublicSharePolicy.MAX_ACTIVE_DEFAULT
    "${it.activeTotal} of $cap active"
  }

  Box(modifier.fillMaxSize().background(c.bg)) {
    Column(Modifier.fillMaxSize()) {
      SmallTopBar("Public shares", subtitle = subtitle, onBack = onBack)
      notice?.let { msg ->
        Text(msg, style = Hub.type.meta.copy(color = c.ink), modifier = Modifier.fillMaxWidth().background(c.sunk).padding(horizontal = 16.dp, vertical = 10.dp))
      }
      when (val s = load) {
        PublicSharesLoad.Loading -> Text("Loading public shares.", style = Hub.type.meta.copy(color = c.ink2), modifier = Modifier.padding(16.dp))
        PublicSharesLoad.Unsupported -> Text(
          "Update your hub to manage public shares from this phone.",
          style = Hub.type.body.copy(color = c.ink2),
          modifier = Modifier.padding(16.dp),
        )
        PublicSharesLoad.Offline -> RetryNote("Public shares could not be loaded.", vm::reload)
        is PublicSharesLoad.Failed -> RetryNote(s.message, vm::reload)
        is PublicSharesLoad.Ready -> {
          val listing = s.listing
          val cap = listing.maxActive.takeIf { m -> m > 0 } ?: PublicSharePolicy.MAX_ACTIVE_DEFAULT
          Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (!listing.enabled || !listing.available) {
              SectionLabel("Public shares", note = "0 of $cap", topPadding = 12.dp)
              Text(
                listing.reason ?: "Public shares are unavailable on this hub.",
                style = Hub.type.body.copy(color = c.ink2),
                modifier = Modifier.padding(16.dp),
              )
            } else {
              val active = listing.shares.filter { PublicSharePolicy.isActive(it.revokedAt, it.expiresAt, now) }
              val inactive = listing.shares.filterNot { PublicSharePolicy.isActive(it.revokedAt, it.expiresAt, now) }
              val ordered = active + inactive
              SectionLabel(
                text = "Active shares",
                note = "${listing.activeTotal} of $cap",
                topPadding = 12.dp,
              )
              if (ordered.isEmpty()) {
                Text(
                  "No public shares are active. Open an artifact and choose Share to make one.",
                  style = Hub.type.body.copy(color = c.ink2),
                  modifier = Modifier.padding(16.dp),
                )
              } else {
                ordered.forEach { share ->
                  val isActive = PublicSharePolicy.isActive(share.revokedAt, share.expiresAt, now)
                  HubShareRow(
                    share = share,
                    isActive = isActive,
                    fmt = fmt,
                    now = now,
                    onOpenArtifact = { onOpenArtifact(share.artifactId) },
                    onRevoke = { confirm = HubShareConfirm.Revoke(share.artifactId, share.shareId, share.artifactTitle) },
                    onKick = { deviceId, deviceName -> confirm = HubShareConfirm.Kick(share.artifactId, share.shareId, deviceId, deviceName) },
                  )
                }
                if (active.isNotEmpty()) {
                  Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                    HubButton(
                      text = "Revoke all",
                      onClick = { confirm = HubShareConfirm.RevokeAll(active.size) },
                      kind = ButtonKind.Default,
                      size = ButtonSize.Normal,
                    )
                  }
                }
                Text(
                  "Revoking a share stops link access immediately and deletes no artifact bytes.",
                  style = Hub.type.meta.copy(color = c.ink2),
                  modifier = Modifier.padding(16.dp),
                )
              }
            }
          }
        }
      }
    }

    when (val pending = confirm) {
      null -> Unit
      is HubShareConfirm.Revoke -> HubDialog(
        title = "Revoke public link for ${pending.title}?",
        body = "Anyone holding this link loses access. The artifact itself is not deleted.",
        onDismiss = { confirm = null },
        dismissLabel = "Keep",
        confirmLabel = "Revoke",
        destructive = false,
        filled = false,
        onConfirm = {
          confirm = null
          vm.revoke(pending.artifactId, pending.shareId)
        },
      )
      is HubShareConfirm.Kick -> HubDialog(
        title = "Kick ${pending.deviceName}?",
        body = "This device loses access to the share. Other claimed devices keep access.",
        onDismiss = { confirm = null },
        dismissLabel = "Keep",
        confirmLabel = "Kick",
        destructive = false,
        filled = false,
        onConfirm = {
          confirm = null
          vm.kick(pending.artifactId, pending.shareId, pending.deviceId)
        },
      )
      is HubShareConfirm.RevokeAll -> HubDialog(
        title = "Revoke all ${pending.count} active public ${if (pending.count == 1) "share" else "shares"}?",
        body = "Every public link stops working immediately. No artifact bytes are deleted.",
        onDismiss = { confirm = null },
        dismissLabel = "Keep",
        confirmLabel = "Revoke all",
        destructive = false,
        filled = false,
        onConfirm = {
          confirm = null
          vm.revokeAll()
        },
      )
    }
  }
}

@Composable
private fun HubShareRow(
  share: HubPublicShareSummary,
  isActive: Boolean,
  fmt: Fmt,
  now: Instant,
  onOpenArtifact: () -> Unit,
  onRevoke: () -> Unit,
  onKick: (String, String) -> Unit,
) {
  val c = Hub.colors
  val meta = buildList {
    if (share.projectId.isNotBlank()) add(share.projectId)
    add(PublicSharePolicy.versionText(share.pinnedVersion, share.currentVersion))
    add(PublicSharePolicy.audienceText(share.audience, share.claimedDevices, share.maxDevices))
    add(expiryLabel(share.expiresAt, fmt, now))
    if (share.label.isNotBlank()) add(share.label.trim())
  }.joinToString(" · ")

  Column(
    Modifier.fillMaxWidth().hairlineBottom(c.line).padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
      Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        share.artifactTitle,
        style = Hub.type.bodyStrong.copy(color = c.ink, textDecoration = TextDecoration.Underline),
        modifier = Modifier
          .weight(1f, fill = false)
          .heightIn(min = 48.dp)
          .clickable(role = Role.Button, onClickLabel = "Open ${share.artifactTitle}", onClick = onOpenArtifact)
          .padding(vertical = 12.dp),
      )
      if (isActive) {
        StateWord("active", Dot.Live)
      } else {
        Text(if (share.revokedAt != null) "revoked" else "expired", style = Hub.type.monoSmall.copy(color = c.ink3))
      }
    }
    Text(meta, style = Hub.type.monoSmall.copy(color = c.ink2))
    if (isActive) {
      Box(Modifier.padding(top = 2.dp)) {
        HubButton("Revoke", onRevoke, kind = ButtonKind.Default, size = ButtonSize.Small)
      }
    }
    if (isActive && share.audience == "claim" && share.claimedDevices.isNotEmpty()) {
      ClaimedDevicesList(share.claimedDevices, onKick)
    }
  }
}
