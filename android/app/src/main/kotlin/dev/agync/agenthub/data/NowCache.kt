package dev.agync.agenthub.data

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
import dev.agync.agenthub.model.WebAddress
import java.time.Instant
import kotlinx.serialization.Serializable

data class CachedNow(val snapshot: NowSnapshot, val lastVia: String?)

/**
 * Disk codec for the last Now snapshot and route seen for a hub, persisted via [StoreJson]
 * so cold starts can render metadata immediately while a fresh sync runs.
 */
object NowCache {
  private const val VERSION = 1

  fun encode(snapshot: NowSnapshot, lastVia: String?): String =
    StoreJson.encodeToString(StoredNow.serializer(), snapshot.toStored(lastVia))

  fun decode(raw: String): CachedNow? =
    runCatching {
      val stored = StoreJson.decodeFromString(StoredNow.serializer(), raw)
      if (stored.version != VERSION) return null
      stored.toCached()
    }.getOrNull()

  @Serializable
  private data class StoredNow(
    val version: Int = VERSION,
    val info: StoredHubInfo,
    val asOf: String,
    val asks: List<StoredAsk> = emptyList(),
    val recent: List<StoredFeedEvent> = emptyList(),
    val live: List<StoredSessionSummary> = emptyList(),
    val answeredToday: List<StoredFeedEvent> = emptyList(),
    val lastVia: String? = null,
  ) {
    fun toCached(): CachedNow =
      CachedNow(
        snapshot = NowSnapshot(
          info = info.toModel(),
          asOf = Instant.parse(asOf),
          asks = asks.map(StoredAsk::toModel),
          recent = recent.map(StoredFeedEvent::toModel),
          live = live.map(StoredSessionSummary::toModel),
          answeredToday = answeredToday.map(StoredFeedEvent::toModel),
        ),
        lastVia = lastVia,
      )
  }

  @Serializable
  private data class StoredHubInfo(
    val name: String,
    val version: String,
    val via: String? = null,
    val phones: List<StoredPhoneDevice> = emptyList(),
    val webUrl: String? = null,
  ) {
    fun toModel(): HubInfo =
      HubInfo(
        name = name,
        version = version,
        via = via,
        phones = phones.map(StoredPhoneDevice::toModel),
        webUrl = WebAddress.parse(webUrl),
      )
  }

  @Serializable
  private data class StoredPhoneDevice(val name: String, val thisPhone: Boolean) {
    fun toModel(): PhoneDevice = PhoneDevice(name = name, thisPhone = thisPhone)
  }

  @Serializable
  private data class StoredReceipts(
    val session: String? = null,
    val sessionEvents: Int? = null,
    val brainKey: String? = null,
    val artifact: String? = null,
    val artifactVersion: Int? = null,
    val eventId: String? = null,
    val sessionName: String? = null,
  ) {
    fun toModel(): Receipts =
      Receipts(
        session = session,
        sessionEvents = sessionEvents,
        brainKey = brainKey,
        artifact = artifact,
        artifactVersion = artifactVersion,
        eventId = eventId,
        sessionName = sessionName,
      )
  }

  @Serializable
  private data class StoredEnrolment(
    val machine: String,
    val memberId: String? = null,
    val firstAgent: String? = null,
    val system: String? = null,
    val from: String? = null,
    val reason: String? = null,
    val requestedProjects: List<String> = emptyList(),
  ) {
    fun toModel(): Enrolment =
      Enrolment(
        machine = machine,
        memberId = memberId,
        firstAgent = firstAgent,
        system = system,
        from = from,
        reason = reason,
        requestedProjects = requestedProjects,
      )
  }

  @Serializable
  private data class StoredRelatedAsk(
    val agent: String,
    val sentence: String,
    val outcome: String,
    val whenLabel: String,
  ) {
    fun toModel(): RelatedAsk = RelatedAsk(agent = agent, sentence = sentence, outcome = outcome, whenLabel = whenLabel)
  }

  @Serializable
  private data class StoredFollowUp(
    val id: String,
    val body: String,
    val at: String,
    val deliveredAt: String? = null,
  ) {
    fun toModel(): FollowUp =
      FollowUp(id = id, body = body, at = Instant.parse(at), deliveredAt = deliveredAt?.let(Instant::parse))
  }

