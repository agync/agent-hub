package dev.agync.agenthub.model

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class AnswerOptionsTest {
  @Test fun `an option ending in recommended is the recommendation and loses the suffix`() {
    val o = AnswerOptions.of(listOf("Ship it (recommended)", "Wait"))
    assertEquals(listOf("Ship it", "Wait"), o.map { it.label })
    assertEquals(listOf(true, false), o.map { it.recommended })
  }

  @Test fun `the answer sent is the original string`() {
    val o = AnswerOptions.of(listOf("Ship it (Recommended)"))
    assertEquals("Ship it (Recommended)", o.single().value)
  }

  @Test fun `the match ignores case and surrounding whitespace`() {
    assertEquals("A", AnswerOptions.of(listOf("  A (RECOMMENDED)  ")).single().label)
    assertTrue(AnswerOptions.of(listOf("B (rEcommended)\n")).single().recommended)
    assertEquals("B", AnswerOptions.of(listOf("B(recommended)")).single().label)
  }

  @Test fun `only the first match is the recommendation`() {
    val o = AnswerOptions.of(listOf("A", "B (recommended)", "C (recommended)"))
    assertEquals(listOf(true, false, false), o.map { it.recommended })
    assertEquals(listOf("B", "A", "C"), o.map { it.label })
  }

  @Test fun `the recommendation comes first and the rest keep their order`() {
    val o = AnswerOptions.of(listOf("Hold", "Pick (recommended)", "Wait"))
    assertEquals(listOf("Pick", "Hold", "Wait"), o.map { it.label })
    assertEquals(listOf(true, false, false), o.map { it.recommended })
    assertEquals(listOf("Pick (recommended)", "Hold", "Wait"), o.map { it.value })
  }

  @Test fun `with no recommendation the order is unchanged`() {
    assertEquals(listOf("Hold", "Wait", "Skip"), AnswerOptions.of(listOf("Hold", "Wait", "Skip")).map { it.value })
  }

  @Test fun `a later match loses the suffix but is not the recommendation`() {
    val o = AnswerOptions.of(listOf("B (recommended)", "C (recommended)"))
    assertEquals("C", o[1].label)
    assertFalse(o[1].recommended)
    assertEquals("C (recommended)", o[1].value)
  }

  @Test fun `the suffix counts only at the end`() {
    val o = AnswerOptions.of(listOf("(recommended) first", "mid (recommended) dle"))
    assertTrue(o.none { it.recommended })
    assertEquals(listOf("(recommended) first", "mid (recommended) dle"), o.map { it.label })
  }

  @Test fun `an option that is only the suffix keeps a label`() {
    val o = AnswerOptions.of(listOf("(recommended)"))
    assertTrue(o.single().recommended)
    assertEquals("(recommended)", o.single().label)
  }

  @Test fun `no match leaves every option plain`() {
    val o = AnswerOptions.of(listOf("Yes", "No"))
    assertFalse(o.any { it.recommended })
    assertEquals(listOf("Yes", "No"), o.map { it.value })
  }

  @Test fun `no options is an empty list`() {
    assertTrue(AnswerOptions.of(emptyList()).isEmpty())
  }
}
