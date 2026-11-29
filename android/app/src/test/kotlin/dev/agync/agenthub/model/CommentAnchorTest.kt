package dev.agync.agenthub.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentAnchorTest {
  @Test fun `a selection becomes a text anchor with the quote and the words around it`() {
    val a = CommentAnchors.text(Selection("batches of 2,000", prefix = "from line items in ", suffix = " rows each"))!!
    assertEquals(JsonPrimitive("text"), a["mode"])
    assertEquals(JsonPrimitive("batches of 2,000"), a["quote"])
    assertEquals(JsonPrimitive("from line items in "), a["prefix"])
    assertEquals(JsonPrimitive(" rows each"), a["suffix"])
  }

  @Test fun `no selection and a blank one anchor nothing, so the comment is on the whole artifact`() {
    assertNull(CommentAnchors.text(null))
    assertNull(CommentAnchors.text(Selection("   \n ")))
  }

  @Test fun `empty context is left out`() {
    val a = CommentAnchors.text(Selection("only the quote"))!!
    assertEquals(setOf("mode", "quote"), a.keys)
  }

  @Test fun `a long quote is cut to 1500 bytes without splitting a character, as the web app does`() {
    val a = CommentAnchors.text(Selection("é".repeat(1000)))!!
    val quote = (a["quote"] as JsonPrimitive).content
    assertTrue(quote.toByteArray().size <= 1500)
    assertEquals(750, quote.length)
  }

  @Test fun `context is cut to 32 characters and a lone half of a pair is dropped`() {
    val high = "\uD83D"
    val a = CommentAnchors.text(Selection("q", prefix = "p".repeat(31) + "😀", suffix = high + "tail"))!!
    assertEquals(31, (a["prefix"] as JsonPrimitive).content.length)
    assertEquals("tail", (a["suffix"] as JsonPrimitive).content)
  }

  @Test fun `the page's answer to the selection script is read back, and nothing selected reads as null`() {
    val raw = """"{\"quote\":\"two words\",\"prefix\":\"the \",\"suffix\":\" here\"}""""
    assertEquals(Selection("two words", "the ", " here"), CommentAnchors.parseSelection(raw))
    assertNull(CommentAnchors.parseSelection("null"))
    assertNull(CommentAnchors.parseSelection(""""""""))
    assertNull(CommentAnchors.parseSelection(null))
    assertNull(CommentAnchors.parseSelection("not json"))
    assertNull(CommentAnchors.parseSelection(""""{\"quote\":\"\"}""""))
  }

  @Test fun `a comment body is trimmed and refused when empty or past the hub's cap`() {
    assertEquals("hello", CommentAnchors.body("  hello \n"))
    assertNull(CommentAnchors.body("   "))
    assertEquals(2000, CommentAnchors.body("x".repeat(2500))!!.length)
  }
}
