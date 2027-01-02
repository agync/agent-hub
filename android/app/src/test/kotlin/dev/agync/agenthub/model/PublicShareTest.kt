package dev.agync.agenthub.model

import dev.agync.agenthub.data.SeededHub
import dev.agync.agenthub.tendril.HubJson
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicShareTest {
  private val now = Instant.parse("2027-01-02T12:00:00Z")

  @Test fun `QrPath parses compact run commands and ignores malformed input`() {
    val runs = QrPath.parseRuns("M0 0h7v1H0zM8 0h2v1H8zM1 10h3v1H1z")
    assertEquals(
      listOf(QrRun(0, 0, 7), QrRun(8, 0, 2), QrRun(1, 10, 3)),
      runs,
    )
    assertTrue(QrPath.parseRuns("").isEmpty())
    assertTrue(QrPath.parseRuns("not-a-path").isEmpty())
    assertTrue(QrPath.parseRuns("M0 0h0v1H0z").isEmpty())

    val seeded = SeededHub.SEEDED_QR.runs()
    assertTrue(seeded.isNotEmpty())
    assertTrue(seeded.all { it.x >= 0 && it.y >= 0 && it.width > 0 && it.x + it.width <= SeededHub.SEEDED_QR.size })
  }

  @Test fun `PublicSharePolicy validates UTF-8 label bytes and device limits`() {
    assertNull(PublicSharePolicy.validateLabel("a".repeat(64)))
    assertNotNull(PublicSharePolicy.validateLabel("a".repeat(65)))
    // 22 3-byte UTF-8 chars = 66 bytes, over the 64-byte cap even though length is 22.
    assertNotNull(PublicSharePolicy.validateLabel("\u2603".repeat(22)))
    assertNull(PublicSharePolicy.validateLabel("\u2603".repeat(21)))

    assertNull(PublicSharePolicy.validateMaxDevices("0"))
    assertNull(PublicSharePolicy.validateMaxDevices("17"))
    assertNull(PublicSharePolicy.validateMaxDevices("abc"))
    assertEquals(1, PublicSharePolicy.validateMaxDevices("1"))
    assertEquals(16, PublicSharePolicy.validateMaxDevices(" 16 "))
  }

  @Test fun `PublicSharePolicy checks active state and formats version and audience`() {
    assertTrue(PublicSharePolicy.isActive(null, null, now))
    assertTrue(PublicSharePolicy.isActive(null, now.plusSeconds(60), now))
    assertFalse(PublicSharePolicy.isActive(null, now, now))
    assertFalse(PublicSharePolicy.isActive(null, now.minusSeconds(1), now))
    assertFalse(PublicSharePolicy.isActive(now.minusSeconds(10), null, now))

    assertEquals("v3", PublicSharePolicy.versionText(3, 5))
    assertEquals("latest (v5)", PublicSharePolicy.versionText(null, 5))
    assertEquals("latest", PublicSharePolicy.versionText(null, null))

    val devices = listOf(
      ClaimedDevice("d1", "laptop", 1_700_000_000L, kicked = false),
      ClaimedDevice("d2", "tablet", 1_700_000_100L, kicked = true),
    )
    assertEquals("Anyone", PublicSharePolicy.audienceText("any", devices, null))
    assertEquals("Claimed 1/3", PublicSharePolicy.audienceText("claim", devices, 3))
  }

  @Test fun `HubJson parses preflight, share lists, issued share, and artifact count`() {
    val preflightJson = Json.parseToJsonElement(
      """
      {
        "eligible": true,
        "blocked_reason": null,
        "protected": false,
        "confidential": false,
        "resolved_version": 4,
        "skipped": false,
        "skip_reason": null,
        "findings": [
          {"category": "home_path", "line": 12, "snippet": "path=/home/<user>/..."}
        ],
        "findings_truncated": true
      }
      """.trimIndent(),
    ).jsonObject
    val preflight = HubJson.publicSharePreflight(preflightJson)
    assertTrue(preflight.eligible)
    assertEquals(4, preflight.resolvedVersion)
    assertTrue(preflight.findingsTruncated)
    assertEquals(listOf(HygieneFinding("home_path", 12, "path=/home/<user>/...")), preflight.findings)

    val listJson = Json.parseToJsonElement(
      """
      {
        "enabled": true,
        "available": true,
        "reason": null,
        "viewer_url": "https://hub.example/open",
        "active_total": 1,
        "max_active": 64,
        "shares": [
          {
            "share_id": "shr_1",
            "project_id": "home-lab",
            "artifact_id": "ar2",
            "artifact_title": "Backup report",
            "pinned_version": null,
            "current_version": 3,
            "require_protected": false,
            "audience": "claim",
            "max_devices": 4,
            "label": "ops",
            "created_at": "2027-01-02T10:00:00Z",
            "expires_at": "2027-01-09T10:00:00Z",
            "revoked_at": null,
            "active_sessions": 1,
            "claimed_devices": [
              {"device_id": "dev_a", "name": "laptop", "claimed_at": 1700000000, "kicked": false}
            ]
          }
        ]
      }
      """.trimIndent(),
    ).jsonObject
    val list = HubJson.publicShareList(listJson, HubJson::hubPublicShareSummary)
    assertTrue(list.enabled && list.available)
    assertEquals(1, list.activeTotal)
    assertEquals(64, list.maxActive)
    val share = list.shares.single()
    assertEquals("Backup report", share.artifactTitle)
    assertEquals(3, share.currentVersion)
    assertNull(share.pinnedVersion)
    assertEquals(1_700_000_000L, share.claimedDevices.single().claimedAt)

    val issuedJson = Json.parseToJsonElement(
      """
      {
        "share_id": "shr_new",
        "url": "https://hub.example/open#tendril://share?v=2",
        "tendril_uri": "tendril://share?v=2",
        "qr": {"size": 21, "path": "M0 0h7v1H0z"},
        "pinned_version": 2,
        "resolved_version": 2,
        "require_protected": false,
        "audience": "any",
        "max_devices": null,
        "label": "demo",
        "created_at": "2027-01-02T12:00:00Z",
        "expires_at": null,
        "warnings": ["check host"]
      }
      """.trimIndent(),
    ).jsonObject
    val issued = HubJson.issuedPublicShare(issuedJson)!!
    assertEquals("shr_new", issued.shareId)
    assertEquals(21, issued.qr?.size)
    assertEquals(listOf("check host"), issued.warnings)
    assertNull(issued.expiresAt)

    val artifactJson = Json.parseToJsonElement(
      """
      {
        "id": "ar9",
        "title": "Demo",
        "project_id": "p1",
        "version": 2,
        "size_bytes": 120,
        "public_shares_count": 3
      }
      """.trimIndent(),
    ).jsonObject
    assertEquals(3, HubJson.artifact(artifactJson, now)?.publicSharesCount)
  }
}
