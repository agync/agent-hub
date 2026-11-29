package dev.agync.agenthub.model

import dev.agync.agenthub.data.HeldDecision
import java.time.Instant

/** What became of an ask in a run. */
sealed interface RunOutcome {
  data class Answered(val label: String) : RunOutcome

  data class Later(val until: Instant) : RunOutcome

  /** Passed over without an answer, as walk mode's "next" does. It stays on Now. */
  data object Skipped : RunOutcome
}

/** The run offered above the steady list: every open ask it can take, and the quick ones among them. */
data class RunOffer(val all: List<Ask>, val quick: List<Ask>, val waiting: Int) {
  val allMinutes: Int get() = FocusRun.minutes(all)
  val quickMinutes: Int get() = FocusRun.minutes(quick)
}

/**
 * A focus run: a few asks, fixed when it starts, answered one to a screen. [index] is the ask on screen. An ask
 * that arrives meanwhile does not join; one answered elsewhere is passed over.
 */
data class FocusRun(
  val asks: List<Ask>,
  val quick: Boolean,
  val index: Int = 0,
  val outcomes: Map<String, RunOutcome> = emptyMap(),
  val done: Boolean = false,
) {
  /** Settles on the first ask from [index] that has no outcome and still waits. Past the last one the run is done. */
  fun settle(waiting: Set<String>): FocusRun {
    if (done) return this
    var i = index
    while (i < asks.size && (asks[i].id in outcomes || asks[i].id !in waiting)) i++
    return if (i >= asks.size) copy(index = asks.size, done = true) else copy(index = i)
  }

  fun answered(askId: String, label: String, waiting: Set<String>): FocusRun = moveOn(askId, RunOutcome.Answered(label), waiting)

  fun later(askId: String, until: Instant, waiting: Set<String>): FocusRun = moveOn(askId, RunOutcome.Later(until), waiting)

  private fun moveOn(askId: String, outcome: RunOutcome, waiting: Set<String>): FocusRun {
    val at = asks.indexOfFirst { it.id == askId }
    if (at < 0) return this
    return copy(outcomes = outcomes + (askId to outcome), index = maxOf(index, at + 1), done = false).settle(waiting)
  }

  fun skip(askId: String, waiting: Set<String>): FocusRun = moveOn(askId, RunOutcome.Skipped, waiting)

  /** Undo on an answer: the ask comes back on screen with nothing sent. */
  fun undo(askId: String): FocusRun {
    val at = asks.indexOfFirst { it.id == askId }
    if (at < 0) return this
    return copy(outcomes = outcomes - askId, index = at, done = false)
  }

  /** Drops an answer the hub did not take, so the done screen does not claim it. */
  fun forget(askId: String): FocusRun = copy(outcomes = outcomes - askId)

  /** Ending early is one tap and lands on the done screen. */
  fun end(): FocusRun = copy(done = true)

  /** "2 of 3 quick ones", "4 of 5". */
  fun position(): String {
    val n = minOf(index + 1, asks.size)
    return if (quick) "$n of ${asks.size} quick ${if (asks.size == 1) "one" else "ones"}" else "$n of ${asks.size}"
  }

  companion object {
    /** A run is short by design: at most this many asks. */
    const val MAX = 5

    /** The asks a run can take: a question or an approval. A joining request and an idea open on their own screens. */
    fun runnable(ask: Ask): Boolean = ask.kind == AskKind.Question || ask.kind == AskKind.Approval

    /** The offer above the steady list, or null when nothing a run can take is open. */
    fun offer(view: SteadyView): RunOffer? {
      val open = view.rows.filter { it.state is RowState.Open && runnable(it.ask) }
      if (open.isEmpty()) return null
      return RunOffer(open.map { it.ask }.take(MAX), open.filter { it.group == SteadyGroup.Quick }.map { it.ask }.take(MAX), open.size)
    }

    fun start(offer: RunOffer, quick: Boolean): FocusRun = FocusRun(if (quick) offer.quick else offer.all, quick = quick && offer.quick.size < offer.waiting)

    /**
     * A guess at how long an ask takes, on the phone: a base for its kind, a few seconds an answer, and its body
     * read at 200 words a minute.
     */
    fun seconds(ask: Ask): Int {
      val words = ask.prose?.trim()?.takeIf { it.isNotEmpty() }?.split(Regex("""\s+"""))?.size ?: 0
      val base = if (ask.kind == AskKind.Approval) 30 else 15
      return base + 3 * ask.answers.size + words * 60 / 200
    }

    /** Whole minutes, rounded up, and never less than one. */
    fun minutes(asks: List<Ask>): Int = maxOf(1, (asks.sumOf(::seconds) + 59) / 60)
  }
}

/** The undo bar under a run: the last answer still held on the phone. */
data class UndoBar(val askId: String, val message: String)

/** The planned stop: what was answered, what can wait, and whether to keep going. */
data class RunDone(
  val answered: List<Pair<Ask, String>>,
  val left: List<Ask>,
  val more: RunOffer?,
  val newAsks: Int,
  /** "Nothing left is due today.", or how many are. */
  val dueLine: String,
) {
  val headline: String get() = if (answered.isEmpty()) "Nothing answered. You can stop here." else "${answered.size} done. You can stop here."
}

/** What the run screen shows: the ask on screen, or the done screen, and the undo bar when an answer is held. */
data class RunView(val run: FocusRun, val current: Ask?, val position: String, val undo: UndoBar?, val done: RunDone?) {
  companion object {
    fun of(raw: FocusRun, steady: SteadyView, held: Map<String, HeldDecision>, waiting: Set<String>): RunView {
      val run = raw.settle(waiting)
      val inRun = run.asks.mapTo(HashSet()) { it.id }
      val undo =
        held.values.filter { it.decision.askId in inRun }.maxByOrNull { it.untilEpochMilli }
          ?.let { UndoBar(it.decision.askId, "Sent to ${it.decision.agent}: ${it.label}") }
      if (!run.done) return RunView(run, run.asks[run.index], run.position(), undo, null)
      val answered = run.asks.mapNotNull { a -> (run.outcomes[a.id] as? RunOutcome.Answered)?.let { a to it.label } }
      val left = steady.rows.filter { it.state is RowState.Open || it.state is RowState.Later }.map { it.ask }
      val due = steady.rows.count { it.state is RowState.Open && it.group == SteadyGroup.DueToday }
      val dueLine =
        when {
          left.isEmpty() -> "Nothing is left on Now."
          due == 0 -> "Nothing left is due today."
          due == 1 -> "1 left is due today."
          else -> "$due left are due today."
        }
      return RunView(run, null, "Run done", undo, RunDone(answered, left, FocusRun.offer(steady), steady.fresh.size, dueLine))
    }
  }
}
