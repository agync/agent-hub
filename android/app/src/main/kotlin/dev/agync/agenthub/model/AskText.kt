package dev.agync.agenthub.model

/** The words the app uses for an ask, in one place so rows, the lede, the shade and the widget agree. */
object AskText {
  private val numbers = listOf("No", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten")

  fun word(n: Int): String = numbers.getOrNull(n) ?: n.toString()

  /** "wants a decision: Run the migration on staging", the row sentence after the bold agent. */
  fun rowTail(ask: Ask): String =
    when (ask.kind) {
      AskKind.Approval -> "wants a decision: ${line(ask)}"
      AskKind.Question -> "asks: ${line(ask)}"
      AskKind.Joining -> "wants to join the hub"
      AskKind.Idea -> "noted: ${line(ask)}"
    }

  /** The ask's sentence for a one-line preview: the words, with no markup an agent put in them. */
  private fun line(ask: Ask): String = AgentMarkdown.title(ask.sentence)

  /** The clause the lede uses: agent in bold by the caller, then this. */
  fun ledeTail(ask: Ask): String =
    when (ask.kind) {
      AskKind.Approval -> "wants a decision on “${line(ask)}”"
      AskKind.Question -> "asks “${line(ask)}”"
      AskKind.Joining -> "wants to join the hub"
      AskKind.Idea -> "noted “${line(ask)}”"
    }

  /** The notification title. Names the agent, because the shade shows the user's own device. */
  fun notificationTitle(ask: Ask): String {
    // An agent's reply to a nudge reads as a fresh ask, led by what it did, since the ask is the one the person left.
    ask.reply?.let { return (if (it.respond == Respond.Context) "Updated: " else "Still relevant: ") + line(ask) }
    return when (ask.kind) {
      AskKind.Approval -> "${ask.agent} wants a decision"
      AskKind.Question -> "${ask.agent} asks"
      AskKind.Joining -> "${ask.agent} wants to join"
      AskKind.Idea -> "An idea of yours waits"
    }
  }

  /** The notification that stands for a hub's asks when there are many. */
  fun summaryTitle(count: Int): String = if (count == 1) "One ask waits on you" else "${word(count)} asks wait on you"

  fun notificationBody(ask: Ask): String {
    ask.reply?.let { r -> return if (r.respond == Respond.Context) "${ask.agent}: ${r.body?.let(AgentMarkdown::plain)?.ifEmpty { null } ?: "added context."}" else "${ask.agent} says it still matters." + r.body?.let(AgentMarkdown::plain)?.ifEmpty { null }?.let { " $it" }.orEmpty() }
    return notificationBodyOf(ask)
  }

  private fun notificationBodyOf(ask: Ask): String =
    when (ask.kind) {
      AskKind.Approval -> buildString {
        append(line(ask))
        if (!ask.prose.isNullOrBlank()) AgentMarkdown.plain(ask.prose).trimEnd('.').takeIf { it.isNotEmpty() }?.let { append(". ").append(it) }
        if (ask.onSilence != null) append(". ").append(ask.onSilence).append(" if silent")
        append('.')
      }.replace("..", ".")
      AskKind.Question -> line(ask)
      AskKind.Joining -> ask.enrolment?.let { e ->
        listOfNotNull(e.firstAgent, e.system?.let { "on $it" }).joinToString(" ") +
          (e.from?.let { ", from $it" } ?: "")
      } ?: "A machine asks to join."
      AskKind.Idea -> line(ask)
    }

  /** The lock screen names no agent and says nothing of the ask. */
  fun lockTitle(kind: AskKind): String =
    when (kind) {
      AskKind.Approval -> "An agent wants a decision"
      AskKind.Question -> "An agent asks a question"
      AskKind.Joining -> "A machine wants to join"
      AskKind.Idea -> "An idea of yours waits"
    }

  fun lockBody(kind: AskKind): String =
    when (kind) {
      AskKind.Approval -> "Unlock to see what it asks."
      AskKind.Question -> "Unlock to see it and reply."
      AskKind.Joining -> "Unlock to review it."
      AskKind.Idea -> "Unlock to see it."
    }

  /** Why the person is seeing the ask: what happens if they do nothing, else the body's first sentence, else who waits. Never empty. */
  fun why(ask: Ask): String {
    ask.onSilence?.takeIf { it.isNotBlank() }?.let { return "If you do nothing: ${it.trim().replaceFirstChar(Char::lowercase).trimEnd('.')}." }
    val first = AgentMarkdown.lead(ask.prose)
    if (first != null) return "Why you see this: $first."
    return "Why you see this: ${ask.agent} is waiting for you."
  }

  /**
   * The body [why] has not already quoted: all of it, or what follows its first sentence. Null when nothing is left.
   * A body that is more than one paragraph is returned whole, since cutting it at a stop could cut a table or a list.
   */
  fun contextAfterWhy(ask: Ask): String? {
    val body = ask.prose?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!ask.onSilence.isNullOrBlank()) return body
    return AgentMarkdown.afterLead(body)
  }

  /** The outcome word of a decided ask. */
  fun outcome(s: AskStatus): String =
    when (s) {
      AskStatus.Waiting -> "Waiting on you"
      AskStatus.Approved -> "Approved"
      AskStatus.Declined -> "Declined"
      AskStatus.Answered -> "Answered"
      AskStatus.Admitted -> "Admitted"
      AskStatus.TurnedAway -> "Turned away"
      AskStatus.ClosedAtDeadline -> "Closed"
      AskStatus.Resolved -> "Resolved"
      AskStatus.Cleared -> "Cleared"
      AskStatus.Withdrawn -> "Withdrawn"
    }

  /** "re: Cut 1.4 today?" on a linked ask, or null for any other. When the hub no longer holds the first ask it says so. */
  fun reLine(ask: Ask): String? = ask.parent?.let { "re: ${it.summary ?: "an earlier ask"}" }

  fun kindLabel(kind: AskKind): String =
    when (kind) {
      AskKind.Approval -> "Approval"
      AskKind.Question -> "Question"
      AskKind.Joining -> "Joining"
      AskKind.Idea -> "Idea"
    }

  fun kindMark(kind: AskKind): String =
    when (kind) {
      AskKind.Approval -> "!"
      AskKind.Question -> "?"
      AskKind.Joining -> ""
      AskKind.Idea -> "*"
    }
}
