package dev.agync.agenthub.data

import dev.agync.agenthub.model.AgentSeen
import dev.agync.agenthub.model.Anchor
import dev.agync.agenthub.model.ArtifactComment
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.ArtifactVersionInfo
import dev.agync.agenthub.model.RawArtifact
import dev.agync.agenthub.tendril.Markdown
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import dev.agync.agenthub.model.BrainEntry
import dev.agync.agenthub.model.ClaimedDevice
import dev.agync.agenthub.model.CreatePublicShareRequest
import dev.agync.agenthub.model.HubPublicShareSummary
import dev.agync.agenthub.model.HygieneFinding
import dev.agync.agenthub.model.IssuedPublicShare
import dev.agync.agenthub.model.PublicShareList
import dev.agync.agenthub.model.PublicSharePolicy
import dev.agync.agenthub.model.PublicSharePreflight
import dev.agync.agenthub.model.PublicShareSummary
import dev.agync.agenthub.model.QrMatrix
import dev.agync.agenthub.model.SearchHit
import dev.agync.agenthub.model.SearchKind
import dev.agync.agenthub.model.SearchResults
import dev.agync.agenthub.model.ArtifactSummary
import dev.agync.agenthub.model.ArtifactView
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskParent
import dev.agync.agenthub.model.AskThread
import dev.agync.agenthub.model.FollowUp
import dev.agync.agenthub.model.Nudge
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeReply
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.WaitingOn
import dev.agync.agenthub.model.ThreadEntry
import dev.agync.agenthub.model.ThreadRole
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.AskText
import dev.agync.agenthub.model.Enrolment
import dev.agync.agenthub.model.EndedSession
import dev.agync.agenthub.model.EventKind
import dev.agync.agenthub.model.FeedEvent
import dev.agync.agenthub.model.Grant
import dev.agync.agenthub.model.HubInfo
import dev.agync.agenthub.model.Member
import dev.agync.agenthub.model.Participant
import dev.agync.agenthub.model.PhoneDevice
import dev.agync.agenthub.model.ProjectSummary
import dev.agync.agenthub.model.Receipts
import dev.agync.agenthub.model.RelatedAsk
import dev.agync.agenthub.model.SealedArtifact
import dev.agync.agenthub.crypto.Envelope
import dev.agync.agenthub.model.SessionState
import dev.agync.agenthub.model.SessionSummary
import dev.agync.agenthub.model.Storage
import dev.agync.agenthub.model.StorageSegment
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * The hub the design board shows, in memory. It stands in for the real transport until the hub
 * contract lands, drives the screenshots and the tests, and runs the app with no hub at all.
 * Times are minutes before [base], so the board's 14:32 reads the same on any day.
 */
