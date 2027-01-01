package dev.agync.agenthub.data

import dev.agync.agenthub.Fixtures
import dev.agync.agenthub.model.Anchor
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskParent
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.Enrolment
import dev.agync.agenthub.model.EventKind
import dev.agync.agenthub.model.FeedEvent
import dev.agync.agenthub.model.FollowUp
import dev.agync.agenthub.model.HubInfo
import dev.agync.agenthub.model.Nudge
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeReply
import dev.agync.agenthub.model.Participant
import dev.agync.agenthub.model.PhoneDevice
import dev.agync.agenthub.model.Receipts
import dev.agync.agenthub.model.RelatedAsk
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.SessionState
import dev.agync.agenthub.model.SessionSummary
import dev.agync.agenthub.model.WaitingOn
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class NowCacheTest {
  private val t1 = Instant.parse("2026-11-24T14:00:00Z")
  private val t2 = Instant.parse("2026-11-24T14:15:30.500Z")
  private val t3 = Instant.parse("2026-11-24T14:32:00.123456Z")

  private fun richSnapshot() =
    NowSnapshot(
      info = HubInfo(
        name = "home hub",
        version = "1.15.0",
        via = "LAN",
        phones = listOf(PhoneDevice("pixel-phone", true), PhoneDevice("tablet", false)),
        webUrl = "https://hub.example.com",
      ),
      asOf = t3,
      asks = listOf(
        Ask(
          id = "A1",
          kind = AskKind.Question,
          agent = "nightly",
          sentence = "Upgrade k3s to 1.31 tonight?",
          prose = "Drains each node in turn.",
          project = "home-lab",
          tool = "gemini",
          machine = "build-box",
          askedAt = t1,
          deadline = t3.plus(Duration.ofHours(2)),
          onSilence = "Declined at 16:32",
          answers = listOf("Yes, tonight", "Wait"),
          receipts = Receipts("sess-1", 12, "kv/plan", "art-1", 3, "EV1", "nightly"),
          status = AskStatus.Waiting,
          related = listOf(RelatedAsk("nightly", "Rotate key?", "Answered: Yes", "Mon")),
          followUps = listOf(FollowUp("fu-1", "Check logs first", t2, t3)),
          parent = AskParent("p-1", "Earlier ask"),
          waitingOn = WaitingOn.Human,
          nudge = Nudge(
            eventId = "nd-1",
            ask = NudgeAsk.Context,
            note = "More detail?",
            at = t1,
            actor = "human",
            deliveredAt = t2,
            reply = NudgeReply(Respond.Context, "Added context", t3, "rp-1"),
            queued = false,
          ),
        ),
        Ask(
          id = "A2",
          kind = AskKind.Joining,
          agent = "studio-mac",
          sentence = "studio-mac wants to join",
          askedAt = t1,
          tool = "opencode",
          enrolment = Enrolment(
            machine = "studio-mac",
            memberId = "m-1",
            firstAgent = "opencode",
            system = "macOS 15",
            from = "192.168.1.42",
            reason = "Design work",
            requestedProjects = listOf("space-a", "docs-site"),
          ),
          status = AskStatus.Admitted,
          decidedAt = t2,
          decidedWith = "Approved",
          decidedBy = "human",
          waitingOn = WaitingOn.Agent,
          nudge = Nudge("nd-2", NudgeAsk.Relevance, null, t2, queued = true),
        ),
        Ask(
          id = "A3",
          kind = AskKind.Idea,
          agent = "You",
          sentence = "Check disk layout",
          prose = "https://example.com/disks",
          project = "home-lab",
          askedAt = t1,
          status = AskStatus.Resolved,
        ),
        Ask(
          id = "A4",
          kind = AskKind.Approval,
          agent = "feat-invoices",
          sentence = "Run migration",
          askedAt = t1,
          status = AskStatus.ClosedAtDeadline,
          decidedAt = t3,
          decidedBy = "hub",
        ),
      ),
      recent = listOf(
        FeedEvent("ev-1", EventKind.Published, "writer", "Published guide", "claude", "laptop", t1, "docs-site", waitingOnYou = true, askId = "A1"),
        FeedEvent("ev-2", EventKind.Finished, "builder", "Build green", at = t2, project = "home-lab"),
        FeedEvent("ev-3", EventKind.Captured, "You", "Idea note", at = t3, project = "home-lab"),
      ),
      live = listOf(
        SessionSummary(
          id = "s-1",
          name = "feat-invoices",
          project = "billing-svc",
          parent = "root-sess",
          state = SessionState.Live,
          events = 48,
          bytes = 2048L,
          participants = listOf(Participant("claude", "laptop", t2)),
          lastActivity = t3,
          startedAt = t1,
          anchor = Anchor("verify", "claude", t2, "Running checks", listOf("lint", "test")),
          brainEntries = 7,
        ),
      ),
      answeredToday = listOf(
        FeedEvent("ev-4", EventKind.Answered, "human", "Answered k3s question", at = t2, project = "home-lab", askId = "A1"),
        FeedEvent("ev-5", EventKind.Approved, "human", "Approved migration", at = t3, project = "billing-svc"),
      ),
    )

  @Test fun `round-trips full snapshot, webUrl and lastVia`() {
    val snap = richSnapshot()
    val encoded = NowCache.encode(snap, "Tailnet")
    val decoded = requireNotNull(NowCache.decode(encoded))
    assertEquals(snap, decoded.snapshot)
    assertEquals("Tailnet", decoded.lastVia)
    assertEquals("https://hub.example.com", decoded.snapshot.info.webUrl)

    val trailing = snap.copy(info = snap.info.copy(webUrl = "https://hub.example.com/"))
    assertEquals("https://hub.example.com", requireNotNull(NowCache.decode(NowCache.encode(trailing, null))).snapshot.info.webUrl)

    val badScheme = snap.copy(info = snap.info.copy(webUrl = "javascript:alert(1)"))
    assertNull(requireNotNull(NowCache.decode(NowCache.encode(badScheme, null))).snapshot.info.webUrl)

    val withCreds = snap.copy(info = snap.info.copy(webUrl = "https://user:pass@hub.example.com"))
    assertNull(requireNotNull(NowCache.decode(NowCache.encode(withCreds, null))).snapshot.info.webUrl)
  }

  @Test fun `decode returns null on corrupt json or invalid schema`() {
    val valid = NowCache.encode(richSnapshot(), "LAN")
    assertNull(NowCache.decode(""))
    assertNull(NowCache.decode("{not json"))
    assertNull(NowCache.decode("{}"))
    assertNull(NowCache.decode(valid.replace("\"version\":1", "\"version\":99")))
    assertNull(NowCache.decode(valid.replace("\"Question\"", "\"UnknownKind\"")))
    assertNull(NowCache.decode(valid.replace(t3.toString(), "not-a-timestamp")))
  }

  @Test fun `cold start hydrates cached snapshot, overlays queued nudges, and transitions Connecting to Online`() = runTest {
    val store = MemoryStore()
    val rig = Fixtures.Rig(store = store, scope = backgroundScope)
    rig.repo.refresh()
    assertNotNull(store.get("nowcache.seeded-hub"))

    rig.seeded.reachable = false
    assertTrue(rig.repo.holdNudge(rig.repo.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }, NudgeAsk.Context, "why"))
    advanceTimeBy(HubRepository.HOLD.toMillis() + 1)
    runCurrent()

    val reopened = HubRepository(Fixtures.hub, rig.seeded, store, rig.clock, scope = backgroundScope)
    assertEquals(Connection.Connecting, reopened.state.value.connection)
    assertEquals("LAN", reopened.state.value.lastVia)
    assertEquals(4, reopened.state.value.snapshot!!.asks.size)
    val overlaid = reopened.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }
    assertEquals(WaitingOn.Agent, overlaid.waitingOn)
    assertTrue(overlaid.nudge!!.queued)

    rig.seeded.reachable = true
    reopened.refresh()
    assertEquals(Connection.Online, reopened.state.value.connection)
    assertTrue(reopened.state.value.nudges.isEmpty())
    val live = reopened.state.value.snapshot!!.asks.first { it.id == "9MX4TB" }
    assertEquals(WaitingOn.Agent, live.waitingOn)
    assertFalse(live.nudge!!.queued)

    val persisted = requireNotNull(NowCache.decode(store.get("nowcache.seeded-hub")!!))
    val cachedAsk = persisted.snapshot.asks.first { it.id == "9MX4TB" }
    assertEquals(WaitingOn.Agent, cachedAsk.waitingOn)
    assertFalse(cachedAsk.nudge!!.queued)
  }

  @Test fun `cold start offline preserves cached snapshot and sets lastConnected`() = runTest {
    val store = MemoryStore()
    val rig = Fixtures.Rig(store = store, scope = backgroundScope)
    rig.repo.refresh()

    rig.clock.at = Fixtures.now.plus(Duration.ofMinutes(15))
    rig.seeded.reachable = false
    val reopened = HubRepository(Fixtures.hub, rig.seeded, store, rig.clock, scope = backgroundScope)
    assertEquals(Connection.Connecting, reopened.state.value.connection)
    assertNotNull(reopened.state.value.snapshot)

    reopened.refresh()
    val offline = reopened.state.value.connection as Connection.Offline
    assertEquals(Fixtures.now.plus(Duration.ofMinutes(15)), offline.attemptedAt)
    assertEquals(Fixtures.now, offline.lastConnected)
    assertEquals("LAN", offline.lastVia)
    assertEquals(4, reopened.state.value.snapshot!!.asks.size)
  }

  @Test fun `unpaired hub skips cache on init, and Unpaired or close discard wipes it`() = runTest {
    val store = MemoryStore()
    val rig = Fixtures.Rig(store = store, scope = backgroundScope)
    rig.repo.refresh()
    assertNotNull(store.get("nowcache.seeded-hub"))

    val unpairedInit = HubRepository(Fixtures.hub.copy(unpaired = true), rig.seeded, store, rig.clock, scope = backgroundScope)
    assertEquals(Connection.Unpaired, unpairedInit.state.value.connection)
    assertNull(unpairedInit.state.value.snapshot)
    assertNull(unpairedInit.state.value.lastVia)

    rig.seeded.revoked = true
    rig.repo.refresh()
    assertEquals(Connection.Unpaired, rig.repo.state.value.connection)
    assertNull(store.get("nowcache.seeded-hub"))

    val second = Fixtures.Rig(scope = backgroundScope)
    second.repo.refresh()
    assertNotNull(second.store.get("nowcache.seeded-hub"))
    second.repo.close(discard = false)
    assertNotNull(second.store.get("nowcache.seeded-hub"))
    second.repo.close(discard = true)
    assertNull(second.store.get("nowcache.seeded-hub"))
  }
}
