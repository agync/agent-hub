package dev.agync.agenthub.model

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** One time an ask can be put off to on this phone. [afterDeadline] is set when the ask declines itself first. */
data class LaterOption(val label: String, val until: Instant, val afterDeadline: Boolean, val default: Boolean)

/** The times Later offers: in an hour, this evening, tomorrow morning. The default is the first the deadline does not pass. */
object LaterTimes {
  private val evening = LocalTime.of(18, 0)
  private val morning = LocalTime.of(9, 0)

  fun options(ask: Ask, now: Instant, zone: ZoneId): List<LaterOption> {
    val today = now.atZone(zone).toLocalDate()
    val hour = now.plus(Duration.ofHours(1))
    val tonight = today.atTime(evening).atZone(zone).toInstant()
    val tomorrow = today.plusDays(1).atTime(morning).atZone(zone).toInstant()
    val times = buildList {
      add("In 1 hour" to hour)
      if (tonight.isAfter(hour)) add("This evening" to tonight)
      add("Tomorrow morning" to tomorrow)
    }
    val late = { until: Instant -> ask.deadline?.isBefore(until) == true }
    val first = times.indexOfFirst { !late(it.second) }
    return times.mapIndexed { i, (label, until) -> LaterOption(label, until, late(until), i == first) }
  }
}
