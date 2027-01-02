package dev.agync.agenthub.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agync.agenthub.data.HubRepository
import dev.agync.agenthub.model.ArtifactExport
import dev.agync.agenthub.model.ClaimedDevice
import dev.agync.agenthub.model.ExportTarget
import dev.agync.agenthub.model.Fmt
import dev.agync.agenthub.model.IssuedPublicShare
import dev.agync.agenthub.model.PublicSharePolicy
import dev.agync.agenthub.model.PublicSharePreflight
import dev.agync.agenthub.model.PublicShareSummary
import dev.agync.agenthub.model.QrMatrix
import dev.agync.agenthub.ui.components.HubDialog
import dev.agync.agenthub.ui.components.HubSheet
import dev.agync.agenthub.ui.components.SettingsRow
import dev.agync.agenthub.ui.theme.ButtonKind
import dev.agync.agenthub.ui.theme.ButtonSize
import dev.agync.agenthub.ui.theme.G
import dev.agync.agenthub.ui.theme.Hub
import dev.agync.agenthub.ui.theme.HubButton
import dev.agync.agenthub.ui.theme.HubCheckbox
import dev.agync.agenthub.ui.theme.HubChip
import dev.agync.agenthub.ui.theme.HubField
import dev.agync.agenthub.ui.theme.HubIconButton
import dev.agync.agenthub.ui.theme.hairlineTop
import dev.agync.agenthub.viewmodel.ArtifactPublicShareController
import dev.agync.agenthub.viewmodel.ArtifactPublicShareUi
import dev.agync.agenthub.viewmodel.ArtifactShareLoad
import dev.agync.agenthub.viewmodel.ShareVersionMode
import java.time.Instant

private sealed interface ShareConfirm {
  data class Revoke(val shareId: String) : ShareConfirm

  data class Kick(val shareId: String, val deviceId: String, val deviceName: String) : ShareConfirm
}

