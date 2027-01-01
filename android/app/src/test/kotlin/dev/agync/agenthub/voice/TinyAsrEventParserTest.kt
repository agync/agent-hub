package dev.agync.agenthub.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrEventParserTest {
  @Test
  fun emptyAndMalformedInputsReturnEmptyUpdate() {
    assertEquals(TinyAsrUpdate(), TinyAsrEvents.parse(null))
    assertEquals(TinyAsrUpdate(), TinyAsrEvents.parse(""))
    assertEquals(TinyAsrUpdate(), TinyAsrEvents.parse("   "))
    assertEquals(TinyAsrUpdate(), TinyAsrEvents.parse("[]"))
    assertEquals(TinyAsrUpdate(), TinyAsrEvents.parse("{not valid json"))
    assertEquals(TinyAsrUpdate(), TinyAsrEvents.parse("""{"type":"commit","words":[]}"""))
  }

  @Test
  fun parsesCommitWordsAndJoinFlag() {
    val raw = """
      [
        {"type":"commit","words":[
          {"text":"Approve","start":0.10,"end":0.42},
          {"text":"it","start":0.45,"end":0.60},
          {"text":".","start":0.60,"end":0.65,"join":true}
        ]}
      ]
    """.trimIndent()
    val update = TinyAsrEvents.parse(raw)
    assertEquals(listOf("Approve", "it."), update.committed)
    assertEquals("", update.partial)
    assertFalse(update.endOfUtterance)
    assertFalse(update.replaced)
  }

  @Test
  fun replaceOverridesEarlierCommitAndSubsequentCommitAppends() {
    val raw = """
      [
        {"type":"commit","words":[{"text":"old","start":0.00,"end":0.20}]},
        {"type":"replace","words":[
          {"text":"Hello","start":0.00,"end":0.30},
          {"text":"\n\n","start":0.30,"end":0.30,"join":true},
          {"text":"World","start":0.40,"end":0.70}
        ]},
        {"type":"commit","words":[{"text":"now","start":0.80,"end":1.00}]}
      ]
    """.trimIndent()
    val update = TinyAsrEvents.parse(raw)
    assertEquals(listOf("Hello\n\n", "World", "now"), update.committed)
    assertTrue(update.replaced)
  }

  @Test
  fun partialCombinesOpenAndTailWithJoinSpacing() {
    val raw = """
      [
        {"type":"partial",
         "open":[{"text":"Send","start":0.10,"end":0.30},{"text":",","start":0.30,"end":0.31,"join":true}],
         "tail":[{"text":"the","start":0.35,"end":0.45},{"text":"reply","start":0.46,"end":0.80}]}
      ]
    """.trimIndent()
    val update = TinyAsrEvents.parse(raw)
    assertEquals("Send, the reply", update.partial)
    assertTrue(update.committed.isEmpty())
    assertFalse(update.endOfUtterance)
  }

  @Test
  fun eouUsesHalfThresholdStrictly() {
    val low = TinyAsrEvents.parse("""[{"type":"eou","at":1.20,"p":0.500}]""")
    val high = TinyAsrEvents.parse("""[{"type":"eou","at":1.80,"p":0.501}]""")
    val missing = TinyAsrEvents.parse("""[{"type":"eou","at":2.10}]""")
    assertFalse(low.endOfUtterance)
    assertTrue(high.endOfUtterance)
    assertFalse(missing.endOfUtterance)
  }

  @Test
  fun parsesCombinedBatchAndIgnoresUnknownEvents() {
    val raw = """
      [
        {"type":"unknown","foo":"bar"},
        {"type":"commit","words":[{"text":"Pick","start":0.12,"end":0.30}]},
        {"type":"partial","open":[{"text":"option","start":0.32,"end":0.60}],"tail":[{"text":"\"two\"","start":0.62,"end":0.90}]},
        {"type":"eou","at":1.40,"p":0.930}
      ]
    """.trimIndent()
    val update = TinyAsrEvents.parse(raw)
    assertEquals(listOf("Pick"), update.committed)
    assertEquals("option \"two\"", update.partial)
    assertTrue(update.endOfUtterance)
  }
}
