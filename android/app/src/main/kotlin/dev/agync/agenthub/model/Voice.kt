package dev.agync.agenthub.model

import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** The one word the audio check ends on. The words carry the state; bars and colour only repeat it. */
enum class AudioQuality(val word: String, val line: String) {
  Good("Good for voice", "Speak as you would to a person."),
  Noisy("Noisy", "Buttons first. Hold the mic to speak."),
  TooNoisy("Too noisy for voice", "The room is about as loud as your voice."),
  NotOnPhone("Not on this phone", "Needs the English speech pack. Never falls back to a cloud service."),

  /** The microphone was not allowed: read aloud and big buttons still work. */
  NoMic("Microphone off", "Voice answers are off. Read aloud and the buttons still work."),
  ;

  /** Whether the phone listens at all. Noisy listens only when asked; the others do not listen. */
  val listens: Boolean get() = this == Good || this == Noisy

  /** Bars out of three, for the glyph beside the word. */
  val bars: Int get() = when (this) { Good -> 3; Noisy -> 2; TooNoisy -> 1; NotOnPhone, NoMic -> 0 }
}

/** Where the microphone is. A Bluetooth headset in call mode is narrowband, and is at best Noisy. */
enum class MicKind(val label: String) { Phone("Phone mic"), Wired("Headset, wired"), Bluetooth("Headset, Bluetooth"), BluetoothNarrow("Headset, Bluetooth call mode") }

/** Room sound before anyone speaks: its level in dB below full scale, and whether the input clipped. */
data class AudioSample(val roomDbfs: Double, val clipped: Boolean)

/**
 * What the audio check found: the mic, where speech goes, a sample of the room, and whether a recogniser
 * runs on the phone for the language. [sample] is null when the microphone was not allowed.
 */
data class AudioReport(
  val mic: MicKind,
  val headphones: Boolean,
  val sample: AudioSample?,
  val onDevice: Boolean,
  val language: String = "English",
  val micAllowed: Boolean = true,
) {
  val quality: AudioQuality get() = AudioCheck.quality(this)
}

object AudioCheck {
  /** Speech close to a phone or headset mic, assumed before the person speaks. A starting point to tune on devices. */
  const val SPEECH_DBFS = -26.0

  /** Speech this far above the room is Good; between [NOISY_DB] and this it is Noisy; under it, Too noisy. */
  const val GOOD_DB = 20.0
  const val NOISY_DB = 10.0

  /** How far speech is expected to stand above the room. */
  fun margin(s: AudioSample): Double = SPEECH_DBFS - s.roomDbfs

  fun quality(r: AudioReport): AudioQuality {
    if (!r.micAllowed || r.sample == null) return AudioQuality.NoMic
    if (!r.onDevice) return AudioQuality.NotOnPhone
    val m = margin(r.sample)
    return when {
      r.sample.clipped || m < NOISY_DB -> AudioQuality.TooNoisy
      m < GOOD_DB || r.mic == MicKind.BluetoothNarrow -> AudioQuality.Noisy
      else -> AudioQuality.Good
    }
  }

  /** The room in words, for the Level row. */
  fun roomWords(s: AudioSample?): String {
    if (s == null) return "Not measured"
    if (s.clipped) return "Too loud to measure"
    val m = margin(s)
    return when {
      m >= 30 -> "Quiet room"
      m >= GOOD_DB -> "Quiet street"
      m >= NOISY_DB -> "Some talk nearby"
      else -> "As loud as speech"
    }
  }

  /** The level meter: 0 to 6 bars lit for the margin, so a quiet room lights most of them. */
  fun meterBars(s: AudioSample?): Int = if (s == null || s.clipped) 0 else (margin(s) / 6.0).toInt().coerceIn(0, 6)
}

/** What is read on the speaker when there are no headphones. Asked once per phone and remembered. */
enum class SpeakerReads(val key: String, val label: String, val detail: String) {
  Titles("titles", "Titles only", "Agent and question. No details."),
  Everything("all", "Everything", "The whole ask and its options."),
  Nothing("none", "Nothing: captions only", "Voice answers still work."),
  ;

  companion object {
    fun of(key: String?): SpeakerReads? = entries.firstOrNull { it.key == key }
  }
}

/** How much of each ask is read aloud on this walk. Captions show whatever is read, and always show. */
enum class ReadMode { Everything, Titles, Captions }

/** A phrase read aloud and shown as a caption. [title] is the ask's own sentence, drawn larger. */
/** One thing said aloud. [offer] marks the line that offers a pile: the screen shows that offer as a card, not as a caption. */
data class Phrase(val text: String, val title: Boolean = false, val offer: Boolean = false)

