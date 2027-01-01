package dev.agync.agenthub.voice

import dev.agync.agenthub.model.AnswerOption
import dev.agync.agenthub.model.AnswerOptions
import dev.agync.agenthub.model.Ask
import dev.agync.agenthub.model.AskKind
import dev.agync.agenthub.model.AudioReport
import dev.agync.agenthub.model.MicKind
import dev.agync.agenthub.model.NudgeAsk
import dev.agync.agenthub.model.Piles
import dev.agync.agenthub.model.ReadMode
import dev.agync.agenthub.model.Receipts
import dev.agync.agenthub.model.SpeakerReads
import dev.agync.agenthub.model.WaitingOn
import dev.agync.agenthub.model.WalkEffect
import dev.agync.agenthub.model.WalkMachine
import dev.agync.agenthub.model.WalkPhase
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WalkControllerTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")
  private val ask = Ask("Q1", AskKind.Question, "claude", "Which branch should 1.22 be cut from?", askedAt = now, answers = listOf("main (recommended)", "release/1.21"))

  private class Host : WalkHost {
    val calls = mutableListOf<String>()
    var micAnswer = true
    var hasAsks = true

    override fun startRun(): Boolean = hasAsks.also { calls += "start" }

    override fun answer(ask: Ask, option: AnswerOption) { calls += "answer ${option.label}" }

    override fun answerPile(asks: List<Ask>, label: String) { calls += "pile ${asks.size} $label" }

    override fun decide(ask: Ask, approve: Boolean, note: String?) { calls += "decide $approve" }

    override fun later(ask: Ask) { calls += "later" }

    override fun nudge(ask: Ask, kind: NudgeAsk) { calls += "nudge ${kind.wire}" }

    override fun skip(ask: Ask) { calls += "skip" }

    override fun undo(): Boolean = true.also { calls += "undo" }

    override fun endRun() { calls += "end" }

    override fun remember(reads: SpeakerReads) { calls += "remember ${reads.key}" }

    override fun askForMic(onResult: (Boolean) -> Unit) { calls += "mic"; onResult(micAnswer) }
  }

  private fun rig(kit: FakeVoiceKit = FakeVoiceKit(allowed = true)): Triple<WalkController, FakeVoiceKit, Host> {
    val host = Host()
    val c = WalkController(WalkMachine(null, zone = ZoneOffset.UTC, now = { now }), kit, host, TestScope(UnconfinedTestDispatcher()))
    return Triple(c, kit, host)
  }

  private fun WalkController.reading(kit: FakeVoiceKit) {
    on { open(true, kit.allowed) }
    on { start() }
    on { shown(ask, false) }
  }

  @Test fun `reading an ask never opens the mic`() {
    val (c, kit, _) = rig()
    c.reading(kit)
    kit.speaker!!.finish()
    assertEquals(WalkPhase.Reading(null), c.state.value.phase)
    assertTrue(kit.listeners.isEmpty())
    assertTrue(kit.said.first().startsWith("Which branch"))
  }

  @Test fun `a voice answer goes to the run only after send`() {
    val (c, kit, host) = rig()
    c.reading(kit)
    c.on { talk() }
    kit.listener!!.say("main")
    assertFalse(host.calls.any { it.startsWith("answer") })
    c.on { talk() }
    kit.listener!!.say("send")
    assertEquals("answer main", host.calls.last())
    assertTrue(kit.said.toString(), "Sent, main. Say undo to take it back." in kit.said)
  }

  @Test fun `a nudge by voice is shown first, reaches the run only after send, and is spoken with Say undo`() {
    val (c, kit, host) = rig()
    c.on { open(true, kit.allowed) }
    c.on { start() }
    c.on { shown(ask.copy(waitingOn = WaitingOn.Human), false) }
    c.on { talk() }
    kit.listener!!.say("ask for more context")
    assertFalse(host.calls.toString(), host.calls.any { it.startsWith("nudge") })
    assertTrue(kit.said.toString(), "Heard ask claude for more context. Say send, or tap Send." in kit.said)
    c.on { talk() }
    kit.listener!!.say("send")
    assertEquals("nudge context", host.calls.last())
    assertTrue(kit.said.toString(), "Asked claude for more. Say undo to take it back." in kit.said)
    assertFalse(host.calls.any { it.startsWith("answer") })
  }

  @Test fun `a tap on Still relevant reaches the run at once`() {
    val (c, kit, host) = rig()
    c.on { open(true, kit.allowed) }
    c.on { start() }
    c.on { shown(ask.copy(waitingOn = WaitingOn.Human), false) }
    c.on { nudged(NudgeAsk.Relevance) }
    assertEquals("nudge relevance", host.calls.last())
  }

  @Test fun `a tap on a pile reaches the run once, and the confirmation is spoken`() {
    val (c, kit, host) = rig()
    c.reading(kit)
    c.on { pileTapped(listOf(ask, ask.copy(id = "Q2")), "main") }
    assertEquals(listOf("pile 2 main"), host.calls.filter { it.startsWith("pile") })
    assertTrue(kit.said.toString(), "Sent 2 answers, main. Say undo to take them back." in kit.said)
  }

  @Test fun `the mic is closed as soon as it has heard`() {
    val (c, kit, _) = rig()
    c.reading(kit)
    c.on { talk() }
    assertTrue(kit.listener!!.open)
    kit.listener!!.silence()
    assertFalse(kit.listener!!.open)
    assertEquals("Nothing heard. Hold the button and speak.", c.state.value.notice)
  }

  @Test fun `a denied mic is asked for once, and the check runs without it`() {
    val kit = FakeVoiceKit(allowed = false)
    val (c, _, host) = rig(kit)
    host.micAnswer = false
    c.on { open(true, false) }
    c.on { allowMic() }
    assertEquals(listOf("mic"), host.calls)
    assertEquals(1, kit.checks)
    assertFalse(c.state.value.voice)
  }

  @Test fun `a phone with no on-device recogniser turns voice off rather than use another`() {
    val (c, kit, _) = rig(FakeVoiceKit(allowed = true, recogniser = false))
    c.reading(kit)
    c.on { talk() }
    assertFalse(c.state.value.voice)
  }

  @Test fun `ending lets go of both engines and ends the run`() {
    val (c, kit, host) = rig()
    c.reading(kit)
    c.on { talk() }
    c.on { end() }
    assertTrue(kit.speaker!!.released)
    assertTrue(kit.listener!!.released)
    assertFalse(kit.listener!!.open)
    assertEquals("end", host.calls.last())
    assertEquals(WalkPhase.Ended, c.state.value.phase)
  }

  @Test fun `closing the screen mid-sentence stops the speech and the mic, and nothing runs after`() {
    val (c, kit, _) = rig()
    c.reading(kit)
    c.on { talk() }
    c.close()
    assertTrue(kit.speaker!!.stops > 0)
    assertTrue(kit.speaker!!.released)
    assertTrue(kit.listener!!.released)
    c.on { talk() }
    assertEquals(1, kit.listeners.size)
  }

  @Test fun `speech cut off by again does not mark the old phrases`() {
    val (c, kit, _) = rig()
    c.reading(kit)
    c.on { phraseStarted(1) }
    c.on { again() }
    assertEquals(WalkPhase.Reading(0), c.state.value.phase)
    kit.speaker!!.finish()
    assertEquals(WalkPhase.Reading(null), c.state.value.phase)
  }

  @Test fun `the end of earlier speech does not end the next ask's reading or open the mic`() {
    val host = Host()
    val kit = FakeVoiceKit(allowed = true)
    val c = WalkController(WalkMachine(null, listenAfter = true, zone = ZoneOffset.UTC, now = { now }), kit, host, TestScope(UnconfinedTestDispatcher()))
    c.reading(kit)
    c.on { tapped(AnswerOptions.of(ask.answers)[0]) }
    c.on { shown(ask.copy(id = "Q2", sentence = "Send it?"), false) }
    kit.speaker!!.finishFirst()
    assertEquals(WalkPhase.Reading(0), c.state.value.phase)
    assertTrue("the mic opened while the next ask was read", kit.listeners.isEmpty())
    kit.speaker!!.finishFirst()
    assertEquals(listOf(true), kit.listeners.map { it.open })
  }

  @Test fun `closing the screen silences a speaker still finishing its last phrase`() {
    val (c, kit, _) = rig()
    c.reading(kit)
    c.on { runDone() }
    assertFalse(kit.speaker!!.releasedNow)
    c.close()
    assertTrue(kit.speaker!!.releasedNow)
  }

  @Test fun `with nothing to run, start ends walk mode`() {
    val (c, kit, host) = rig()
    host.hasAsks = false
    c.on { open(true, true) }
    c.on { start() }
    assertEquals(WalkPhase.Ended, c.state.value.phase)
    assertTrue(kit.speakers.all { it.released })
  }

  @Test fun `check warms up the speaker`() {
    val (c, kit, _) = rig()
    c.on { open(true, kit.allowed) }
    assertEquals(1, kit.speakers.size)
    assertTrue(kit.speaker!!.warmedUp)
  }

  @Test fun `prepare forwards phrases to the speaker and ignores empty or closed calls`() {
    val (c, kit, _) = rig()
    c.prepare(emptyList())
    assertTrue(kit.speakers.isEmpty())
    val phrases = listOf("First phrase.", "Second phrase.")
    c.prepare(phrases)
    assertEquals(listOf(phrases), kit.speaker!!.prepared)
    c.close()
    c.prepare(listOf("After close."))
    assertEquals(1, kit.speakers.size)
    assertEquals(listOf(phrases), kit.speaker!!.prepared)
  }

  @Test fun `previewPhrases matches spoken phrases for normal pile needsScreen and confidential asks`() {
    val machine = WalkMachine(null, zone = ZoneOffset.UTC, now = { now })
    val pileAsk1 = ask.copy(project = "hub", receipts = Receipts(session = "s1"))
    val pileAsk2 = pileAsk1.copy(id = "Q2", sentence = "Which branch should 1.23 be cut from?")
    val pile = Piles.offer(pileAsk1, listOf(pileAsk1, pileAsk2), now)!!
    val codeAsk = ask.copy(id = "Q3", prose = "```kotlin\nval x = 1\n```")

    machine.open(hasAsks = true, micAllowed = true)
    machine.start()
    val stateBefore = machine.state

    val normalPreview = machine.previewPhrases(ask, confidential = false)
    assertEquals(stateBefore, machine.state)
    val normalSpoken = machine.shown(ask, confidential = false).filterIsInstance<WalkEffect.Speak>().single().phrases
    assertEquals(normalSpoken, normalPreview)

    val pilePreview = machine.previewPhrases(pileAsk1, confidential = false, pile = pile)
    val pileSpoken = machine.shown(pileAsk1, confidential = false, pile = pile).filterIsInstance<WalkEffect.Speak>().single().phrases
    assertEquals(pileSpoken, pilePreview)
    assertTrue(pilePreview.last().contains("Answer 2 together"))

    val screenPreview = machine.previewPhrases(codeAsk, confidential = false)
    val screenSpoken = machine.shown(codeAsk, confidential = false).filterIsInstance<WalkEffect.Speak>().single().phrases
    assertEquals(screenSpoken, screenPreview)
    assertTrue(screenPreview.last().contains("needs a screen"))

    val confidentialPreview = machine.previewPhrases(pileAsk1, confidential = true, pile = pile)
    val confidentialSpoken = machine.shown(pileAsk1, confidential = true, pile = pile).filterIsInstance<WalkEffect.Speak>().single().phrases
    assertEquals(confidentialSpoken, confidentialPreview)
  }

  @Test fun `previewPhrases returns empty in captions mode`() {
    val (c, _, _) = rig()
    c.on { open(true, true) }
    c.on { checked(AudioReport(MicKind.Phone, headphones = false, sample = null, onDevice = true, micAllowed = false)) }
    assertTrue(c.previewPhrases(ask, confidential = false).isNotEmpty())
    c.on { start(other = true) }
    assertEquals(ReadMode.Captions, c.state.value.mode)
    assertEquals(emptyList<String>(), c.previewPhrases(ask, confidential = false))
  }
}
