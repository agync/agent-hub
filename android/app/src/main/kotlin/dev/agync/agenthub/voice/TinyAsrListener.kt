package dev.agync.agenthub.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * On-device streaming speech recogniser powered by tinyasr and Silero VAD. All native calls run on
 * a single worker thread because tinyasr objects are not thread-safe. Callbacks arrive on main.
 */
internal class TinyAsrListener(
  private val asrModel: File,
  private val vadModel: File,
  private val lang: String = "en",
) : Listener {
  private val main = Handler(Looper.getMainLooper())
  private val executor = Executors.newSingleThreadExecutor { task ->
    Thread(task, "tinyasr-stt").apply { isDaemon = true }
  }
  private val lock = Any()
  private val recLock = Any()
  private val generation = AtomicInteger(0)

  @Volatile private var stopRequested = false
  @Volatile private var cancelRequested = false
  @Volatile private var released = false
  private var activeRecorder: AudioRecord? = null

  private var modelHandle = 0L

  override fun start(hearing: Hearing) {
    val gen: Int
    synchronized(lock) {
      if (released || executor.isShutdown) {
        main.post { hearing.notHeard(lost = true) }
        return
      }
      cancelCurrentLocked()
      stopRequested = false
      cancelRequested = false
      gen = generation.incrementAndGet()
      executor.execute { runSession(gen, hearing) }
    }
  }

  override fun stop() {
    stopRequested = true
    synchronized(recLock) {
      activeRecorder?.let { runCatching { it.stop() } }
    }
  }

  override fun cancel() {
    synchronized(lock) {
      cancelCurrentLocked()
    }
  }

  override fun release() {
    synchronized(lock) {
      if (released) return
      released = true
      cancelCurrentLocked()
      if (!executor.isShutdown) {
        executor.execute(::freeModel)
        executor.shutdown()
      }
    }
  }

  private fun cancelCurrentLocked() {
    cancelRequested = true
    stopRequested = true
    generation.incrementAndGet()
    synchronized(recLock) {
      activeRecorder?.let { runCatching { it.stop() } }
    }
  }

  private fun isActive(gen: Int): Boolean = !released && !cancelRequested && generation.get() == gen

  @SuppressLint("MissingPermission")
  private fun runSession(gen: Int, hearing: Hearing) {
    if (!isActive(gen)) return
    if (!TinyAsrJni.isAvailable) {
      postLost(gen, hearing)
      return
    }

    val models = ensureModel()
    if (models == 0L) {
      postLost(gen, hearing)
      return
    }
    if (!isActive(gen)) return

    val session = TinyAsrJni.sessionNew(models, lang)
    if (session == 0L) {
      postLost(gen, hearing)
      return
    }

    var recorder: AudioRecord? = null
    try {
      val rec = openRecorder()
      if (rec == null) {
        postLost(gen, hearing)
        return
      }
      recorder = rec
      synchronized(recLock) {
        if (!isActive(gen)) return
        activeRecorder = rec
      }

      rec.startRecording()
      val shortBuf = ShortArray(CHUNK_SAMPLES)
      val floatBuf = FloatArray(CHUNK_SAMPLES)
      val committed = mutableListOf<String>()
      var readError = false

      while (isActive(gen) && !stopRequested) {
        val read = rec.read(shortBuf, 0, shortBuf.size)
        if (read < 0) {
          readError = !stopRequested
          break
        }
        if (read == 0) continue

        var sumSquares = 0.0
        for (i in 0 until read) {
          val sample = shortBuf[i] / 32_768f
          floatBuf[i] = sample
          sumSquares += sample.toDouble() * sample
        }
        val rms = sqrt(sumSquares / read)
        val dbfs = if (rms < 1e-5) -90f else (20.0 * log10(rms)).toFloat()
        // WalkController maps SpeechRecognizer-style dB values using ((db + 2) / 12).
        val levelDb = (dbfs + DBFS_TO_METER_OFFSET).coerceIn(-2f, 10f)
        if (isActive(gen)) {
          main.post { if (isActive(gen)) hearing.level(levelDb) }
        }

        val raw = TinyAsrJni.sessionPush(session, floatBuf, read)
        val update = TinyAsrEvents.parse(raw)
        applyUpdate(committed, update)

        val display = buildTranscript(committed, update.partial)
        if (display.isNotEmpty() && isActive(gen)) {
          main.post { if (isActive(gen)) hearing.partial(display) }
        }
        if (update.endOfUtterance) break
      }

      if (!isActive(gen)) return
      if (readError) {
        postLost(gen, hearing)
        return
      }

      val finishRaw = TinyAsrJni.sessionFinish(session)
      val finishUpdate = TinyAsrEvents.parse(finishRaw)
      applyUpdate(committed, finishUpdate)
      val finalText = buildTranscript(committed, finishUpdate.partial)

      main.post {
        if (!isActive(gen)) return@post
        if (finalText.isBlank()) {
          hearing.notHeard(lost = false)
        } else {
          hearing.heard(listOf(finalText))
        }
      }
    } catch (_: Throwable) {
      postLost(gen, hearing)
    } finally {
      synchronized(recLock) {
        if (activeRecorder === recorder) activeRecorder = null
        recorder?.let {
          runCatching { it.stop() }
          runCatching { it.release() }
        }
      }
      TinyAsrJni.sessionFree(session)
    }
  }

  private fun ensureModel(): Long {
    if (modelHandle != 0L) return modelHandle
    modelHandle = TinyAsrJni.loadFile(asrModel.absolutePath, vadModel.absolutePath)
    return modelHandle
  }

  private fun freeModel() {
    if (modelHandle != 0L) {
      TinyAsrJni.free(modelHandle)
      modelHandle = 0L
    }
    main.removeCallbacksAndMessages(null)
  }

  @SuppressLint("MissingPermission")
  private fun openRecorder(): AudioRecord? {
    val minBytes = AudioRecord.getMinBufferSize(
      SAMPLE_RATE_HZ,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
    if (minBytes <= 0) return null
    val bufferBytes = maxOf(minBytes, CHUNK_SAMPLES * Short.SIZE_BYTES * 4)
    val rec = try {
      AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        SAMPLE_RATE_HZ,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferBytes,
      )
    } catch (_: Exception) {
      return null
    }
    if (rec.state != AudioRecord.STATE_INITIALIZED) {
      rec.release()
      return null
    }
    return rec
  }

  private fun applyUpdate(committed: MutableList<String>, update: TinyAsrUpdate) {
    if (update.replaced) {
      committed.clear()
      committed.addAll(update.committed)
    } else if (update.committed.isNotEmpty()) {
      committed.addAll(update.committed)
    }
  }

  private fun buildTranscript(committed: List<String>, partial: String): String {
    val base = TinyAsrEvents.joinTokens(committed)
    val tail = partial.trim()
    return when {
      base.isEmpty() -> tail
      tail.isEmpty() -> base
      else -> "$base $tail"
    }
  }

  private fun postLost(gen: Int, hearing: Hearing) {
    if (isActive(gen)) {
      main.post { if (isActive(gen)) hearing.notHeard(lost = true) }
    }
  }

  companion object {
    private const val SAMPLE_RATE_HZ = 16_000
    private const val CHUNK_SAMPLES = 1_600 // 100 ms at 16 kHz
    private const val DBFS_TO_METER_OFFSET = 50f
  }
}
