package dev.agync.agenthub.tendril

import dev.agync.agenthub.model.AgentSeen
import dev.agync.agenthub.model.ArtifactComment
import dev.agync.agenthub.model.ArtifactKind
import dev.agync.agenthub.model.ArtifactVersionInfo
import dev.agync.agenthub.model.ArtifactSummary
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AskParent
import dev.agync.agenthub.model.AskThread
import dev.agync.agenthub.model.AskStatus
import dev.agync.agenthub.model.ClaimedDevice
import dev.agync.agenthub.model.Enrolment
import dev.agync.agenthub.model.EndedSession
import dev.agync.agenthub.model.EventKind
import dev.agync.agenthub.model.FeedEvent
import dev.agync.agenthub.model.FollowUp
import dev.agync.agenthub.model.HubPublicShareSummary
import dev.agync.agenthub.model.HygieneFinding
import dev.agync.agenthub.model.IssuedPublicShare
import dev.agync.agenthub.model.Member
import dev.agync.agenthub.model.Nudge
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.NudgeReply
import dev.agync.agenthub.model.Respond
import dev.agync.agenthub.model.WaitingOn
import dev.agync.agenthub.model.Participant
import dev.agync.agenthub.model.ProjectSummary
import dev.agync.agenthub.model.PublicShareList
import dev.agync.agenthub.model.PublicSharePolicy
import dev.agync.agenthub.model.PublicSharePreflight
import dev.agync.agenthub.model.PublicShareSummary
import dev.agync.agenthub.model.QrMatrix
import dev.agync.agenthub.model.Receipts
import dev.agync.agenthub.model.SearchHit
import dev.agync.agenthub.model.SearchKind
import dev.agync.agenthub.model.SearchResults
import dev.agync.agenthub.model.SessionState
import dev.agync.agenthub.model.SessionSummary
import dev.agync.agenthub.model.Storage
import dev.agync.agenthub.model.StorageSegment
import dev.agync.agenthub.model.ThreadEntry
import dev.agync.agenthub.model.ThreadRole
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

internal fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.time(k: String): Instant? = str(k)?.let { runCatching { Instant.parse(it) }.getOrNull() }

internal fun JsonObject.sub(k: String): JsonObject? = this[k] as? JsonObject

/** The objects of a list the hub may send bare or under one of [keys]. */
internal fun JsonElement.rows(vararg keys: String): List<JsonObject> {
  val arr: JsonArray? = this as? JsonArray ?: keys.firstNotNullOfOrNull { (this as? JsonObject)?.get(it) as? JsonArray }
  return arr.orEmpty().mapNotNull { it as? JsonObject }
}

