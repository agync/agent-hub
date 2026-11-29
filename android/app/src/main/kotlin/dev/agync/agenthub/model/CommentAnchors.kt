package dev.agync.agenthub.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** What the reader selected in the page: the quote and the normalised words just before and after it. */
data class Selection(val quote: String, val prefix: String = "", val suffix: String = "")

/** A comment's anchor the way the web app writes one, so the hub and the web frame place it the same. */
object CommentAnchors {
  private const val QUOTE_BYTES = 1500
  private const val CONTEXT_CHARS = 32
  const val BODY_CHARS = 2000

  /** Asked of the page with `evaluateJavascript`: the page answers, and nothing it holds is handed to the app. */
  const val SELECTION_SCRIPT =
    "(function(){try{var s=window.getSelection();if(!s||s.isCollapsed||!s.rangeCount)return '';" +
      "var raw=s.toString();var q=raw.trim();if(!q)return '';var r=s.getRangeAt(0);" +
      "if(r.startContainer.nodeType!==3||r.endContainer.nodeType!==3)return JSON.stringify({quote:q,prefix:'',suffix:''});" +
      "var n=function(t){return t.replace(/\\s+/g,' ')};var skip={SCRIPT:1,STYLE:1,NOSCRIPT:1};" +
      "var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,{acceptNode:function(t){return skip[t.parentNode.nodeName]?NodeFilter.FILTER_REJECT:NodeFilter.FILTER_ACCEPT}});" +
      "var pre=[],post=[],seenStart=false,seenEnd=false,t;" +
      "while((t=w.nextNode())){" +
      "if(t===r.startContainer){pre.push(t.data.slice(0,r.startOffset));seenStart=true}else if(!seenStart){pre.push(t.data)}" +
      "if(t===r.endContainer){post.push(t.data.slice(r.endOffset));seenEnd=true}else if(seenEnd){post.push(t.data)}}" +
      "var lead=raw.slice(0,raw.length-raw.trimStart().length);var trail=raw.slice(raw.trimEnd().length);" +
      "var p=n(pre.join(' ')+lead);var x=n(trail+post.join(' '));" +
      "return JSON.stringify({quote:q,prefix:p.slice(Math.max(0,p.length-$CONTEXT_CHARS)),suffix:x.slice(0,$CONTEXT_CHARS)});}catch(e){return '';}})()"

  fun parseSelection(raw: String?): Selection? {
    val outer = raw ?: return null
    return try {
      val text = Json.parseToJsonElement(outer).jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
      val o = Json.parseToJsonElement(text).jsonObject
      val quote = o["quote"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
      Selection(quote, o["prefix"]?.jsonPrimitive?.contentOrNull.orEmpty(), o["suffix"]?.jsonPrimitive?.contentOrNull.orEmpty())
    } catch (_: Exception) {
      null
    }
  }

  /** The anchor for [s], or null when nothing usable is selected: the comment is then on the whole artifact. */
  fun text(s: Selection?): JsonObject? {
    if (s == null || s.quote.isBlank()) return null
    val prefix = context(s.prefix)
    val suffix = context(s.suffix)
    return buildJsonObject {
      put("mode", "text")
      put("quote", quote(s.quote))
      if (prefix.isNotEmpty()) put("prefix", prefix)
      if (suffix.isNotEmpty()) put("suffix", suffix)
    }
  }

  fun body(text: String): String? = text.trim().takeIf { it.isNotEmpty() }?.take(BODY_CHARS)

  private fun quote(text: String): String {
    var bytes = 0
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      val size = String(Character.toChars(cp)).toByteArray().size
      if (bytes + size > QUOTE_BYTES) break
      bytes += size
      out.appendCodePoint(cp)
      i += Character.charCount(cp)
    }
    return out.toString()
  }

  private fun context(text: String): String = dropLoneSurrogates(text.take(CONTEXT_CHARS))

  private fun dropLoneSurrogates(text: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
      val c = text[i]
      when {
        Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> { out.append(c).append(text[i + 1]); i += 2 }
        Character.isSurrogate(c) -> i++
        else -> { out.append(c); i++ }
      }
    }
    return out.toString()
  }
}
