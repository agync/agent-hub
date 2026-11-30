package dev.agync.agenthub.model

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkMachineTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")
  private val branch =
    Ask("Q1", AskKind.Question, "claude", "Which branch should 1.22 be cut from?", prose = "The release job is paused until you pick.", project = "agent-hub", askedAt = now, answers = listOf("main (recommended)", "release/1.21", "Wait for PR 212"))
  private val noPick = branch.copy(id = "Q2", answers = listOf("Yes", "No"))
  private val approval = Ask("A1", AskKind.Approval, "claude", "Deploy billing-svc 2.14.0 to production.", project = "billing-svc", askedAt = now)
  private val good = AudioReport(MicKind.Bluetooth, headphones = true, AudioSample(-60.0, false), onDevice = true)
  private val noisy = good.copy(sample = AudioSample(-40.0, false))
  private val speaker = AudioReport(MicKind.Phone, headphones = false, AudioSample(-60.0, false), onDevice = true)

  private fun machine(remembered: SpeakerReads? = null, listenAfter: Boolean = false) = WalkMachine(remembered, listenAfter, zone = ZoneOffset.UTC, now = { now })

  /** A walk on headphones in a quiet room, started and reading [ask]. */
  private fun walking(ask: Ask = branch, report: AudioReport = good, listenAfter: Boolean = false): WalkMachine =
    machine(listenAfter = listenAfter).apply {
      open(hasAsks = true, micAllowed = true)
      checked(report)
      start()
      shown(ask, confidential = false)
    }

  @Test fun `with nothing waiting walk mode says so and never asks for the mic`() {
    val m = machine()
    assertEquals(emptyList<WalkEffect>(), m.open(hasAsks = false, micAllowed = false))
    assertEquals(WalkPhase.Empty, m.state.phase)
  }

  @Test fun `the mic is asked for only after the reason, and a denial still reads aloud with buttons`() {
    val m = machine()
    assertEquals(emptyList<WalkEffect>(), m.open(hasAsks = true, micAllowed = false))
    assertEquals(WalkPhase.Why, m.state.phase)
    assertEquals(listOf(WalkEffect.AskForMic), m.allowMic())
    assertEquals(listOf(WalkEffect.Check(false)), m.micAnswered(false))
    m.checked(good.copy(sample = null, micAllowed = false))
    assertEquals(AudioQuality.NoMic, m.state.quality)
    assertFalse(m.state.voice)
    m.start()
    val e = m.shown(branch, false)
    assertTrue(e.toString(), e.any { it is WalkEffect.Speak })
    assertEquals(emptyList<WalkEffect>(), m.talk())
  }

  @Test fun `headphones and a quiet room start voice first, reading everything`() {
    val m = machine()
    assertEquals(listOf(WalkEffect.Check(true)), m.open(true, true))
    m.checked(good)
    assertEquals(WalkPhase.Checked, m.state.phase)
    assertEquals(ReadMode.Everything, m.state.mode)
    assertTrue(m.state.voiceFirst)
    assertEquals(listOf(WalkEffect.StartRun), m.start())
  }

  @Test fun `with no headphones the first time it asks, with titles only selected, and remembers the answer`() {
    val m = machine()
    m.open(true, true)
    m.checked(speaker)
    assertEquals(WalkPhase.SpeakerQuestion(SpeakerReads.Titles), m.state.phase)
    m.selectSpeaker(SpeakerReads.Everything)
    assertEquals(listOf(WalkEffect.Remember(SpeakerReads.Everything)), m.confirmSpeaker())
    assertEquals(ReadMode.Everything, m.state.mode)
    assertEquals(WalkPhase.Checked, m.state.phase)
  }

  @Test fun `a remembered choice skips the question, and captions only this time leaves it as it was`() {
    val m = machine(remembered = SpeakerReads.Titles)
    m.open(true, true)
    m.checked(speaker)
    assertEquals(WalkPhase.Checked, m.state.phase)
    assertEquals(ReadMode.Titles, m.state.mode)
    assertEquals(listOf(WalkEffect.StartRun), m.start(other = true))
    assertEquals(ReadMode.Captions, m.state.mode)
    assertEquals(SpeakerReads.Titles, m.state.remembered)
    assertEquals("captions only reads nothing aloud", emptyList<WalkEffect>(), m.shown(branch, false))
  }

  @Test fun `Change reopens the question on the remembered choice`() {
    val m = machine(remembered = SpeakerReads.Nothing)
    m.open(true, true)
    m.checked(speaker)
    m.change()
    assertEquals(WalkPhase.SpeakerQuestion(SpeakerReads.Nothing), m.state.phase)
  }

  @Test fun `an ask is read phrase by phrase, and the phrase being spoken is marked`() {
    val m = walking()
    assertEquals(WalkPhase.Reading(0), m.state.phase)
    m.phraseStarted(2)
    assertEquals(WalkPhase.Reading(2), m.state.phase)
    assertEquals(emptyList<WalkEffect>(), m.spoken())
    assertEquals(WalkPhase.Reading(null), m.state.phase)
  }

  @Test fun `listen after reading opens the mic once the options are read, in a good room only`() {
    assertEquals(listOf(WalkEffect.Listen), walking(listenAfter = true).spoken())
    assertEquals(emptyList<WalkEffect>(), walking(report = noisy, listenAfter = true).spoken())
  }

  @Test fun `listen after reading opens the mic again after a pick is read back, and send sends that pick`() {
    val m = walking(listenAfter = true)
    m.spoken()
    m.heard(listOf("two"))
    assertEquals(listOf(WalkEffect.Listen), m.spoken())
    assertEquals(WalkEffect.Answer(branch, AnswerOptions.of(branch.answers)[1]), m.heard(listOf("send")).last())
  }

  @Test fun `a confidential project's answer is said by its number, never its words`() {
    val m = machine().apply { open(true, true); checked(good); start(); shown(branch, confidential = true) }
    m.talk()
    assertEquals(WalkEffect.Speak(listOf("Heard answer 2. Say send, or tap Send."), true), m.heard(listOf("two")).single())
    m.talk()
    val sent = m.heard(listOf("send"))
    assertTrue(sent.toString(), sent.filterIsInstance<WalkEffect.Speak>().flatMap { it.phrases }.none { "release" in it })
  }

  @Test fun `on the run's last ask it does not promise a spoken undo`() {
    val m = machine().apply { open(true, true); checked(good); start(); shown(branch, false, last = true) }
    assertEquals(WalkEffect.Speak(listOf("Sent, main. Undo is on screen."), true), m.tapped(AnswerOptions.of(branch.answers)[0]).filterIsInstance<WalkEffect.Speak>().single())
  }

  @Test fun `once ended, an ask shown again is not read`() {
    val m = walking()
    m.runDone()
    assertEquals(emptyList<WalkEffect>(), m.shown(approval, false))
    assertEquals(emptyList<WalkEffect>(), m.talk())
    assertEquals(WalkPhase.Ended, m.state.phase)
  }

  @Test fun `a voice pick that is no longer shown is never what send sends`() {
    val m = walking()
    m.talk()
    m.heard(listOf("two"))
    m.again()
    m.talk()
    assertEquals(WalkEffect.Answer(branch, AnswerOptions.of(branch.answers)[0]), m.heard(listOf("send")).last())
  }

  @Test fun `a new ask shown while listening closes the mic`() {
    val m = walking()
    m.talk()
    assertTrue(WalkEffect.CancelListening in m.shown(approval, false))
  }

  @Test fun `the mic opens only on talk, and what was heard is shown before anything is sent`() {
    val m = walking()
    assertEquals(listOf(WalkEffect.StopSpeaking, WalkEffect.Listen), m.talk())
    m.partial("cut it from")
    assertEquals("cut it from", (m.state.phase as WalkPhase.Listening).transcript.text)
    val e = m.heard(listOf("cut it from main please"))
    assertTrue(e.toString(), e.none { it is WalkEffect.Answer || it is WalkEffect.Decide })
    val c = m.state.phase as WalkPhase.Confirm
    assertEquals(Said.Choose(AnswerOptions.of(branch.answers)[0]), c.heard.said)
    m.talk()
    val sent = m.heard(listOf("send"))
    assertEquals(WalkEffect.Answer(branch, AnswerOptions.of(branch.answers)[0]), sent.last())
    assertTrue(sent.toString(), sent.any { it is WalkEffect.Speak })
  }

  @Test fun `picking and sending in one breath only picks`() {
    val m = walking()
    m.talk()
    assertTrue(m.heard(listOf("two send")).none { it is WalkEffect.Answer })
    assertEquals(Said.Choose(AnswerOptions.of(branch.answers)[1]), m.state.picked?.said)
  }

  @Test fun `send with nothing picked sends the agent's pick shown first, and nothing on an approval`() {
    val q = walking()
    q.talk()
    assertEquals(WalkEffect.Answer(branch, AnswerOptions.of(branch.answers)[0]), q.heard(listOf("send")).last())
    val a = walking(approval)
    a.talk()
    assertTrue(a.heard(listOf("send")).none { it is WalkEffect.Decide })
    assertEquals("Say approve or decline first.", a.state.notice)
    val n = walking(noPick)
    n.talk()
    assertTrue(n.heard(listOf("send")).none { it is WalkEffect.Answer })
  }

  @Test fun `decline with a note still needs send, and the note goes with it`() {
    val m = walking(approval)
    m.talk()
    m.heard(listOf("decline the migration needs a backup first"))
    assertEquals(Heard(Said.Decline, "the migration needs a backup first"), (m.state.phase as WalkPhase.Confirm).heard)
    m.talk()
    assertEquals(WalkEffect.Decide(approval, false, "the migration needs a backup first"), m.heard(listOf("send")).last())
  }

  @Test fun `fixing a word can pick an answer but never send`() {
    val m = walking()
    m.talk()
    m.heard(listOf("go with mean", "go with main"))
    assertEquals(Said.Unknown, (m.state.phase as WalkPhase.Confirm).heard.said)
    assertEquals(listOf("main"), (m.state.phase as WalkPhase.Confirm).transcript.words[2].alternatives)
    assertTrue(m.fixWord(2, "send").none { it is WalkEffect.Answer })
    m.fixWord(2, "main")
    assertEquals(Said.Choose(AnswerOptions.of(branch.answers)[0]), (m.state.phase as WalkPhase.Confirm).heard.said)
  }

  @Test fun `later, next, undo, again, pause and stop`() {
    fun said(text: String) = walking().run { talk(); heard(listOf(text)) to state }
    assertEquals(WalkEffect.Later(branch), said("later").first.single())
    assertEquals(WalkEffect.Skip(branch), said("next").first.single())
    assertEquals(WalkEffect.Undo, said("undo").first.single())
    assertTrue(said("read again").first.any { it is WalkEffect.Speak && it.flush })
    said("pause").let { (e, s) -> assertTrue(WalkEffect.StopSpeaking in e); assertEquals(WalkPhase.Paused, s.phase) }
    said("stop").let { (e, s) ->
      assertEquals(WalkPhase.Ended, s.phase)
      assertTrue(e.toString(), WalkEffect.EndRun in e && WalkEffect.Release in e && WalkEffect.CancelListening in e)
    }
  }

  @Test fun `more context reads the folded body, but not for a confidential project`() {
    val m = walking(branch.copy(prose = "The release job is paused. It needs a branch to build from."))
    val e = m.moreContext()
    assertEquals(WalkEffect.Speak(listOf("It needs a branch to build from."), flush = true), e.last())
    val c = machine().apply { open(true, true); checked(good); start(); shown(branch, confidential = true) }
    assertEquals(Readout.CONFIDENTIAL, c.state.phrases.first().text)
    assertEquals(WalkEffect.Speak(listOf("Its context is on screen."), true), c.moreContext().single())
  }

  @Test fun `an ask that needs a screen is read as its title and why, then handed back`() {
    val table = branch.copy(id = "T1", prose = "Compare:\n\n| a | b |\n|---|---|\n| 1 | 2 |")
    val m = machine().apply { open(true, true); checked(good); start() }
    val e = m.shown(table, false)
    assertEquals(WalkEffect.Skip(table), e.last())
    assertEquals(listOf(table to "it has a table that does not read well aloud"), m.state.handedBack)
    m.shown(approval, false)
    assertEquals("The last ask needs a screen: it has a table that does not read well aloud. It waits on Now.", m.state.notice)
  }

  @Test fun `a recogniser that stops turns voice off and leaves the buttons`() {
    val m = walking()
    m.talk()
    m.notHeard(lost = true)
    assertFalse(m.state.voice)
    assertEquals(emptyList<WalkEffect>(), m.talk())
    val n = walking()
    n.talk()
    n.notHeard(lost = false)
    assertTrue(n.state.voice)
    assertEquals("Nothing heard. Hold the button and speak.", n.state.notice)
  }

  @Test fun `a tap on an answer sends it, as in the run`() {
    val m = walking()
    val opt = AnswerOptions.of(branch.answers)[2]
    assertEquals(WalkEffect.Answer(branch, opt), m.tapped(opt).last())
    assertEquals(WalkEffect.Decide(approval, true, null), walking(approval).tappedDecision(true).last())
  }

  @Test fun `cancel drops what was heard, and nothing is sent`() {
    val m = walking()
    m.talk()
    m.heard(listOf("two"))
    assertTrue(m.cancel().none { it is WalkEffect.Answer })
    assertNull(m.state.picked)
    assertEquals(WalkPhase.Reading(null), m.state.phase)
  }

  @Test fun `the run's planned stop ends walk mode and lets the engines go`() {
    val m = walking()
    assertEquals(listOf(WalkEffect.CancelListening, WalkEffect.Release), m.runDone())
    assertEquals(WalkPhase.Ended, m.state.phase)
  }

  @Test fun `noisy keeps voice on request, with the buttons in front`() {
    val m = walking(report = noisy)
    assertFalse(m.state.voiceFirst)
    assertTrue(m.state.canTalk)
  }

  @Test fun `too noisy can carry on with buttons, or type`() {
    val m = machine()
    m.open(true, true)
    m.checked(good.copy(sample = AudioSample(-28.0, false)))
    assertEquals(AudioQuality.TooNoisy, m.state.quality)
    assertFalse(m.state.canTalk)
    m.start(typing = true)
    assertTrue(m.state.typing)
    assertFalse(m.state.voice)
  }

  private val askable = branch.copy(waitingOn = WaitingOn.Human)

  @Test fun `still relevant is shown as heard and goes only on send, then through the undo with a spoken Say undo`() {
    val m = walking(askable)
    m.talk()
    val e = m.heard(listOf("is this still relevant"))
    assertEquals(listOf(WalkEffect.Speak(listOf("Heard ask claude if this still matters. Say send, or tap Send."), flush = true)), e)
    val phase = m.state.phase as WalkPhase.Confirm
    assertEquals(Said.Nudge(NudgeAsk.Relevance), phase.heard.said)
    assertEquals(phase.heard, m.state.picked)
    m.talk()
    val sent = m.heard(listOf("send"))
    assertEquals(WalkEffect.Nudge(askable, NudgeAsk.Relevance), sent.last())
    assertTrue(sent.toString(), WalkEffect.Speak(listOf("Asked claude if it still matters. Say undo to take it back."), flush = true) in sent)
    assertNull(m.state.picked)
  }

  @Test fun `ask for more context is shown as heard, takes no note, and is held only on send`() {
    val m = walking(askable)
    m.talk()
    assertEquals(listOf(WalkEffect.Speak(listOf("Heard ask claude for more context. Say send, or tap Send."), flush = true)), m.heard(listOf("ask for more context please")))
    assertTrue(m.state.picked != null && m.state.picked!!.note == null)
    val sent = m.sendPicked()
    assertEquals(WalkEffect.Nudge(askable, NudgeAsk.Context), sent.last())
  }

  @Test fun `more context still reads the context aloud and sends nothing`() {
    val m = walking(askable.copy(prose = "The release job is paused. It needs a branch to build from."))
    m.talk()
    val e = m.heard(listOf("more context"))
    assertEquals(WalkEffect.Speak(listOf("It needs a branch to build from."), flush = true), e.last())
    assertTrue(e.none { it is WalkEffect.Nudge })
    assertNull(m.state.picked)
  }

  @Test fun `a tap on a nudge button holds it at once, without a Heard as`() {
    val m = walking(askable)
    val e = m.nudged(NudgeAsk.Context)
    assertEquals(WalkEffect.Nudge(askable, NudgeAsk.Context), e.last())
    assertEquals(WalkPhase.Reading(null), m.state.phase)
  }

  @Test fun `on the run's last ask a nudge says the Undo is on screen`() {
    val m = machine().apply { open(true, true); checked(good); start(); shown(askable, confidential = false, last = true) }
    val e = m.nudged(NudgeAsk.Relevance)
    assertTrue(e.toString(), WalkEffect.Speak(listOf("Asked claude if it still matters. Undo is on screen."), flush = true) in e)
  }

  @Test fun `an ask that cannot be nudged says so and nothing goes`() {
    for (ask in listOf(branch, askable.copy(waitingOn = WaitingOn.Agent), askable.copy(status = AskStatus.Answered))) {
      val m = walking(ask)
      m.talk()
      val e = m.heard(listOf("ask for more context"))
      assertTrue(e.toString(), e.none { it is WalkEffect.Nudge })
      assertNull(m.state.picked)
      assertEquals("This ask cannot be put to its agent now.", m.state.notice)
      assertTrue(m.nudged(NudgeAsk.Context).none { it is WalkEffect.Nudge })
    }
  }

  @Test fun `a confidential project's nudge is said by its kind, never the ask's words or its agent`() {
    val m = machine().apply { open(true, true); checked(good); start(); shown(askable, confidential = true) }
    m.talk()
    val heard = m.heard(listOf("ask for more context")).filterIsInstance<WalkEffect.Speak>().single().phrases.single()
    assertEquals("Heard ask the agent for more context. Say send, or tap Send.", heard)
    val sent = m.sendPicked().filterIsInstance<WalkEffect.Speak>().single().phrases.single()
    assertEquals("Asked for more. Say undo to take it back.", sent)
    val relevance = machine().apply { open(true, true); checked(good); start(); shown(askable, confidential = true) }.nudged(NudgeAsk.Relevance).filterIsInstance<WalkEffect.Speak>().single().phrases.single()
    assertEquals("Asked if it still matters. Say undo to take it back.", relevance)
    for (said in listOf(heard, sent, relevance)) assertTrue(said, "claude" !in said && "branch" !in said && "1.22" !in said)
  }

  @Test fun `a fixed word never turns into a nudge`() {
    val m = walking(askable)
    m.talk()
    m.heard(listOf("main"))
    val e = m.fixWord(0, "ask for more context")
    assertTrue(e.none { it is WalkEffect.Nudge })
    assertEquals(Said.Unknown, (m.state.phase as WalkPhase.Confirm).heard.said)
    assertNull("what the screen no longer shows is not what send sends", m.state.picked)
    assertTrue(m.sendPicked().none { it is WalkEffect.Nudge })
  }
}