class SeededHub(
  private val clock: Clock,
  private val base: Instant = clock.instant(),
  private val thisPhone: String = "pixel-phone",
) : HubClient {
  /** Switches for the failure states the board draws. */
  @Volatile var reachable: Boolean = true
  @Volatile var revoked: Boolean = false
  @Volatile var version: String = "1.13.0"
  @Volatile var via: String? = "LAN"

  /** The refusal the next decision gets, as when someone else answered first. */
  @Volatile var refuseNext: Refusal? = null

  /** A hub that takes the call and never answers: for the callers that must not wait on it. */
  @Volatile var hangNow: Boolean = false
  @Volatile var hangDecide: Boolean = false

  /** Asks the hub turns down with a 4xx whenever they are answered, decided or admitted. */
  val rejectAsks: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private fun rejectIfMarked(id: String) {
    if (id in rejectAsks) throw HubException.Rejected(422, "not acceptable")
  }

  /** A hub that does not let a phone approve a joining machine, as when the operator reserves it for the web app. */
  @Volatile var refuseAdmitFromPhone: Boolean = false

  private val tickFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 8, replay = 0)
  override val ticks: Flow<Unit> = tickFlow.asSharedFlow()

  fun emitTick() = tickFlow.tryEmit(Unit)

  private fun ago(minutes: Long) = base.minus(Duration.ofMinutes(minutes))

  private val asks = mutableListOf(
    Ask(
      id = "7HQ2KD", kind = AskKind.Approval, agent = "feat-invoices", sentence = "Run the migration on staging",
      prose = "Applies 0042_invoice_totals to billing_staging. Alters 3 tables, about 18,000 rows. The down migration reverses it.",
      project = "billing-svc", tool = "claude", machine = "laptop", askedAt = ago(11),
      deadline = base.plus(Duration.ofMinutes(208)), onSilence = "Declined at 18:00",
      receipts = Receipts("feat-invoices", 48, null, "migration-plan.md", 3, "7HQ2KD"),
    ),
    Ask(
      id = "9MX4TB", kind = AskKind.Question, agent = "nightly", sentence = "Upgrade k3s to 1.31 tonight?",
      prose = "The upgrade drains each node in turn, so expect about 20 minutes of reduced capacity. I read the release notes; none of the removed APIs appear in our manifests.",
      project = "home-lab", tool = "gemini", machine = "build-box", askedAt = ago(24),
      answers = listOf("Yes, tonight", "Wait for the weekend"),
      receipts = Receipts("nightly", 12, "kv/upgrade-plan", null, null, "9MX4TB"),
      related = listOf(RelatedAsk("nightly", "Rotate the backup key?", "Answered: Yes", "Mon")),
    ),
    Ask(
      id = "JN3STU", kind = AskKind.Joining, agent = "studio-mac", sentence = "studio-mac wants to join the hub",
      askedAt = ago(42), tool = "opencode",
      enrolment = Enrolment("studio-mac", "studio-mac", "opencode", "macOS 15", "192.168.1.42", "Design work in space-a", listOf("space-a", "docs-site")),
      receipts = Receipts(eventId = "JN3STU"),
    ),
    Ask(
      id = "DS5REF", kind = AskKind.Question, agent = "docs-sweep", sentence = "Which section should the API reference live under?",
      prose = "Both fit. Reference keeps it next to the CLI pages; Guides puts it beside the tutorials.",
      project = "docs-site", tool = "opencode", machine = "desktop", askedAt = ago(112),
      answers = listOf("Reference (recommended)", "Guides"), receipts = Receipts("docs-sweep", 9, null, null, null, "DS5REF"),
    ),
  )

  private val answered = mutableListOf<FeedEvent>()

  /**
   * Asks answered earlier. The hub's Now lists only what waits, so these are reached by id, as an old answered ask is.
   * The release ask has a follow-up, a reply and a linked ask answered after it.
   */
  private val archive = mutableListOf(
    Ask(
      id = "RL14", kind = AskKind.Question, agent = "release-bot", sentence = "Cut 1.4 today?",
      prose = "All checks are green on main. #88 is the last open PR in the milestone.",
      project = "billing-svc", tool = "claude", machine = "laptop", askedAt = ago(34), answers = listOf("Cut it (recommended)", "Wait for #88"),
      receipts = Receipts("release-1-4", 12, null, null, null, "RL14", "release-1-4"),
      status = AskStatus.Answered, decidedAt = ago(30), decidedWith = "Cut it (recommended)", decidedBy = "human",
      followUps = listOf(FollowUp("U000", "wait for #88", ago(23), ago(22))),
    ),
    Ask(
      id = "RL15", kind = AskKind.Question, agent = "release-bot", sentence = "Cut without #89?",
      project = "billing-svc", tool = "claude", machine = "laptop", askedAt = ago(15), answers = listOf("yes", "no, wait for #89"),
      receipts = Receipts("release-1-4", 12, null, null, null, "RL15", "release-1-4"),
      status = AskStatus.Answered, decidedAt = ago(10), decidedWith = "yes", decidedBy = "human", parent = AskParent("RL14", "Cut 1.4 today?"),
    ),
  )

  private val families = mutableMapOf(
    "RL14" to listOf(
      ThreadEntry("T01", ThreadRole.Ask, "RL14", "release-bot", false, "Cut 1.4 today?", ago(34)),
      ThreadEntry("T02", ThreadRole.Answer, "RL14", "You", true, "Cut it (recommended)", ago(30)),
      ThreadEntry("T03", ThreadRole.FollowUp, "RL14", "You", true, "wait for #88", ago(23), ago(22)),
      ThreadEntry("T04", ThreadRole.Reply, "RL14", "release-bot", false, "holding, #88 lands about 2h", ago(21)),
      ThreadEntry("T05", ThreadRole.LinkedAsk, "RL15", "release-bot", false, "Cut without #89?", ago(15)),
      ThreadEntry("T06", ThreadRole.Answer, "RL15", "You", true, "yes", ago(10)),
    ),
  )

  /** Puts an ask in the archive, with its family when it has one, for a test or a screen that needs an old ask. */
  fun archive(ask: Ask, family: List<ThreadEntry>? = null) {
    archive += ask
    if (family != null) families[ask.parent?.id ?: ask.id] = family
  }

  /** A linked ask waits on Now, set apart from the default list since every screen counts the asks on it. */
  fun addLinkedAsk() {
    asks += Ask(
      id = "RL16", kind = AskKind.Question, agent = "release-bot", sentence = "Ship the release notes without #89?",
      prose = "#88 landed. #89 is still in review, about a day out.", project = "billing-svc", tool = "claude", machine = "laptop", askedAt = ago(2),
      answers = listOf("yes", "no, wait for #89"), receipts = Receipts("release-1-4", 12, null, null, null, "RL16", "release-1-4"),
      parent = AskParent("RL14", "Cut 1.4 today?"),
    )
  }

  /** A question whose body is markdown, as agents write them: a bold lead, a table and a closing line. Not on the default list. */
  fun addMarkdownAsk() {
    asks += Ask(
      id = "MD1", kind = AskKind.Question, agent = "claude-b2be859f", sentence = "#1780 stall move, Q10/10: --to equal to the source node",
      prose = MARKDOWN_BODY, project = "Roundhouse", tool = "rmcp", machine = "nibbler", askedAt = ago(3),
      answers = listOf("a: refuse, point at rollout / place --device (recommended)", "b: allow a same-node card move"),
      receipts = Receipts("claude-b2be859f", 12, null, null, null, "MD1", "claude-b2be859f"),
    )
  }

  /** The follow-ups the phone sent, as the hub got them: ask, body and key. */
  val followUpsPosted = mutableListOf<Triple<String, String, String>>()

  /** Asks whose session was pruned: the hub refuses a follow-up on them. */
  val prunedAsks: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private val followUpKeys = mutableMapOf<String, String>()

  /** The nudges the phone sent, as the hub got them. */
  data class NudgePost(val askId: String, val ask: NudgeAsk, val note: String?, val key: String)

  val nudgesPosted = mutableListOf<NudgePost>()

  /** Asks at their deadline and closing: the hub refuses a nudge on them. */
  val closingAsks: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private val nudgeKeys = mutableMapOf<String, String>()

  /** An open question or approval says who it waits on, as a hub that knows nudges does. */
  private fun view(a: Ask): Ask = if (a.waiting && (a.kind == AskKind.Question || a.kind == AskKind.Approval) && a.waitingOn == null) a.copy(waitingOn = WaitingOn.Human) else a

  private fun addToThread(a: Ask, entry: ThreadEntry) {
    val root = a.parent?.id ?: a.id
    families[root] = (families[root] ?: generic(a)) + entry
  }

  override suspend fun nudge(askId: String, ask: NudgeAsk, note: String?, idempotencyKey: String): String {
    gate()
    nudgeKeys[idempotencyKey]?.let { return it }
    val a = find(askId)?.let(::view) ?: throw HubException.Rejected(404, "no ask $askId")
    val word = if (a.kind == AskKind.Approval) "approval" else "question"
    if (a.kind != AskKind.Question && a.kind != AskKind.Approval) throw HubException.Rejected(400, "$word $askId is an enrolment and has no agent to nudge")
    if (!a.waiting) throw HubException.Rejected(409, "$word $askId is already resolved; nothing waits on a nudge")
    if (askId in closingAsks) throw HubException.Rejected(409, "$word $askId reached its deadline and is closing")
    if (askId in prunedAsks) throw HubException.Rejected(409, "the session $askId was asked in was pruned; nothing would read this")
    if (a.waitingOn == WaitingOn.Agent) throw HubException.Rejected(409, "$word $askId already has a nudge with no reply yet")
    val id = "NU%03d".format(nudgesPosted.size + 1)
    val text = note?.trim()?.takeIf { it.isNotEmpty() }
    nudgeKeys[idempotencyKey] = id
    nudgesPosted += NudgePost(askId, ask, text, idempotencyKey)
    val n = Nudge(id, ask, text, clock.instant())
    replace(a.copy(waitingOn = WaitingOn.Agent, nudge = n))
    addToThread(a, ThreadEntry(id, ThreadRole.Nudge, askId, "You", true, text.orEmpty(), n.at, nudgeAsk = ask))
    return id
  }

  /** The hub gives a nudge to the agent: its delivered time is set from now. */
  fun deliverNudges(askId: String) {
    val a = find(askId) ?: return
    val n = a.nudge ?: return
    replace(a.copy(nudge = n.copy(deliveredAt = n.deliveredAt ?: clock.instant())))
    families.entries.toList().forEach { (root, list) ->
      families[root] = list.map { if (it.role == ThreadRole.Nudge && it.id == n.eventId && it.deliveredAt == null) it.copy(deliveredAt = clock.instant()) else it }
    }
  }

  /** The agent answers its newest nudge and hands the ask back, as `ask_respond` does for context and relevant. */
  fun respond(askId: String, respond: Respond, body: String?) {
    val a = find(askId) ?: return
    val n = a.nudge ?: return
    val reply = NudgeReply(respond, body, clock.instant(), "RP%03d".format(families.values.sumOf { l -> l.count { it.role == ThreadRole.Reply } } + 1))
    replace(a.copy(waitingOn = WaitingOn.Human, nudge = n.copy(reply = reply)))
    addToThread(a, ThreadEntry(reply.eventId, ThreadRole.Reply, askId, a.agent, false, body.orEmpty(), reply.at, respond = respond))
  }

  /** The agent withdraws the ask: it is resolved, with [by] and the [reason]. It is quiet: nothing goes in the feed. */
  fun withdraw(askId: String, reason: String, by: String) {
    val a = find(askId) ?: return
    val at = clock.instant()
    // The real hub lists only what waits, so a withdrawn ask is reached by id, as an old one is.
    asks.removeAll { it.id == askId }
    archive += a.copy(status = AskStatus.Withdrawn, decidedAt = at, decidedWith = reason, decidedBy = by, waitingOn = null)
    addToThread(a, ThreadEntry("WD-$askId", ThreadRole.Answer, askId, by, false, "Withdrawn: $reason", at))
  }

  private fun find(id: String): Ask? = asks.firstOrNull { it.id == id } ?: archive.firstOrNull { it.id == id }

  private fun replace(a: Ask) {
    val i = asks.indexOfFirst { it.id == a.id }
    if (i >= 0) asks[i] = a else archive[archive.indexOfFirst { it.id == a.id }] = a
  }

  /** The hub gives a follow-up to the agent: its Delivered time is set from now. */
  fun deliverFollowUps(askId: String) {
    val a = find(askId) ?: return
    replace(a.copy(followUps = a.followUps.map { it.copy(deliveredAt = it.deliveredAt ?: clock.instant()) }))
    families.entries.toList().forEach { (root, list) ->
      families[root] = list.map { if (it.role == ThreadRole.FollowUp && it.askId == askId && it.deliveredAt == null) it.copy(deliveredAt = clock.instant()) else it }
    }
  }

  private val feed = mutableListOf(
    FeedEvent("E1", EventKind.Asked, "nightly", "asks: Upgrade k3s to 1.31 tonight?", "gemini", "build-box", ago(24), "home-lab", waitingOnYou = true, askId = "9MX4TB"),
    FeedEvent("E2", EventKind.Published, "nightly", "published Backup report", "gemini", "build-box", ago(52), "home-lab"),
    FeedEvent("E3", EventKind.Noted, "nightly/verify", "noted: 14 of 14 snapshots restore cleanly", "gemini", "build-box", ago(61), "home-lab"),
    FeedEvent("E4", EventKind.Started, "nightly", "started nightly/verify", "gemini", "build-box", ago(90), "home-lab"),
    FeedEvent("E5", EventKind.Finished, "upgrade-dns", "finished: Pi-hole moved to the new node", "claude", "laptop", ago(197), "home-lab"),
    FeedEvent("E6", EventKind.Captured, "You", "captured: Try Longhorn for the media volume", at = ago(330), project = "home-lab"),
    FeedEvent("E7", EventKind.Published, "docs-sweep", "published Docs sweep report", "opencode", "desktop", ago(80), "docs-site"),
    FeedEvent("E8", EventKind.Published, "feat-invoices", "published release notes v2", "claude", "laptop", ago(4), "billing-svc"),
    FeedEvent("E9", EventKind.Finished, "feat-invoices", "finished: tests green on staging", "claude", "laptop", ago(11), "billing-svc"),
    FeedEvent("E10", EventKind.Noted, "feat-invoices", "noted: migration 0042 is additive", "claude", "laptop", ago(32), "billing-svc"),
    FeedEvent("E11", EventKind.Started, "feat-invoices/tests", "started session feat-invoices/tests", "claude", "laptop", ago(40), "billing-svc"),
    FeedEvent("E12", EventKind.Noted, "fix-rounding", "noted: rounding fixed for tax lines", "claude", "laptop", ago(120), "billing-svc"),
    FeedEvent("E14", EventKind.Finished, "fix-rounding", "finished: lint clean", "claude", "laptop", ago(150), "billing-svc"),
    FeedEvent("E13", EventKind.Published, "docs-sweep", "published API reference draft", "opencode", "desktop", ago(95), "docs-site"),
  )

  private fun session(
    id: String, name: String, project: String, state: SessionState, events: Int, bytes: Long, minutes: Long,
    parent: String? = null, who: List<Participant>, started: Long = minutes + 60, anchor: Anchor? = null, brain: Int = 0,
  ) = SessionSummary(id, name, project, parent, state, events, bytes, who, ago(minutes), ago(started), anchor, brain)

  private val claudeLaptop = Participant("claude", "laptop", ago(11))
  private val sessions = mutableListOf(
    session(
      "01JDQ7RT", "feat-invoices", "billing-svc", SessionState.Live, 48, 4_100_000, 14, who = listOf(claudeLaptop, Participant("opencode", "desktop", ago(36))),
      started = 74, brain = 7,
      anchor = Anchor("implement", "claude", ago(30), "Totals are computed in the service; the migration adds the columns. Tests pass against a copy of staging.", listOf("Get approval for the staging migration", "Run it, then the smoke tests")),
    ),
    session("01JDQ8AA", "feat-invoices/tests", "billing-svc", SessionState.Live, 9, 300_000, 6, "feat-invoices", listOf(claudeLaptop)),
    session("01JDQ8AB", "feat-invoices/migrations", "billing-svc", SessionState.Ended, 14, 220_000_000, 40, "feat-invoices", listOf(claudeLaptop)),
    session("01JDQ5FR", "fix-rounding", "billing-svc", SessionState.Idle, 22, 610_000, 120, who = listOf(claudeLaptop)),
    session("01JDM1IE", "invoice-export", "billing-svc", SessionState.Ended, 6, 90_000, 60L * 24 * 1, who = listOf(Participant("gemini", "build-box"))),
    session("01JDQ9NI", "nightly", "home-lab", SessionState.Live, 12, 1_200_000, 31, who = listOf(Participant("gemini", "build-box", ago(24)))),
    session("01JDQ9NV", "nightly/verify", "home-lab", SessionState.Ended, 5, 80_000, 8, "nightly", listOf(Participant("gemini", "build-box"))),
    session("01JDP2UD", "upgrade-dns", "home-lab", SessionState.Ended, 31, 70_000_000, 197, who = listOf(claudeLaptop)),
    session("01JDP3DC", "dns-cleanup", "home-lab", SessionState.Ended, 11, 120_000_000, 60L * 30, who = listOf(claudeLaptop)),
    session("01JDQ2DS", "docs-sweep", "docs-site", SessionState.Idle, 9, 940_000, 80, who = listOf(Participant("opencode", "desktop"))),
  )

  private fun artifact(
    id: String, name: String, project: String, tool: String, version: Int, kb: Long, minutes: Long, comments: Int = 0, live: Boolean = false, protectedFlag: Boolean = false,
    kind: ArtifactKind = ArtifactKind.Html, description: String = "", label: String? = null,
  ) = ArtifactSummary(id, name, project, tool, version, kb * 1000, ago(minutes), comments, live, protectedFlag, kind, description, label)

  private val artifacts =
    mutableListOf(
      artifact(
        "ar1", "migration-plan.md", "billing-svc", "claude", 4, 4, 1, 2, kind = ArtifactKind.Markdown, label = "schedule added",
        description = "Moves invoice totals into two stored columns and backfills them in batches. Staging first, production after a 24 hour soak.",
      ),
      artifact("ar2", "Backup report", "home-lab", "gemini", 1, 18, 52, live = true, description = "Last night's backup run: two disks, one skipped share."),
      artifact("ar3", "Docs sweep report", "docs-site", "opencode", 1, 22, 80),
      artifact("ar4", "q3-roadmap.html", "space-a", "claude", 2, 31, 60L * 24, protectedFlag = true, description = "Plans for the third quarter, kept sealed."),
      artifact("ar5", "k3s upgrade plan", "home-lab", "gemini", 2, 6, 60L * 24 * 2, kind = ArtifactKind.Markdown),
    ) + (1..9).map {
      artifact("ar-old$it", listOf("dns notes", "node inventory", "invoice schema", "restore drill", "tax export", "runbook", "style guide", "release notes", "cost review")[it - 1],
        listOf("home-lab", "home-lab", "billing-svc", "home-lab", "billing-svc", "home-lab", "docs-site", "docs-site", "infra-notes")[it - 1], "claude", 1 + it % 3, 3L + it * 2, 60L * 24 * (3 + it), protectedFlag = it == 6)
    }

  private val projectsList = listOf(
    ProjectSummary("home-lab", false, 1, 0, 1_800_000, ago(13), 4, 6),
    ProjectSummary("billing-svc", false, 1, 1, 6_200_000, ago(11), 5, 3),
    ProjectSummary("docs-site", false, 0, 1, 940_000, ago(60), 1, 2),
    ProjectSummary("space-a", true, 0, 0, 120_000, ago(60L * 24), 0, 1),
    ProjectSummary("infra-notes", false, 0, 0, 48_000, ago(60L * 24 * 12), 0, 1),
  )

  private fun gate() {
    if (!reachable) throw HubException.Unreachable()
    if (revoked) throw HubException.Unpaired()
  }

  /** The web address the hub reports, when it reports one. */
  @Volatile var webUrl: String? = null

  private fun infoNow() = HubInfo("home hub", version, via, listOf(PhoneDevice(thisPhone, true), PhoneDevice("tablet", false)), webUrl)

  override suspend fun info(): HubInfo = gate().let { infoNow() }

  override suspend fun now(): NowSnapshot {
    gate()
    if (hangNow) kotlinx.coroutines.awaitCancellation()
    val live = sessions.filter { it.state == SessionState.Live }
    return NowSnapshot(
      info = infoNow(),
      asOf = clock.instant(),
      asks = asks.map(::view),
      recent = feed.filter { it.kind != EventKind.Asked && it.kind != EventKind.Started }.take(12),
      live = live,
      answeredToday = answered.toList(),
    )
  }

  /** Puts an ask on the hub, as an agent posting one would. */
  fun post(ask: Ask) {
    asks += ask
  }

  override suspend fun ask(id: String): Ask {
    gate()
    return find(id)?.let(::view) ?: throw HubException.Unreachable("no ask $id")
  }

  override suspend fun followUp(askId: String, body: String, idempotencyKey: String) {
    gate()
    if (followUpKeys[idempotencyKey] != null) return
    val a = find(askId) ?: throw HubException.Rejected(404, "no ask $askId")
    if (a.waiting) throw HubException.Rejected(409, "the ask is open: answer it instead")
    if (askId in prunedAsks) throw HubException.Rejected(409, "the session was pruned. Nothing would read this.")
    val id = "U%03d".format(followUpsPosted.size + 1)
    followUpKeys[idempotencyKey] = id
    followUpsPosted += Triple(askId, body, idempotencyKey)
    val f = FollowUp(id, body, clock.instant())
    replace(a.copy(followUps = a.followUps + f))
    val root = a.parent?.id ?: a.id
    families[root] = (families[root] ?: generic(a)) + ThreadEntry(id, ThreadRole.FollowUp, askId, "You", true, body, f.at)
  }

  private fun generic(a: Ask): List<ThreadEntry> =
    listOfNotNull(
      ThreadEntry("${a.id}-0", ThreadRole.Ask, a.id, a.agent, false, a.sentence, a.askedAt),
      a.decidedAt?.let { ThreadEntry("${a.id}-1", if (a.kind == AskKind.Approval) ThreadRole.Decision else ThreadRole.Answer, a.id, "You", true, a.decidedWith ?: AskText.outcome(a.status), it) },
    ) + a.followUps.map { ThreadEntry(it.id, ThreadRole.FollowUp, a.id, "You", true, it.body, it.at, it.deliveredAt) }

  override suspend fun thread(askId: String): AskThread {
    gate()
    val a = find(askId) ?: throw HubException.Rejected(404, "no ask $askId")
    val root = a.parent?.id ?: a.id
    return AskThread(root, families[root] ?: generic(a))
  }

  private fun close(id: String, status: AskStatus, text: String, kind: EventKind) {
    val i = asks.indexOfFirst { it.id == id }
    if (i < 0) return
    val a = asks[i]
    asks[i] = a.copy(status = status, decidedAt = clock.instant(), decidedWith = text, decidedBy = "human")
    answered += FeedEvent("done-$id", kind, "You", text, at = clock.instant(), project = a.project, askId = id)
  }

  private fun refuseIfSet() {
    refuseNext?.let { r -> refuseNext = null; throw HubException.Refused(r) }
  }

  override suspend fun answer(askId: String, text: String) {
    gate()
    refuseIfSet()
    rejectIfMarked(askId)
    val a = asks.firstOrNull { it.id == askId }
    if (a == null || !a.waiting) throw HubException.Refused(Refusal.AnsweredElsewhere(clock.instant(), null))
    close(askId, AskStatus.Answered, "answered ${a.agent}: $text", EventKind.Answered)
  }

  override suspend fun decide(askId: String, approve: Boolean, note: String?) {
    gate()
    if (hangDecide) kotlinx.coroutines.awaitCancellation()
    refuseIfSet()
    rejectIfMarked(askId)
    val a = asks.firstOrNull { it.id == askId }
    if (a == null || !a.waiting) throw HubException.Refused(Refusal.AnsweredElsewhere(clock.instant(), null))
    close(askId, if (approve) AskStatus.Approved else AskStatus.Declined, "${if (approve) "approved" else "declined"} ${a.agent}: ${a.sentence}", EventKind.Approved)
  }

  override suspend fun admit(askId: String, approve: Boolean, name: String, grants: Set<String>) {
    gate()
    refuseIfSet()
    rejectIfMarked(askId)
    if (refuseAdmitFromPhone) throw HubException.NotAllowed("enrol approve")
    val a = asks.firstOrNull { it.id == askId } ?: throw HubException.Refused(Refusal.AnsweredElsewhere(clock.instant(), null))
    close(askId, if (approve) AskStatus.Admitted else AskStatus.TurnedAway, "${if (approve) "admitted" else "turned away"} $name", EventKind.Approved)
    if (approve) members.add(Member(name, tools = listOfNotNull(a.enrolment?.firstAgent), firstSeen = clock.instant(), grants = grants.map { Grant(it, clock.instant()) }))
    members.removeAll { it.pending && it.name == a.enrolment?.machine }
  }

  override suspend fun projects(): List<ProjectSummary> = gate().let { projectsList }

  override suspend fun feed(project: String): List<FeedEvent> = gate().let { feed.filter { it.project == project }.sortedByDescending { it.at } }

  override suspend fun sessions(project: String): List<SessionSummary> = gate().let { sessions.filter { it.project == project } }

  override suspend fun session(id: String): SessionSummary = gate().let { sessions.firstOrNull { it.id == id || it.name == id } ?: throw HubException.Rejected(404, "no session $id") }

  override suspend fun endSession(id: String) {
    gate()
    val i = sessions.indexOfFirst { it.id == id }
    if (i >= 0) sessions[i] = sessions[i].copy(state = SessionState.Ended)
  }

  override suspend fun artifacts(): List<ArtifactSummary> = gate().let {
    artifacts
      .map { a -> a.copy(publicSharesCount = activePublicShareCount(a.id)) }
      .sortedByDescending { it.at }
  }

  /** What each seeded artifact had in each version: the migration plan grows a section and loses a question between v3 and v4. */
  private fun source(s: ArtifactSummary, version: Int): String =
    when {
      s.id == "ar1" ->
        buildString {
          append("# Migration plan: invoice totals\n\n## Goal\n\nStore invoice totals so reports stop summing line items.\n\n## Steps\n\n")
          append("Migration 0042 adds total_cents and tax_cents to invoices.\n\n")
          append(if (version >= 3) "It backfills them from line items in batches of 2,000, with 200 ms between batches.\n\n" else "It backfills them from line items in one pass.\n\n")
          append("## Rollback\n\nThe down migration restores the view and drops the columns.")
          if (version >= 4) append(" It takes under a minute on staging.")
          append("\n\n")
          if (version >= 4) append("## Schedule\n\nStaging on Tuesday, production after a 24 hour soak.\n") else append("## Open questions\n\nShould the backfill pause when the search index is busy?\n")
        }
      s.kind == ArtifactKind.Markdown -> "# ${s.name}\n\n## Plan\n\nUpgrade one node at a time.\n\n## Checks\n\nDrain, upgrade, uncordon, then wait for ready.\n"
      else -> SAMPLE_HTML
    }

  private val labels = mapOf("ar1" to listOf("first draft", "one pass", "batches", "schedule added"))

  private val comments =
    mutableMapOf(
      "ar1" to mutableListOf(
        ArtifactComment("c1", "you", ago(8), "Do the batches pause between runs? Staging shares the disk with the search index.", "backfills them from line items in batches of 2,000"),
        ArtifactComment("c2", "claude", ago(5), "Yes, 200 ms between batches.", null),
      ),
    )

  /** The comments the phone posted, as the hub got them: artifact, body, anchor quote and the version it was made on. */
  val posted = mutableListOf<List<String?>>()

  override suspend fun artifact(id: String, version: Int?): ArtifactView {
    gate()
    val s = artifacts.first { it.id == id }
    val shown = version ?: (if (s.id == "ar1") s.version - 1 else s.version).coerceAtLeast(1)
    val label = labels[id]?.getOrNull(shown - 1)
    if (s.protected) {
      return ArtifactView(s, version ?: s.version, s.version, s.at, "", emptyList(), SealedArtifact(PROTECTED_ENVELOPE, PROTECTED_CIPHERTEXT), s.kind, s.description, null)
    }
    val text = source(s, shown)
    val page = if (s.kind == ArtifactKind.Markdown) Markdown.page(s.name, text) else text
    return ArtifactView(
      summary = s, shownVersion = shown, latestVersion = s.version, latestAt = s.at, html = page,
      comments = comments[id].orEmpty().toList(), kind = s.kind, description = s.description, label = label, source = text,
    )
  }

  override suspend fun artifactVersions(id: String): List<ArtifactVersionInfo> {
    gate()
    val s = artifacts.first { it.id == id }
    return (1..s.version).map { v -> ArtifactVersionInfo(v, labels[id]?.getOrNull(v - 1), if (v == s.version) s.description else "", s.at.minusSeconds(3600L * (s.version - v) * 6), s.tool, s.bytes) }
  }

  override suspend fun artifactRaw(id: String, version: Int, protected: Boolean): RawArtifact {
    gate()
    val s = artifacts.first { it.id == id }
    if (s.protected) return RawArtifact(null, SealedArtifact(PROTECTED_ENVELOPE, PROTECTED_CIPHERTEXT))
    return RawArtifact(source(s, version), null)
  }

  override suspend fun postArtifactComment(id: String, body: String, anchor: JsonObject?, anchorVersion: Int?, idempotencyKey: String): ArtifactComment {
    gate()
    if (refuseComments) throw HubException.NotAllowed("comments")
    posted += listOf(id, body, (anchor?.get("quote") as? JsonPrimitive)?.content, anchorVersion?.toString(), idempotencyKey)
    return ArtifactComment("c${posted.size + 2}", "you", clock.instant(), body, (anchor?.get("quote") as? JsonPrimitive)?.content).also { comments.getOrPut(id) { mutableListOf() }.add(it) }
  }

  /** A hub that turns comments away, as one that does not allow them to a phone would. */
  @Volatile var refuseComments: Boolean = false

  private val members = mutableListOf(
    Member("studio-mac", pending = true, reason = "Design work in space-a", tools = listOf("opencode"), lastUsed = ago(42)),
    Member("laptop", tools = listOf("claude", "opencode"), live = 1, idle = 1, firstSeen = ago(60L * 24 * 53), lastUsed = ago(11),
      agentsSeen = listOf(AgentSeen("claude", "feat-invoices (live), fix-rounding (idle)", ago(11)), AgentSeen("opencode", "no session now", ago(60L * 24 * 2))),
      grants = listOf(Grant("space-a", ago(60L * 24 * 12)))),
    Member("desktop", tools = listOf("opencode"), live = 1, idle = 1),
    Member("build-box", tools = listOf("gemini"), live = 1),
  )

  override suspend fun members(): List<Member> = gate().let { members.toList() }

  override suspend fun storage(): Storage {
    gate()
    return Storage(
      2_400_000_000,
      listOf(
        StorageSegment("Session brains", 1_100_000_000, 0), StorageSegment("Artifacts", 530_000_000, 1),
        StorageSegment("Feed and index", 410_000_000, 2), StorageSegment("Knowledge bases", 360_000_000, 3),
      ),
      sessions.filter { it.state == SessionState.Ended }.map { EndedSession(it.name, it.project, it.bytes) },
    )
  }

  private val pruned = mutableMapOf<String, SessionSummary>()

  override suspend fun pruneEnded(): PruneUndo {
    gate()
    val gone = sessions.filter { it.state == SessionState.Ended }
    sessions.removeAll(gone)
    gone.forEach { pruned["undo-${it.id}"] = it }
    return PruneUndo(gone.map { "undo-${it.id}" }, clock.instant().plusSeconds(30))
  }

  override suspend fun pruneSession(id: String): PruneUndo {
    gate()
    val s = sessions.firstOrNull { it.id == id && it.state == SessionState.Ended } ?: return PruneUndo(emptyList(), null)
    sessions.remove(s)
    pruned["undo-${s.id}"] = s
    return PruneUndo(listOf("undo-${s.id}"), clock.instant().plusSeconds(30))
  }

  override suspend fun undoPrune(undo: PruneUndo) {
    gate()
    undo.tokens.forEach { t -> pruned.remove(t)?.let { sessions += it } }
  }

  override suspend fun captureIdea(project: String, text: String, link: String?) {
    gate()
    val id = "idea-${feed.size}"
    feed.add(0, FeedEvent(id, EventKind.Captured, "You", "captured: ${text.ifBlank { link.orEmpty() }}", at = clock.instant(), project = project))
    asks += Ask(id, AskKind.Idea, "You", text.ifBlank { link.orEmpty() }, prose = link, project = project, askedAt = clock.instant(), receipts = Receipts(eventId = id))
  }

  private fun closeIdea(id: String, status: AskStatus) {
    gate()
    refuseIfSet()
    val i = asks.indexOfFirst { it.id == id && it.kind == AskKind.Idea }
    if (i >= 0) asks[i] = asks[i].copy(status = status, decidedAt = clock.instant())
  }

  override suspend fun resolveIdea(id: String) = closeIdea(id, AskStatus.Resolved)

  override suspend fun clearIdea(id: String) = closeIdea(id, AskStatus.Cleared)

  /** The notes added to ideas, newest last, for tests and the debug build. */
  val ideaNotes = mutableListOf<Pair<String, String>>()

  override suspend fun replyIdea(id: String, text: String) {
    gate()
    ideaNotes += id to text
  }

  private val brain = mapOf(
    ("nightly" to "/kv/upgrade-plan") to "plan: upgrade k3s to 1.31\nnodes: drain one at a time, about 20 minutes of reduced capacity\nchecked: none of the removed APIs appear in our manifests\nrollback: the 1.30 snapshot taken at 22:00",
  )

  override suspend fun search(query: String): SearchResults {
    gate()
    val q = query.trim().lowercase()
    if (q.isEmpty()) return SearchResults(emptyList(), false)
    val feedHits = feed.filter { it.text.lowercase().contains(q) }.map { e ->
      SearchHit(SearchKind.Feed, e.askId ?: e.id, e.project, e.text, e.text, e.at, by = e.who)
    }
    val artifactHits = artifacts.filter { it.name.lowercase().contains(q) && !it.protected }.map { a ->
      SearchHit(SearchKind.Artifact, a.id, a.project, a.name, "${a.name}, version ${a.version}", a.at, by = a.tool)
    }
    val brainHits = brain.filter { (_, v) -> v.lowercase().contains(q) }.map { (k, v) ->
      SearchHit(SearchKind.Brain, k.second, null, k.second, v.lineSequence().first(), null, session = k.first, sessionName = k.first)
    }
    return SearchResults(feedHits + artifactHits + brainHits, false)
  }

  override suspend fun brainEntry(session: String, path: String): BrainEntry? {
    gate()
    return brain[session to path]?.let { BrainEntry(path, "key", it.length.toLong(), it) }
  }

  /** The newest event each project's feed was marked seen up to. */
  val feedSeen = mutableMapOf<String, String>()

  /** A hub that turns the cursor away, for the test that the feed still shows. */
  @Volatile var refuseSeen: Boolean = false

  override suspend fun markFeedSeen(project: String, eventId: String) {
    gate()
    if (refuseSeen) throw HubException.NotAllowed("feed/seen")
    feedSeen[project] = eventId
  }

  /** How many times this phone asked the hub to unpair it, and a hub from before it could, which turns the call away. */
  @Volatile var unpairCalls: Int = 0
  @Volatile var refuseUnpair: Boolean = false

  override suspend fun unpairSelf() {
    gate()
    if (refuseUnpair) throw HubException.NotAllowed("devices/me")
    unpairCalls++
    revoked = true
  }

  /** Switches and fixtures for public Tendril shares. */
  @Volatile var publicSharesEnabled: Boolean = true
  @Volatile var publicSharesAvailable: Boolean = true
  @Volatile var publicSharesReason: String? = null
  @Volatile var refusePublicShares: Boolean = false
  @Volatile var publicSharesViewerUrl: String = "https://hub.agync.dev/open"
  val preflightFindings: MutableMap<String, List<HygieneFinding>> = mutableMapOf()
  val preflightTruncated: MutableSet<String> = mutableSetOf()
  val lastCreatePublicShareRequests: MutableList<Pair<String, CreatePublicShareRequest>> = mutableListOf()

  private val publicShares = mutableListOf(
    PublicShareSummary(
      shareId = "shr_seed0001",
      artifactId = "ar2",
      pinnedVersion = null,
      requireProtected = false,
      audience = "claim",
      maxDevices = 3,
      label = "Ops review",
      createdAt = ago(95),
      expiresAt = base.plus(Duration.ofDays(7)),
      revokedAt = null,
      activeSessions = 0,
      claimedDevices = listOf(
        ClaimedDevice("dev_seed0001", "review-laptop", base.minus(Duration.ofMinutes(40)).epochSecond, kicked = false),
      ),
    ),
  )

  private fun activePublicShareCount(artifactId: String): Int =
    publicShares.count { it.artifactId == artifactId && PublicSharePolicy.isActive(it.revokedAt, it.expiresAt, clock.instant()) }

  private fun totalActivePublicShares(): Int =
    publicShares.count { PublicSharePolicy.isActive(it.revokedAt, it.expiresAt, clock.instant()) }

  private fun gatePublicShares() {
    gate()
    if (refusePublicShares) throw HubException.NotAllowed("public-shares")
  }

  private fun projectIsConfidential(projectName: String): Boolean =
    projectsList.firstOrNull { it.name == projectName || it.id == projectName }?.confidential == true

  override suspend fun publicSharePreflight(artifactId: String, version: Int?): PublicSharePreflight {
    gatePublicShares()
    val art = artifacts.firstOrNull { it.id == artifactId } ?: throw HubException.Rejected(404, "no artifact $artifactId")
    val resolved = version ?: art.version
    val confidential = projectIsConfidential(art.project)
    if (confidential && !art.protected) {
      return PublicSharePreflight(
        eligible = false,
        blockedReason = "Plain public shares are forbidden on confidential projects. Encrypt this artifact first.",
        protected = false,
        confidential = true,
        resolvedVersion = resolved,
        skipped = true,
        skipReason = "confidential_plain",
        findings = emptyList(),
        findingsTruncated = false,
      )
    }
    if (art.protected) {
      return PublicSharePreflight(
        eligible = true,
        blockedReason = null,
        protected = true,
        confidential = confidential,
        resolvedVersion = resolved,
        skipped = true,
        skipReason = "protected",
        findings = emptyList(),
        findingsTruncated = false,
      )
    }
    val findings = preflightFindings[artifactId].orEmpty()
    return PublicSharePreflight(
      eligible = true,
      blockedReason = null,
      protected = false,
      confidential = confidential,
      resolvedVersion = resolved,
      skipped = false,
      skipReason = null,
      findings = findings,
      findingsTruncated = artifactId in preflightTruncated,
    )
  }

  override suspend fun artifactPublicShares(artifactId: String): PublicShareList<PublicShareSummary> {
    gatePublicShares()
    return PublicShareList(
      enabled = publicSharesEnabled,
      available = publicSharesAvailable,
      reason = publicSharesReason,
      viewerUrl = publicSharesViewerUrl,
      activeTotal = totalActivePublicShares(),
      maxActive = PublicSharePolicy.MAX_ACTIVE_DEFAULT,
      shares = publicShares.filter { it.artifactId == artifactId }.toList(),
    )
  }

  override suspend fun createPublicShare(artifactId: String, request: CreatePublicShareRequest): IssuedPublicShare {
    gatePublicShares()
    if (!publicSharesEnabled || !publicSharesAvailable) {
      throw HubException.ServerError(503, publicSharesReason ?: "Public shares are unavailable on this hub.")
    }
    val check = publicSharePreflight(artifactId, request.pinVersion)
    if (!check.eligible) {
      throw HubException.Rejected(403, check.blockedReason ?: "This artifact cannot be shared publicly.")
    }
    val label = request.label.orEmpty().trim()
    PublicSharePolicy.validateLabel(label)?.let { throw HubException.Rejected(400, it) }
    val audience = if (request.audience == "claim") "claim" else "any"
    val maxDevices = if (audience == "claim") (request.maxDevices ?: PublicSharePolicy.DEFAULT_MAX_DEVICES) else null
    if (maxDevices != null && maxDevices !in 1..PublicSharePolicy.MAX_DEVICES_CAP) {
      throw HubException.Rejected(400, "Device limit must be between 1 and ${PublicSharePolicy.MAX_DEVICES_CAP}.")
    }
    if (totalActivePublicShares() >= PublicSharePolicy.MAX_ACTIVE_DEFAULT) {
      throw HubException.Rejected(409, "Active public share limit reached (64).")
    }
    lastCreatePublicShareRequests += artifactId to request
    val now = clock.instant()
    val id = "shr_seed%04d".format(publicShares.size + 1)
    val expiresAt = request.ttlSecs?.let { now.plusSeconds(it) }
    val row = PublicShareSummary(
      shareId = id,
      artifactId = artifactId,
      pinnedVersion = request.pinVersion,
      requireProtected = check.protected || check.confidential,
      audience = audience,
      maxDevices = maxDevices,
      label = label,
      createdAt = now,
      expiresAt = expiresAt,
      revokedAt = null,
      activeSessions = 0,
      claimedDevices = emptyList(),
    )
    publicShares.add(0, row)
    val uri = "tendril://share?v=2&sid=$id&host=agent-hub"
    return IssuedPublicShare(
      shareId = id,
      url = "$publicSharesViewerUrl#$uri",
      tendrilUri = uri,
      qr = SEEDED_QR,
      pinnedVersion = request.pinVersion,
      resolvedVersion = check.resolvedVersion,
      requireProtected = row.requireProtected,
      audience = audience,
      maxDevices = maxDevices,
      label = label,
      createdAt = now,
      expiresAt = expiresAt,
      warnings = emptyList(),
    )
  }

  override suspend fun revokePublicShare(artifactId: String, shareId: String) {
    gatePublicShares()
    val idx = publicShares.indexOfFirst { it.artifactId == artifactId && it.shareId == shareId && it.revokedAt == null }
    if (idx < 0) throw HubException.Rejected(404, "no active public share $shareId")
    publicShares[idx] = publicShares[idx].copy(revokedAt = clock.instant())
  }

  override suspend fun kickPublicShareDevice(artifactId: String, shareId: String, deviceId: String) {
    gatePublicShares()
    val idx = publicShares.indexOfFirst { it.artifactId == artifactId && it.shareId == shareId && it.revokedAt == null }
    if (idx < 0) throw HubException.Rejected(404, "no active public share $shareId")
    val row = publicShares[idx]
    publicShares[idx] = row.copy(
      claimedDevices = row.claimedDevices.map { if (it.deviceId == deviceId) it.copy(kicked = true) else it },
    )
  }

  override suspend fun hubPublicShares(): PublicShareList<HubPublicShareSummary> {
    gatePublicShares()
    val rows = publicShares.map { s ->
      val art = artifacts.firstOrNull { it.id == s.artifactId }
      HubPublicShareSummary(
        shareId = s.shareId,
        projectId = art?.project.orEmpty(),
        artifactId = s.artifactId,
        artifactTitle = art?.name ?: s.artifactId,
        pinnedVersion = s.pinnedVersion,
        currentVersion = art?.version ?: 1,
        requireProtected = s.requireProtected,
        audience = s.audience,
        maxDevices = s.maxDevices,
        label = s.label,
        createdAt = s.createdAt,
        expiresAt = s.expiresAt,
        revokedAt = s.revokedAt,
        activeSessions = s.activeSessions,
        claimedDevices = s.claimedDevices,
      )
    }
    return PublicShareList(
      enabled = publicSharesEnabled,
      available = publicSharesAvailable,
      reason = publicSharesReason,
      viewerUrl = publicSharesViewerUrl,
      activeTotal = totalActivePublicShares(),
      maxActive = PublicSharePolicy.MAX_ACTIVE_DEFAULT,
      shares = rows,
    )
  }

  override suspend fun revokeAllPublicShares(): Int {
    gatePublicShares()
    val now = clock.instant()
    var count = 0
    for (i in publicShares.indices) {
      if (PublicSharePolicy.isActive(publicShares[i].revokedAt, publicShares[i].expiresAt, now)) {
        publicShares[i] = publicShares[i].copy(revokedAt = now)
        count++
      }
    }
    return count
  }

  companion object {
    /** A deterministic 21x21 finder-and-data matrix for seeded screenshots and tests. */
    val SEEDED_QR = QrMatrix(
      21,
      "M0 0h7v1H0zM8 0h1v1H8zM10 0h2v1H10zM14 0h7v1H14z" +
        "M0 1h1v1H0zM6 1h1v1H6zM9 1h2v1H9zM14 1h1v1H14zM20 1h1v1H20z" +
        "M0 2h1v1H0zM2 2h3v1H2zM6 2h1v1H6zM8 2h1v1H8zM11 2h1v1H11zM14 2h1v1H14zM16 2h3v1H16zM20 2h1v1H20z" +
        "M0 3h1v1H0zM2 3h3v1H2zM6 3h1v1H6zM10 3h2v1H10zM14 3h1v1H14zM16 3h3v1H16zM20 3h1v1H20z" +
        "M0 4h1v1H0zM2 4h3v1H2zM6 4h1v1H6zM8 4h2v1H8zM14 4h1v1H14zM16 4h3v1H16zM20 4h1v1H20z" +
        "M0 5h1v1H0zM6 5h1v1H6zM9 5h3v1H9zM14 5h1v1H14zM20 5h1v1H20z" +
        "M0 6h7v1H0zM8 6h1v1H8zM10 6h1v1H10zM12 6h1v1H12zM14 6h7v1H14z" +
        "M8 8h2v1H8zM11 8h3v1H11zM16 8h2v1H16z" +
        "M0 9h3v1H0zM5 9h2v1H5zM9 9h2v1H9zM13 9h2v1H13zM17 9h3v1H17z" +
        "M1 10h2v1H1zM4 10h3v1H4zM8 10h4v1H8zM14 10h2v1H14zM18 10h3v1H18z" +
        "M0 11h2v1H0zM5 11h2v1H5zM10 11h3v1H10zM15 11h2v1H15zM19 11h2v1H19z" +
        "M2 12h4v1H2zM8 12h2v1H8zM12 12h3v1H12zM17 12h2v1H17z" +
        "M0 14h7v1H0zM8 14h3v1H8zM13 14h2v1H13zM17 14h3v1H17z" +
        "M0 15h1v1H0zM6 15h1v1H6zM9 15h2v1H9zM14 15h3v1H14zM19 15h2v1H19z" +
        "M0 16h1v1H0zM2 16h3v1H2zM6 16h1v1H6zM8 16h2v1H8zM12 16h2v1H12zM16 16h3v1H16z" +
        "M0 17h1v1H0zM2 17h3v1H2zM6 17h1v1H6zM10 17h3v1H10zM15 17h2v1H15zM18 17h3v1H18z" +
        "M0 18h1v1H0zM2 18h3v1H2zM6 18h1v1H6zM9 18h2v1H9zM13 18h3v1H13zM17 18h2v1H17z" +
        "M0 19h1v1H0zM6 19h1v1H6zM8 19h3v1H8zM12 19h2v1H12zM16 19h4v1H16z" +
        "M0 20h7v1H0zM9 20h2v1H9zM13 20h3v1H13zM18 20h3v1H18z",
    )

    /** Sealed by the web app's own crypto module with [PROTECTED_PASSWORD]: a cross-implementation vector. */
    const val PROTECTED_PASSWORD = "correct horse battery"
    val PROTECTED_ENVELOPE = Envelope("AES-256-GCM", "PBKDF2-HMAC-SHA256", 600000, "4lflaJENhdz7CimJUxk1jg==", "Leh1Ru+RyJYwvLS/")
    const val PROTECTED_CIPHERTEXT = "pIRdNLp+Cyigh5bjda8kUBz3L4lfZD9o/svINTWnB+JGcwamxz6x8+M2GG5+FFyOyMwRW/R07I0meOg7gYM7I2LtWTwOJUJaClTPJg=="

    val SAMPLE_HTML = """
      <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
      <style>body{font:16px/1.6 system-ui,sans-serif;margin:0;padding:4px 56px 24px 16px;color:#151B17;background:#FBFCFA}
      h1{font-size:24px;margin:12px 0 8px}h2{font-size:18px;margin:20px 0 6px}table{width:100%;border-collapse:collapse;font-size:14px}
      th,td{text-align:left;padding:8px 6px 8px 0;border-bottom:1px solid #D3DAD2}@media(prefers-color-scheme:dark){body{background:#161B18;color:#E4EAE5}th,td{border-color:#29312C}}</style></head>
      <body><h1>Staging migration: invoice totals</h1><p>Version 3</p><h2>What changes</h2>
      <p>Migration 0042 adds total_cents and tax_cents to invoices, backfills them from line items in batches of 2,000, and drops the old view.</p>
      <h2>Tables touched</h2><table><tr><th>Table</th><th>Change</th><th>Rows</th></tr>
      <tr><td>invoices</td><td>2 columns</td><td>11,204</td></tr><tr><td>line_items</td><td>index</td><td>6,881</td></tr>
      <tr><td>invoice_view</td><td>dropped</td><td>0</td></tr></table>
      <h2>Rollback</h2><p>The down migration restores the view and drops the columns. It takes under a minute on staging.</p></body></html>
    """.trimIndent()
  }
}

/** An agent's body as written: bold, inline code, a three-column table, then a closing line. */
const val MARKDOWN_BODY: String =
  "**What:** the operator names the node the stall is already on (e.g. to change cards).\n\n" +
    "| Option | Behaviour | Trade-off |\n|---|---|---|\n" +
    "| a | Refuse; point at `rh rollout` (same cards, new spec) or `rh model place --device` (other cards) | Clear; a move is always between nodes |\n" +
    "| b | Allow a same-node card move | Both copies compete for one node's memory, so it's really a replace and usually won't fit |\n\n" +
    "**Recommend (a).**"