/**
 * The artifact Share sheet: Public link (Tendril) at the top with full parity to the web app,
 * and Share file below to export the artifact bytes through Android's share sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArtifactShareSheet(
  repo: HubRepository,
  artifactId: String,
  artifactTitle: String,
  shownVersion: Int,
  liveDraft: Boolean,
  target: ExportTarget,
  fmt: Fmt,
  now: Instant,
  onDismiss: () -> Unit,
  onShareFile: () -> Unit,
  onCopy: (String, String) -> Unit,
  onShareText: (String, String) -> Boolean,
  onMessage: (String) -> Unit,
  onChanged: () -> Unit = {},
) {
  val scope = rememberCoroutineScope()
  val controller = remember(repo, artifactId, shownVersion, liveDraft) {
    ArtifactPublicShareController(repo, scope, artifactId, shownVersion, liveDraft, onChanged)
  }
  val ui by controller.ui.collectAsState()
  var confirm by remember { mutableStateOf<ShareConfirm?>(null) }
  val c = Hub.colors
  val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

  HubSheet("Share", onDismiss) {
    Column(
      Modifier
        .fillMaxWidth()
        .heightIn(max = maxHeight)
        .verticalScroll(rememberScrollState()),
    ) {
      PublicLinkSection(
        ui = ui,
        artifactTitle = artifactTitle,
        shownVersion = shownVersion,
        liveDraft = liveDraft,
        fmt = fmt,
        now = now,
        controller = controller,
        onCopy = { url ->
          onCopy("public share link", url)
          onMessage("Copied public link")
        },
        onShareText = { url ->
          if (!onShareText(artifactTitle, url)) {
            onMessage("No app could take the link.")
          }
        },
        onAskRevoke = { shareId -> confirm = ShareConfirm.Revoke(shareId) },
        onAskKick = { shareId, deviceId, name -> confirm = ShareConfirm.Kick(shareId, deviceId, name) },
      )
      Column(Modifier.padding(top = 8.dp).hairlineTop(c.line)) {
        SettingsRow(
          G.Share,
          "Share file",
          detail = AnnotatedString(ArtifactExport.menuLine(target)),
          onClick = onShareFile,
        )
      }
    }
  }

  when (val pending = confirm) {
    null -> Unit
    is ShareConfirm.Revoke -> HubDialog(
      title = "Revoke this public link?",
      body = "Anyone holding it loses access. The artifact itself is not deleted.",
      onDismiss = { confirm = null },
      dismissLabel = "Keep",
      confirmLabel = "Revoke",
      destructive = false,
      filled = false,
      onConfirm = {
        confirm = null
        controller.revoke(pending.shareId)
      },
    )
    is ShareConfirm.Kick -> HubDialog(
      title = "Kick ${pending.deviceName}?",
      body = "This device loses access to the share. Other claimed devices keep access.",
      onDismiss = { confirm = null },
      dismissLabel = "Keep",
      confirmLabel = "Kick",
      destructive = false,
      filled = false,
      onConfirm = {
        confirm = null
        controller.kick(pending.shareId, pending.deviceId)
      },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublicLinkSection(
  ui: ArtifactPublicShareUi,
  artifactTitle: String,
  shownVersion: Int,
  liveDraft: Boolean,
  fmt: Fmt,
  now: Instant,
  controller: ArtifactPublicShareController,
  onCopy: (String) -> Unit,
  onShareText: (String) -> Unit,
  onAskRevoke: (String) -> Unit,
  onAskKick: (String, String, String) -> Unit,
) {
  val c = Hub.colors
  val ready = ui.load as? ArtifactShareLoad.Ready
  Column(
    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
        "PUBLIC LINK (TENDRIL)",
        style = Hub.type.label.copy(color = c.ink2),
        modifier = Modifier.weight(1f),
      )
      if (ready != null) {
        val cap = ready.listing.maxActive.takeIf { it > 0 } ?: PublicSharePolicy.MAX_ACTIVE_DEFAULT
        Text("${ready.listing.activeTotal} of $cap", style = Hub.type.monoSmall.copy(color = c.ink2))
      }
    }

    when (val load = ui.load) {
      ArtifactShareLoad.Loading -> Text("Checking public share settings.", style = Hub.type.meta.copy(color = c.ink2))
      ArtifactShareLoad.Unsupported -> Text(
        "Update your hub to create and manage public links from this phone. You can still share this artifact as a file below.",
        style = Hub.type.meta.copy(color = c.ink2),
      )
      ArtifactShareLoad.Offline -> {
        Text("Public links need the hub, which is out of reach.", style = Hub.type.meta.copy(color = c.ink2))
        HubButton("Try again", controller::reloadAll, size = ButtonSize.Small)
      }
      is ArtifactShareLoad.Failed -> {
        Text(load.message, style = Hub.type.meta.copy(color = c.ink))
        HubButton("Try again", controller::reloadAll, size = ButtonSize.Small)
      }
      is ArtifactShareLoad.Ready -> {
        val listing = load.listing
        if (!listing.enabled || !listing.available) {
          Text(
            listing.reason ?: "Public shares are unavailable on this hub.",
            style = Hub.type.meta.copy(color = c.ink2),
          )
          return@Column
        }

        ui.created?.let { created ->
          CreatedPublicLinkCard(
            created = created,
            onCopy = { onCopy(created.url) },
            onShareText = { onShareText(created.url) },
          )
        }

        val preflight = ui.preflight
        if (preflight != null && !preflight.eligible) {
          Box(
            Modifier
              .fillMaxWidth()
              .background(c.sunk, RoundedCornerShape(4.dp))
              .border(1.dp, c.lineStrong, RoundedCornerShape(4.dp))
              .padding(12.dp),
          ) {
            Text(
              preflight.blockedReason ?: "Plain public shares are forbidden on confidential projects. Encrypt this artifact first.",
              style = Hub.type.meta.copy(color = c.ink),
            )
          }
        } else {
          ShareCreateForm(
            ui = ui,
            shownVersion = shownVersion,
            liveDraft = liveDraft,
            controller = controller,
          )
        }

        val active = listing.shares.filter { PublicSharePolicy.isActive(it.revokedAt, it.expiresAt, now) }
        if (active.isNotEmpty()) {
          Column(Modifier.padding(top = 8.dp).hairlineTop(c.line), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
              Text("ACTIVE PUBLIC LINKS", style = Hub.type.label.copy(color = c.ink2), modifier = Modifier.weight(1f))
              Text(active.size.toString(), style = Hub.type.monoSmall.copy(color = c.ink2))
            }
            active.forEach { share ->
              CompactShareRow(
                share = share,
                fmt = fmt,
                now = now,
                onRevoke = { onAskRevoke(share.shareId) },
                onKick = { deviceId, name -> onAskKick(share.shareId, deviceId, name) },
              )
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareCreateForm(
  ui: ArtifactPublicShareUi,
  shownVersion: Int,
  liveDraft: Boolean,
  controller: ArtifactPublicShareController,
) {
  val c = Hub.colors
  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Version", style = Hub.type.meta.copy(fontWeight = FontWeight.Medium, color = c.ink2))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HubChip("Latest version", ui.versionMode == ShareVersionMode.Latest, { controller.setVersionMode(ShareVersionMode.Latest) })
        if (liveDraft) {
          Text("Draft, not sealed (shares latest sealed)", style = Hub.type.meta.copy(color = c.ink3), modifier = Modifier.padding(vertical = 10.dp))
        } else {
          HubChip("Pin to v$shownVersion", ui.versionMode == ShareVersionMode.Pin, { controller.setVersionMode(ShareVersionMode.Pin) })
        }
      }
      if (ui.versionMode == ShareVersionMode.Latest) {
        Text("Updates automatically when a new version is sealed.", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink3))
      }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Expires", style = Hub.type.meta.copy(fontWeight = FontWeight.Medium, color = c.ink2))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PublicSharePolicy.TTL_PRESETS.forEach { (secs, label) ->
          HubChip(label, ui.ttlSecs == secs, { controller.setTtl(secs) })
        }
      }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Who can open", style = Hub.type.meta.copy(fontWeight = FontWeight.Medium, color = c.ink2))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HubChip("Anyone", ui.audience != "claim", { controller.setAudience("any") })
        HubChip("Limited devices", ui.audience == "claim", { controller.setAudience("claim") })
      }
    }

    if (ui.audience == "claim") {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Device limit (1 to ${PublicSharePolicy.MAX_DEVICES_CAP})", style = Hub.type.meta.copy(fontWeight = FontWeight.Medium, color = c.ink2))
        HubField(
          value = ui.maxDevicesText,
          onValueChange = controller::setMaxDevicesText,
          modifier = Modifier.fillMaxWidth(),
          description = "Device limit",
          textStyle = Hub.type.mono,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
      }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Label (optional)", style = Hub.type.meta.copy(fontWeight = FontWeight.Medium, color = c.ink2))
      HubField(
        value = ui.label,
        onValueChange = controller::setLabel,
        modifier = Modifier.fillMaxWidth(),
        hint = "Shared review",
        description = "Label",
      )
    }

    if (ui.preflightLoading) {
      Text("Checking this version before sharing.", style = Hub.type.meta.copy(color = c.ink2))
    }

    val preflight = ui.preflight
    if (preflight != null && preflight.findings.isNotEmpty()) {
      HygieneFindingsBox(preflight, ui.acknowledged, controller::setAcknowledged)
    }

    ui.error?.let { msg ->
      Text(msg, style = Hub.type.meta.copy(color = c.ink, fontWeight = FontWeight.Medium))
    }

    val needsAck = preflight != null && preflight.findings.isNotEmpty() && !ui.acknowledged
    val canCreate = !ui.creating && preflight != null && preflight.eligible && !needsAck
    HubButton(
      text = if (ui.creating) "Creating..." else "Create public link",
      onClick = controller::create,
      modifier = Modifier.fillMaxWidth(),
      kind = ButtonKind.Primary,
      size = ButtonSize.Large,
      enabled = canCreate,
    )
  }
}

@Composable
private fun HygieneFindingsBox(preflight: PublicSharePreflight, acknowledged: Boolean, onAckChange: (Boolean) -> Unit) {
  val c = Hub.colors
  Column(
    Modifier
      .fillMaxWidth()
      .background(c.accentBg, RoundedCornerShape(4.dp))
      .border(1.dp, c.lineStrong, RoundedCornerShape(4.dp))
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text("Check before sharing publicly", style = Hub.type.bodyStrong.copy(color = c.ink))
    Text(
      "Redacted excerpts from this version matched paths, local addresses, or token shapes.",
      style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2),
    )
    preflight.findings.forEach { f ->
      Column(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(4.dp)).padding(8.dp)) {
        Text("${f.category} · line ${f.line}", style = Hub.type.monoSmall.copy(color = c.ink2, fontWeight = FontWeight.Medium))
        if (f.snippet.isNotBlank()) {
          Text(f.snippet, style = Hub.type.monoSmall.copy(color = c.ink))
        }
      }
    }
    if (preflight.findingsTruncated) {
      Text("More findings omitted.", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
    }
    Row(
      Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .toggleable(value = acknowledged, role = Role.Checkbox, onValueChange = onAckChange)
        .padding(vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      HubCheckbox(acknowledged)
      Text("I checked these items and want to share publicly", style = Hub.type.meta.copy(color = c.ink), modifier = Modifier.weight(1f))
    }
  }
}

@Composable
private fun CreatedPublicLinkCard(created: IssuedPublicShare, onCopy: () -> Unit, onShareText: () -> Unit) {
  val c = Hub.colors
  Column(
    Modifier
      .fillMaxWidth()
      .background(c.sunk, RoundedCornerShape(4.dp))
      .border(1.dp, c.lineStrong, RoundedCornerShape(4.dp))
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Text("Public link ready", style = Hub.type.bodyStrong.copy(color = c.ink))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
        created.url,
        style = Hub.type.monoSmall.copy(color = c.ink),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      HubIconButton(G.Copy, "Copy public link", onCopy, glyphSize = 20.dp)
      HubIconButton(G.Share, "Share public link", onShareText, glyphSize = 20.dp)
    }
    created.qr?.let { qr ->
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        PublicShareQr(qr)
      }
    }
    created.warnings.forEach { w ->
      Text(w, style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
    }
    Text("Shown once. This hub does not store the link secret.", style = Hub.type.meta.copy(fontSize = 13.sp, color = c.ink2))
  }
}

/**
 * Draws the hub's QR module runs with a 4-module quiet zone on a fixed light ground so cameras scan it
 * reliably in both light and dark themes.
 */
