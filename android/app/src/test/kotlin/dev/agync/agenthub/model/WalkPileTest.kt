package dev.agync.agenthub.model

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pile in walk mode is a line and a button on screen. It is never sent by voice alone. */
class WalkPileTest {
  private val now = Instant.parse("2026-11-24T14:32:00Z")
  private val answers = listOf("Publish (recommended)", "Hold")

  private fun docs(id: String) = Ask(id, AskKind.Question, "docs-writer", "Publish $id now?", project = "docs-site", askedAt = now.plusSeconds(id.last().digitToInt().toLong()), answers = answers, receipts = Receipts(session = "s1"))

  private val asks = listOf(docs("P1"), docs("P2"), docs("P3"))
  private val pile = Piles.detect(asks, now).single()
  private val good = AudioReport(MicKind.Bluetooth, headphones = true, AudioSample(-60.0, false), onDevice = true)

  private fun walking(confidential: Boolean = false, pile: Pile? = this.pile, report: AudioReport = good): WalkMachine =
    WalkMachine(null, zone = ZoneOffset.UTC, now = { now }).apply {
      open(true, true)
      checked(report)
      start()
      shown(asks.first(), confidential, last = false, pile = pile)
    }

  private fun WalkMachine.said(): String = state.phrases.joinToString(" ") { it.text }

  @Test fun `an ask in a pile is read with one short line that names the tap`() {
    val m = walking()
    assertEquals("Two more from docs-writer have the same answers. To answer all three together, tap Answer 3 together.", m.state.phrases.last().text)
  }

  @Test fun `an ask on its own is read as it was`() {
    val m = walking(pile = null)
    assertFalse(m.said().contains("together"))
  }

  @Test fun `the line is spoken with the ask, and titles only reads it too`() {
    val speaking = WalkMachine(null, zone = ZoneOffset.UTC, now = { now }).apply { open(true, true); checked(good); start() }
    val said = speaking.shown(asks.first(), false, pile = pile).filterIsInstance<WalkEffect.Speak>().single().phrases
    assertTrue(said.last().contains("Answer 3 together"))
    val onSpeaker = WalkMachine(SpeakerReads.Titles, zone = ZoneOffset.UTC, now = { now }).apply { open(true, true); checked(good.copy(headphones = false)); start() }
    val titles = onSpeaker.shown(asks.first(), false, pile = pile).filterIsInstance<WalkEffect.Speak>().single().phrases
    assertEquals(ReadMode.Titles, onSpeaker.state.mode)
    assertEquals(2, titles.size)
    assertTrue(titles.last().contains("Answer 3 together"))
  }

  @Test fun `a confidential ask says nothing of the pile aloud, the screen still offers it`() {
    val m = walking(confidential = true)
    assertFalse(m.said().contains("together"))
    assertEquals(CONFIDENTIAL_LINES, m.state.phrases.size)
  }

  @Test fun `a tap on the pile sends one effect for the asks ticked, and says what went and how to undo`() {
    val m = walking()
    val effects = m.pileTapped(asks.take(2), "Publish")
    assertEquals(WalkEffect.AnswerPile(asks.take(2), "Publish"), effects.filterIsInstance<WalkEffect.AnswerPile>().single())
    assertEquals("Sent 2 answers, Publish. Say undo to take them back.", effects.filterIsInstance<WalkEffect.Speak>().single().phrases.single())
  }

  @Test fun `a confidential pile is confirmed without saying the answer`() {
    val effects = walking(confidential = true).pileTapped(asks, "Publish")
    assertEquals("Sent 3 answers. Say undo to take them back.", effects.filterIsInstance<WalkEffect.Speak>().single().phrases.single())
  }

  @Test fun `a pile that leaves the run nothing says the undo is on screen`() {
    val effects = walking().pileTapped(asks, "Publish", ends = true)
    assertEquals("Sent 3 answers, Publish. Undo is on screen.", effects.filterIsInstance<WalkEffect.Speak>().single().phrases.single())
  }

  @Test fun `nothing ticked sends nothing`() {
    assertEquals(emptyList<WalkEffect>(), walking().pileTapped(emptyList(), "Publish"))
  }

  @Test fun `no spoken word sends a pile, however it is put`() {
    val said = listOf("answer all three", "publish them all", "send to three", "answer them together", "yes to all", "send all")
    for (words in said) {
      val m = walking()
      val effects = mutableListOf<WalkEffect>()
      effects += m.talk()
      effects += m.heard(listOf(words))
      effects += m.sendPicked(byVoice = true)
      assertTrue("'$words' sent a pile: $effects", effects.none { it is WalkEffect.AnswerPile })
    }
  }

  @Test fun `saying send with a pile on screen sends the ask on screen alone`() {
    val m = walking()
    val sent = m.sendPicked(byVoice = true)
    assertEquals(listOf(WalkEffect.Answer(asks.first(), AnswerOptions.of(answers).first())), sent.filterIsInstance<WalkEffect.Answer>())
    assertTrue(sent.none { it is WalkEffect.AnswerPile })
  }

  @Test fun `with the voice off the pile is still a tap`() {
    val m = walking(report = good.copy(sample = AudioSample(-20.0, false)))
    assertTrue(m.pileTapped(asks, "Publish").any { it is WalkEffect.AnswerPile })
  }

  private companion object {
    const val CONFIDENTIAL_LINES = 2
  }
}
