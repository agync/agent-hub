package dev.agync.agenthub.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.agync.agenthub.data.DevicePrefs
import dev.agync.agenthub.data.VoiceModelManager
import dev.agync.agenthub.model.AudioReport
import dev.agync.agenthub.model.AudioSample
import dev.agync.agenthub.model.KokoroVoices
import dev.agync.agenthub.model.MicKind
import dev.agync.agenthub.model.SttEngine
import dev.agync.agenthub.model.TtsEngine
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Walk mode on downloaded local models (Kokoro TTS and TinyASR STT) when available, falling back to
 * Android's offline TextToSpeech and API 31+ on-device SpeechRecognizer. Nothing here opens a
 * network connection or falls back to a cloud recogniser; a phone without an on-device one gets buttons.
 */
class AndroidVoiceKit(
  context: Context,
  private val prefs: () -> DevicePrefs = { DevicePrefs() },
  private val models: VoiceModelManager? = null,
) : VoiceKit {
  private val app = context.applicationContext
  private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val previewLock = Any()
  private var previewKokoro: KokoroSpeaker? = null
  private var previewModelDir: File? = null
  private var previewSystem: Speaker? = null

  override fun micAllowed(): Boolean = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  private fun tinyAsrReady(): Boolean =
    TinyAsrJni.isAvailable && prefs().sttEngine == SttEngine.TinyAsr.key && models?.tinyAsrFiles() != null

  private fun onDevice(): Boolean =
    tinyAsrReady() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(app))

  private fun mic(): MicKind {
    val inputs = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.type }
    return when {
      AudioDeviceInfo.TYPE_WIRED_HEADSET in inputs || AudioDeviceInfo.TYPE_USB_HEADSET in inputs -> MicKind.Wired
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && AudioDeviceInfo.TYPE_BLE_HEADSET in inputs -> MicKind.Bluetooth
      else -> MicKind.Phone
    }
  }

  private fun headphones(): Boolean {
    val outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
    val kinds = mutableSetOf(
      AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
      AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) kinds += AudioDeviceInfo.TYPE_HEARING_AID
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) kinds += AudioDeviceInfo.TYPE_BLE_HEADSET
    return outs.any { it in kinds }
  }

  override suspend fun check(micAllowed: Boolean): AudioReport {
    val sample = if (micAllowed && micAllowed()) withContext(Dispatchers.IO) { sample() } else null
    return AudioReport(mic(), headphones(), sample, onDevice(), micAllowed = sample != null)
  }

  /** Two seconds of the room, in 100 ms windows: the median window is the room, and a run of full-scale samples is clipping. */
  @SuppressLint("MissingPermission")
  private fun sample(): AudioSample? {
    val rate = 16_000
    val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (min <= 0) return null
    val rec =
      try {
        AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5))
      } catch (_: Exception) {
        return null
      }
    try {
      if (rec.state != AudioRecord.STATE_INITIALIZED) return null
      return measure(rec, rate)
    } catch (_: Exception) {
      return null
    } finally {
      try { rec.stop() } catch (_: IllegalStateException) {}
      rec.release()
    }
  }

  /** A muted mic (the system privacy switch) gives only zeros: that is no sample, not a quiet room. */
  @SuppressLint("MissingPermission")
  private fun measure(rec: AudioRecord, rate: Int): AudioSample? {
    rec.startRecording()
    val window = ShortArray(rate / 10)
    val levels = ArrayList<Double>()
    var loud = 0
    var total = 0
    var silent = true
    repeat(20) {
      var got = 0
      while (got < window.size) {
        val n = rec.read(window, got, window.size - got)
        if (n <= 0) return null
        got += n
      }
      var sum = 0.0
      for (s in window) {
        if (s.toInt() != 0) silent = false
        sum += s.toDouble() * s
        if (abs(s.toInt()) >= 32_000) loud++
      }
      total += window.size
      val rms = sqrt(sum / window.size)
      levels += if (rms < 1.0) -90.0 else 20 * log10(rms / 32_768.0)
    }
    if (silent) return null
    levels.sort()
    return AudioSample(levels[levels.size / 2], loud > total / 1000)
  }

  override fun speaker(rate: Float): Speaker = speaker(rate, voiceId = null)

  override fun speaker(rate: Float, voiceId: String?): Speaker {
    val p = prefs()
    val kokoroDir = if (p.ttsEngine == TtsEngine.Kokoro.key) models?.kokoroDir() else null
    return if (kokoroDir != null) {
      KokoroSpeaker(kokoroDir, KokoroVoices.byId(voiceId ?: p.ttsVoiceId), rate)
    } else {
      AndroidSpeaker(app, rate)
    }
  }

  override fun preview(text: String, rate: Float, voiceId: String?) {
    synchronized(previewLock) {
      val kokoroDir = if (voiceId != null) models?.kokoroDir() else null
      if (kokoroDir != null && voiceId != null) {
        previewSystem?.let {
          it.stop()
          it.release(now = true)
          previewSystem = null
        }
        val voice = KokoroVoices.byId(voiceId)
        val existing = previewKokoro
        val speaker =
          if (existing != null && previewModelDir == kokoroDir) {
            existing.also { it.configure(voice, rate) }
          } else {
            existing?.let {
              it.stop()
              it.release(now = true)
            }
            KokoroSpeaker(kokoroDir, voice, rate).also {
              previewKokoro = it
              previewModelDir = kokoroDir
            }
          }
        speaker.speak(listOf(text), flush = true, onStart = {}, onDone = {})
      } else {
        previewKokoro?.let {
          it.stop()
          it.release(now = true)
          previewKokoro = null
          previewModelDir = null
        }
        previewSystem?.let {
          it.stop()
          it.release(now = true)
        }
        val s = AndroidSpeaker(app, rate)
        previewSystem = s
        s.speak(
          phrases = listOf(text),
          flush = true,
          onStart = {},
          onDone = {
            synchronized(previewLock) {
              if (previewSystem === s) previewSystem = null
            }
            s.release(now = false)
          },
        )
      }
    }
  }

  override fun listener(): Listener? {
    if (!micAllowed()) return null
    val tinyFiles = if (TinyAsrJni.isAvailable && prefs().sttEngine == SttEngine.TinyAsr.key) models?.tinyAsrFiles() else null
    return when {
      tinyFiles != null -> TinyAsrListener(tinyFiles.first, tinyFiles.second)
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(app) -> AndroidListener(app)
      else -> null
    }
  }

  override fun info(): VoiceInfo {
    val p = prefs()
    val tinyReady = TinyAsrJni.isAvailable && p.sttEngine == SttEngine.TinyAsr.key && models?.tinyAsrFiles() != null
    val systemStt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
    val kokoroReady = p.ttsEngine == TtsEngine.Kokoro.key && models?.kokoroDir() != null
    val speechPack = when {
      tinyReady -> "TinyASR English, on this phone"
      systemStt -> "English, on this phone"
      else -> "Not on this phone"
    }
    val voice = if (kokoroReady) {
      val v = KokoroVoices.byId(p.ttsVoiceId)
      "Kokoro, ${v.name} (${v.accent})"
    } else {
      "The phone's own voice, offline"
    }
    val ttsActive = if (kokoroReady) TtsEngine.Kokoro.key else TtsEngine.System.key
    val sttActive = if (tinyReady) SttEngine.TinyAsr.key else SttEngine.System.key
    return VoiceInfo(speechPack, voice, ttsEngineActive = ttsActive, sttEngineActive = sttActive)
  }
}

