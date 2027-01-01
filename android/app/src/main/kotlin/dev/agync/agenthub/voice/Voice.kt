package dev.agync.agenthub.voice

import dev.agync.agenthub.model.AnswerOption
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AudioReport
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Pile
import dev.agync.agenthub.model.SpeakerReads
import dev.agync.agenthub.model.WalkEffect
import dev.agync.agenthub.model.WalkMachine
import dev.agync.agenthub.model.WalkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The phone's text to speech. Callbacks arrive on the main thread. [speak] queues behind what is being said, or
 * replaces it when [flush]; [onStart] is told the index of each phrase as it begins and [onDone] once, after the
 * last, unless a later call flushed it first.
 */
interface Speaker {
  /** Hints that speech is likely soon so the engine can load without blocking main. */
  fun warmUp() {}

  /** Hints that [phrases] are likely to be spoken soon so the engine can pre-synthesize them. */
  fun prepare(phrases: List<String>) {}

  fun speak(phrases: List<String>, flush: Boolean, onStart: (Int) -> Unit, onDone: () -> Unit)

  fun stop()

  /** Lets go of the engine once anything still queued has been said, or at once when [now]. */
  fun release(now: Boolean = false)
}

/** What the recogniser reports while it listens. Calls arrive on the main thread. */
interface Hearing {
  fun level(db: Float)

  fun partial(text: String)

  /** Its guesses, best first. */
  fun heard(hypotheses: List<String>)

  /** Nothing was heard ([lost] false), or the recogniser cannot go on (true). */
  fun notHeard(lost: Boolean)
}

/** The phone's on-device speech recogniser. There is no cloud one to fall back to. */
interface Listener {
  fun start(hearing: Hearing)

  /** Stops listening; what was heard still arrives. */
  fun stop()

  /** Stops listening and drops what was heard. */
  fun cancel()

  fun release()
}

/** What Voice settings shows about the phone's own speech pack and voice. */
data class VoiceInfo(
  val speechPack: String,
  val voice: String,
  val ttsEngineActive: String = "system",
  val sttEngineActive: String = "system",
)

/** The phone's speech, for walk mode. Tests use fakes; the app uses downloaded models or Android's on-device engines. */
interface VoiceKit {
  fun micAllowed(): Boolean

  /** A 2 second sample of the room, and what the phone has: the mic, headphones, an on-device recogniser. */
  suspend fun check(micAllowed: Boolean): AudioReport

  fun speaker(rate: Float): Speaker

  /** Speaker configured for a specific voice id when supported by the active TTS engine. */
  fun speaker(rate: Float, voiceId: String?): Speaker = speaker(rate)

  /** Short one-shot sample playback for the Voice settings picker. */
  fun preview(text: String, rate: Float, voiceId: String?) {}

  /** Null when the phone has no on-device recogniser: walk mode then uses buttons, never a cloud service. */
  fun listener(): Listener?

  fun info(): VoiceInfo
}

/** What walk mode does to the run and to the phone's settings. The host is the focus run's view model. */
interface WalkHost {
  /** Starts the run; false when nothing waits. */
  fun startRun(): Boolean

  fun answer(ask: Ask, option: AnswerOption)

  /** A pile answered with one choice, from a tap on its Send. */
  fun answerPile(asks: List<Ask>, label: String)

  fun decide(ask: Ask, approve: Boolean, note: String?)

  fun later(ask: Ask)

  /** Puts [ask] to its agent without answering it. Held for the undo window like an answer, and the run moves on. */
  fun nudge(ask: Ask, kind: NudgeAsk)

  fun skip(ask: Ask)

  /** Takes back the newest answer of the run still held on the phone. */
  fun undo(): Boolean

  fun endRun()

  fun remember(reads: SpeakerReads)

  fun askForMic(onResult: (Boolean) -> Unit)
}

/**
 * Runs walk mode's machine against the phone: it speaks, listens and sends what the machine asks, and feeds the
 * engines' callbacks back in. Everything happens on the main thread. The engines are made when first needed and let
 * go on [WalkEffect.Release]; the recogniser runs only between Listen and the result.
 */
