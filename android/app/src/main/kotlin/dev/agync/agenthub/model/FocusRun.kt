package dev.agync.agenthub.model

import dev.agync.agenthub.data.HeldDecision
import java.time.Instant

/** What became of an ask in a run. */
sealed interface RunOutcome {
  data class Answered(val label: String) : RunOutcome

  data class Later(val until: Instant) : RunOutcome

  /** The person asked the agent about it instead (a nudge): the ask stays open and leaves the run like Later. */
  data class Asked(val ask: NudgeAsk) : RunOutcome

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
  /** The asks each pile answered together, so the done screen can count decisions as well as asks. */
  val piled: List<Set<String>> = emptyList(),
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

  /** A nudge held for the ask: the run moves on as it does for Later. Undo brings the ask back. */
  fun asked(askId: String, ask: NudgeAsk, waiting: Set<String>): FocusRun = moveOn(askId, RunOutcome.Asked(ask), waiting)

  private fun moveOn(askId: String, outcome: RunOutcome, waiting: Set<String>): FocusRun {
    val at = asks.indexOfFirst { it.id == askId }
    if (at < 0) return this
    return copy(outcomes = outcomes + (askId to outcome), index = maxOf(index, at + 1), done = false).settle(waiting)
  }

  fun skip(askId: String, waiting: Set<String>): FocusRun = moveOn(askId, RunOutcome.Skipped, waiting)

  /**
   * A pile answered with one choice. Each ask in it is answered, and the run settles on the first ask with nothing
   * said, so an ask between two in the pile is not passed over.
   */
  fun answeredTogether(ids: Collection<String>, label: String, waiting: Set<String>): FocusRun {
    val inRun = ids.filter { id -> asks.any { it.id == id } }
    if (inRun.isEmpty()) return this
    return copy(outcomes = outcomes + inRun.associateWith { RunOutcome.Answered(label) }, piled = piled + listOf(inRun.toSet()), done = false).settle(waiting)
  }

  /** Undo on an answer: the ask comes back on screen with nothing sent. */
  fun undo(askId: String): FocusRun = undo(listOf(askId))

  /** Undo on a pile: every ask in it comes back, and the first of them is on screen. */
  fun undo(ids: Collection<String>): FocusRun {
    val at = ids.map { id -> asks.indexOfFirst { it.id == id } }.filter { it >= 0 }.minOrNull() ?: return this
    return copy(outcomes = outcomes - ids.toSet(), piled = piled.map { it - ids.toSet() }.filter { it.isNotEmpty() }, index = at, done = false)
  }

