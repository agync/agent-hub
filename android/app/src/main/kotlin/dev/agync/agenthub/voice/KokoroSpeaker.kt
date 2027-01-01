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
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal data class SynthesizedAudio(val samples: FloatArray, val sampleRate: Int) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is SynthesizedAudio) return false
    return sampleRate == other.sampleRate && samples.contentEquals(other.samples)
  }

  override fun hashCode(): Int = 31 * samples.contentHashCode() + sampleRate
}

internal data class CacheKey(val phrase: String, val sid: Int, val speed: Float)

/**
 * Single-writer synthesis queue with urgent/prefetch prioritization and a bounded LRU PCM cache.
 * All [prepareEngine], [synthesize], and [onShutdown] calls execute on one daemon thread so native
 * TTS state is never accessed concurrently across threads.
 */
internal class SynthesisPipeline(
  private val synthesize: (phrase: String, sid: Int, speed: Float) -> SynthesizedAudio?,
  private val maxCachedPhrases: Int = KokoroSpeaker.MAX_CACHED_PHRASES,
  private val prepareEngine: () -> Boolean = { true },
  private val onShutdown: () -> Unit = {},
) {
  private sealed interface WorkerTask {
    data object WarmUp : WorkerTask

    data class Synthesize(val key: CacheKey) : WorkerTask
  }

  private val lock = ReentrantLock()
  private val condition = lock.newCondition()

  private val urgentQueue = ArrayDeque<CacheKey>()
  private val urgentSet = HashSet<CacheKey>()
  private val prefetchQueue = ArrayDeque<CacheKey>()
  private val prefetchSet = HashSet<CacheKey>()
  private val inFlight = HashMap<CacheKey, CompletableFuture<SynthesizedAudio?>>()
  private val cache = java.util.LinkedHashMap<CacheKey, SynthesizedAudio>(16, 0.75f, true)

  private var worker: Thread? = null
  private var activeKey: CacheKey? = null
  private var warmUpRequested = false
  private var enginePrepared = false
  private var engineFailed = false
  private var shuttingDown = false
  private var dropPending = false
  private var shutdownRan = false

  fun warmUp() {
    lock.withLock {
      if (shuttingDown || enginePrepared || engineFailed || warmUpRequested) return
      warmUpRequested = true
      ensureStartedLocked()
      condition.signalAll()
    }
  }

  fun prefetch(phrases: List<String>, sid: Int, speed: Float) {
    for (phrase in phrases) {
      if (phrase.isBlank()) continue
      request(CacheKey(phrase, sid, speed), urgent = false)
    }
  }

  fun request(key: CacheKey, urgent: Boolean): CompletableFuture<SynthesizedAudio?> {
    lock.withLock {
      if (shuttingDown) return cancelledFuture()
      cache[key]?.let { return CompletableFuture.completedFuture(it) }
      val existing = inFlight[key]
      if (existing != null) {
        if (urgent && key != activeKey && key !in urgentSet) {
          if (prefetchSet.remove(key)) {
            prefetchQueue.remove(key)
          }
          urgentQueue.addLast(key)
          urgentSet.add(key)
          condition.signalAll()
        }
        return existing
      }
      val future = CompletableFuture<SynthesizedAudio?>()
      inFlight[key] = future
      if (urgent) {
        urgentQueue.addLast(key)
        urgentSet.add(key)
      } else {
        prefetchQueue.addLast(key)
        prefetchSet.add(key)
      }
      ensureStartedLocked()
      condition.signalAll()
      return future
    }
  }

  /** Drops unstarted urgent requests without touching the currently running synthesis call. */
  fun clearPendingUrgent() {
    val toCancel = ArrayList<CompletableFuture<SynthesizedAudio?>>()
    lock.withLock {
      for (key in urgentQueue) {
        if (key != activeKey) {
          inFlight.remove(key)?.let { toCancel += it }
        }
      }
      urgentQueue.clear()
      urgentSet.clear()
    }
    for (future in toCancel) {
      future.cancel(false)
    }
  }

  fun shutdown(now: Boolean) {
    val toCancel = ArrayList<CompletableFuture<SynthesizedAudio?>>()
    val runCleanupNow: Boolean
    lock.withLock {
      shuttingDown = true
      warmUpRequested = false
      if (now) {
        dropPending = true
        urgentQueue.clear()
        urgentSet.clear()
        prefetchQueue.clear()
        prefetchSet.clear()
        cache.clear()
        toCancel.addAll(inFlight.values)
        inFlight.clear()
      } else {
        for (key in prefetchQueue) {
          if (key != activeKey && key !in urgentSet) {
            inFlight.remove(key)?.let { toCancel += it }
          }
        }
        prefetchQueue.clear()
        prefetchSet.clear()
      }
      runCleanupNow = worker == null && !shutdownRan
      if (runCleanupNow) shutdownRan = true
      condition.signalAll()
    }
    for (future in toCancel) {
      future.cancel(false)
    }
    if (runCleanupNow) {
      runCatching { onShutdown() }
    }
  }

  internal fun awaitTermination(timeoutMs: Long): Boolean {
    val thread = lock.withLock { worker } ?: return true
    thread.join(timeoutMs)
    return !thread.isAlive
  }

  private fun ensureStartedLocked() {
    if (worker != null || shuttingDown) return
    worker = Thread(::workerLoop, "kokoro-synth").apply {
      isDaemon = true
      start()
    }
  }

  private fun cancelledFuture(): CompletableFuture<SynthesizedAudio?> =
    CompletableFuture<SynthesizedAudio?>().apply { cancel(false) }

  private fun nextTask(): WorkerTask? {
    lock.lock()
    try {
      while (true) {
        if (shuttingDown && (dropPending || urgentQueue.isEmpty())) {
          return null
        }
        val nextUrgent = urgentQueue.pollFirst()
        if (nextUrgent != null) {
          urgentSet.remove(nextUrgent)
          activeKey = nextUrgent
          return WorkerTask.Synthesize(nextUrgent)
        }
        if (warmUpRequested && !enginePrepared && !engineFailed) {
          warmUpRequested = false
          return WorkerTask.WarmUp
        }
        if (!shuttingDown) {
          val nextPrefetch = prefetchQueue.pollFirst()
          if (nextPrefetch != null) {
            prefetchSet.remove(nextPrefetch)
            activeKey = nextPrefetch
            return WorkerTask.Synthesize(nextPrefetch)
          }
        }
        try {
          condition.await()
        } catch (_: InterruptedException) {
          // Re-check shutdown and queue state.
        }
      }
    } finally {
      lock.unlock()
    }
  }

  private fun workerLoop() {
    try {
      while (true) {
        val task = nextTask() ?: return
        when (task) {
          WorkerTask.WarmUp -> ensureEngineReady()
          is WorkerTask.Synthesize -> processKey(task.key)
        }
      }
    } finally {
      cleanupAndShutdown()
    }
  }

  private fun ensureEngineReady(): Boolean {
    lock.withLock {
      if (enginePrepared) return true
      if (engineFailed || (shuttingDown && dropPending)) return false
    }
    val ok = try {
      prepareEngine()
    } catch (_: Throwable) {
      false
    }
    lock.withLock {
      if (ok) enginePrepared = true else engineFailed = true
    }
    return ok
  }

  private fun processKey(key: CacheKey) {
    val cached = lock.withLock {
      if (shuttingDown && dropPending) {
        if (activeKey == key) activeKey = null
        return
      }
      cache[key]
    }
    if (cached != null) {
      completeKey(key, cached)
      return
    }
    if (!ensureEngineReady()) {
      completeKey(key, null)
      return
    }
    if (lock.withLock { shuttingDown && dropPending }) {
      completeKey(key, null)
      return
    }
    val audio = try {
      synthesize(key.phrase, key.sid, key.speed)
    } catch (_: Throwable) {
      null
    }
    completeKey(key, audio)
  }

  private fun completeKey(key: CacheKey, audio: SynthesizedAudio?) {
    val future = lock.withLock {
      if (activeKey == key) activeKey = null
      val f = inFlight.remove(key)
      if (audio != null && !(shuttingDown && dropPending) && maxCachedPhrases > 0) {
        cache[key] = audio
        evictLocked()
      }
      f
    }
    future?.complete(audio)
  }

  private fun evictLocked() {
    val it = cache.entries.iterator()
    while (cache.size > maxCachedPhrases && it.hasNext()) {
      it.next()
      it.remove()
    }
  }

  private fun cleanupAndShutdown() {
    val toCancel = ArrayList<CompletableFuture<SynthesizedAudio?>>()
    val runShutdown: Boolean
    lock.withLock {
      urgentQueue.clear()
      urgentSet.clear()
      prefetchQueue.clear()
      prefetchSet.clear()
      cache.clear()
      toCancel.addAll(inFlight.values)
      inFlight.clear()
      activeKey = null
      runShutdown = !shutdownRan
      if (runShutdown) shutdownRan = true
    }
    for (future in toCancel) {
      future.cancel(false)
    }
    if (runShutdown) {
      runCatching { onShutdown() }
    }
  }
}

