package dev.agync.agenthub.model

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")

  private fun question(vararg answers: String, prose: String? = "The release job is paused until you pick. It waits on you.") =
    Ask("Q1", AskKind.Question, "claude", "Which branch should 1.22 be cut from?", prose = prose, project = "agent-hub", askedAt = now, answers = answers.toList())

  private val branch = question("release/1.21 plus backports", "main (recommended)", "Wait for PR 212")
  private val approval =
    Ask("A1", AskKind.Approval, "claude", "Deploy billing-svc 2.14.0 to production.", project = "billing-svc", askedAt = now, deadline = Instant.parse("2026-11-24T18:00:00Z"))

  private fun report(room: Double, clipped: Boolean = false, mic: MicKind = MicKind.Phone, onDevice: Boolean = true) = AudioReport(mic, true, AudioSample(room, clipped), onDevice)

  @Test fun `the audio check turns the room into one of four words`() {
    assertEquals(AudioQuality.Good, report(-60.0).quality)
    assertEquals(AudioQuality.Noisy, report(-40.0).quality)
    assertEquals(AudioQuality.TooNoisy, report(-30.0).quality)
    assertEquals("an input that clips is too noisy however quiet it reads", AudioQuality.TooNoisy, report(-60.0, clipped = true).quality)
    assertEquals("a call-mode Bluetooth mic is Noisy at best", AudioQuality.Noisy, report(-60.0, mic = MicKind.BluetoothNarrow).quality)
    assertEquals("no recogniser on the phone is never a cloud one", AudioQuality.NotOnPhone, report(-60.0, onDevice = false).quality)
    assertEquals(AudioQuality.NoMic, AudioReport(MicKind.Phone, true, null, true, micAllowed = false).quality)
  }

  @Test fun `only Good and Noisy listen`() {
    assertEquals(listOf(AudioQuality.Good, AudioQuality.Noisy), AudioQuality.entries.filter { it.listens })
  }

  @Test fun `the level row says the room in words`() {
    assertEquals("Quiet room", AudioCheck.roomWords(AudioSample(-60.0, false)))
    assertEquals("Some talk nearby", AudioCheck.roomWords(AudioSample(-40.0, false)))
    assertEquals("As loud as speech", AudioCheck.roomWords(AudioSample(-30.0, false)))
  }

  @Test fun `an ask is read with its options numbered, the pick first and called recommended`() {
    val p = Readout.phrases(branch, ReadMode.Everything, confidential = false, ZoneOffset.UTC, now).map { it.text }
    assertEquals("Which branch should 1.22 be cut from?", p[0])
    assertEquals("The release job is paused until you pick.", p[1])
    assertEquals("One: main, recommended. Two: release 1.21 plus backports. Three: Wait for PR 212.", p.last())
  }

  @Test fun `titles only reads the agent and the question and nothing else`() {
    assertEquals(listOf("claude asks: Which branch should 1.22 be cut from?"), Readout.phrases(branch, ReadMode.Titles, false, ZoneOffset.UTC, now).map { it.text })
  }

  @Test fun `a confidential project is read as an ask in a confidential project, whatever the mode`() {
    for (m in ReadMode.entries) {
      val p = Readout.phrases(branch, m, confidential = true, ZoneOffset.UTC, now).map { it.text }
      assertEquals("An ask in a confidential project.", p.first())
      assertTrue(p.none { "branch" in it || "main" in it })
    }
  }

  @Test fun `a deadline is read as words, never a countdown`() {
    val p = Readout.phrases(approval, ReadMode.Everything, false, ZoneOffset.UTC, now).map { it.text }
    assertTrue(p.toString(), "It declines itself at 6 in the evening." in p)
    assertEquals("Say approve or decline.", p.last())
    assertEquals("half past 9 in the morning", Readout.timeWords(9, 30))
    assertEquals("quarter to 7 in the evening", Readout.timeWords(18, 45))
    assertEquals("noon", Readout.timeWords(12, 0))
    assertEquals("tomorrow at 10 past 8 in the morning", Readout.whenWords(Instant.parse("2026-11-25T08:10:00Z"), ZoneOffset.UTC, now))
  }

  @Test fun `an ask with a table or code needs a screen`() {
    assertEquals("it has a table that does not read well aloud", Readout.needsScreen(question(prose = "Compare:\n\n| a | b |\n|---|---|\n| 1 | 2 |")))
    assertEquals("it has code that does not read well aloud", Readout.needsScreen(question(prose = "Run:\n```\nmake check\n```")))
    assertNull(Readout.needsScreen(branch))
  }

  @Test fun `words the recogniser was unsure of carry what it also heard`() {
    val t = Transcript.of(listOf("decline the migration needs a backup first", "decline the migration needs a pickup first", "decline the migration needs back up first now"))
    assertEquals("decline the migration needs a backup first", t.text)
    assertEquals(listOf("pickup"), t.words[5].alternatives)
    assertTrue(t.words.filterIndexed { i, _ -> i != 5 }.none { it.unsure })
    assertEquals("decline the migration needs a back-up first", t.replace(5, "back-up").text)
  }

  private fun said(text: String, ask: Ask? = branch) = VoiceCommands.parse(text, ask).said

  @Test fun `numbers, the recommended one and a label pick an answer`() {
    val opts = AnswerOptions.of(branch.answers)
    assertEquals(Said.Choose(opts[0]), said("one"))
    assertEquals(Said.Choose(opts[1]), said("two"))
    assertEquals(Said.Choose(opts[2]), said("three"))
    assertEquals(Said.Choose(opts[1]), said("number two"))
    assertEquals(Said.Choose(opts[0]), said("the recommended one"))
    assertEquals(Said.Choose(opts[0]), said("cut it from main please"))
    assertEquals("a label said in full beats the number in it", Said.Choose(opts[2]), said("wait for PR 212"))
  }

  @Test fun `picking and sending in one breath only picks`() {
    assertEquals(Said.Choose(AnswerOptions.of(branch.answers)[1]), said("two, send"))
    assertEquals(Said.Choose(AnswerOptions.of(branch.answers)[0]), said("send main"))
  }

  @Test fun `an approval takes approve and decline, and what follows is the note`() {
    assertEquals(Heard(Said.Approve), VoiceCommands.parse("approve", approval))
    assertEquals(Heard(Said.Decline, "the migration needs a backup first"), VoiceCommands.parse("decline, the migration needs a backup first", approval))
  }

  @Test fun `the short commands do what the board says`() {
    assertEquals(Said.Send, said("send"))
    assertEquals(Said.Send, said("send it"))
    assertEquals(Said.Undo, said("undo"))
    assertEquals(Said.Later, said("later"))
    assertEquals(Said.Next, said("next"))
    assertEquals(Said.Next, said("skip"))
    assertEquals(Said.Again, said("read again"))
    assertEquals(Said.MoreContext, said("more context"))
    assertEquals(Said.Pause, said("pause"))
    assertEquals(Said.Stop, said("stop"))
    assertEquals(Said.Cancel, said("cancel"))
    assertEquals(Said.Unknown, said("what is the weather like today"))
    assertEquals("a sentence with send in it is not a send", Said.Unknown, said("please do not send anything to the hub yet"))
    for (no in listOf("don't send", "do not send", "no send", "wait, don't send it")) assertEquals(no, false, said(no) == Said.Send)
    assertEquals(Said.Undo, said("undo send"))
    assertEquals(Said.Undo, said("undo that send"))
    assertEquals(Said.Cancel, said("cancel send"))
    assertEquals(Said.Stop, said("stop"))
    assertEquals("stop, don't send it", false, said("stop, don't send it") == Said.Send)
    assertEquals(Said.Send, said("okay send"))
  }

  @Test fun `spoken text drops markdown and reads a path as words`() {
    assertEquals("release 1.21 with backports", Readout.spoken("`release/1.21` with **backports**"))
  }

  @Test fun `still relevant and ask for more context are their own commands`() {
    fun said(text: String, ask: Ask? = branch) = VoiceCommands.parse(text, ask).said
    for (t in listOf("still relevant", "is this still relevant", "is it still relevant", "Is this still relevant?", "is this still relevant please")) {
      assertEquals(t, Said.Nudge(NudgeAsk.Relevance), said(t))
    }
    for (t in listOf("ask for more context", "ask for context", "ask for more", "ask the agent for more context", "Ask for more context.", "please ask for more")) {
      assertEquals(t, Said.Nudge(NudgeAsk.Context), said(t))
    }
    assertEquals(Said.Nudge(NudgeAsk.Relevance), said("is this still relevant", approval))
    assertEquals(Said.Nudge(NudgeAsk.Context), said("ask for more context", null))
  }

  @Test fun `more context still reads the context, and is never taken for ask for more context`() {
    fun said(text: String) = VoiceCommands.parse(text, branch).said
    assertEquals(Said.MoreContext, said("more context"))
    assertEquals(Said.MoreContext, said("more"))
    assertEquals(Said.MoreContext, said("give me more context"))
    assertEquals(Said.Nudge(NudgeAsk.Context), said("ask for more context"))
    assertEquals("asking is what makes it a nudge", Said.Nudge(NudgeAsk.Context), said("ask more context"))
  }

  @Test fun `the recogniser's asked, asks and asking still make it a nudge`() {
    for (t in listOf("asked for more context", "asking for more", "asks for context")) assertEquals(t, Said.Nudge(NudgeAsk.Context), VoiceCommands.parse(t, branch).said)
  }

  @Test fun `a negated or cancelled nudge never nudges`() {
    fun said(text: String) = VoiceCommands.parse(text, branch).said
    for (t in listOf("don't ask for more context", "do not ask for more", "never ask for context", "cancel ask for more context", "undo ask for more context", "stop, is this still relevant")) {
      assertTrue(t, said(t) !is Said.Nudge)
    }
    assertEquals(Said.Unknown, said("don't ask for more context"))
    assertEquals(Said.Undo, said("undo ask for more context"))
  }

  @Test fun `a nudge word never sends, and send never nudges`() {
    assertTrue(VoiceCommands.parse("is this still relevant send", branch).said is Said.Nudge)
    assertEquals(Said.Send, VoiceCommands.parse("send", branch).said)
  }
}