/** TextToSpeech with an offline English voice. Requests made before it is ready wait for it. */
private class AndroidSpeaker(context: Context, private val rate: Float) : Speaker {
  private val main = Handler(Looper.getMainLooper())
  private var ready = false
  private var dead = false
  private var releasing = false
  private val waiting = ArrayDeque<() -> Unit>()
  private val calls = HashMap<String, Pair<(Int) -> Unit, () -> Unit>>()
  private var serial = 0
  private var pending = 0
  private val tts: TextToSpeech =
    TextToSpeech(context) { status ->
      main.post {
        if (status != TextToSpeech.SUCCESS) { dead = true; waiting.clear(); return@post }
        ready = true
        pick()
        while (waiting.isNotEmpty()) waiting.removeFirst().invoke()
      }
    }

  init {
    tts.setOnUtteranceProgressListener(
      object : UtteranceProgressListener() {
        override fun onStart(id: String) { main.post { part(id)?.let { (call, i) -> calls[call]?.first?.invoke(i) } } }

        override fun onDone(id: String) { main.post { finished(id) } }

        @Deprecated("Deprecated in Java")
        override fun onError(id: String) { main.post { finished(id) } }

        override fun onError(id: String, errorCode: Int) { main.post { finished(id) } }

        override fun onStop(id: String, interrupted: Boolean) { main.post { finished(id, stopped = true) } }
      },
    )
  }

