package dev.agync.agenthub.model

import dev.agync.agenthub.data.HubState
import java.time.Instant

/** One project's line in the digest: what is new in it, newest first. */
data class DigestLine(val project: String, val events: List<FeedEvent>) {
  val count: Int get() = events.size

  val newest: FeedEvent get() = events.first()

  /** The newest finished and published items by name, then a count of the rest. */
  val summary: String get() = DigestBuilder.summary(events)
}

/** A line as the digest shows it. A seen line keeps its place, and its height, until the screen is left. */
data class DigestRow(val line: DigestLine, val seen: Boolean)

/** The lines the digest held when it was put together, so they do not move while the person works. [since] is when something was last marked seen before. */
data class DigestHold(val lines: List<DigestLine>, val since: Instant? = null)

/**
 * What the digest screen and the card on Now show: [rows] in the held order, [fresh] updates that arrived
 * since and wait under a line until shown, and [undoing] projects marked seen that can still be taken back.
 */
data class DigestView(
  val rows: List<DigestRow> = emptyList(),
  val fresh: Int = 0,
  val undoing: Int = 0,
  /** When the person last marked something seen on this phone, for the "Seen at" line. */
  val markedAt: Instant? = null,
  /** When something was last marked seen before this digest was put together: the "Since 07:10" of its first line. */
  val since: Instant? = null,
) {
  val unseen: List<DigestRow> get() = rows.filter { !it.seen }

  /** Projects with something new. */
  val projects: Int get() = unseen.size

  val updates: Int get() = unseen.sumOf { it.line.count }

  /** "14 updates in 3 projects", of what is still new. */
  val lede: String
    get() = "${plural(updates, "update")} in ${plural(projects, "project")}"

  /** The same, of what the digest opened with. It does not change as projects are marked seen, so the lines below it stay put. */
  val ledeAtOpen: String
    get() = "${plural(rows.sumOf { it.line.count }, "update")} in ${plural(rows.size, "project")}"

  private fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"
}

data class ArrangedDigest(val view: DigestView, val hold: DigestHold?)

/** The digest is put together on the phone from the events the hub already sends. Nothing here asks the hub for more. */
object DigestBuilder {
  /** Events shown under an open line before the rest are offered. */
  const val SHOWN = 4

  /** Lines in the summary that name an item. */
  private const val NAMED = 2

  // An ask is on Now, and what the person answered is a receipt there, so neither is an update.
  private val skipped = setOf(EventKind.Asked, EventKind.Answered, EventKind.Approved)

  private val order = listOf(EventKind.Finished, EventKind.Published, EventKind.Noted, EventKind.Captured, EventKind.Started)

  /** The events above each project's seen cursor, and above the older whole-hub one, with a project to put them under. */
  fun unseen(state: HubState): List<FeedEvent> = state.snapshot?.recent.orEmpty().filter { e -> e.kind !in skipped && e.project != null && !isSeen(state, e) }

  /** Whether the phone has marked the event's project seen up to it, or the older whole-hub mark covers it. */
  private fun isSeen(state: HubState, e: FeedEvent): Boolean {
    val floor = state.seenAt
    val cursor = state.seenCursors[e.project]
    return (floor != null && !e.at.isAfter(floor)) || (cursor != null && !e.at.isAfter(cursor))
  }

  /** One line per project, the project with the newest update first. */
  fun lines(events: List<FeedEvent>): List<DigestLine> =
    events.filter { it.project != null }.groupBy { it.project!! }
      .map { (project, list) -> DigestLine(project, list.sortedWith(compareByDescending<FeedEvent> { it.at }.thenBy { it.id })) }
      .sortedWith(compareByDescending<DigestLine> { it.newest.at }.thenBy { it.project })

  /** "Finished: tests green on staging. Published: release notes v2. 4 more." */
  fun summary(events: List<FeedEvent>): String {
    val newest = events.sortedByDescending { it.at }
    val named = order.mapNotNull { kind -> newest.firstOrNull { it.kind == kind } }.take(NAMED)
    val rest = newest.size - named.size
    val clauses = named.map { "${label(it.kind)}: ${subject(it)}." }
    val more = if (rest > 0) listOf("$rest more.") else emptyList()
    return (clauses + more).ifEmpty { listOf(if (newest.size == 1) "1 update." else "${newest.size} updates.") }.joinToString(" ")
  }

  private fun label(kind: EventKind) =
    when (kind) {
      EventKind.Finished -> "Finished"
      EventKind.Published -> "Published"
      EventKind.Noted -> "Note"
      EventKind.Captured -> "Captured"
      else -> "Started"
    }

  private val verb = Regex("""^(finished|published|noted|captured|started)\b:?\s*""", RegexOption.IGNORE_CASE)

  /** The item by name: the event's text without the verb that opens it, and without its closing full stop. */
  private fun subject(e: FeedEvent): String = AgentMarkdown.title(e.text).let { t -> t.replace(verb, "").trimEnd('.').ifEmpty { t.trimEnd('.') } }

  /**
   * Puts the digest of [state] in the held order. With no [hold] it is made now from what is unseen; with one, the
   * lines stay as they were and only whether each is seen changes. [markedAt] is the last time something was marked seen.
   */
  fun arrange(hold: DigestHold?, state: HubState): ArrangedDigest {
    val current = lines(unseen(state))
    val kept = hold ?: DigestHold(current, state.seenMarkedAt ?: state.seenAt)
    val unseen = current.flatMapTo(HashSet()) { l -> l.events.map { it.id } }
    val shown = kept.lines.flatMapTo(HashSet()) { l -> l.events.map { it.id } }
    // Seen means the phone's cursor covers the line, not that its events are gone: the hub only keeps so many recent ones.
    val rows = kept.lines.map { l -> DigestRow(l, seen = isSeen(state, l.newest)) }
    val fresh = unseen.count { it !in shown }
    return ArrangedDigest(DigestView(rows, fresh, state.seenHeld.size, state.seenMarkedAt, kept.since), kept)
  }
}
