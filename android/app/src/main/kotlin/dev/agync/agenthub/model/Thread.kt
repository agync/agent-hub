package dev.agync.agenthub.model

import java.time.Instant

/** A later message from the person on an answered ask. [deliveredAt] is when the hub gave it to an agent. */
data class FollowUp(val id: String, val body: String, val at: Instant, val deliveredAt: Instant? = null)

/** The ask a linked ask follows from. [summary] is null when the hub no longer holds that ask. */
data class AskParent(val id: String, val summary: String?)

/** What an entry on an ask's thread is, as the hub names it. */
enum class ThreadRole { Ask, LinkedAsk, Answer, Decision, FollowUp, Reply, Nudge }

/**
 * One entry on an ask's thread. [askId] is the ask the entry belongs to: its own id for an ask, otherwise the ask
 * whose thread it sits on. [byYou] is true when the person wrote it, [open] when it is an ask that still waits.
 */
data class ThreadEntry(
  val id: String,
  val role: ThreadRole,
  val askId: String,
  val who: String,
  val byYou: Boolean,
  val text: String,
  val at: Instant,
  val deliveredAt: Instant? = null,
  val open: Boolean = false,
  /** On an agent's reply to a nudge: how it answered. */
  val respond: Respond? = null,
  /** On a nudge: what it asked. */
  val nudgeAsk: NudgeAsk? = null,
)

/**
 * An ask's family: the first ask, its linked asks and every event on their threads. The hub sends it in event id
 * order, which is commit order, and [fromHub] is false for the short thread worked out from the ask alone.
 */
data class AskThread(val root: String, val entries: List<ThreadEntry>, val fromHub: Boolean = true)

/** A follow-up that has not reached the hub: [refusal] is why the hub turned it down, when it did. */
data class PendingFollowUp(val key: String, val body: String, val at: Instant, val refusal: String? = null)

/** What the thread view needs to say where a follow-up stands. [name] is the asking session, which resumes when it ended. */
data class SessionNote(val name: String, val ended: Boolean)

/** One line of the thread as the screen draws it. */
data class ThreadRow(
  val id: String,
  val mark: String,
  val who: String,
  val byYou: Boolean,
  val text: String,
  val at: String,
  /** A line under the text: where a follow-up stands, or "Waiting on you" on an open linked ask. */
  val status: String? = null,
  /** A linked ask and what answers it sit set in under the ask they follow. */
  val nested: Boolean = false,
  val accent: Boolean = false,
  /** A follow-up that has not been sent: the key that names it, so it can be copied or dropped. */
  val pendingKey: String? = null,
  /** What a copy glyph on the row copies, when that is not the row's own text: a nudge's note without the words round it. */
  val copyText: String? = null,
)

object ThreadRows {
  private fun mark(role: ThreadRole) =
    when (role) {
      ThreadRole.Ask, ThreadRole.LinkedAsk -> "?"
      ThreadRole.Answer, ThreadRole.Decision -> "↳"
      ThreadRole.FollowUp -> "↷"
      ThreadRole.Reply -> "·"
      ThreadRole.Nudge -> "→"
    }

  /**
   * The rows for [viewed], in the hub's event order, which is commit order. The viewed ask is the screen's title, so it
   * has no row of its own; a linked ask and everything on its thread is set in. Follow-ups still waiting on this phone
   * come last, since they were written last.
   */
  fun of(viewed: String, thread: AskThread, pending: List<PendingFollowUp>, fmt: Fmt, session: SessionNote?, pendingNudges: List<PendingNudge> = emptyList()): List<ThreadRow> {
    val hub =
      (if (thread.fromHub) thread.entries.sortedBy { it.id } else thread.entries).filter { e -> !(e.askId == viewed && (e.role == ThreadRole.Ask || e.role == ThreadRole.LinkedAsk)) }.map { e ->
        ThreadRow(
          e.id, mark(e.role), e.who, e.byYou, text(e), fmt.time(e.at),
          status = when {
            e.role == ThreadRole.FollowUp || e.role == ThreadRole.Nudge -> FollowUps.delivery(e.deliveredAt, fmt, session)
            e.role == ThreadRole.LinkedAsk && e.open -> "Waiting on you"
            else -> null
          },
          nested = e.askId != thread.root,
          accent = e.open,
        )
      }
    return hub + pending.map { p ->
      ThreadRow(
        "pending-${p.key}", mark(ThreadRole.FollowUp), "You", true, p.body, fmt.time(p.at),
        status = p.refusal?.let { "Not sent: $it" } ?: FollowUps.WAITING, pendingKey = p.key,
      )
    } + pendingNudges.map { p ->
      ThreadRow(
        "pending-${p.key}", mark(ThreadRole.Nudge), "You", true, asked(p.ask, p.note), fmt.time(p.at),
        status = p.refusal?.let { "Not sent: $it" } ?: FollowUps.WAITING, pendingKey = p.key, copyText = p.note.orEmpty(),
      )
    }
  }

  /** What the hub knows only from the ask itself, drawn as a thread when the route for it cannot be reached. */
  fun fromAsk(ask: Ask, fmt: Fmt): AskThread {
    val answer =
      if (ask.status == AskStatus.ClosedAtDeadline) listOf(ThreadEntry("a-${ask.id}", ThreadRole.Answer, ask.id, "The hub", false, "closed at its deadline with no answer", ask.decidedAt ?: ask.askedAt))
      else if (ask.decidedAt != null) {
        val byYou = ask.decidedBy.isNullOrEmpty() || ask.decidedBy == "human"
        val role = if (ask.kind == AskKind.Approval) ThreadRole.Decision else ThreadRole.Answer
        listOf(ThreadEntry("a-${ask.id}", role, ask.id, if (byYou) "You" else ask.decidedBy.orEmpty(), byYou, FollowUps.answer(ask), ask.decidedAt))
      } else emptyList()
    val ups = ask.followUps.map { ThreadEntry(it.id, ThreadRole.FollowUp, ask.id, "You", true, it.body, it.at, it.deliveredAt) }
    return AskThread(ask.id, answer + ups, fromHub = false)
  }

  private fun asked(ask: NudgeAsk?, note: String?): String =
    (if (ask == NudgeAsk.Context) "asked for more" else "asked if it still matters") + note?.trim()?.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()

  private fun text(e: ThreadEntry): String =
    when (e.role) {
      ThreadRole.Nudge -> asked(e.nudgeAsk, e.text)
      ThreadRole.Reply ->
        when (e.respond) {
          Respond.Context -> "added context" + AgentMarkdown.plain(e.text).takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
          Respond.Relevant -> "says it still matters" + AgentMarkdown.plain(e.text).takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
          null -> AgentMarkdown.plain(e.text)
        }
      ThreadRole.Ask -> "asked: ${AgentMarkdown.title(e.text)}"
      ThreadRole.LinkedAsk -> "asks: ${AgentMarkdown.title(e.text)}"
      // An answer is read as it was chosen, without the agent's mark on it.
      ThreadRole.Answer -> AnswerOptions.of(listOf(e.text)).first().label
      else -> e.text
    }
}