  @Serializable
  private data class StoredAskParent(val id: String, val summary: String? = null) {
    fun toModel(): AskParent = AskParent(id = id, summary = summary)
  }

  @Serializable
  private data class StoredNudgeReply(
    val respond: String,
    val body: String? = null,
    val at: String,
    val eventId: String,
  ) {
    fun toModel(): NudgeReply =
      NudgeReply(respond = Respond.valueOf(respond), body = body, at = Instant.parse(at), eventId = eventId)
  }

  @Serializable
  private data class StoredNudge(
    val eventId: String,
    val ask: String,
    val note: String? = null,
    val at: String,
    val actor: String = "human",
    val deliveredAt: String? = null,
    val reply: StoredNudgeReply? = null,
    val queued: Boolean = false,
  ) {
    fun toModel(): Nudge =
      Nudge(
        eventId = eventId,
        ask = NudgeAsk.valueOf(ask),
        note = note,
        at = Instant.parse(at),
        actor = actor,
        deliveredAt = deliveredAt?.let(Instant::parse),
        reply = reply?.toModel(),
        queued = queued,
      )
  }

  @Serializable
  private data class StoredAsk(
    val id: String,
    val kind: String,
    val agent: String,
    val sentence: String,
    val prose: String? = null,
    val project: String? = null,
    val tool: String? = null,
    val machine: String? = null,
    val askedAt: String,
    val deadline: String? = null,
    val onSilence: String? = null,
    val answers: List<String> = emptyList(),
    val receipts: StoredReceipts = StoredReceipts(),
    val enrolment: StoredEnrolment? = null,
    val status: String = AskStatus.Waiting.name,
    val decidedAt: String? = null,
    val decidedWith: String? = null,
    val related: List<StoredRelatedAsk> = emptyList(),
    val decidedBy: String? = null,
    val followUps: List<StoredFollowUp> = emptyList(),
    val parent: StoredAskParent? = null,
    val waitingOn: String? = null,
    val nudge: StoredNudge? = null,
  ) {
    fun toModel(): Ask =
      Ask(
        id = id,
        kind = AskKind.valueOf(kind),
        agent = agent,
        sentence = sentence,
        prose = prose,
        project = project,
        tool = tool,
        machine = machine,
        askedAt = Instant.parse(askedAt),
        deadline = deadline?.let(Instant::parse),
        onSilence = onSilence,
        answers = answers,
        receipts = receipts.toModel(),
        enrolment = enrolment?.toModel(),
        status = AskStatus.valueOf(status),
        decidedAt = decidedAt?.let(Instant::parse),
        decidedWith = decidedWith,
        related = related.map(StoredRelatedAsk::toModel),
        decidedBy = decidedBy,
        followUps = followUps.map(StoredFollowUp::toModel),
        parent = parent?.toModel(),
        waitingOn = waitingOn?.let(WaitingOn::valueOf),
        nudge = nudge?.toModel(),
      )
  }

  @Serializable
  private data class StoredFeedEvent(
    val id: String,
    val kind: String,
    val who: String,
    val text: String,
    val tool: String? = null,
    val machine: String? = null,
    val at: String,
    val project: String? = null,
    val waitingOnYou: Boolean = false,
    val askId: String? = null,
  ) {
    fun toModel(): FeedEvent =
      FeedEvent(
        id = id,
        kind = EventKind.valueOf(kind),
        who = who,
        text = text,
        tool = tool,
        machine = machine,
        at = Instant.parse(at),
        project = project,
        waitingOnYou = waitingOnYou,
        askId = askId,
      )
  }

  @Serializable
  private data class StoredParticipant(
    val tool: String,
    val machine: String,
    val lastWrite: String? = null,
  ) {
    fun toModel(): Participant =
      Participant(tool = tool, machine = machine, lastWrite = lastWrite?.let(Instant::parse))
  }

  @Serializable
  private data class StoredAnchor(
    val phase: String,
    val by: String,
    val at: String,
    val summary: String,
    val steps: List<String> = emptyList(),
  ) {
    fun toModel(): Anchor =
      Anchor(phase = phase, by = by, at = Instant.parse(at), summary = summary, steps = steps)
  }

