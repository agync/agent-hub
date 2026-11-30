package dev.agync.agenthub.model

/** The words for an answered ask and the follow-ups on it, in one place so the screen, the sheet and the tests agree. */
object FollowUps {
  const val WAITING = "Waiting to send, this phone sends it when the hub is back"

  /** The follow-up and its field reach a person in this many characters. The hub refuses more. */
  const val MAX = 2000

  /** Where a follow-up stands: given to the agent, sent and not yet given, or sent to a session that ended. Best effort, as the hub says. */
  fun delivery(deliveredAt: java.time.Instant?, fmt: Fmt, session: SessionNote?): String =
    when {
      deliveredAt != null -> "Delivered ${fmt.time(deliveredAt)}, given to the agent"
      session?.ended == true -> "Sent, given to the agent when ${session.name} resumes"
      else -> "Sent, not yet given to the agent"
    }

  /** What the person last told the agent on this ask, without the "(recommended)" mark: the newest follow-up, else the answer. */
  fun told(ask: Ask): String = ask.followUps.lastOrNull()?.body ?: answer(ask)

  /** What was answered or decided, as the person reads it: the label without its "(recommended)" mark, or "Approved: note". */
  fun answer(ask: Ask): String {
    val said = ask.decidedWith?.trim()?.takeIf { it.isNotEmpty() }
    return when (ask.status) {
      AskStatus.Approved -> listOfNotNull("Approved", said).joinToString(": ")
      AskStatus.Declined -> listOfNotNull("Declined", said).joinToString(": ")
      AskStatus.Withdrawn -> listOfNotNull("Withdrawn", said).joinToString(": ")
      else -> said?.let { AnswerOptions.of(listOf(it)).first().label } ?: AskText.outcome(ask.status)
    }
  }

  /** The composer's first line: what the agent was asked and what it was told last, with when. */
  fun quote(ask: Ask, fmt: Fmt): Pair<String, String> {
    val last = ask.followUps.lastOrNull()
    if (last == null && ask.status == AskStatus.ClosedAtDeadline) return ask.sentence to "It closed${ask.decidedAt?.let { " at ${fmt.time(it)}" }.orEmpty()} with no answer."
    val when_ = (last?.at ?: ask.decidedAt)?.let { " at ${fmt.time(it)}" }.orEmpty()
    val label = if (last != null) "You followed up$when_" else "You told ${ask.agent}$when_"
    return ask.sentence to "$label: ${told(ask)}"
  }

  /** The composer's quote for an answer this phone just sent, when the hub's copy of the ask is not at hand. */
  fun quoteSent(ask: Ask, label: String, at: java.time.Instant, fmt: Fmt): Pair<String, String> = ask.sentence to "You told ${ask.agent} at ${fmt.time(at)}: $label"

  /** The status word beside the title: "Answered", then "Answered, followed up" once a follow-up exists or waits. */
  fun statusWord(ask: Ask, pending: Int): String = AskText.outcome(ask.status) + if (ask.followUps.isNotEmpty() || pending > 0) ", followed up" else ""

  /** Who answered and from where, as far as the phone knows. A send from this phone is recorded; the hub only says "human". */
  fun answeredLine(ask: Ask, sent: Sent?, fmt: Fmt): String {
    val at = ask.decidedAt ?: sent?.at
    val time = at?.let { " at ${fmt.time(it)}" }.orEmpty()
    val verb = AskText.outcome(ask.status)
    if (ask.status == AskStatus.Withdrawn) return "Withdrawn by ${ask.decidedBy?.takeIf { it.isNotEmpty() } ?: ask.agent}$time" + ask.decidedWith?.let { ": $it" }.orEmpty()
    if (ask.status == AskStatus.ClosedAtDeadline) return "Closed$time by its deadline. No one answered."
    val by = ask.decidedBy?.takeIf { it.isNotEmpty() }
    return when {
      by == "hub" -> "$verb by the hub$time"
      sent != null && (by == null || by == "human") -> "$verb from this phone$time"
      by == null || by == "human" -> "$verb by you$time"
      else -> "$verb by $by$time"
    }
  }
}
