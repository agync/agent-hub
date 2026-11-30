package dev.agync.agenthub.model

import java.time.Instant
import kotlinx.serialization.Serializable

/** What a nudge asks the agent: whether the ask still matters, or for more to go on. */
@Serializable
enum class NudgeAsk(val wire: String) {
  Relevance("relevance"),
  Context("context"),
  ;

  companion object {
    fun of(wire: String?): NudgeAsk? = entries.firstOrNull { it.wire == wire }
  }
}

/** How an agent answered a nudge and kept the ask open. A withdraw is not one: it resolves the ask. */
enum class Respond(val wire: String) {
  Context("context"),
  Relevant("relevant"),
  ;

  companion object {
    fun of(wire: String?): Respond? = entries.firstOrNull { it.wire == wire }
  }
}

/** Who an open ask waits on, as the hub derives it from the ask's thread. */
enum class WaitingOn { Human, Agent }

/** The agent's reply to a nudge. [eventId] is the reply's own event, which tells one reply from the next. */
data class NudgeReply(val respond: Respond, val body: String?, val at: Instant, val eventId: String)

/**
 * The newest nudge on an ask. [queued] is true while it waits on this phone for the hub: it is drawn as if sent, and
 * [eventId] is then the key it will be sent under.
 */
data class Nudge(
  val eventId: String,
  val ask: NudgeAsk,
  val note: String?,
  val at: Instant,
  val actor: String = "human",
  val deliveredAt: Instant? = null,
  val reply: NudgeReply? = null,
  val queued: Boolean = false,
)

/** A nudge written while the hub could not be reached, or one it turned down. It is kept under its key like a follow-up. */
data class PendingNudge(val key: String, val ask: NudgeAsk, val note: String?, val at: Instant, val refusal: String? = null)

/** The words for a nudge, in one place so the rows, the sheet, the bars and the tests agree. */
object NudgeWords {
  /** The key a nudge is sent under, made from the held record, so a send that may have landed is safe to repeat and a second nudge is not mistaken for it. */
  fun key(askId: String, kind: NudgeAsk, note: String?, queuedAtEpochMilli: Long): String =
    java.util.UUID.nameUUIDFromBytes("nudge|$askId|${kind.wire}|${note.orEmpty()}|$queuedAtEpochMilli".toByteArray()).toString()

  /** The note and its field reach the agent in this many characters. The hub refuses more. */
  const val MAX = 2000

  /** What the person said they did, past tense, as a row's label once it is held or sent. */
  fun label(kind: NudgeAsk): String = if (kind == NudgeAsk.Context) "Asked for more" else "Asked if it still matters"

  /** The bar above the dock while the nudge is held: the agent and what it was asked, with the ask clipped. */
  fun held(agent: String, kind: NudgeAsk, sentence: String): String =
    if (kind == NudgeAsk.Context) "Asked $agent for more on “${clip(sentence)}”" else "Asked $agent if “${clip(sentence)}” still matters"

  /** The ask cut at a word, so a bar never ends in half of one. */
  private fun clip(raw: String, max: Int = 36): String {
    val s = AgentMarkdown.title(raw)
    if (s.length <= max) return s
    val cut = s.take(max - 1)
    return cut.substringBeforeLast(' ', cut).trimEnd() + "…"
  }

  /** The line under a row on Now: what was asked and when, and when the agent was given it. */
  fun asked(nudge: Nudge, fmt: Fmt): String {
    val what = if (nudge.ask == NudgeAsk.Context) "asked for more" else "asked if still relevant"
    val given = if (nudge.queued) " · waiting to send, this phone sends it when the hub is back" else nudge.deliveredAt?.let { " · given ${fmt.time(it)}" }.orEmpty()
    return "$what ${fmt.time(nudge.at)}$given"
  }

  /** "Updated 14:20": the copper word for an ask the agent answered and handed back. */
  fun updated(reply: NudgeReply, fmt: Fmt): String = if (reply.respond == Respond.Context) "Updated ${fmt.time(reply.at)}" else "Still relevant ${fmt.time(reply.at)}"

  /** What the agent did, as the line beside the pill. */
  fun replied(agent: String, reply: NudgeReply): String = if (reply.respond == Respond.Context) "$agent added context" else "$agent says it still matters"

  /** Why the hub turned a nudge down, in plain words. [detail] is the hub's own sentence. */
  fun refused(status: Int, detail: String?, agent: String): String {
    val d = detail.orEmpty().lowercase()
    return when {
      "already resolved" in d -> "That ask was answered first, so $agent was not asked."
      "already has a nudge" in d -> "You already asked $agent. It has not replied yet."
      "pruned" in d -> "That session was pruned, so nothing would read it."
      "deadline" in d -> "That ask reached its deadline and is closing, so $agent was not asked."
      "enrolment" in d -> "A joining request has no agent to ask."
      status == 404 -> "The hub no longer holds that ask."
      else -> "The hub did not accept that."
    }
  }
}