  @Serializable
  private data class StoredSessionSummary(
    val id: String,
    val name: String,
    val project: String,
    val parent: String? = null,
    val state: String,
    val events: Int,
    val bytes: Long,
    val participants: List<StoredParticipant> = emptyList(),
    val lastActivity: String,
    val startedAt: String? = null,
    val anchor: StoredAnchor? = null,
    val brainEntries: Int = 0,
  ) {
    fun toModel(): SessionSummary =
      SessionSummary(
        id = id,
        name = name,
        project = project,
        parent = parent,
        state = SessionState.valueOf(state),
        events = events,
        bytes = bytes,
        participants = participants.map(StoredParticipant::toModel),
        lastActivity = Instant.parse(lastActivity),
        startedAt = startedAt?.let(Instant::parse),
        anchor = anchor?.toModel(),
        brainEntries = brainEntries,
      )
  }

  private fun NowSnapshot.toStored(lastVia: String?): StoredNow =
    StoredNow(
      version = VERSION,
      info = info.toStored(),
      asOf = asOf.toString(),
      asks = asks.map { it.toStored() },
      recent = recent.map { it.toStored() },
      live = live.map { it.toStored() },
      answeredToday = answeredToday.map { it.toStored() },
      lastVia = lastVia,
    )

  private fun HubInfo.toStored(): StoredHubInfo =
    StoredHubInfo(
      name = name,
      version = version,
      via = via,
      phones = phones.map { StoredPhoneDevice(it.name, it.thisPhone) },
      webUrl = webUrl,
    )

  private fun Ask.toStored(): StoredAsk =
    StoredAsk(
      id = id,
      kind = kind.name,
      agent = agent,
      sentence = sentence,
      prose = prose,
      project = project,
      tool = tool,
      machine = machine,
      askedAt = askedAt.toString(),
      deadline = deadline?.toString(),
      onSilence = onSilence,
      answers = answers,
      receipts = receipts.toStored(),
      enrolment = enrolment?.toStored(),
      status = status.name,
      decidedAt = decidedAt?.toString(),
      decidedWith = decidedWith,
      related = related.map { StoredRelatedAsk(it.agent, it.sentence, it.outcome, it.whenLabel) },
      decidedBy = decidedBy,
      followUps = followUps.map { StoredFollowUp(it.id, it.body, it.at.toString(), it.deliveredAt?.toString()) },
      parent = parent?.let { StoredAskParent(it.id, it.summary) },
      waitingOn = waitingOn?.name,
      nudge = nudge?.toStored(),
    )

  private fun Receipts.toStored(): StoredReceipts =
    StoredReceipts(session, sessionEvents, brainKey, artifact, artifactVersion, eventId, sessionName)

  private fun Enrolment.toStored(): StoredEnrolment =
    StoredEnrolment(machine, memberId, firstAgent, system, from, reason, requestedProjects)

  private fun Nudge.toStored(): StoredNudge =
    StoredNudge(
      eventId = eventId,
      ask = ask.name,
      note = note,
      at = at.toString(),
      actor = actor,
      deliveredAt = deliveredAt?.toString(),
      reply = reply?.let { StoredNudgeReply(it.respond.name, it.body, it.at.toString(), it.eventId) },
      queued = queued,
    )

  private fun FeedEvent.toStored(): StoredFeedEvent =
    StoredFeedEvent(id, kind.name, who, text, tool, machine, at.toString(), project, waitingOnYou, askId)

  private fun SessionSummary.toStored(): StoredSessionSummary =
    StoredSessionSummary(
      id = id,
      name = name,
      project = project,
      parent = parent,
      state = state.name,
      events = events,
      bytes = bytes,
      participants = participants.map { StoredParticipant(it.tool, it.machine, it.lastWrite?.toString()) },
      lastActivity = lastActivity.toString(),
      startedAt = startedAt?.toString(),
      anchor = anchor?.let { StoredAnchor(it.phase, it.by, it.at.toString(), it.summary, it.steps) },
      brainEntries = brainEntries,
    )
}
