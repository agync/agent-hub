package dev.agync.agenthub.model

import java.time.Instant

/** One redacted disclosure warning from the pre-share hygiene scanner. */
data class HygieneFinding(
  val category: String,
  val line: Int,
  val snippet: String,
)

/** Policy and disclosure check result before creating a public share. */
data class PublicSharePreflight(
  val eligible: Boolean,
  val blockedReason: String?,
  val protected: Boolean,
  val confidential: Boolean,
  val resolvedVersion: Int,
  val skipped: Boolean,
  val skipReason: String?,
  val findings: List<HygieneFinding>,
  val findingsTruncated: Boolean,
)

/** A device that claimed a slot on a limited-devices (`claim`) public share. */
data class ClaimedDevice(
  val deviceId: String,
  val name: String?,
  /** Unix epoch seconds as reported by the share host. */
  val claimedAt: Long,
  val kicked: Boolean,
)

/** One public Tendril share listed on an artifact. */
data class PublicShareSummary(
  val shareId: String,
  val artifactId: String,
  val pinnedVersion: Int?,
  val requireProtected: Boolean,
  val audience: String,
  val maxDevices: Int?,
  val label: String,
  val createdAt: Instant?,
  val expiresAt: Instant?,
  val revokedAt: Instant?,
  val activeSessions: Int,
  val claimedDevices: List<ClaimedDevice>,
)

/** One public Tendril share listed hub-wide on Hub > Public shares. */
data class HubPublicShareSummary(
  val shareId: String,
  val projectId: String,
  val artifactId: String,
  val artifactTitle: String,
  val pinnedVersion: Int?,
  val currentVersion: Int,
  val requireProtected: Boolean,
  val audience: String,
  val maxDevices: Int?,
  val label: String,
  val createdAt: Instant?,
  val expiresAt: Instant?,
  val revokedAt: Instant?,
  val activeSessions: Int,
  val claimedDevices: List<ClaimedDevice>,
)

/** Envelope returned by both the per-artifact and hub-wide public-share listings. */
data class PublicShareList<T>(
  val enabled: Boolean,
  val available: Boolean,
  val reason: String?,
  val viewerUrl: String,
  val activeTotal: Int,
  val maxActive: Int,
  val shares: List<T>,
)

/** One horizontal run of dark QR modules starting at ([x], [y]) with width [width]. */
data class QrRun(val x: Int, val y: Int, val width: Int)

/** The QR code SVG path sent by the hub (`M{x} {y}h{w}v1H{x}z`). */
data class QrMatrix(val size: Int, val path: String) {
  fun runs(): List<QrRun> = QrPath.parseRuns(path)
}

/** Parses the hub's compact row-run QR SVG path into rectangles for a Compose Canvas. */
object QrPath {
  private val runPattern = Regex("""M(\d+)\s+(\d+)h(\d+)v1H\d+z""")

  fun parseRuns(path: String): List<QrRun> {
    if (path.isBlank()) return emptyList()
    return runPattern.findAll(path).mapNotNull { m ->
      val x = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
      val y = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
      val w = m.groupValues[3].toIntOrNull() ?: return@mapNotNull null
      if (w <= 0) null else QrRun(x, y, w)
    }.toList()
  }
}

/**
 * A newly minted public share, returned once with its full viewer URL.
 * Never persist [url] or [tendrilUri] on disk.
 */
data class IssuedPublicShare(
  val shareId: String,
  val url: String,
  val tendrilUri: String,
  val qr: QrMatrix?,
  val pinnedVersion: Int?,
  val resolvedVersion: Int,
  val requireProtected: Boolean,
  val audience: String,
  val maxDevices: Int?,
  val label: String,
  val createdAt: Instant?,
  val expiresAt: Instant?,
  val warnings: List<String>,
)

/** Parameters sent to `POST /api/v1/artifacts/{id}/public-shares`. */
data class CreatePublicShareRequest(
  val pinVersion: Int? = null,
  val ttlSecs: Long? = PublicSharePolicy.DEFAULT_TTL_SECS,
  val audience: String = "any",
  val maxDevices: Int? = null,
  val label: String? = null,
)

/** Shared constants, validation, and display formatting for public Tendril shares. */
object PublicSharePolicy {
  const val DEFAULT_TTL_SECS: Long = 7L * 24L * 60L * 60L
  const val DEFAULT_MAX_DEVICES: Int = 3
  const val MAX_DEVICES_CAP: Int = 16
  const val MAX_LABEL_BYTES: Int = 64
  const val MAX_ACTIVE_DEFAULT: Int = 64

  val TTL_PRESETS: List<Pair<Long?, String>> = listOf(
    3_600L to "1 hour",
    86_400L to "24 hours",
    604_800L to "7 days",
    2_592_000L to "30 days",
    null to "No expiry",
  )

  fun isExpired(expiresAt: Instant?, now: Instant): Boolean =
    expiresAt != null && !expiresAt.isAfter(now)

  fun isActive(revokedAt: Instant?, expiresAt: Instant?, now: Instant): Boolean =
    revokedAt == null && !isExpired(expiresAt, now)

  /** Returns an error message when [raw] exceeds 64 UTF-8 bytes, otherwise null. */
  fun validateLabel(raw: String): String? {
    val trimmed = raw.trim()
    val bytes = trimmed.toByteArray(Charsets.UTF_8).size
    return if (bytes > MAX_LABEL_BYTES) "Label must be $MAX_LABEL_BYTES bytes or shorter." else null
  }

  /** Parses a claimed-device limit in `1..16`, or returns null when invalid. */
  fun validateMaxDevices(raw: String): Int? {
    val parsed = raw.trim().toIntOrNull() ?: return null
    return parsed.takeIf { it in 1..MAX_DEVICES_CAP }
  }

  fun versionText(pinnedVersion: Int?, currentVersion: Int? = null): String = when {
    pinnedVersion != null -> "v$pinnedVersion"
    currentVersion != null -> "latest (v$currentVersion)"
    else -> "latest"
  }

  fun audienceText(audience: String, claimedDevices: List<ClaimedDevice>, maxDevices: Int?): String {
    if (audience == "claim") {
      val activeCount = claimedDevices.count { !it.kicked }
      val cap = maxDevices ?: DEFAULT_MAX_DEVICES
      return "Claimed $activeCount/$cap"
    }
    return "Anyone"
  }
}