/**
 * On-device text-to-speech powered by Kokoro-82M via sherpa-onnx. Model loading, synthesis, and
 * release run on a dedicated synth thread; AudioTrack playback runs on a second daemon thread so
 * upcoming phrases synthesize while the current phrase plays. Callbacks arrive on main.
 */
internal class KokoroSpeaker(
  private val modelDir: File,
  @Volatile private var voice: VoiceOption,
  @Volatile private var rate: Float,
) : Speaker {
  private data class PlayPhrase(
    val index: Int,
    val future: CompletableFuture<SynthesizedAudio?>,
  )

  private data class PlayUtterance(
    val gen: Int,
    val phrases: List<PlayPhrase>,
    val onStart: (Int) -> Unit,
    val onDone: () -> Unit,
  )

  private val main = Handler(Looper.getMainLooper())
  private val lock = ReentrantLock()
  private val playCondition = lock.newCondition()
  private val trackLock = Any()
  private val generation = AtomicInteger(0)
  private val playQueue = ArrayDeque<PlayUtterance>()

  @Volatile private var dead = false
  @Volatile private var forceShutdown = false
  private var activeTrack: AudioTrack? = null
  private var playThread: Thread? = null
  private var releasing = false
  private var tts: OfflineTts? = null

  private val pipeline = SynthesisPipeline(
    synthesize = ::synthesizePhrase,
    maxCachedPhrases = MAX_CACHED_PHRASES,
    prepareEngine = ::ensureEngine,
    onShutdown = ::shutdownEngine,
  )

  /** Updates the voice and rate used for subsequent utterances without reloading the ONNX session. */
  fun configure(nextVoice: VoiceOption, nextRate: Float) {
    voice = nextVoice
    rate = nextRate
  }

  override fun warmUp() {
    lock.withLock {
      if (dead || releasing) return
      pipeline.warmUp()
    }
  }

  override fun prepare(phrases: List<String>) {
    if (phrases.isEmpty()) return
    lock.withLock {
      if (dead || releasing) return
      pipeline.prefetch(phrases, voice.sid, rate.coerceIn(MIN_SPEED, MAX_SPEED))
    }
  }

  override fun speak(phrases: List<String>, flush: Boolean, onStart: (Int) -> Unit, onDone: () -> Unit) {
    if (phrases.isEmpty()) {
      main.post(onDone)
      return
    }
    lock.withLock {
      if (dead || releasing) {
        main.post(onDone)
        return
      }
      val gen = if (flush) {
        generation.incrementAndGet().also {
          interruptActiveTrack()
          playQueue.clear()
          pipeline.clearPendingUrgent()
          interruptPlayThreadLocked()
        }
      } else {
        generation.get()
      }
      val sid = voice.sid
      val speed = rate.coerceIn(MIN_SPEED, MAX_SPEED)
      val playPhrases = ArrayList<PlayPhrase>(phrases.size)
      for (i in phrases.indices) {
        val phrase = phrases[i]
        if (phrase.isBlank()) continue
        val future = pipeline.request(CacheKey(phrase, sid, speed), urgent = true)
        playPhrases += PlayPhrase(i, future)
      }
      if (playPhrases.isEmpty()) {
        main.post { if (!forceShutdown && generation.get() == gen) onDone() }
        return
      }
      playQueue.addLast(PlayUtterance(gen, playPhrases, onStart, onDone))
      ensurePlayThreadLocked()
      playCondition.signalAll()
    }
  }

  override fun stop() {
    lock.withLock {
      generation.incrementAndGet()
      interruptActiveTrack()
      playQueue.clear()
      pipeline.clearPendingUrgent()
      interruptPlayThreadLocked()
      playCondition.signalAll()
    }
  }

  override fun release(now: Boolean) {
    val shutdownPipelineNow: Boolean
    val forceCleanupMain: Boolean
    lock.withLock {
      releasing = true
      if (now) {
        dead = true
        forceShutdown = true
        generation.incrementAndGet()
        interruptActiveTrack()
        playQueue.clear()
        shutdownPipelineNow = true
      } else {
        shutdownPipelineNow = playThread == null
      }
      forceCleanupMain = now && playThread == null
      playCondition.signalAll()
    }
    if (shutdownPipelineNow) {
      pipeline.shutdown(now = now)
    }
    if (forceCleanupMain) {
      main.removeCallbacksAndMessages(null)
    }
  }

  private fun ensurePlayThreadLocked() {
    if (playThread != null || dead) return
    playThread = Thread(::playLoop, "kokoro-play").apply {
      isDaemon = true
      start()
    }
  }

  private fun interruptPlayThreadLocked() {
    playThread?.takeIf { it !== Thread.currentThread() }?.interrupt()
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

  private fun nextUtterance(): PlayUtterance? {
    lock.lock()
    try {
      while (true) {
        if (dead) return null
        val next = playQueue.pollFirst()
        if (next != null) {
          if (next.gen != generation.get()) continue
          // Clear any stale interrupt left by a stop or flush for an earlier generation.
          Thread.interrupted()
          return next
        }
        if (releasing) return null
        try {
          playCondition.await()
        } catch (_: InterruptedException) {
          // Re-check loop condition.
        }
      }
    } finally {
      lock.unlock()
    }
  }

  private fun playLoop() {
    try {
      while (true) {
        val utterance = nextUtterance() ?: return
        runUtterance(utterance)
      }
    } finally {
      val force = lock.withLock {
        playQueue.clear()
        forceShutdown
      }
      pipeline.shutdown(now = force)
      if (force) {
        main.removeCallbacksAndMessages(null)
      }
    }
  }

  private fun runUtterance(utterance: PlayUtterance) {
    val gen = utterance.gen
    if (isCancelled(gen)) return
    for (phrase in utterance.phrases) {
      if (isCancelled(gen)) return
      val audio = try {
        phrase.future.get()
      } catch (_: CancellationException) {
        return
      } catch (_: InterruptedException) {
        return
      } catch (t: Throwable) {
        Log.w(TAG, "Kokoro synthesis failed", t)
        null
      }
      if (isCancelled(gen)) return
      if (audio == null || audio.samples.isEmpty() || audio.sampleRate <= 0) continue
      main.post { if (!forceShutdown && generation.get() == gen) utterance.onStart(phrase.index) }
      playSamples(audio.samples, audio.sampleRate, gen)
    }
    if (!isCancelled(gen)) {
      main.post { if (!forceShutdown && generation.get() == gen) utterance.onDone() }
    }
  }

  private fun ensureEngine(): Boolean {
    tts?.let { return true }
    if (dead) return false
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
      tts = OfflineTts(assetManager = null, config = config)
      true
    } catch (t: Throwable) {
      Log.w(TAG, "Failed to load Kokoro model from $modelDir", t)
      false
    }
  }

  private fun synthesizePhrase(phrase: String, sid: Int, speed: Float): SynthesizedAudio? {
    val engine = tts ?: return null
    return try {
      val audio = engine.generate(phrase, sid, speed)
      if (audio.samples.isEmpty() || audio.sampleRate <= 0) null
      else SynthesizedAudio(audio.samples, audio.sampleRate)
    } catch (t: Throwable) {
      Log.w(TAG, "Kokoro synthesis failed", t)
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
    tts?.let {
      runCatching { it.release() }
      tts = null
    }
  }

  companion object {
    private const val TAG = "KokoroSpeaker"
    private const val MIN_SPEED = 0.5f
    private const val MAX_SPEED = 2.0f
    internal const val MAX_CACHED_PHRASES = 24
    private const val WRITE_CHUNK_FLOATS = 4096
    private const val DRAIN_POLL_MS = 15L
    private const val DRAIN_GRACE_MS = 500L
  }
}