@Composable
fun PublicShareQr(qr: QrMatrix, modifier: Modifier = Modifier) {
  val runs = remember(qr.path) { qr.runs() }
  val c = Hub.colors
  val quiet = 4f
  val span = qr.size + quiet * 2f
  val bg = Color(0xFFFBFCFA)
  val fg = Color(0xFF151B17)
  Canvas(
    modifier
      .size(184.dp)
      .background(bg, RoundedCornerShape(4.dp))
      .border(1.dp, c.line, RoundedCornerShape(4.dp))
      .semantics { contentDescription = "Public share link as a QR picture" },
  ) {
    if (qr.size <= 0 || runs.isEmpty()) return@Canvas
    val unit = size.minDimension / span
    val ox = (size.width - span * unit) / 2f
    val oy = (size.height - span * unit) / 2f
    runs.forEach { run ->
      drawRect(
        color = fg,
        topLeft = Offset(ox + (run.x + quiet) * unit, oy + (run.y + quiet) * unit),
        size = Size(run.width * unit, unit),
      )
    }
  }
}

@Composable
private fun CompactShareRow(
  share: PublicShareSummary,
  fmt: Fmt,
  now: Instant,
  onRevoke: () -> Unit,
  onKick: (String, String) -> Unit,
) {
  val c = Hub.colors
  val meta = buildList {
    add(PublicSharePolicy.versionText(share.pinnedVersion))
    add(PublicSharePolicy.audienceText(share.audience, share.claimedDevices, share.maxDevices))
    add(expiryLabel(share.expiresAt, fmt, now))
    if (share.label.isNotBlank()) add(share.label.trim())
  }.joinToString(" · ")
  Column(
    Modifier.fillMaxWidth().background(c.sunk, RoundedCornerShape(4.dp)).padding(10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(meta, style = Hub.type.monoSmall.copy(color = c.ink2), modifier = Modifier.weight(1f))
      HubButton("Revoke", onRevoke, kind = ButtonKind.Default, size = ButtonSize.Small)
    }
    if (share.audience == "claim" && share.claimedDevices.isNotEmpty()) {
      ClaimedDevicesList(share.claimedDevices, onKick)
    }
  }
}

@Composable
internal fun ClaimedDevicesList(devices: List<ClaimedDevice>, onKick: (String, String) -> Unit) {
  val c = Hub.colors
  Column(Modifier.fillMaxWidth().padding(top = 4.dp).hairlineTop(c.line), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    devices.forEach { device ->
      val name = device.name?.takeIf { it.isNotBlank() } ?: device.deviceId.take(10).ifBlank { "device" }
      Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(name, style = Hub.type.monoSmall.copy(color = if (device.kicked) c.ink3 else c.ink), modifier = Modifier.weight(1f))
        if (device.kicked) {
          Text("kicked", style = Hub.type.monoSmall.copy(color = c.ink3))
        } else {
          HubButton("Kick", { onKick(device.deviceId, name) }, kind = ButtonKind.Default, size = ButtonSize.Small)
        }
      }
    }
  }
}

internal fun expiryLabel(expiresAt: Instant?, fmt: Fmt, now: Instant): String {
  if (expiresAt == null) return "No expiry"
  return if (!expiresAt.isAfter(now)) "expired ${fmt.date(expiresAt)}" else "expires ${fmt.date(expiresAt)}"
}