/** What walk mode reads for an ask, as phrases, and when an ask is handed back to the screen. */
object Readout {
  private val numbers = listOf("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten")

  const val CONFIDENTIAL = "An ask in a confidential project."

  /** Why an ask does not read well aloud, or null when it does: a table or code in its body. */
  fun needsScreen(ask: Ask): String? {
    val body = ask.prose ?: return null
    if (body.contains("```") || body.lines().any { it.startsWith("    ") && it.isNotBlank() }) return "it has code that does not read well aloud"
    if (body.lines().any { Regex("""^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?\s*$""").matches(it) }) return "it has a table that does not read well aloud"
    return null
  }

  /** Markdown and paths, said as words: no asterisk, backtick or pipe is read out. */
  fun spoken(text: String): String =
    AgentMarkdown.title(text).replace(Regex("""(?<=\w)[/_](?=\w)"""), " ").replace(Regex("""[`*_#>|~]"""), "").replace(Regex("""\s+"""), " ").trim()

  /** The ask's sentence as a phrase of its own, ending in a stop so the voice pauses after it. */
  private fun titled(text: String): String = spoken(text).let { if (it.isEmpty() || it.last() in ".?!") it else "$it." }

  fun phrases(ask: Ask, mode: ReadMode, confidential: Boolean, zone: ZoneId, now: Instant): List<Phrase> {
    if (confidential) {
      val rest = if (ask.kind == AskKind.Approval) "Approve and Decline are on screen." else "Its answers are on screen."
      return listOf(Phrase(CONFIDENTIAL, title = true), Phrase(rest))
    }
    if (mode == ReadMode.Titles) return listOf(Phrase("${ask.agent} asks: ${titled(ask.sentence)}", title = true))
    val out = mutableListOf(Phrase(titled(ask.sentence), title = true))
    firstSentence(ask.prose)?.let { out += Phrase(it) }
    ask.deadline?.let { d ->
      out += Phrase(if (ask.kind == AskKind.Approval) "It declines itself ${whenWords(d, zone, now)}." else "It needs an answer ${whenWords(d, zone, now)}.")
    }
    out += Phrase(options(ask))
    return out
  }

  /** The line that offers a pile: how many more share the answers, and that answering them together is a tap. */
  fun pile(pile: Pile): String {
    val more = pile.size - 1
    val all = if (pile.size == 2) "both" else "all ${numbers.getOrElse(pile.size - 1) { pile.size.toString() }.lowercase()}"
    val others = numbers.getOrElse(more - 1) { more.toString() }
    return "$others more from ${spoken(pile.agent)} ${if (more == 1) "has" else "have"} the same answers. To answer $all together, tap Answer ${pile.size} together."
  }

  /** "One: main, recommended. Two: release 1.21 with backports." An approval says its two words. */
  fun options(ask: Ask): String {
    if (ask.kind == AskKind.Approval) return "Say approve or decline."
    val opts = AnswerOptions.of(ask.answers)
    if (opts.isEmpty()) return "Reply on screen."
    return opts.mapIndexed { i, o -> "${numbers.getOrElse(i) { (i + 1).toString() }}: ${spoken(o.label)}${if (o.recommended) ", recommended" else ""}." }.joinToString(" ")
  }

  /** The folded context, for "more context". */
  fun context(ask: Ask): String = AskText.contextAfterWhy(ask)?.let(AgentMarkdown::plain)?.let(::spoken) ?: "There is no more context."

  private fun firstSentence(prose: String?): String? =
    prose?.trim()?.takeIf { it.isNotEmpty() && needsScreenText(it) == null }?.let(AgentMarkdown::firstSentence)?.let(::spoken)?.takeIf { it.isNotEmpty() }

  private fun needsScreenText(t: String): String? = needsScreen(Ask("", AskKind.Question, "", "", prose = t, askedAt = Instant.EPOCH))

