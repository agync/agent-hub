package dev.agync.agenthub.model

import dev.agync.agenthub.data.HubState
import java.time.Instant
import java.time.ZoneId

/** The groups of the steady list, in the order they are shown. */
enum class SteadyGroup(val label: String) { DueToday("Due today"), Quick("Quick"), NeedsReading("Needs reading") }

/** What a row on the steady list says now. The row keeps its place whichever it is. */
sealed interface RowState {
  data object Open : RowState

  /** Nothing waits on this phone any more. [sent] is what this phone sent, or null when the ask closed some other way. */
  data class Answered(val sent: Sent?) : RowState

  data class Later(val until: Instant) : RowState

  /** The answer waits on this phone for its hold window, and can still be taken back. */
  data class Holding(val sent: Sent) : RowState

  /** The answer waits in this phone's outbox until the hub is back. */
  data object Queued : RowState

  /** The person asked the agent about this ask and it has not replied. The row keeps its place until the list is put together again. */
  data class Asked(val nudge: Nudge) : RowState
}

/** What this phone sent for an ask, as the person reads it back. */
data class Sent(val label: String, val at: Instant, val nudge: Boolean = false)

data class SteadyRow(val ask: Ask, val group: SteadyGroup, val state: RowState)

data class Held(val ask: Ask, val group: SteadyGroup)

/** The asks on the list and the order they were put in. It changes only when the person asks for a new one. */
data class SteadyHold(val held: List<Held>)

/**
 * What Now shows for the asks that need the person: [rows] in the held order, and [fresh], the asks that
 * arrived since and wait under a line until they are shown.
 */
data class SteadyView(val rows: List<SteadyRow> = emptyList(), val fresh: List<Ask> = emptyList()) {
  val open: Int get() = rows.count { it.state is RowState.Open }
  val answered: Int
    get() = rows.count { (it.state is RowState.Answered && it.state.sent?.nudge != true) || (it.state is RowState.Holding && !it.state.sent.nudge) }

  fun visible(expanded: Boolean): List<SteadyRow> = if (expanded) rows else rows.take(SteadyList.SHOWN)
}

data class Arranged(val view: SteadyView, val hold: SteadyHold?)

/**
 * The steady list. The order is deadline first, then the asks one tap answers, then the asks that need reading,
 * oldest first within each. It is fixed when the list opens and holds while the person works: an answered row
 * stays where it was, and a new ask waits under a line. Only [arrange] with no hold puts the order together again.
 */
object SteadyList {
  /** Rows shown before the rest are offered. */
  const val SHOWN = 7

  /** A body longer than this does not fit one screen, so the ask is not quick. */
  const val QUICK_BODY = 400

  fun groupOf(ask: Ask, now: Instant, zone: ZoneId): SteadyGroup {
    val deadline = ask.deadline
    if (deadline != null && deadline.atZone(zone).toLocalDate() <= now.atZone(zone).toLocalDate()) return SteadyGroup.DueToday
    val pick = AnswerOptions.of(ask.answers).firstOrNull()?.recommended == true
    val short = (ask.prose?.length ?: 0) <= QUICK_BODY
    return if (ask.kind == AskKind.Question && pick && short) SteadyGroup.Quick else SteadyGroup.NeedsReading
  }

  fun order(asks: List<Ask>, now: Instant, zone: ZoneId): List<Held> =
    asks.map { Held(it, groupOf(it, now, zone)) }
      .sortedWith(compareBy<Held>({ it.group }, { if (it.group == SteadyGroup.DueToday) it.ask.deadline ?: Instant.MAX else Instant.MAX }, { it.ask.askedAt }, { it.ask.id }))

  /**
   * Puts [state] in the held order. With no [hold] the order is made now from the asks that need the person;
   * with one, it stays and only what each row says changes. [sent] is what this phone sent, by ask.
   */
  fun arrange(hold: SteadyHold?, state: HubState, now: Instant, zone: ZoneId, sent: Map<String, Sent>): Arranged {
    val snap = state.snapshot ?: return Arranged(SteadyView(), hold)
    val waiting = snap.asks.filter { it.waiting }
    val queued = state.outbox.filter { !it.refused }.mapTo(HashSet()) { it.askId }
    val snoozed = { a: Ask -> state.snoozes[a.id]?.isAfter(now) == true }
    val onItsWay = { a: Ask -> a.id in sent && a.id !in state.held && a.id !in queued }
    // An answer this phone holds or keeps waiting to send has not reached the hub, so its row stays through a new order.
    val needs = waiting.filter { !snoozed(it) && !onItsWay(it) && !it.waitingOnAgent }
    val kept = hold ?: SteadyHold(order(needs, now, zone))
    val live = waiting.associateBy { it.id }
    val rows =
      kept.held.map { h ->
        val ask = live[h.ask.id]
        val rowState =
          when {
            h.ask.id in state.held -> state.held.getValue(h.ask.id).let { RowState.Holding(sent[h.ask.id] ?: Sent(it.label, it.decision.queuedAt)) }
            h.ask.id in queued -> RowState.Queued
            ask != null && onItsWay(ask) -> RowState.Answered(sent[ask.id])
            ask != null && ask.waitingOnAgent && ask.nudge != null -> RowState.Asked(ask.nudge)
            ask != null && snoozed(ask) -> RowState.Later(state.snoozes.getValue(ask.id))
            ask != null -> RowState.Open
            else -> RowState.Answered(sent[h.ask.id])
          }
        SteadyRow(ask ?: h.ask, h.group, rowState)
      }
    val held = kept.held.mapTo(HashSet()) { it.ask.id }
    val fresh = order(needs.filter { it.id !in held }, now, zone).map { it.ask }
    return Arranged(SteadyView(rows, fresh), kept)
  }

  /** "about 2 min read" for a body of 200 words or more, at 200 words a minute. A shorter one is quicker than saying so. */
  fun readTime(ask: Ask): String? {
    val words = ask.prose?.trim()?.takeIf { it.isNotEmpty() }?.split(Regex("""\s+"""))?.size ?: return null
    val minutes = (words + 199) / 200
    return if (minutes >= 2) "about $minutes min read" else null
  }

  /** The line above the list: how many need the person, and when it is fine to stop. */
  fun lede(view: SteadyView): List<Span> {
    val open = view.rows.filter { it.state is RowState.Open }
    val done = view.answered
    val answered = " $done answered."
    if (open.isEmpty() && view.fresh.isNotEmpty()) {
      return listOf(Span("Nothing is left on this list."), Span("${if (done > 0) answered else ""} New asks wait below.", muted = true))
    }
    if (open.isEmpty()) {
      val tail =
        if (done == 0) " Asks are listed by deadline, then by how quick they are. The order holds while you answer."
        else "$answered You can stop here."
      return listOf(Span("Nothing needs you."), Span(tail, muted = true))
    }
    val head = if (open.size == 1) "1 needs you." else "${open.size} need you."
    if (done > 0 && open.all { it.group == SteadyGroup.NeedsReading }) {
      return listOf(Span(head), Span(" None is due today.$answered You can stop here.", muted = true))
    }
    return listOf(Span(head), Span(" Order holds while you work.", muted = true))
  }
}
