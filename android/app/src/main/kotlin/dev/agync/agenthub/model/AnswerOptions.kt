package dev.agync.agenthub.model

/** An ask's suggested answer: what is sent, what is shown, and whether the agent recommends it. */
data class AnswerOption(val value: String, val label: String, val recommended: Boolean)

/**
 * Agents mark their pick by ending an option with "(recommended)"; the hub carries no separate field.
 * The suffix is dropped from every label that has it, only the first such option is the pick, and
 * the pick comes first with the rest in the agent's order.
 */
object AnswerOptions {
  private val marker = Regex("""\s*\(recommended\)\s*$""", RegexOption.IGNORE_CASE)

  fun of(options: List<String>): List<AnswerOption> {
    val first = options.indexOfFirst { marker.containsMatchIn(it) }
    val all = options.mapIndexed { i, v ->
      AnswerOption(v, v.replace(marker, "").trim().ifEmpty { v.trim() }, i == first)
    }
    return if (first > 0) listOf(all[first]) + all.filterIndexed { i, _ -> i != first } else all
  }
}
