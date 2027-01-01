package dev.agync.agenthub.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** Parsed event batch returned by tinyasr_session_push or tinyasr_session_finish. */
data class TinyAsrUpdate(
  val committed: List<String> = emptyList(),
  val partial: String = "",
  val endOfUtterance: Boolean = false,
  val replaced: Boolean = false,
)

/**
 * Pure Kotlin parser for tinyasr JSON event arrays. Kept separate from native loading so unit tests
 * can exercise it directly on the JVM without loading libtinyasr_jni.so.
 */
object TinyAsrEvents {
  private val json = Json { ignoreUnknownKeys = true }

  fun parse(raw: String?): TinyAsrUpdate {
    if (raw.isNullOrBlank()) return TinyAsrUpdate()
    val root = try {
      json.parseToJsonElement(raw) as? JsonArray
    } catch (_: Exception) {
      null
    } ?: return TinyAsrUpdate()

    val committed = mutableListOf<String>()
    var replaced = false
    var partial = ""
    var endOfUtterance = false

    for (element in root) {
      val obj = (element as? JsonObject) ?: continue
      val type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: continue
      when (type) {
        "commit" -> {
          val words = obj["words"] as? JsonArray ?: continue
          appendWords(committed, words)
          partial = ""
        }
        "replace" -> {
          val words = obj["words"] as? JsonArray ?: continue
          committed.clear()
          appendWords(committed, words)
          replaced = true
          partial = ""
        }
        "partial" -> {
          val buf = mutableListOf<String>()
          (obj["open"] as? JsonArray)?.let { appendWords(buf, it) }
          (obj["tail"] as? JsonArray)?.let { appendWords(buf, it) }
          partial = joinTokens(buf)
        }
        "eou" -> {
          val probability = (obj["p"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
          if (probability > EOU_THRESHOLD) {
            endOfUtterance = true
          }
        }
      }
    }

    return TinyAsrUpdate(
      committed = committed,
      partial = partial,
      endOfUtterance = endOfUtterance,
      replaced = replaced,
    )
  }

  internal fun joinTokens(tokens: List<String>): String {
    val sb = StringBuilder()
    for (token in tokens) {
      if (token.isEmpty()) continue
      if (sb.isNotEmpty() && !sb.last().isWhitespace() && !token.first().isWhitespace()) {
        sb.append(' ')
      }
      sb.append(token)
    }
    return sb.toString().trim()
  }

  private fun appendWords(target: MutableList<String>, words: JsonArray) {
    for (item in words) {
      val obj = (item as? JsonObject) ?: continue
      val text = (obj["text"] as? JsonPrimitive)?.contentOrNull ?: continue
      if (text.isEmpty()) continue
      val join = (obj["join"] as? JsonPrimitive)?.booleanOrNull == true
      if (join && target.isNotEmpty()) {
        target[target.lastIndex] = target.last() + text
      } else {
        target += text
      }
    }
  }

  private const val EOU_THRESHOLD = 0.5
}

/** Lazy JNI bridge to libtinyasr_jni.so. Touching [TinyAsrEvents] never triggers library loading. */
object TinyAsrJni {
  private val loaded: Boolean by lazy {
    try {
      System.loadLibrary("tinyasr_jni")
      true
    } catch (_: Throwable) {
      false
    }
  }

  val isAvailable: Boolean get() = loaded

  fun version(): Int = if (loaded) nativeVersion() else 0

  fun loadFile(asrPath: String, vadPath: String): Long =
    if (loaded) nativeLoadFile(asrPath, vadPath) else 0L

  fun free(handle: Long) {
    if (loaded && handle != 0L) nativeFree(handle)
  }

  fun sessionNew(handle: Long, lang: String): Long =
    if (loaded && handle != 0L) nativeSessionNew(handle, lang) else 0L

  fun sessionPush(session: Long, pcm: FloatArray, len: Int): String? =
    if (loaded && session != 0L && len > 0) nativeSessionPush(session, pcm, len) else null

  fun sessionFinish(session: Long): String? =
    if (loaded && session != 0L) nativeSessionFinish(session) else null

  fun sessionFree(session: Long) {
    if (loaded && session != 0L) nativeSessionFree(session)
  }

  @JvmStatic private external fun nativeVersion(): Int

  @JvmStatic private external fun nativeLoadFile(asrPath: String, vadPath: String): Long

  @JvmStatic private external fun nativeFree(handle: Long)

  @JvmStatic private external fun nativeSessionNew(handle: Long, lang: String): Long

  @JvmStatic private external fun nativeSessionPush(session: Long, pcm: FloatArray, len: Int): String?

  @JvmStatic private external fun nativeSessionFinish(session: Long): String?

  @JvmStatic private external fun nativeSessionFree(session: Long)
}