  /** An offline English voice, so nothing is sent off the phone to be spoken. */
  private fun pick() {
    tts.setSpeechRate(rate)
    val voices = runCatching { tts.voices }.getOrNull().orEmpty()
    val offline =
      voices.filter { !it.isNetworkConnectionRequired && it.locale.language == "en" && "notInstalled" !in it.features.orEmpty() }
        .maxByOrNull { (if (it.locale == Locale.getDefault()) 1000 else 0) + it.quality }
    if (offline != null) tts.voice = offline
    // With no offline voice the ask would be sent off the phone to be spoken, so it is not spoken: captions still show.
    if (runCatching { tts.voice?.isNetworkConnectionRequired != false }.getOrDefault(true)) dead = true
  }

  private fun part(id: String): Pair<String, Int>? = id.split(':').takeIf { it.size == 3 }?.let { "${it[0]}:${it[1]}" to it[2].toInt() }

  private fun finished(id: String, stopped: Boolean = false) {
    val (call, i) = part(id) ?: return
    val last = lastIndex[call] ?: return
    if (i != last && !stopped) return
    val entry = calls.remove(call)
    lastIndex.remove(call)
    pending = (pending - 1).coerceAtLeast(0)
    if (!stopped) entry?.second?.invoke()
    if (releasing && pending == 0) shutdown()
  }

  private val lastIndex = HashMap<String, Int>()

  override fun speak(phrases: List<String>, flush: Boolean, onStart: (Int) -> Unit, onDone: () -> Unit) {
    if (dead || phrases.isEmpty()) {
      main.post(onDone)
      return
    }
    val go = go@{
      if (dead) {
        onDone()
        return@go
      }
      val call = "u:${serial++}"
      if (flush) { calls.clear(); lastIndex.clear(); pending = 0 }
      calls[call] = onStart to onDone
      lastIndex[call] = phrases.lastIndex
      pending++
      phrases.forEachIndexed { i, p ->
        tts.speak(p, if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), "$call:$i")
      }
    }
    if (ready) go() else waiting.addLast(go)
  }

  override fun stop() {
    waiting.clear()
    calls.clear()
    lastIndex.clear()
    pending = 0
    if (ready) tts.stop()
  }

  override fun release(now: Boolean) {
    waiting.clear()
    if (now || !ready || pending <= 0) shutdown() else {
      releasing = true
      // Whatever is still being said gets a few seconds, then the engine goes regardless.
      main.postDelayed(::shutdown, 8_000)
    }
  }

  private fun shutdown() {
    if (dead) return
    dead = true
    main.removeCallbacksAndMessages(null)
    tts.stop()
    tts.shutdown()
  }
}

/** The on-device recogniser, made only when the phone has one. It listens between [start] and its result, never longer. */
@RequiresApi(Build.VERSION_CODES.S)
private class AndroidListener(context: Context) : Listener {
  private val recogniser: SpeechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
  private var hearing: Hearing? = null

  init {
    recogniser.setRecognitionListener(
      object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) { hearing?.level(rmsdB) }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
          val h = hearing ?: return
          hearing = null
          val lost =
            error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && error != SpeechRecognizer.ERROR_CLIENT
          h.notHeard(lost)
        }

        override fun onResults(results: Bundle?) {
          val h = hearing ?: return
          hearing = null
          val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
          if (all.isEmpty()) h.notHeard(false) else h.heard(all)
        }

        override fun onPartialResults(partialResults: Bundle?) {
          partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { hearing?.partial(it) }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
      },
    )
  }

  override fun start(hearing: Hearing) {
    this.hearing = hearing
    val intent =
      Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (Locale.getDefault().language == "en") Locale.getDefault().toLanguageTag() else "en-US")
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    recogniser.startListening(intent)
  }

  override fun stop() = recogniser.stopListening()

  override fun cancel() {
    hearing = null
    recogniser.cancel()
  }

  override fun release() {
    hearing = null
    recogniser.cancel()
    recogniser.destroy()
  }
}