class WalkController(
  private val machine: WalkMachine,
  private val kit: VoiceKit,
  private val host: WalkHost,
  private val scope: CoroutineScope,
  private val rate: Float = 1f,
) {
  private val _state = MutableStateFlow(machine.state)
  val state: StateFlow<WalkState> = _state

  /** The live input level while the mic is open, 0 to 1, for the meter. */
  private val _level = MutableStateFlow(0f)
  val level: StateFlow<Float> = _level

  private var speaker: Speaker? = null
  private var listener: Listener? = null
  private var listening = false
  private var check: Job? = null

  /** Speech calls not yet finished; a flush or stop drops the older ones' callbacks. */
  private var generation = 0
  private var closed = false

  private val queue = ArrayDeque<WalkMachine.() -> List<WalkEffect>>()
  private var busy = false

  /** Feeds an event to the machine and carries out what it asks. An event raised while one is handled waits its turn. */
  fun on(event: WalkMachine.() -> List<WalkEffect>) {
    if (closed) return
    queue.addLast(event)
    if (busy) return
    busy = true
    try {
      while (queue.isNotEmpty()) {
        val effects = machine.(queue.removeFirst())()
        _state.value = machine.state
        effects.forEach(::run)
      }
    } finally {
      busy = false
    }
  }

  /** Ensures the speaker exists and warms up its engine in the background. */
  fun warmUp() {
    if (closed) return
    val s = speaker ?: kit.speaker(rate).also { speaker = it }
    s.warmUp()
  }

  /** Pre-synthesizes [phrases] ahead of playback when supported by the speaker. */
  fun prepare(phrases: List<String>) {
    if (closed || phrases.isEmpty()) return
    val s = speaker ?: kit.speaker(rate).also { speaker = it }
    s.prepare(phrases)
  }

  /** Returns the exact phrases that will be spoken for [ask] in the current mode, without mutating state. */
  fun previewPhrases(ask: Ask, confidential: Boolean, pile: Pile? = null): List<String> =
    machine.previewPhrases(ask, confidential, pile)

  private fun run(e: WalkEffect) {
    when (e) {
      WalkEffect.AskForMic -> host.askForMic { ok -> on { micAnswered(ok) } }
      is WalkEffect.Check -> {
        warmUp()
        check?.cancel()
        check = scope.launch { val r = kit.check(e.micAllowed); on { checked(r) } }
      }
      is WalkEffect.Remember -> host.remember(e.reads)
      WalkEffect.StartRun -> if (!host.startRun()) on { end() }
      is WalkEffect.Speak -> {
        val s = speaker ?: kit.speaker(rate).also { speaker = it }
        // Only the newest call reaches the machine: a phrase queued earlier finishing must not end the one after it.
        val gen = ++generation
        s.speak(e.phrases, e.flush, { i -> if (gen == generation) on { phraseStarted(i) } }, { if (gen == generation) on { spoken() } })
      }
      WalkEffect.StopSpeaking -> { generation++; speaker?.stop() }
      WalkEffect.Listen -> listen()
      WalkEffect.StopListening -> listener?.stop()
      WalkEffect.CancelListening -> stopListening()
      is WalkEffect.Answer -> host.answer(e.ask, e.option)
      is WalkEffect.AnswerPile -> host.answerPile(e.asks, e.label)
      is WalkEffect.Decide -> host.decide(e.ask, e.approve, e.note)
      is WalkEffect.Later -> host.later(e.ask)
      is WalkEffect.Nudge -> host.nudge(e.ask, e.kind)
      is WalkEffect.Skip -> host.skip(e.ask)
      WalkEffect.Undo -> host.undo()
      WalkEffect.EndRun -> host.endRun()
      WalkEffect.Release -> release()
    }
  }

  private fun listen() {
    val l = listener ?: kit.listener()?.also { listener = it }
    if (l == null) {
      on { notHeard(lost = true) }
      return
    }
    listening = true
    l.start(
      object : Hearing {
        override fun level(db: Float) { _level.value = ((db + 2f) / 12f).coerceIn(0f, 1f) }

        override fun partial(text: String) = on { partial(text) }

        override fun heard(hypotheses: List<String>) { listening = false; _level.value = 0f; on { heard(hypotheses) } }

        override fun notHeard(lost: Boolean) { listening = false; _level.value = 0f; on { notHeard(lost) } }
      },
    )
  }

  private fun stopListening() {
    if (listening) listener?.cancel()
    listening = false
    _level.value = 0f
  }

  private fun release() {
    check?.cancel()
    stopListening()
    listener?.release()
    listener = null
    speaker?.let { draining += it; it.release() }
    speaker = null
  }

  /** Speakers let go while still finishing a phrase, so closing the screen can still silence them. */
  private val draining = mutableListOf<Speaker>()

  /** The screen went away: walk mode ends, and nothing is left listening or speaking. */
  fun close() {
    if (closed) return
    on { end() }
    generation++
    speaker?.stop()
    release()
    draining.forEach { it.release(now = true) }
    draining.clear()
    closed = true
  }
}
