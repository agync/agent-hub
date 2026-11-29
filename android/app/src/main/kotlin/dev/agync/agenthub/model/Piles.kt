package dev.agync.agenthub.model

import java.time.Duration
import java.time.Instant

/**
 * Questions from one agent that can be answered together: the same project and session, the same set of options and the
 * same recommended one. [asks] are in the order they were asked. One choice is applied to each.
 */
data class Pile(val asks: List<Ask>, val options: List<AnswerOption>) {
  val agent: String get() = asks.first().agent
  val project: String? get() = asks.first().project
  val size: Int get() = asks.size

  /** The agent's pick, which the whole pile shares, or null when it made none. */
  val pick: AnswerOption? get() = options.firstOrNull { it.recommended }

  /** What to send [ask] for the option called [label]: the ask's own text for it, which may differ from another ask's in marker only. */
  fun valueFor(ask: Ask, label: String): String? = AnswerOptions.of(ask.answers).firstOrNull { it.label == label }?.value

  /** The pile with [ids] left out, or null when fewer than two asks remain: one ask is answered on its own. */
  fun without(ids: Set<String>): Pile? = Pile(asks.filter { it.id !in ids }, options).takeIf { it.asks.size >= Piles.MIN }
}

/**
 * Piles: when several asks can be answered with one choice. Only questions pile, and only when batching is safe.
 * An approval never does: each one changes something in its own way and is decided alone.
 */
object Piles {
  /** A pile is at least two asks and at most this many; more are split into piles of nearly the same size. */
  const val MIN = 2
  const val MAX = 5

  /** A pile with a deadline this close, or already past, is not offered: it must not hide urgency. */
  val URGENT: Duration = Duration.ofHours(1)

  private data class Key(val project: String?, val agent: String, val session: String?, val labels: List<String>, val pick: String?)

  private fun keyOf(ask: Ask): Key? {
    // Without a session id there is no telling two sessions of one agent apart, so the ask is never piled.
    if (ask.kind != AskKind.Question || !ask.waiting || ask.answers.isEmpty() || ask.receipts.session == null) return null
    val options = AnswerOptions.of(ask.answers)
    return Key(ask.project, ask.agent, ask.receipts.session, options.map { it.label }.sorted(), options.firstOrNull { it.recommended }?.label)
  }

  /** Every pile among [asks], in the order of the first ask of each. */
  fun detect(asks: List<Ask>, now: Instant): List<Pile> {
    val groups = LinkedHashMap<Key, MutableList<Ask>>()
    for (ask in asks) keyOf(ask)?.let { groups.getOrPut(it) { mutableListOf() } += ask }
    val limit = now.plus(URGENT)
    return groups.values.flatMap { group ->
      val ordered = group.sortedWith(compareBy({ it.askedAt }, { it.id }))
      split(ordered).filter { chunk -> chunk.size >= MIN && chunk.none { a -> a.deadline?.let { !it.isAfter(limit) } == true } }.map { Pile(it, orderOf(it.first())) }
    }.sortedBy { it.asks.first().askedAt }
  }

  /** The pile that holds [current], or null when it is in none. [candidates] are the asks that may join it. */
  fun offer(current: Ask, candidates: List<Ask>, now: Instant): Pile? = detect(candidates, now).firstOrNull { p -> p.asks.any { it.id == current.id } }

  private fun orderOf(first: Ask): List<AnswerOption> = AnswerOptions.of(first.answers)

  /** [asks] in as few chunks of at most [MAX] as it takes, each of nearly the same size. */
  private fun split(asks: List<Ask>): List<List<Ask>> {
    if (asks.size <= MAX) return listOf(asks)
    val parts = (asks.size + MAX - 1) / MAX
    val base = asks.size / parts
    val extra = asks.size % parts
    var at = 0
    return (0 until parts).map { i ->
      val n = base + if (i < extra) 1 else 0
      asks.subList(at, at + n).also { at += n }
    }
  }
}
