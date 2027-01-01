package dev.agync.agenthub.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import dev.agync.agenthub.data.FileVoiceModelManager
import dev.agync.agenthub.model.VoiceOption
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * On-device text-to-speech powered by Kokoro-82M via sherpa-onnx. Model loading, synthesis, and
 * AudioTrack playback run sequentially on a single daemon thread; callbacks arrive on main.
 */
internal class KokoroSpeaker(
  private val modelDir: File,
  @Volatile private var voice: VoiceOption,
  @Volatile private var rate: Float,
) : Speaker {
  private val main = Handler(Looper.getMainLooper())
  private val executor = Executors.newSingleThreadExecutor { task ->
    Thread(task, "kokoro-tts").apply { isDaemon = true }
  }
  private val lock = Any()
  private val trackLock = Any()
  private val generation = AtomicInteger(0)

  @Volatile private var dead = false
  @Volatile private var forceShutdown = false
  private var activeTrack: AudioTrack? = null

  private var releasing = false
  private var shutdownScheduled = false
  private var tts: OfflineTts? = null

  /** Updates the voice and rate used for subsequent utterances without reloading the ONNX session. */
  fun configure(nextVoice: VoiceOption, nextRate: Float) {
    voice = nextVoice
    rate = nextRate
  }

  override fun speak(phrases: List<String>, flush: Boolean, onStart: (Int) -> Unit, onDone: () -> Unit) {
    if (phrases.isEmpty()) {
      main.post(onDone)
      return
    }
    val gen: Int
    synchronized(lock) {
      if (dead || releasing || executor.isShutdown) {
        main.post(onDone)
        return
      }
      if (flush) {
        gen = generation.incrementAndGet()
        interruptActiveTrack()
      } else {
        gen = generation.get()
      }
      executor.execute { runUtterance(phrases, gen, onStart, onDone) }
    }
  }

  override fun stop() {
    generation.incrementAndGet()
    interruptActiveTrack()
  }

  override fun release(now: Boolean) {
    synchronized(lock) {
      releasing = true
      if (now) {
        dead = true
        forceShutdown = true
        generation.incrementAndGet()
        interruptActiveTrack()
      }
      if (!shutdownScheduled && !executor.isShutdown) {
        shutdownScheduled = true
        executor.execute(::shutdownEngine)
        executor.shutdown()
      }
    }
  }

  private fun isCancelled(gen: Int): Boolean = dead || generation.get() != gen

  private fun interruptActiveTrack() {
    synchronized(trackLock) {
      val track = activeTrack ?: return
      runCatching {
        track.pause()
        track.flush()
        track.stop()
      }
    }
  }

  private fun runUtterance(phrases: List<String>, gen: Int, onStart: (Int) -> Unit, onDone: () -> Unit) {
    if (isCancelled(gen)) return
    val engine = ensureEngine()
    if (engine == null) {
      main.post { if (!forceShutdown && generation.get() == gen) onDone() }
      return
    }
    val currentVoice = voice
    val speed = rate.coerceIn(MIN_SPEED, MAX_SPEED)
    for (i in phrases.indices) {
      if (isCancelled(gen)) return
      val phrase = phrases[i]
      if (phrase.isBlank()) continue
      val samples: FloatArray
      val sampleRate: Int
      try {
        val audio = engine.generate(phrase, currentVoice.sid, speed)
        samples = audio.samples
        sampleRate = audio.sampleRate
      } catch (t: Throwable) {
        Log.w(TAG, "Kokoro synthesis failed", t)
        continue
      }
      if (isCancelled(gen)) return
      if (samples.isEmpty() || sampleRate <= 0) continue
      main.post { if (!forceShutdown && generation.get() == gen) onStart(i) }
      playSamples(samples, sampleRate, gen)
    }
    if (!isCancelled(gen)) {
      main.post { if (!forceShutdown && generation.get() == gen) onDone() }
    }
  }

  private fun ensureEngine(): OfflineTts? {
    tts?.let { return it }
    if (dead) return null
    return try {
      val lexicons = buildList {
        val us = File(modelDir, FileVoiceModelManager.KOKORO_LEXICON_US)
        if (us.isFile) add(us.absolutePath)
        val gb = File(modelDir, FileVoiceModelManager.KOKORO_LEXICON_GB)
        if (gb.isFile) add(gb.absolutePath)
      }.joinToString(",")
      val kokoro = OfflineTtsKokoroModelConfig(
        model = File(modelDir, FileVoiceModelManager.KOKORO_MODEL).absolutePath,
        voices = File(modelDir, FileVoiceModelManager.KOKORO_VOICES).absolutePath,
        tokens = File(modelDir, FileVoiceModelManager.KOKORO_TOKENS).absolutePath,
        dataDir = "",
        lexicon = lexicons,
      )
      val config = OfflineTtsConfig(
        model = OfflineTtsModelConfig(
          kokoro = kokoro,
          numThreads = 2,
          debug = false,
          provider = "cpu",
        ),
      )
      OfflineTts(assetManager = null, config = config).also { tts = it }
    } catch (t: Throwable) {
      Log.w(TAG, "Failed to load Kokoro model from $modelDir", t)
      dead = true
      null
    }
  }

  private fun playSamples(samples: FloatArray, sampleRate: Int, gen: Int) {
    val minBytes = AudioTrack.getMinBufferSize(
      sampleRate,
      AudioFormat.CHANNEL_OUT_MONO,
      AudioFormat.ENCODING_PCM_FLOAT,
    )
    if (minBytes <= 0) return
    val bufferBytes = maxOf(minBytes, WRITE_CHUNK_FLOATS * Float.SIZE_BYTES)
    val track = try {
      AudioTrack.Builder()
        .setAudioAttributes(
          AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build(),
        )
        .setAudioFormat(
          AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .build(),
        )
        .setBufferSizeInBytes(bufferBytes)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    } catch (t: Throwable) {
      Log.w(TAG, "Failed to create AudioTrack", t)
      return
    }

    if (track.state != AudioTrack.STATE_INITIALIZED) {
      track.release()
      return
    }

    synchronized(trackLock) {
      if (isCancelled(gen)) {
        track.release()
        return
      }
      activeTrack = track
      runCatching { track.play() }
    }
    try {
      var offset = 0
      while (offset < samples.size && !isCancelled(gen)) {
        val count = minOf(WRITE_CHUNK_FLOATS, samples.size - offset)
        val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
        if (written <= 0) break
        offset += written
      }
      if (!isCancelled(gen)) {
        // MODE_STREAM stop() returns immediately while buffered audio drains; wait for the head.
        runCatching { track.stop() }
        val durationMs = (samples.size.toLong() * 1_000L) / sampleRate
        val deadlineMs = System.nanoTime() / 1_000_000L + durationMs + DRAIN_GRACE_MS
        while (!isCancelled(gen)) {
          val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }.getOrDefault(samples.size.toLong())
          if (head >= offset.toLong()) break
          if (System.nanoTime() / 1_000_000L >= deadlineMs) break
          try {
            Thread.sleep(DRAIN_POLL_MS)
          } catch (_: InterruptedException) {
            break
          }
        }
      } else {
        interruptActiveTrack()
      }
    } catch (_: IllegalStateException) {
      // Track was stopped concurrently during flush or release.
    } finally {
      synchronized(trackLock) {
        if (activeTrack === track) activeTrack = null
        runCatching { track.release() }
      }
    }
  }

  private fun shutdownEngine() {
    dead = true
    synchronized(trackLock) {
      activeTrack?.let {
        runCatching { it.stop() }
        runCatching { it.release() }
        activeTrack = null
      }
    }
    tts?.let {
      runCatching { it.release() }
      tts = null
    }
    if (forceShutdown) {
      main.removeCallbacksAndMessages(null)
    }
  }

  companion object {
    private const val TAG = "KokoroSpeaker"
    private const val MIN_SPEED = 0.5f
    private const val MAX_SPEED = 2.0f
    private const val WRITE_CHUNK_FLOATS = 4096
    private const val DRAIN_POLL_MS = 15L
    private const val DRAIN_GRACE_MS = 500L
  }
}