  /** A deadline as words, never a countdown: "at 6 in the evening", "tomorrow at half past 9 in the morning". */
  fun whenWords(at: Instant, zone: ZoneId, now: Instant): String {
    val t = at.atZone(zone)
    val days = java.time.temporal.ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), t.toLocalDate())
    val time = "at " + timeWords(t.hour, t.minute)
    return when (days) {
      0L -> time
      1L -> "tomorrow $time"
      else -> "on ${t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK)} $time"
    }
  }

  fun timeWords(hour: Int, minute: Int): String {
    if (minute == 0 && hour == 12) return "noon"
    if (minute == 0 && hour == 0) return "midnight"
    val next = minute > 30
    val h = if (next) (hour + 1) % 24 else hour
    val h12 = if (h % 12 == 0) 12 else h % 12
    val period =
      when (h) {
        in 5..11 -> "in the morning"
        in 12..16 -> "in the afternoon"
        in 17..20 -> "in the evening"
        else -> "at night"
      }
    val clock =
      when (minute) {
        0 -> "$h12"
        15 -> "quarter past $h12"
        30 -> "half past $h12"
        45 -> "quarter to $h12"
        else -> if (next) "${60 - minute} to $h12" else "$minute past $h12"
      }
    return "$clock $period"
  }
}

/** One word of what was heard, with what the recogniser also thought it might be. A word with alternatives is unsure. */
data class HeardWord(val text: String, val alternatives: List<String> = emptyList()) {
  val unsure: Boolean get() = alternatives.isNotEmpty()
}

/** What was heard, word by word. */
data class Transcript(val words: List<HeardWord> = emptyList()) {
  val text: String get() = words.joinToString(" ") { it.text }

  fun replace(index: Int, word: String): Transcript =
    if (index !in words.indices) this else Transcript(words.mapIndexed { i, w -> if (i == index) HeardWord(word.trim()) else w })

  companion object {
    /** A live partial result: words only, nothing to correct yet. */
    fun partial(text: String): Transcript = Transcript(text.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }.map { HeardWord(it) })

    /**
     * The recogniser's best guess, with the words its other guesses disagree on marked unsure. Only guesses of the
     * same length are compared word by word, so a word is offered only what was heard in its place.
     */
    fun of(hypotheses: List<String>): Transcript {
      val split = hypotheses.map { h -> h.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() } }.filter { it.isNotEmpty() }
      val best = split.firstOrNull() ?: return Transcript()
      val others = split.drop(1).filter { it.size == best.size }
      return Transcript(
        best.mapIndexed { i, w ->
          HeardWord(w, others.map { it[i] }.filter { !it.equals(w, ignoreCase = true) }.distinctBy { it.lowercase() })
        },
      )
    }
  }
}

/** What a short command does. Only [Send] sends, and only what is already shown as picked. */
sealed interface Said {
  /** Selects an answer; it is shown under "Heard as" and waits for "send". */
  data class Choose(val option: AnswerOption) : Said

  data object Approve : Said

  data object Decline : Said

  data object Send : Said

  data object Undo : Said

  data object Later : Said

  data object Next : Said

  data object Again : Said

  /** Reads the folded context aloud. "Ask for more context" is [Nudge], not this. */
  data object MoreContext : Said

  /** Puts the ask to its agent instead of answering it. Shown under "Heard as" and sent only on "send" or a tap. */
  data class Nudge(val ask: NudgeAsk) : Said

  data object Pause : Said

  data object Stop : Said

  data object Cancel : Said

  /** Nothing the phone knows. It is shown, and nothing happens. */
  data object Unknown : Said
}

/** A parsed utterance. [note] is what was said after the answer word, kept for an approval's note. */
data class Heard(val said: Said, val note: String? = null)

/**
 * The short commands of walk mode. An utterance that picks an answer never also sends it: "two, send" picks two
 * and waits, so what goes is always what was shown first.
 */
object VoiceCommands {
  private val ordinals =
    mapOf(
      "one" to 0, "1" to 0, "first" to 0, "two" to 1, "2" to 1, "second" to 1, "to" to 1, "too" to 1, "three" to 2, "3" to 2, "third" to 2,
      "four" to 3, "4" to 3, "fourth" to 3, "for" to 3, "five" to 4, "5" to 4, "fifth" to 4,
    )

  private val filler = setOf("the", "a", "an", "please", "ok", "okay", "um", "uh", "it", "that", "one", "option", "number", "answer", "choose", "pick", "go", "with", "i", "say", "let's", "lets", "from", "cut", "use", "take")

  private fun words(text: String): List<String> =
    text.lowercase(Locale.UK).replace(Regex("""[^\p{L}\p{N}'.\s]"""), " ").replace(Regex("""(?<!\d)\.|\.(?!\d)"""), " ").split(Regex("""\s+""")).filter { it.isNotEmpty() }

