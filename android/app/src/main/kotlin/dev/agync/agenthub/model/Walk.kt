package dev.agync.agenthub.model

import java.time.Instant
import java.time.ZoneId

/** Where walk mode is. */
sealed interface WalkPhase {
  /** Before the microphone is asked for: why walk mode wants it. */
  data object Why : WalkPhase

  /** The 2 second sample. */
  data object Checking : WalkPhase

  /** No headphones and nothing remembered: what to read on the speaker. [choice] is the one selected. */
  data class SpeakerQuestion(val choice: SpeakerReads) : WalkPhase

  /** The audio check's result and the start button, or the paused screen when it is too noisy. */
  data object Checked : WalkPhase

  /** An ask on screen, read aloud. [phrase] is the one being spoken, or null when nothing is. */
  data class Reading(val phrase: Int?) : WalkPhase

  data object Paused : WalkPhase

  /** The mic is open and words appear as they are heard. */
  data class Listening(val transcript: Transcript) : WalkPhase

  /** What was heard and what it was taken as, waiting on "send" or a tap. */
  data class Confirm(val transcript: Transcript, val heard: Heard) : WalkPhase

  /** No asks need the person: walk mode never waits for new ones. */
  data object Empty : WalkPhase

  /** Walk mode is over; the mic and the speaker are off. */
  data object Ended : WalkPhase
}

/** What walk mode asks of the phone and of the run. The controller carries these out; tests read them. */
sealed interface WalkEffect {
  data object AskForMic : WalkEffect

  data class Check(val micAllowed: Boolean) : WalkEffect

  data class Remember(val reads: SpeakerReads) : WalkEffect

  data object StartRun : WalkEffect

  /** Speaks [phrases] after what is already queued, or in its place when [flush]. */
  data class Speak(val phrases: List<String>, val flush: Boolean) : WalkEffect

  data object StopSpeaking : WalkEffect

  data object Listen : WalkEffect

  /** Stops listening and lets the recogniser give what it heard. */
  data object StopListening : WalkEffect

  /** Stops listening and drops what was heard. */
  data object CancelListening : WalkEffect

  data class Answer(val ask: Ask, val option: AnswerOption) : WalkEffect

  /** A pile answered with one choice, by a tap. Nothing a person says ever makes this effect. */
  data class AnswerPile(val asks: List<Ask>, val label: String) : WalkEffect

  data class Decide(val ask: Ask, val approve: Boolean, val note: String?) : WalkEffect

  data class Later(val ask: Ask) : WalkEffect

  /** Puts [ask] to its agent, held for the undo window like an answer. */
  data class Nudge(val ask: Ask, val kind: NudgeAsk) : WalkEffect

  data class Skip(val ask: Ask) : WalkEffect

  /** Takes back the newest answer still held on the phone. */
  data object Undo : WalkEffect

  data object EndRun : WalkEffect

  /** Lets go of the speech engine and the recogniser, once anything still queued has been said. */
  data object Release : WalkEffect
}

/** Walk mode's state, as the screen draws it. */
data class WalkState(
  val phase: WalkPhase = WalkPhase.Why,
  val report: AudioReport? = null,
  /** What this phone reads on the speaker, or null when it has never been asked. */
  val remembered: SpeakerReads? = null,
  val mode: ReadMode = ReadMode.Everything,
  /** Whether the phone takes voice answers on this walk. Off, the big buttons carry it. */
  val voice: Boolean = true,
  val ask: Ask? = null,
  val confidential: Boolean = false,
  val phrases: List<Phrase> = emptyList(),
  /** An answer picked by voice and shown, which "send" or Send will send. */
  val picked: Heard? = null,
  /** A line under the captions, such as "Nothing heard." */
  val notice: String? = null,
  /** Asks handed back to the screen, and why. */
  val handedBack: List<Pair<Ask, String>> = emptyList(),
  /** The privacy line shows on this phone's first audio check only. */
  val firstCheck: Boolean = false,
  /** Open the mic after the options are read, instead of holding the button. */
  val listenAfter: Boolean = false,
  /** The reply field opens on the next question: "Type" on the too-noisy screen. */
  val typing: Boolean = false,
) {
  val quality: AudioQuality? get() = report?.quality

  /** Voice is the way in: a good room and a recogniser. Otherwise the buttons come first. */
  val voiceFirst: Boolean get() = voice && quality == AudioQuality.Good

  /** Whether a mic button is offered at all. */
  val canTalk: Boolean get() = voice && quality?.listens == true
}