private fun JsonObject.strings(k: String): List<String> =
  (this[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }

/**
 * Maps what the hub sends onto the app's models, as the real handlers shape it (checked against a
 * running hub). A field the hub leaves out keeps the model's own default.
 */
internal object HubJson {
  /** An inbox item. [agent] is the asking session's name, which the item carries only as an id. */
  fun ask(item: JsonObject, now: Instant, agent: String? = null): Ask? {
    val payload = item.sub("payload")
    val isEnrol = payload?.str("action") == "enrol_request"
    val kind =
      when (item.str("kind")) {
        "approval" -> if (isEnrol) AskKind.Joining else AskKind.Approval
        "question" -> AskKind.Question
        "idea" -> AskKind.Idea
        else -> return null
      }
    val id = item.str("event_id") ?: return null
    val author = item.sub("author")
    val waiting = item.str("status") == "action"
    val decision = item.sub("decision")
    val answer = item.sub("answer")
    val outcome =
      when {
        waiting -> AskStatus.Waiting
        kind == AskKind.Idea -> if (item.str("status") == "cleared") AskStatus.Cleared else AskStatus.Resolved
        decision?.bool("expired") == true || answer?.bool("expired") == true -> AskStatus.ClosedAtDeadline
        answer?.bool("withdrawn") == true -> AskStatus.Withdrawn
        decision?.str("decision")?.startsWith("approve") == true -> if (isEnrol) AskStatus.Admitted else AskStatus.Approved
        decision != null -> if (isEnrol) AskStatus.TurnedAway else AskStatus.Declined
        else -> AskStatus.Answered
      }
    val expiry = item.time("expires_at")
    // An idea is the person's own, captured on the web app or on this phone.
    val who = if (kind == AskKind.Idea) "You" else agent ?: author?.str("agent") ?: item.str("actor") ?: "an agent"
    val machineName = payload?.str("display_name") ?: payload?.str("member") ?: ""
    return Ask(
      id = id,
      kind = kind,
      agent = if (isEnrol) machineName.ifEmpty { who } else who,
      sentence = item.str("summary") ?: "",
      prose = if (kind == AskKind.Idea) payload?.str("url") ?: payload?.str("body") else payload?.str("body"),
      project = item.str("project_display_name") ?: item.str("project_id"),
      tool = author?.str("agent"),
      machine = author?.str("member"),
      askedAt = item.time("created_at") ?: now,
      deadline = expiry,
      onSilence = if (expiry != null) (if (item.str("on_expiry") == "approve") "Approved" else "Declined") + " at its deadline" else null,
      answers = payload?.strings("options").orEmpty(),
      receipts = Receipts(session = item.str("session_id"), sessionName = if (item.str("session_id") != null) agent else null, brainKey = payload?.str("brain_key"), artifact = payload?.str("artifact_id"), eventId = id.takeLast(6).uppercase()),
      enrolment = if (isEnrol) Enrolment(machine = machineName, memberId = payload.str("member"), firstAgent = author?.str("agent"), from = payload.str("source"), reason = payload.str("why"), requestedProjects = payload.strings("projects")) else null,
      status = outcome,
      decidedAt = (decision?.time("decided_at") ?: answer?.time("answered_at")),
      decidedWith = decision?.str("note") ?: answer?.str("body") ?: answer?.takeIf { it.bool("withdrawn") == true }?.str("reason"),
      decidedBy = decision?.str("actor") ?: answer?.str("actor"),
      followUps = item["follow_ups"]?.rows().orEmpty().mapNotNull(::followUp),
      parent = item.sub("parent")?.let { p -> p.str("event_id")?.let { AskParent(it, p.str("summary")) } },
      waitingOn = if (!waiting) null else when (item.str("waiting_on")) { "agent" -> WaitingOn.Agent; "human" -> WaitingOn.Human; else -> null },
      nudge = item.sub("nudge")?.let(::nudge),
    )
  }

  /** The newest nudge on an ask, with the agent's reply when there is one. A shape the app does not know is left out. */
  private fun nudge(n: JsonObject): Nudge? {
    val id = n.str("event_id") ?: return null
    val ask = NudgeAsk.of(n.str("ask")) ?: return null
    val reply =
      n.sub("reply")?.let { r ->
        val respond = Respond.of(r.str("respond")) ?: return@let null
        NudgeReply(respond, r.str("body"), r.time("at") ?: return@let null, r.str("event_id") ?: return@let null)
      }
    return Nudge(id, ask, n.str("note"), n.time("at") ?: return null, n.str("actor") ?: "human", n.time("delivered_at"), reply)
  }

  private fun followUp(f: JsonObject): FollowUp? {
    val id = f.str("event_id") ?: return null
    return FollowUp(id, f.str("body") ?: return null, f.time("at") ?: return null, f.time("delivered_at"))
  }

  /** An ask's family as the thread route sends it, entries in event id order. A role the app does not know is left out. */
  fun thread(t: JsonObject, now: Instant): AskThread {
    val root = t.str("event_id").orEmpty()
    val entries =
      t["entries"]?.rows().orEmpty().mapNotNull { e ->
        val id = e.str("event_id") ?: return@mapNotNull null
        val role =
          when (e.str("role")) {
            "ask" -> ThreadRole.Ask
            "linked_ask" -> ThreadRole.LinkedAsk
            "answer" -> ThreadRole.Answer
            "decision" -> ThreadRole.Decision
            "follow_up" -> ThreadRole.FollowUp
            "nudge" -> ThreadRole.Nudge
            "reply" -> ThreadRole.Reply
            else -> return@mapNotNull null
          }
        val author = e.sub("author")
        val byHub = e.str("origin") == "hub"
        val byYou = !byHub && (e.str("actor") == "human" || author?.str("kind") == "human")
        val who = if (byHub) "The hub" else if (byYou) "You" else author?.sub("session")?.str("name") ?: author?.str("agent") ?: e.str("actor") ?: "an agent"
        val payload = e.sub("payload")
        val respond = Respond.of(e.str("respond"))
        val withdrawn = payload?.takeIf { role == ThreadRole.Answer && it.bool("withdrawn") == true }?.let { listOfNotNull("Withdrawn", it.str("reason")).joinToString(": ") }
        val text =
          when (role) {
            ThreadRole.Reply -> if (respond != null) e.str("body").orEmpty() else e.str("summary").orEmpty()
            ThreadRole.Nudge -> e.str("body").orEmpty()
            ThreadRole.Answer -> withdrawn ?: e.str("body") ?: e.str("summary").orEmpty()
            ThreadRole.Ask, ThreadRole.LinkedAsk -> e.str("summary").orEmpty()
            ThreadRole.FollowUp -> e.str("body") ?: e.str("summary").orEmpty()
            ThreadRole.Decision -> e.str("body") ?: e.str("decision")?.replaceFirstChar(Char::uppercase) ?: e.str("summary").orEmpty()
          }
        ThreadEntry(
          id, role, e.str("ask_id") ?: root, who, byYou, text, e.time("created_at") ?: now, e.time("delivered_at"),
          open = (role == ThreadRole.Ask || role == ThreadRole.LinkedAsk) && e.str("status") == "action",
          respond = respond, nudgeAsk = if (role == ThreadRole.Nudge) NudgeAsk.of(payload?.str("ask")) else null,
        )
      }
    return AskThread(root, entries)
  }

  /** The hub's search page: hits grouped by corpus, flattened here in the hub's order. */
  fun search(r: JsonObject): SearchResults {
    val hits =
      (r["groups"]?.rows().orEmpty()).flatMap { g -> g["hits"]?.rows().orEmpty() }.mapNotNull { h ->
        val kind =
          when (h.str("kind")) {
            "feed" -> SearchKind.Feed
            "artifact" -> SearchKind.Artifact
            "brain" -> SearchKind.Brain
            "kb" -> SearchKind.Knowledge
            else -> return@mapNotNull null
          }
        val ref = h.str("ref_id") ?: return@mapNotNull null
        SearchHit(
          kind = kind, ref = ref, project = h.str("project_display_name") ?: h.str("project_id"),
          title = h.str("title") ?: h.str("snippet").orEmpty(), snippet = h.str("snippet").orEmpty(), at = h.time("updated_at"),
          session = h.str("session_id"), sessionName = h.str("session_name"), by = h.sub("author")?.str("agent") ?: h.str("actor"),
        )
      }
    return SearchResults(hits, r.bool("truncated") == true)
  }

  fun event(e: JsonObject, now: Instant): FeedEvent? {
    val id = e.str("id") ?: e.str("event_id") ?: return null
    val kind =
      when (e.str("kind")) {
        "question", "approval" -> EventKind.Asked
        "finished" -> EventKind.Finished
        "page", "artifact" -> EventKind.Published
        "idea" -> EventKind.Captured
        "answer" -> EventKind.Answered
        "decision" -> EventKind.Approved
        else -> EventKind.Noted
      }
    val author = e.sub("author")
    val waiting = e.str("inbox_status") == "action" || e.str("status") == "action"
    return FeedEvent(
      id = id, kind = kind, who = e.str("actor") ?: author?.str("agent") ?: "someone", text = e.str("summary") ?: "",
      tool = author?.str("agent"), machine = author?.str("member"), at = e.time("created_at") ?: now,
      project = e.str("project_display_name") ?: e.str("project_id"), waitingOnYou = waiting,
      askId = if (kind == EventKind.Asked) (e.str("thread_id") ?: id) else null,
    )
  }

  /** A session. [nameOf] turns a parent id into the parent's name, which the hub does not send. */
  fun session(s: JsonObject, now: Instant, nameOf: (String) -> String? = { null }, projectName: String? = null): SessionSummary? {
    val id = s.str("id") ?: return null
    val name = s.str("session_name") ?: id
    val parentName = s.str("parent_id")?.let(nameOf)
    val state =
      when {
        s.str("status") == "ended" -> SessionState.Ended
        s.bool("live") == true -> SessionState.Live
        else -> SessionState.Idle
      }
    val parts = s.rows("participants").map { Participant(it.str("agent") ?: "agent", it.str("member") ?: "", it.time("last_seen_at")) }
    return SessionSummary(
      id = id, name = if (parentName != null && !name.contains('/')) "$parentName/$name" else name,
      project = projectName ?: s.str("project_display_name") ?: s.str("project_id") ?: "", parent = parentName,
      state = state, events = (s.long("events") ?: 0).toInt(), bytes = s.long("brain_bytes") ?: 0, participants = parts,
      lastActivity = s.time("last_activity") ?: now, startedAt = s.time("created_at"),
    )
  }

  fun project(p: JsonObject, bytes: Long, lastWrite: Instant?): ProjectSummary? {
    val id = p.str("id") ?: return null
    return ProjectSummary(
      name = p.str("display_name") ?: id, confidential = p.bool("confidential") == true,
      live = (p.long("sessions_live") ?: 0).toInt(), idle = 0, bytes = bytes, lastActivity = lastWrite, sessionCount = 0, artifactCount = 0, id = id,
    )
  }

  fun artifact(a: JsonObject, now: Instant, projectName: String? = null): ArtifactSummary? {
    val id = a.str("id") ?: return null
    return ArtifactSummary(
      id = id, name = a.str("title") ?: id, project = projectName ?: a.str("project_id") ?: "",
      tool = a.sub("author")?.str("agent") ?: a.str("actor") ?: "", version = (a.long("version") ?: 1).toInt(), bytes = a.long("size_bytes") ?: 0,
      at = a.time("updated_at") ?: now, comments = (a.long("comments_count") ?: 0).toInt(), live = a["live_version"].let { it != null && it !is kotlinx.serialization.json.JsonNull },
      protected = a.bool("protected") == true,
      kind = ArtifactKind.of(a.str("kind")), description = a.str("description").orEmpty(), label = a.str("label"),
      publicSharesCount = (a.long("public_shares_count") ?: 0L).toInt(),
    )
  }

  fun versionInfo(v: JsonObject, now: Instant): ArtifactVersionInfo? {
    val n = v.long("version") ?: return null
    return ArtifactVersionInfo(n.toInt(), v.str("label"), v.str("description").orEmpty(), v.time("created_at"), v.sub("author")?.str("agent") ?: v.str("actor"), v.long("size_bytes") ?: 0)
  }

  fun comment(c: JsonObject, now: Instant): ArtifactComment? {
    val id = c.str("id") ?: return null
    return ArtifactComment(id, c.sub("author")?.str("agent") ?: c.str("actor")?.let { if (it == "human") "you" else it } ?: "someone", c.time("created_at") ?: now, c.str("body") ?: "", c.sub("anchor")?.str("quote"), c.bool("done") == true || c.str("status") == "resolved")
  }

  fun member(m: JsonObject): Member? {
    val id = m.str("id") ?: return null
    val enrol = m.sub("enrol")
    return Member(
      name = m.str("display_name") ?: id, pending = m.str("state") == "pending", reason = enrol?.str("note"),
      tools = listOfNotNull(enrol?.str("agent")), live = (m.long("live_sessions") ?: 0).toInt(), firstSeen = m.time("token_issued_at"), lastUsed = m.time("last_seen_at"),
      agentsSeen = emptyList<AgentSeen>(), tokenLive = m.bool("has_live_token") != false,
    )
  }

  fun storage(s: JsonObject, ended: List<EndedSession>): Storage {
    val by = s.sub("by_kind")
    val segs =
      listOf("sessions" to "Session brains", "artifacts" to "Artifacts", "events" to "Feed and index", "knowledge" to "Knowledge bases")
        .mapIndexedNotNull { i, (k, label) -> by?.long(k)?.let { StorageSegment(label, it, i) } }
    return Storage(s.long("used_bytes") ?: s.long("total_bytes") ?: 0, segs, ended)
  }

  fun publicSharePreflight(o: JsonObject): PublicSharePreflight =
    PublicSharePreflight(
      eligible = o.bool("eligible") ?: false,
      blockedReason = o.str("blocked_reason"),
      protected = o.bool("protected") == true,
      confidential = o.bool("confidential") == true,
      resolvedVersion = (o.long("resolved_version") ?: 1L).toInt(),
      skipped = o.bool("skipped") == true,
      skipReason = o.str("skip_reason"),
      findings = o["findings"]?.rows().orEmpty().mapNotNull { f ->
        val category = f.str("category") ?: return@mapNotNull null
        HygieneFinding(category, (f.long("line") ?: 0L).toInt(), f.str("snippet").orEmpty())
      },
      findingsTruncated = o.bool("findings_truncated") == true,
    )

  fun claimedDevice(o: JsonObject): ClaimedDevice? {
    val id = o.str("device_id") ?: return null
    return ClaimedDevice(
      deviceId = id,
      name = o.str("name"),
      claimedAt = o.long("claimed_at") ?: 0L,
      kicked = o.bool("kicked") == true,
    )
  }

  fun publicShareSummary(o: JsonObject): PublicShareSummary? {
    val shareId = o.str("share_id") ?: return null
    val artifactId = o.str("artifact_id") ?: return null
    return PublicShareSummary(
      shareId = shareId,
      artifactId = artifactId,
      pinnedVersion = o.long("pinned_version")?.toInt(),
      requireProtected = o.bool("require_protected") == true,
      audience = o.str("audience") ?: "any",
      maxDevices = o.long("max_devices")?.toInt(),
      label = o.str("label").orEmpty(),
      createdAt = o.time("created_at"),
      expiresAt = o.time("expires_at"),
      revokedAt = o.time("revoked_at"),
      activeSessions = (o.long("active_sessions") ?: 0L).toInt(),
      claimedDevices = o["claimed_devices"]?.rows().orEmpty().mapNotNull(::claimedDevice),
    )
  }

  fun hubPublicShareSummary(o: JsonObject): HubPublicShareSummary? {
    val shareId = o.str("share_id") ?: return null
    val artifactId = o.str("artifact_id") ?: return null
    return HubPublicShareSummary(
      shareId = shareId,
      projectId = o.str("project_id").orEmpty(),
      artifactId = artifactId,
      artifactTitle = o.str("artifact_title") ?: artifactId,
      pinnedVersion = o.long("pinned_version")?.toInt(),
      currentVersion = (o.long("current_version") ?: 1L).toInt(),
      requireProtected = o.bool("require_protected") == true,
      audience = o.str("audience") ?: "any",
      maxDevices = o.long("max_devices")?.toInt(),
      label = o.str("label").orEmpty(),
      createdAt = o.time("created_at"),
      expiresAt = o.time("expires_at"),
      revokedAt = o.time("revoked_at"),
      activeSessions = (o.long("active_sessions") ?: 0L).toInt(),
      claimedDevices = o["claimed_devices"]?.rows().orEmpty().mapNotNull(::claimedDevice),
    )
  }

  fun <T> publicShareList(o: JsonObject, parseItem: (JsonObject) -> T?): PublicShareList<T> =
    PublicShareList(
      enabled = o.bool("enabled") == true,
      available = o.bool("available") == true,
      reason = o.str("reason"),
      viewerUrl = o.str("viewer_url").orEmpty(),
      activeTotal = (o.long("active_total") ?: 0L).toInt(),
      maxActive = (o.long("max_active") ?: PublicSharePolicy.MAX_ACTIVE_DEFAULT.toLong()).toInt(),
      shares = o["shares"]?.rows().orEmpty().mapNotNull(parseItem),
    )

  fun issuedPublicShare(o: JsonObject): IssuedPublicShare? {
    val shareId = o.str("share_id") ?: return null
    val url = o.str("url") ?: return null
    val tendrilUri = o.str("tendril_uri").orEmpty()
    val qrObj = o.sub("qr")
    val qr = qrObj?.let { q ->
      val size = (q.long("size") ?: 0L).toInt()
      val path = q.str("path").orEmpty()
      if (size > 0 && path.isNotEmpty()) QrMatrix(size, path) else null
    }
    return IssuedPublicShare(
      shareId = shareId,
      url = url,
      tendrilUri = tendrilUri,
      qr = qr,
      pinnedVersion = o.long("pinned_version")?.toInt(),
      resolvedVersion = (o.long("resolved_version") ?: 1L).toInt(),
      requireProtected = o.bool("require_protected") == true,
      audience = o.str("audience") ?: "any",
      maxDevices = o.long("max_devices")?.toInt(),
      label = o.str("label").orEmpty(),
      createdAt = o.time("created_at"),
      expiresAt = o.time("expires_at"),
      warnings = o.strings("warnings"),
    )
  }
}
