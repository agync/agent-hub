package dev.agync.agenthub.voice

import dev.agync.agenthub.model.AudioReport
import dev.agync.agenthub.model.AudioSample
import dev.agync.agenthub.model.MicKind

/** A speech engine that records what it was asked to say. [finish] plays the speech through to its end. */
class FakeSpeaker : Speaker {
  val said = mutableListOf<String>()
  var released = false
  var releasedNow = false
  var stops = 0
  private var calls = mutableListOf<Triple<List<String>, (Int) -> Unit, () -> Unit>>()

  override fun speak(phrases: List<String>, flush: Boolean, onStart: (Int) -> Unit, onDone: () -> Unit) {
    if (flush) calls.clear()
    said += phrases
    calls += Triple(phrases, onStart, onDone)
  }

  /** Says everything queued: each phrase starts, then each call is done. */
  fun finish() {
    val now = calls.toList()
    calls.clear()
    for ((p, start, done) in now) {
      p.indices.forEach(start)
      done()
    }
  }

  override fun stop() {
    stops++
    calls.clear()
  }

  override fun release(now: Boolean) {
    released = true
    if (now) releasedNow = true
  }

  /** Says only the oldest queued call through to its end. */
  fun finishFirst() {
    val (p, start, done) = calls.removeAt(0)
    p.indices.forEach(start)
    done()
  }
}

/** A recogniser the test speaks into. It is open from [start] until a result, a cancel or a release. */
class FakeListener : Listener {
  private var hearing: Hearing? = null
  var starts = 0
  var cancels = 0
  var released = false
  val open: Boolean get() = hearing != null

  override fun start(hearing: Hearing) {
    check(!released) { "listening on a released recogniser" }
    starts++
    this.hearing = hearing
  }

  fun say(vararg hypotheses: String) {
    val h = hearing ?: error("the mic is not open")
    hearing = null
    h.heard(hypotheses.toList())
  }

  fun partial(text: String) = hearing?.partial(text)

  fun silence() {
    val h = hearing ?: error("the mic is not open")
    hearing = null
    h.notHeard(false)
  }

  /** Times the recogniser was told to stop and give what it heard. */
  var stops = 0

  override fun stop() {
    stops++
  }

  override fun cancel() {
    if (hearing != null) cancels++
    hearing = null
  }

  override fun release() {
    hearing = null
    released = true
  }
}

/** The phone's speech, faked: a fixed audio check, and every engine it made kept for the test to look at. */
class FakeVoiceKit(
  var report: AudioReport = AudioReport(MicKind.Bluetooth, headphones = true, AudioSample(-60.0, false), onDevice = true),
  var allowed: Boolean = false,
  var recogniser: Boolean = true,
) : VoiceKit {
  val speakers = mutableListOf<FakeSpeaker>()
  val listeners = mutableListOf<FakeListener>()
  var checks = 0

  val speaker: FakeSpeaker? get() = speakers.lastOrNull()
  val listener: FakeListener? get() = listeners.lastOrNull()

  /** Everything said aloud on this walk, across engines. */
  val said: List<String> get() = speakers.flatMap { it.said }

  override fun micAllowed(): Boolean = allowed

  override suspend fun check(micAllowed: Boolean): AudioReport {
    checks++
    return if (micAllowed) report else report.copy(sample = null, micAllowed = false)
  }

  override fun speaker(rate: Float): Speaker = FakeSpeaker().also { speakers += it }

  override fun listener(): Listener? = if (recogniser) FakeListener().also { listeners += it } else null

  override fun info(): VoiceInfo = VoiceInfo("English, on this phone", "English 2, offline")
}