private const val CANNOT_NUDGE = "This ask cannot be put to its agent now."

/**
 * Walk mode: the focus run, read aloud. It never sends on its own: a voice answer is shown first and goes only on
 * "send" or a tap, and then through the run's undo window like any other. Every call returns what the phone should
 * do next; [state] is what the screen shows.
 */
class WalkMachine(
  remembered: SpeakerReads?,
  listenAfter: Boolean = false,
  firstCheck: Boolean = false,
  private val zone: ZoneId = ZoneId.systemDefault(),
  private val now: () -> Instant = Instant::now,
) {
  var state = WalkState(remembered = remembered, listenAfter = listenAfter, firstCheck = firstCheck)
    private set

  private fun set(s: WalkState): WalkState = s.also { state = it }

  /** The last ask was handed back, so its note stays under the next one. */
  private var handedBack = false

  /** The ask on screen is the run's last, so no "say undo" is promised: the mic goes off when the run ends. */
  private var last = false

  private fun speakable(): Boolean = state.mode != ReadMode.Captions

  /** Walk mode opened. With no asks it says so and never touches the mic. */
  fun open(hasAsks: Boolean, micAllowed: Boolean): List<WalkEffect> {
    if (!hasAsks) return set(state.copy(phase = WalkPhase.Empty)).let { emptyList() }
    if (!micAllowed) return emptyList()
    set(state.copy(phase = WalkPhase.Checking))
    return listOf(WalkEffect.Check(true))
  }

  /** "Allow the microphone" on the reason screen. */
  fun allowMic(): List<WalkEffect> = listOf(WalkEffect.AskForMic)

  /** The system's answer, or "Buttons only" (false). A denial is not an error: read aloud and buttons still work. */
  fun micAnswered(granted: Boolean): List<WalkEffect> {
    set(state.copy(phase = WalkPhase.Checking))
    return listOf(WalkEffect.Check(granted))
  }

  fun checked(report: AudioReport): List<WalkEffect> {
    val mode =
      if (report.headphones) ReadMode.Everything
      else when (state.remembered) { SpeakerReads.Everything -> ReadMode.Everything; SpeakerReads.Nothing -> ReadMode.Captions; else -> ReadMode.Titles }
    val ask = !report.headphones && state.remembered == null
    set(state.copy(report = report, mode = mode, voice = report.quality.listens, phase = if (ask) WalkPhase.SpeakerQuestion(SpeakerReads.Titles) else WalkPhase.Checked))
    return emptyList()
  }

  /** Selects a choice in the speaker question. Nothing is remembered until it is confirmed. */
  fun selectSpeaker(reads: SpeakerReads): List<WalkEffect> {
    if (state.phase is WalkPhase.SpeakerQuestion) set(state.copy(phase = WalkPhase.SpeakerQuestion(reads)))
    return emptyList()
  }

  /** "Start: titles only", or Done after Change: the choice is remembered for this phone. */
  fun confirmSpeaker(): List<WalkEffect> {
    val q = state.phase as? WalkPhase.SpeakerQuestion ?: return emptyList()
    val mode = if (state.report?.headphones == true) state.mode else when (q.choice) { SpeakerReads.Titles -> ReadMode.Titles; SpeakerReads.Everything -> ReadMode.Everything; SpeakerReads.Nothing -> ReadMode.Captions }
    set(state.copy(remembered = q.choice, mode = mode, phase = WalkPhase.Checked))
    return listOf(WalkEffect.Remember(q.choice))
  }

  /** Cancel in the question after Change: the remembered choice stays as it was. */
  fun keepSpeaker(): List<WalkEffect> {
    if (state.phase is WalkPhase.SpeakerQuestion && state.remembered != null) set(state.copy(phase = WalkPhase.Checked))
    return emptyList()
  }

  /** Change, beside the remembered choice. */
  fun change(): List<WalkEffect> {
    set(state.copy(phase = WalkPhase.SpeakerQuestion(state.remembered ?: SpeakerReads.Titles)))
    return emptyList()
  }

  fun checkAgain(): List<WalkEffect> {
    val allowed = state.report?.micAllowed ?: true
    set(state.copy(phase = WalkPhase.Checking))
    return listOf(WalkEffect.Check(allowed))
  }

  /**
   * The start button. [other] is the text button under it: titles only with headphones, captions only this time on
   * the speaker; neither changes the remembered choice. [buttons] carries on without voice ("Continue with buttons").
   */
  fun start(other: Boolean = false, buttons: Boolean = false, typing: Boolean = false): List<WalkEffect> {
    var s = state
    if (other) s = s.copy(mode = if (s.report?.headphones == false) ReadMode.Captions else ReadMode.Titles)
    if (buttons || typing) s = s.copy(voice = false, typing = typing)
    set(s.copy(phase = WalkPhase.Reading(null), firstCheck = false))
    return listOf(WalkEffect.StartRun)
  }

  private data class AskReadout(val screenReason: String?, val phrases: List<Phrase>, val spoken: List<String>)

  private fun buildReadout(ask: Ask, confidential: Boolean, pile: Pile?): AskReadout {
    val reason = Readout.needsScreen(ask)
    if (reason != null && !confidential) {
      val said = listOf(Readout.phrases(ask, ReadMode.Titles, false, zone, now()).first().text, AskText.why(ask), "This one needs a screen: $reason. It waits on Now.")
      return AskReadout(screenReason = reason, phrases = emptyList(), spoken = said)
    }
    val phrases = Readout.phrases(ask, state.mode, confidential, zone, now()) + listOfNotNull(pile?.takeIf { !confidential }?.let { Phrase(Readout.pile(it), offer = true) })
    return AskReadout(screenReason = null, phrases = phrases, spoken = phrases.map { it.text })
  }

  /**
   * Returns the exact phrases that [WalkEffect.Speak] would speak for [ask], or an empty list in captions mode.
   * Does not mutate machine state.
   */
  fun previewPhrases(ask: Ask, confidential: Boolean, pile: Pile? = null): List<String> =
    if (!speakable()) emptyList() else buildReadout(ask, confidential, pile).spoken

  /**
   * The run put [ask] on screen. An ask that does not read well aloud is read as its title and why, then handed back.
   * [pile], when the ask is in one, adds a line saying the others can be answered with a tap on screen.
   */
  fun shown(ask: Ask, confidential: Boolean, last: Boolean = false, pile: Pile? = null): List<WalkEffect> {
    // Once walk mode has ended, an answer taken back from its end screen does not start it reading again.
    if (state.phase is WalkPhase.Empty || state.phase is WalkPhase.Ended) return emptyList()
    this.last = last
    val stop = if (state.phase is WalkPhase.Listening) listOf(WalkEffect.CancelListening) else emptyList()
    val readout = buildReadout(ask, confidential, pile)
    if (readout.screenReason != null) {
      val reason = readout.screenReason
      handedBack = true
      set(state.copy(handedBack = state.handedBack + (ask to reason), notice = "The last ask needs a screen: $reason. It waits on Now.", picked = null))
      return stop + (if (speakable()) listOf(WalkEffect.Speak(readout.spoken, flush = false)) else emptyList()) + WalkEffect.Skip(ask)
    }
    val keep = handedBack
    handedBack = false
    set(
      state.copy(
        ask = ask, confidential = confidential, phrases = readout.phrases, picked = null, notice = if (keep) state.notice else null,
        phase = WalkPhase.Reading(if (speakable()) 0 else null),
      ),
    )
    if (!speakable()) return stop + if (state.listenAfter && state.voiceFirst) listen() else emptyList()
    return stop + WalkEffect.Speak(readout.spoken, flush = false)
  }

  /** The speech engine began phrase [index] of the ask. */
  fun phraseStarted(index: Int): List<WalkEffect> {
    if (state.phase is WalkPhase.Reading) set(state.copy(phase = WalkPhase.Reading(index)))
    return emptyList()
  }

  /**
   * Everything queued has been said. In "listen after reading" the mic opens now, on a good room only: after the
   * options, and again after a pick has been read back, to hear "send".
   */
  fun spoken(): List<WalkEffect> {
    if (state.phase is WalkPhase.Confirm && state.picked != null && state.listenAfter && state.voiceFirst) return listen()
    if (state.phase !is WalkPhase.Reading) return emptyList()
    set(state.copy(phase = WalkPhase.Reading(null)))
    return if (state.listenAfter && state.voiceFirst) listen() else emptyList()
  }

  /** "Answer by voice" pressed, or the mic in the app bar. */
  fun talk(): List<WalkEffect> = if (!state.canTalk || state.ask == null || state.phase is WalkPhase.Ended) emptyList() else listOf(WalkEffect.StopSpeaking) + listen()

  private fun listen(): List<WalkEffect> {
    set(state.copy(phase = WalkPhase.Listening(Transcript()), notice = null))
    return listOf(WalkEffect.Listen)
  }

  /** The button let go: the recogniser finishes and gives what it heard. */
  fun letGo(): List<WalkEffect> = if (state.phase is WalkPhase.Listening) listOf(WalkEffect.StopListening) else emptyList()

  fun partial(text: String): List<WalkEffect> {
    if (state.phase is WalkPhase.Listening) set(state.copy(phase = WalkPhase.Listening(Transcript.partial(text))))
    return emptyList()
  }

  /** The recogniser's guesses, best first. */
  fun heard(hypotheses: List<String>): List<WalkEffect> {
    if (state.phase !is WalkPhase.Listening) return emptyList()
    return act(Transcript.of(hypotheses), fixing = false)
  }

  /** Nothing was heard, or the recogniser stopped. [lost] turns voice off for this walk. */
  fun notHeard(lost: Boolean): List<WalkEffect> {
    if (lost) {
      set(state.copy(voice = false, phase = WalkPhase.Reading(null), picked = null, notice = "Voice is off: the recogniser on this phone stopped. The buttons still work."))
      return emptyList()
    }
    if (state.phase !is WalkPhase.Listening) return emptyList()
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = "Nothing heard. Hold the button and speak."))
    return emptyList()
  }

  /** A word tapped and replaced. A fix only ever picks an answer: it never sends, skips or stops. */
  fun fixWord(index: Int, word: String): List<WalkEffect> {
    val c = state.phase as? WalkPhase.Confirm ?: return emptyList()
    return act(c.transcript.replace(index, word), fixing = true)
  }

  private fun act(t: Transcript, fixing: Boolean): List<WalkEffect> {
    val ask = state.ask
    val heard = VoiceCommands.parse(t.text, ask)
    val said = heard.said
    if (fixing && said !is Said.Choose && said !is Said.Approve && said !is Said.Decline) {
      set(state.copy(phase = WalkPhase.Confirm(t, Heard(Said.Unknown)), picked = null))
      return emptyList()
    }
    return when (said) {
      is Said.Choose, Said.Approve, Said.Decline -> {
        set(state.copy(phase = WalkPhase.Confirm(t, heard), picked = heard, notice = null))
        say("Heard ${spokenLabel(heard)}. Say send, or tap Send.")
      }
      is Said.Nudge -> {
        if (ask?.canNudge != true) {
          set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = CANNOT_NUDGE))
          return say(CANNOT_NUDGE)
        }
        set(state.copy(phase = WalkPhase.Confirm(t, heard), picked = heard, notice = null))
        say("Heard ${nudgeHeard(said.ask, ask)}. Say send, or tap Send.")
      }
      Said.Send -> sendPicked(byVoice = true)
      Said.Undo -> { set(state.copy(phase = WalkPhase.Reading(null))); listOf(WalkEffect.Undo) }
      Said.Later -> ask?.let { set(state.copy(phase = WalkPhase.Reading(null))); listOf(WalkEffect.Later(it)) } ?: emptyList()
      Said.Next -> ask?.let { set(state.copy(phase = WalkPhase.Reading(null))); listOf(WalkEffect.Skip(it)) } ?: emptyList()
      Said.Again -> again()
      Said.MoreContext -> moreContext()
      Said.Pause -> pause()
      Said.Stop -> end()
      Said.Cancel -> cancel()
      Said.Unknown -> {
        set(state.copy(phase = WalkPhase.Confirm(t, heard)))
        say("That did not match an answer.")
      }
    }
  }

  private fun say(text: String): List<WalkEffect> = if (speakable()) listOf(WalkEffect.Speak(listOf(text), flush = true)) else emptyList()

  /** What is said aloud for an answer: in a confidential project, its number and never its words. */
  private fun spokenLabel(h: Heard): String {
    val s = h.said
    if (state.confidential && s is Said.Choose) return "answer ${AnswerOptions.of(state.ask?.answers.orEmpty()).indexOf(s.option) + 1}"
    return label(h)
  }

  private fun sentLine(h: Heard): String = "Sent, ${spokenLabel(h)}." + undoLine()

  private fun undoLine(): String = if (last) " Undo is on screen." else " Say undo to take it back."

  /** What a nudge is heard as. In a confidential project it is the kind of nudge, never the ask's words or its agent. */
  private fun nudgeHeard(kind: NudgeAsk, ask: Ask): String {
    val agent = if (state.confidential) "the agent" else Readout.spoken(ask.agent)
    return if (kind == NudgeAsk.Context) "ask $agent for more context" else "ask $agent if this still matters"
  }

  private fun nudgeSent(kind: NudgeAsk, ask: Ask): String {
    val agent = if (state.confidential) "" else " ${Readout.spoken(ask.agent)}"
    return (if (kind == NudgeAsk.Context) "Asked$agent for more." else "Asked$agent if it still matters.") + undoLine()
  }

  private fun label(h: Heard): String =
    when (val s = h.said) {
      is Said.Choose -> s.option.label
      Said.Approve -> "Approve"
      Said.Decline -> "Decline"
      else -> ""
    }

  /**
   * "send", or Send: sends what is shown as picked, and nothing else. With nothing picked by voice it is the agent's
   * pick, which the screen already shows first with its star, as the run's own Send does.
   */
  fun sendPicked(byVoice: Boolean = false): List<WalkEffect> {
    val ask = state.ask ?: return emptyList()
    val pick = state.picked ?: AnswerOptions.of(ask.answers).firstOrNull()?.takeIf { it.recommended && ask.kind == AskKind.Question }?.let { Heard(Said.Choose(it)) }
    if (pick == null) {
      val want = if (ask.kind == AskKind.Approval) "Say approve or decline first." else "Say an answer first."
      set(state.copy(phase = WalkPhase.Reading(null), notice = want))
      return if (byVoice) say(want) else emptyList()
    }
    (pick.said as? Said.Nudge)?.let { return nudged(it.ask, byVoice) }
    val wasListening = state.phase is WalkPhase.Listening
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = null))
    val sent = (if (wasListening) listOf(WalkEffect.CancelListening) else emptyList()) + say(sentLine(pick))
    return when (val s = pick.said) {
      is Said.Choose -> sent + WalkEffect.Answer(ask, s.option)
      Said.Approve -> sent + WalkEffect.Decide(ask, true, pick.note)
      Said.Decline -> sent + WalkEffect.Decide(ask, false, pick.note)
      else -> emptyList()
    }
  }

  /** A nudge shown as picked, or tapped: held for the undo window, with the same spoken Undo as an answer. */
  fun nudged(kind: NudgeAsk, byVoice: Boolean = false): List<WalkEffect> {
    val ask = state.ask ?: return emptyList()
    if (!ask.canNudge) {
      set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = CANNOT_NUDGE))
      return if (byVoice) say(CANNOT_NUDGE) else emptyList()
    }
    val wasListening = state.phase is WalkPhase.Listening
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = null))
    return listOf(WalkEffect.StopSpeaking) + (if (wasListening) listOf(WalkEffect.CancelListening) else emptyList()) + say(nudgeSent(kind, ask)) + WalkEffect.Nudge(ask, kind)
  }

  /** A tap on an answer row or on Approve or Decline sends it, as in the run. */
  fun tapped(option: AnswerOption): List<WalkEffect> {
    val ask = state.ask ?: return emptyList()
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = null))
    return listOf(WalkEffect.StopSpeaking, WalkEffect.CancelListening) + say(sentLine(Heard(Said.Choose(option)))) + WalkEffect.Answer(ask, option)
  }

  /**
   * A tap on a pile's Send, with the [asks] left ticked. [ends] says the pile leaves the run nothing, so the mic is about to go off. This is the only way a pile goes: no word said, "send"
   * included, answers more than the ask on screen.
   */
  fun pileTapped(asks: List<Ask>, label: String, ends: Boolean = last): List<WalkEffect> {
    if (asks.isEmpty()) return emptyList()
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = null))
    val n = asks.size
    val what = if (state.confidential) "" else ", $label"
    val undo = if (ends) "Undo is on screen." else "Say undo to take ${if (n == 1) "it" else "them"} back."
    return listOf(WalkEffect.StopSpeaking, WalkEffect.CancelListening) + say("Sent $n ${if (n == 1) "answer" else "answers"}$what. $undo") + WalkEffect.AnswerPile(asks, label)
  }

  fun tappedDecision(approve: Boolean, note: String? = null): List<WalkEffect> {
    val ask = state.ask ?: return emptyList()
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = null))
    return listOf(WalkEffect.StopSpeaking, WalkEffect.CancelListening) + say(sentLine(Heard(if (approve) Said.Approve else Said.Decline))) + WalkEffect.Decide(ask, approve, note)
  }

  /** Cancel: drops what was heard; nothing was sent. */
  fun cancel(): List<WalkEffect> {
    val wasListening = state.phase is WalkPhase.Listening
    set(state.copy(phase = WalkPhase.Reading(null), picked = null, notice = "Nothing was sent. Say an answer, or tap one."))
    return if (wasListening) listOf(WalkEffect.CancelListening) else emptyList()
  }

  fun again(): List<WalkEffect> {
    if (state.ask == null || state.phase is WalkPhase.Ended) return emptyList()
    set(state.copy(phase = WalkPhase.Reading(if (speakable()) 0 else null), picked = null, notice = null))
    return if (speakable()) listOf(WalkEffect.CancelListening, WalkEffect.Speak(state.phrases.map { it.text }, flush = true)) else emptyList()
  }

  fun moreContext(): List<WalkEffect> {
    val ask = state.ask ?: return emptyList()
    if (state.confidential) return say("Its context is on screen.")
    val more = Phrase(Readout.context(ask))
    val phrases = state.phrases.filterNot { it == more } + more
    set(state.copy(phrases = phrases, picked = null, phase = WalkPhase.Reading(if (speakable()) phrases.lastIndex else null)))
    return if (speakable()) listOf(WalkEffect.CancelListening, WalkEffect.Speak(listOf(more.text), flush = true)) else emptyList()
  }

  fun pause(): List<WalkEffect> {
    set(state.copy(phase = WalkPhase.Paused, picked = null))
    return listOf(WalkEffect.StopSpeaking, WalkEffect.CancelListening)
  }

  /** Resume reads the ask again from its start: speech cannot pick up mid-phrase. */
  fun resume(): List<WalkEffect> = again()

  fun later(): List<WalkEffect> {
    val ask = state.ask ?: return emptyList()
    set(state.copy(phase = WalkPhase.Reading(null)))
    return listOf(WalkEffect.StopSpeaking, WalkEffect.CancelListening, WalkEffect.Later(ask))
  }

  /** The close glyph, "stop", the screen going or the app stopping: the run ends here and the mic and speaker go off. */
  fun end(): List<WalkEffect> {
    if (state.phase is WalkPhase.Ended || state.phase is WalkPhase.Empty) return listOf(WalkEffect.CancelListening, WalkEffect.StopSpeaking, WalkEffect.Release)
    val started = state.ask != null || state.phase is WalkPhase.Reading
    set(state.copy(phase = WalkPhase.Ended))
    return listOf(WalkEffect.CancelListening, WalkEffect.StopSpeaking) + (if (started) listOf(WalkEffect.EndRun) else emptyList()) + WalkEffect.Release
  }

  /** The run reached its planned stop. What is still being said is finished, then both engines are let go. */
  fun runDone(): List<WalkEffect> {
    if (state.phase is WalkPhase.Ended) return emptyList()
    set(state.copy(phase = WalkPhase.Ended))
    return listOf(WalkEffect.CancelListening, WalkEffect.Release)
  }
}
