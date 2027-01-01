package dev.agync.agenthub.model

/** Text-to-speech engine choice. Kokoro runs locally after a one-time download; System uses Android offline TTS. */
enum class TtsEngine(val key: String, val label: String) {
  Kokoro("kokoro", "Kokoro (natural)"),
  System("system", "Phone default"),
  ;

  companion object {
    fun of(key: String?): TtsEngine = entries.firstOrNull { it.key == key } ?: Kokoro
  }
}

/** Speech-to-text engine choice. TinyASR runs locally on Android 8+ after a one-time download; System uses Android 12+ on-device STT. */
enum class SttEngine(val key: String, val label: String) {
  TinyAsr("tinyasr", "TinyASR (offline)"),
  System("system", "Phone default"),
  ;

  companion object {
    fun of(key: String?): SttEngine = entries.firstOrNull { it.key == key } ?: TinyAsr
  }
}

/** A built-in Kokoro-82M English voice. Speaker IDs match sherpa-onnx's kokoro-int8-multi-lang-v1_0 voices.bin order. */
data class VoiceOption(
  val id: String,
  val sid: Int,
  val name: String,
  val accent: String,
  val note: String,
)

object KokoroVoices {
  const val DEFAULT_ID = "af_bella"

  val all: List<VoiceOption> = listOf(
    VoiceOption("af_heart", 3, "Heart", "US", "Expressive female"),
    VoiceOption("af_bella", 2, "Bella", "US", "Warm female"),
    VoiceOption("af_nicole", 6, "Nicole", "US", "Soft female"),
    VoiceOption("af_nova", 7, "Nova", "US", "Bright female"),
    VoiceOption("af_sarah", 9, "Sarah", "US", "Clear female"),
    VoiceOption("af_sky", 10, "Sky", "US", "Light female"),
    VoiceOption("am_adam", 11, "Adam", "US", "Steady male"),
    VoiceOption("am_michael", 16, "Michael", "US", "Calm male"),
    VoiceOption("bf_emma", 21, "Emma", "UK", "Clear female"),
    VoiceOption("bf_isabella", 22, "Isabella", "UK", "Gentle female"),
    VoiceOption("bm_george", 26, "George", "UK", "Deep male"),
    VoiceOption("bm_lewis", 27, "Lewis", "UK", "Crisp male"),
  )

  fun byId(id: String?): VoiceOption = all.firstOrNull { it.id == id } ?: all.first { it.id == DEFAULT_ID }
}

/** Downloadable on-device speech model packs. */
enum class ModelPackId(val dirName: String, val label: String, val approxMb: Int) {
  KokoroEn("kokoro-en", "Kokoro English", 126),
  TinyAsrEn("tinyasr-en", "TinyASR English", 34),
}

/** Lifecycle of a single downloadable model pack on disk. */
sealed interface ModelState {
  data object NotDownloaded : ModelState

  data class Downloading(val bytesDone: Long, val bytesTotal: Long?) : ModelState {
    val fraction: Float? get() = bytesTotal?.takeIf { it > 0 }?.let { (bytesDone.toDouble() / it).toFloat().coerceIn(0f, 1f) }
  }

  data object Extracting : ModelState

  data class Ready(val sizeBytes: Long) : ModelState

  data class Failed(val reason: String) : ModelState
}

/** Snapshot of all downloadable voice model packs. */
data class VoiceModelsState(
  val kokoro: ModelState = ModelState.NotDownloaded,
  val tinyAsr: ModelState = ModelState.NotDownloaded,
) {
  operator fun get(pack: ModelPackId): ModelState = when (pack) {
    ModelPackId.KokoroEn -> kokoro
    ModelPackId.TinyAsrEn -> tinyAsr
  }

  fun with(pack: ModelPackId, state: ModelState): VoiceModelsState = when (pack) {
    ModelPackId.KokoroEn -> copy(kokoro = state)
    ModelPackId.TinyAsrEn -> copy(tinyAsr = state)
  }
}

/** Formats a byte count cleanly in MB for voice settings rows. */
fun formatModelSize(bytes: Long): String {
  val mb = bytes / (1024.0 * 1024.0)
  return if (mb >= 10.0) "${Math.round(mb)} MB" else String.format(java.util.Locale.UK, "%.1f MB", mb)
}