  /** Drops an answer the hub did not take, so the done screen does not claim it. */
  fun forget(askId: String): FocusRun = copy(outcomes = outcomes - askId, piled = piled.map { it - askId }.filter { it.isNotEmpty() })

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

/** The undo bar under a run: the last answer still held on the phone, or the pile held with it. */
data class UndoBar(val askId: String, val message: String, val count: Int = 1) {
  val actionLabel: String get() = if (count > 1) "Undo all" else "Undo"
}

/** An answer of the run that has left the phone: what a follow-up quotes. [label] is what was sent, [at] when. */
data class FollowTarget(val ask: Ask, val label: String, val at: Instant)

/** The bar that takes the undo bar's place once nothing is held: the last answer sent, with Follow up. */
data class FollowBar(val target: FollowTarget, val message: String)

/** An ask the run asked the agent about, and where that stands now, in words. */
data class AskedLine(val ask: Ask, val line: String)

/** The planned stop: what was answered, what can wait, and whether to keep going. */
data class RunDone(
  val answered: List<Pair<Ask, String>>,
  val left: List<Ask>,
  val more: RunOffer?,
  val newAsks: Int,
  /** "Nothing left is due today.", or how many are. */
  val dueLine: String,
  /** What the person decided: a pile answered together is one decision. */
  val decisions: Int = answered.size,
  /** The asks the run put to the agent instead of answering. */
  val asked: List<AskedLine> = emptyList(),
) {
  val headline: String
    get() =
      when {
        answered.isEmpty() -> "Nothing answered. You can stop here."
        decisions < answered.size -> "${answered.size} done in $decisions ${if (decisions == 1) "decision" else "decisions"}. You can stop here."
        else -> "${answered.size} done. You can stop here."
      }
}

/**
 * What the run screen shows: the ask on screen, or the done screen, and the undo bar when an answer is held. [pile] is
 * the offer to answer the ask on screen together with others in the run, or null. [follow] is the bar that offers a
 * follow-up on the last answer sent, and [targets] every answer that can be followed up.
 */
data class RunView(
  val run: FocusRun, val current: Ask?, val position: String, val undo: UndoBar?, val done: RunDone?, val pile: Pile? = null,
  val follow: FollowBar? = null, val targets: Map<String, FollowTarget> = emptyMap(),
  val nextAsk: Ask? = null, val nextPile: Pile? = null,
) {
  companion object {
    /** [sent] is what this phone sent per ask, and [unsent] the asks whose answer still waits in the outbox: neither can be followed up yet. */
    fun of(
      raw: FocusRun, steady: SteadyView, held: Map<String, HeldDecision>, waiting: Set<String>, now: Instant = Instant.now(),
      sent: Map<String, Sent> = emptyMap(), unsent: Set<String> = emptySet(), latest: Map<String, Ask> = emptyMap(),
    ): RunView {
      val run = raw.settle(waiting)
      val inRun = run.asks.mapTo(HashSet()) { it.id }
      val newest = newestHeld(held, inRun)
      val undo = newest?.let { undoBar(it, held, inRun) }
      val targets =
        run.asks.mapNotNull { a ->
          val o = run.outcomes[a.id] as? RunOutcome.Answered ?: return@mapNotNull null
          val at = sent[a.id]?.at ?: return@mapNotNull null
          if (a.id in held || a.id in unsent) null else a.id to FollowTarget(a, o.label, at)
        }.toMap()
      // The last answer sent, with Follow up, takes the undo bar's place once nothing is held. The done screen lists every one.
      val follow = if (undo != null) null else run.outcomes.keys.lastOrNull { it in targets }?.let { id -> targets.getValue(id).let { t -> FollowBar(t, "Sent to ${t.ask.agent}: ${t.label}") } }
      if (!run.done) {
        // The ask as the hub has it now: an agent's reply may have added to it since the run began.
        fun eligible(a: Ask): Boolean = a.id !in run.outcomes && a.id in waiting
        val current = run.asks[run.index].let { latest[it.id] ?: it }
        val candidates = run.asks.filterIndexed { i, a -> i >= run.index && eligible(a) }
        val nextIndex = run.asks.indices.firstOrNull { i -> i > run.index && eligible(run.asks[i]) }
        var nextAsk: Ask? = null
        var nextPile: Pile? = null
        if (nextIndex != null) {
          val resolved = run.asks[nextIndex].let { latest[it.id] ?: it }
          nextAsk = resolved
          nextPile = Piles.offer(resolved, run.asks.filterIndexed { i, a -> i >= nextIndex && eligible(a) }, now)
        }
        return RunView(run, current, run.position(), undo, null, Piles.offer(current, candidates, now), follow, targets, nextAsk, nextPile)
      }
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
      val answeredIds = answered.mapTo(HashSet()) { it.first.id }
      val piles = run.piled.map { g -> g.count { it in answeredIds } }.filter { it > 0 }
      val decisions = answered.size - piles.sum() + piles.size
      return RunView(run, null, "Run done", undo, RunDone(answered, left, FocusRun.offer(steady), steady.fresh.size, dueLine, decisions, asked(run, latest, held)), follow = follow, targets = targets)
    }

    private fun asked(run: FocusRun, latest: Map<String, Ask>, held: Map<String, HeldDecision>): List<AskedLine> =
      run.asks.mapNotNull { a ->
        val o = run.outcomes[a.id] as? RunOutcome.Asked ?: return@mapNotNull null
        val now = latest[a.id] ?: a
        AskedLine(now, askedLine(now, o.ask, a.id in held))
      }

    /** Where an ask the run put to the agent stands: still waiting for it, replied, withdrawn or answered some other way. */
    private fun askedLine(ask: Ask, kind: NudgeAsk, held: Boolean): String {
      if (ask.status == AskStatus.Withdrawn) return "Withdrawn by ${ask.decidedBy ?: ask.agent}" + ask.decidedWith?.let { ": $it" }.orEmpty()
      if (!ask.waiting) return "answered, no longer waits"
      val reply = ask.reply
      if (reply != null && !held) return "${NudgeWords.replied(ask.agent, reply)} · back in Needs you"
      return (if (kind == NudgeAsk.Context) "asked for more" else "asked if it still matters") + " · waits on Now when it replies"
    }

    /** The answer the run held last: the latest to go, and of two that go together, the one held after. */
    fun newestHeld(held: Map<String, HeldDecision>, inRun: Set<String>): HeldDecision? =
      held.values.withIndex().filter { it.value.decision.askId in inRun }.maxWithOrNull(compareBy({ it.value.untilEpochMilli }, { it.index }))?.value

    private fun undoBar(newest: HeldDecision, held: Map<String, HeldDecision>, inRun: Set<String>): UndoBar {
      val d = newest.decision
      d.kind.nudge?.let { return UndoBar(d.askId, NudgeWords.held(d.agent, it, d.sentence)) }
      val group = newest.group
      val together = if (group == null) 1 else held.values.count { it.group == group && it.decision.askId in inRun }
      if (together < 2) return UndoBar(d.askId, "Sent to ${d.agent}: ${newest.label}")
      return UndoBar(d.askId, "Sent to ${d.agent}: $together answers, ${newest.label}", together)
    }
  }
}