  fun parse(text: String, ask: Ask?): Heard {
    val w = words(text)
    if (w.isEmpty()) return Heard(Said.Unknown)
    val joined = w.joinToString(" ")
    if (ask != null) choose(w, ask)?.let { return it }
    val short = w.size <= 4
    // Only a plain "send" sends. "don't send", "undo send" or "cancel send" never do.
    val plain = w.filter { it !in setOf("ok", "okay", "please", "it", "that", "now", "yes") }
    val negated = w.any { it in setOf("not", "don't", "dont", "no", "never", "undo", "cancel", "stop", "wait") }
    return Heard(
      when {
        joined == "undo" || joined.startsWith("undo") || joined == "take it back" -> Said.Undo
        joined == "cancel" || joined == "try again" || (short && "cancel" in w) -> Said.Cancel
        joined == "stop" || joined.startsWith("stop walk") || (short && "stop" in w && "send" !in w) -> Said.Stop
        plain == listOf("send") && !negated -> Said.Send
        !negated && nudge(w) != null -> Said.Nudge(nudge(w)!!)
        joined == "later" || (short && "later" in w) -> Said.Later
        joined == "next" || joined == "skip" || (short && ("next" in w || "skip" in w)) -> Said.Next
        (joined.contains("more context") && w.none { it in setOf("ask", "asks", "asked", "asking") }) || joined == "more" -> Said.MoreContext
        joined.contains("read again") || joined == "again" || joined == "repeat" || (short && ("again" in w || "repeat" in w)) -> Said.Again
        joined == "pause" || (short && "pause" in w) -> Said.Pause
        else -> Said.Unknown
      },
    )
  }

  /**
   * "still relevant" asks if it still matters; "ask for more" or "ask for context" asks for more. The word "ask" is what
   * tells "ask for more context" from "more context", which reads the context aloud.
   */
  private fun nudge(w: List<String>): NudgeAsk? {
    val joined = w.joinToString(" ")
    return when {
      "still relevant" in joined || "still matter" in joined -> NudgeAsk.Relevance
      w.any { it in setOf("ask", "asks", "asked", "asking") } && ("for more" in joined || "for context" in joined || "more context" in joined) -> NudgeAsk.Context
      else -> null
    }
  }

  /** The answer the words pick, with what follows the answer word as a note, or null when they pick none. */
  private fun choose(w: List<String>, ask: Ask): Heard? {
    if (ask.kind == AskKind.Approval) {
      val approve = w.indexOfFirst { it == "approve" || it == "approved" || it == "yes" }
      val decline = w.indexOfFirst { it == "decline" || it == "declined" || it == "deny" || it == "reject" || it == "no" }
      val at = listOf(approve, decline).filter { it >= 0 }.minOrNull() ?: return null
      return Heard(if (at == approve) Said.Approve else Said.Decline, note(w, at))
    }
    val opts = AnswerOptions.of(ask.answers)
    if (opts.isEmpty()) return null
    // A label said in full wins over a number inside it ("Wait for PR 212" is not "two").
    val byLabel =
      opts.mapIndexedNotNull { i, o ->
        val lw = words(o.label).filter { it !in filler }
        if (lw.isEmpty()) return@mapIndexedNotNull null
        val at = indexOfRun(w, lw) ?: if (lw.all { it in w }) w.indexOf(lw.last()) - lw.size + 1 else null
        at?.let { Triple(i, lw.size, it) }
      }.maxByOrNull { it.second }
    if (byLabel != null) return Heard(Said.Choose(opts[byLabel.first]), note(w, byLabel.third + byLabel.second - 1))
    val rec = w.indexOfFirst { it == "recommended" || it == "pick" && w.getOrNull(w.indexOf(it) - 1) in setOf("your", "the") }
    if (rec >= 0) opts.firstOrNull { it.recommended }?.let { return Heard(Said.Choose(it), note(w, rec)) }
    // A number word counts only when it stands for an answer: alone, or after "option", "number" or "the".
    for ((i, word) in w.withIndex()) {
      val n = ordinals[word] ?: continue
      if (word in setOf("to", "too", "for") && w.size > 1) continue
      val before = w.getOrNull(i - 1)
      if (w.size <= 3 || before in setOf("option", "number", "answer", "the") || i == 0) {
        opts.getOrNull(n)?.let { return Heard(Said.Choose(it), note(w, i)) }
      }
    }
    return null
  }

  private fun indexOfRun(w: List<String>, run: List<String>): Int? {
    for (i in 0..(w.size - run.size)) if (w.subList(i, i + run.size) == run) return i
    return null
  }

  private fun note(w: List<String>, at: Int): String? =
    w.drop(at + 1).dropWhile { it in setOf("and", "but", "because", "so") }.joinToString(" ").trim().takeIf { it.split(" ").size >= 2 }
}
