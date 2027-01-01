package dev.agync.agenthub.data

import dev.agync.agenthub.model.ModelPackId
import dev.agync.agenthub.model.ModelState
import dev.agync.agenthub.model.VoiceModelsState
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** Download URLs for the on-device speech packs. Injectable for tests. */
data class ModelUrls(
  val kokoroTarBz2: String,
  val tinyAsrGz: String,
  val sileroVadGz: String,
) {
  companion object {
    val DEFAULT = ModelUrls(
      kokoroTarBz2 = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2",
      tinyAsrGz = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-ru-uk.tzf.gz",
      sileroVadGz = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz",
    )
  }
}

/** Manages optional on-device speech model packs stored privately inside the app's files directory. */
interface VoiceModelManager {
  val state: StateFlow<VoiceModelsState>

  fun download(pack: ModelPackId)

  fun cancel(pack: ModelPackId)

  fun delete(pack: ModelPackId)

  /** Returns the Kokoro model directory when all required files are unpacked and verified. */
  fun kokoroDir(): File?

  /** Returns (asrModel, sileroVad) when both TinyASR files are unpacked and verified. */
  fun tinyAsrFiles(): Pair<File, File>?
}

/**
 * Downloads and unpacks voice model packs using a staging directory under [rootDir]/tmp and atomic rename into
 * [rootDir]/<pack.dirName>. Nothing is downloaded unless the user calls [download].
 */
class FileVoiceModelManager(
  private val rootDir: File,
  private val client: OkHttpClient,
  private val scope: CoroutineScope,
  private val urls: ModelUrls = ModelUrls.DEFAULT,
) : VoiceModelManager {
  private val tmpRoot = File(rootDir, "tmp")
  private val lock = Any()
  private val packLocks = ModelPackId.entries.associateWith { Any() }
  private val generations = HashMap<ModelPackId, Long>()
  private val jobs = HashMap<ModelPackId, Job>()
  private val calls = HashMap<ModelPackId, Call>()

  private val _state: MutableStateFlow<VoiceModelsState>
  override val state: StateFlow<VoiceModelsState> get() = _state

  init {
    rootDir.mkdirs()
    recoverOrphanedDirectories()
    _state = MutableStateFlow(scanDisk())
  }

  private fun packDir(pack: ModelPackId): File = File(rootDir, pack.dirName)

  private fun backupDir(pack: ModelPackId): File = File(rootDir, "${pack.dirName}.old")

  private fun packLock(pack: ModelPackId): Any = packLocks.getValue(pack)

  /** Restores an interrupted swap if `<pack>.old` survived without `<pack>`, then removes leftover staging dirs. */
  private fun recoverOrphanedDirectories() {
    tmpRoot.deleteRecursively()
    for (pack in ModelPackId.entries) {
      val finalDir = packDir(pack)
      val backup = backupDir(pack)
      if (backup.exists()) {
        if (!finalDir.exists() && isValidPack(pack, backup)) {
          backup.renameTo(finalDir)
        } else {
          backup.deleteRecursively()
        }
      }
    }
  }

  private fun scanDisk(): VoiceModelsState = VoiceModelsState(
    kokoro = stateOnDisk(ModelPackId.KokoroEn),
    tinyAsr = stateOnDisk(ModelPackId.TinyAsrEn),
  )

  private fun stateOnDisk(pack: ModelPackId): ModelState {
    val dir = packDir(pack)
    return if (isValidPack(pack, dir)) ModelState.Ready(dirSize(dir)) else ModelState.NotDownloaded
  }

  private fun isValidPack(pack: ModelPackId, dir: File): Boolean = when (pack) {
    ModelPackId.KokoroEn -> isKokoroValid(dir)
    ModelPackId.TinyAsrEn -> isTinyAsrValid(dir)
  }

  private fun nonEmptyFile(dir: File, name: String): Boolean {
    val f = File(dir, name)
    return f.isFile && f.length() > 0L
  }

  private fun isKokoroValid(dir: File): Boolean =
    nonEmptyFile(dir, READY_FILE) && isKokoroFilesPresent(dir)

  private fun isKokoroFilesPresent(dir: File): Boolean =
    nonEmptyFile(dir, KOKORO_MODEL) &&
      nonEmptyFile(dir, KOKORO_VOICES) &&
      nonEmptyFile(dir, KOKORO_TOKENS) &&
      nonEmptyFile(dir, KOKORO_LEXICON_US)

  private fun isTinyAsrValid(dir: File): Boolean =
    nonEmptyFile(dir, READY_FILE) &&
      nonEmptyFile(dir, TINYASR_MODEL) &&
      nonEmptyFile(dir, SILERO_VAD)

  private fun dirSize(dir: File): Long =
    if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

  override fun kokoroDir(): File? = packDir(ModelPackId.KokoroEn).takeIf(::isKokoroValid)

  override fun tinyAsrFiles(): Pair<File, File>? {
    val dir = packDir(ModelPackId.TinyAsrEn)
    return if (isTinyAsrValid(dir)) File(dir, TINYASR_MODEL) to File(dir, SILERO_VAD) else null
  }

  private fun isCurrent(pack: ModelPackId, gen: Long): Boolean =
    synchronized(lock) { generations[pack] == gen }

  private fun updateIfCurrent(pack: ModelPackId, gen: Long, state: ModelState) {
    synchronized(lock) {
      if (generations[pack] == gen) {
        _state.update { it.with(pack, state) }
      }
    }
  }

  override fun download(pack: ModelPackId) {
    synchronized(lock) {
      if (jobs[pack]?.isActive == true) return
      val gen = (generations[pack] ?: 0L) + 1L
      generations[pack] = gen
      _state.update { it.with(pack, ModelState.Downloading(0L, null)) }
      jobs[pack] = scope.launch(Dispatchers.IO) {
        val stage = File(tmpRoot, "${pack.dirName}-$gen")
        try {
          if (!stage.mkdirs() && !stage.isDirectory) {
            throw IOException("Could not create staging directory")
          }
          when (pack) {
            ModelPackId.KokoroEn -> installKokoro(pack, gen, stage)
            ModelPackId.TinyAsrEn -> installTinyAsr(pack, gen, stage)
          }
          val finalDir = packDir(pack)
          val ctx = currentCoroutineContext()
          synchronized(packLock(pack)) {
            ctx.ensureActive()
            synchronized(lock) {
              if (generations[pack] != gen) {
                stage.deleteRecursively()
                return@launch
              }
            }
            swapDirectory(stage, finalDir, backupDir(pack))
            updateIfCurrent(pack, gen, ModelState.Ready(dirSize(finalDir)))
          }
        } catch (ce: CancellationException) {
          stage.deleteRecursively()
          updateIfCurrent(pack, gen, stateOnDisk(pack))
          throw ce
        } catch (e: Exception) {
          stage.deleteRecursively()
          val msg = e.message?.takeIf { it.isNotBlank() } ?: "Download failed"
          updateIfCurrent(pack, gen, ModelState.Failed(msg))
        } finally {
          synchronized(lock) {
            if (generations[pack] == gen) {
              calls.remove(pack)
              jobs.remove(pack)
            }
          }
        }
      }
    }
  }

  private fun stopInFlight(pack: ModelPackId): Pair<Job?, Call?> =
    synchronized(lock) {
      generations[pack] = (generations[pack] ?: 0L) + 1L
      val call = calls.remove(pack)
      val job = jobs.remove(pack)
      job to call
    }

  override fun cancel(pack: ModelPackId) {
    val (job, call) = stopInFlight(pack)
    call?.cancel()
    job?.cancel()
    synchronized(lock) {
      if (jobs[pack] == null) {
        _state.update { it.with(pack, stateOnDisk(pack)) }
      }
    }
  }

  override fun delete(pack: ModelPackId) {
    val (job, call) = stopInFlight(pack)
    call?.cancel()
    job?.cancel()
    synchronized(packLock(pack)) {
      val dir = packDir(pack)
      if (dir.exists() && !dir.deleteRecursively()) {
        synchronized(lock) {
          if (jobs[pack] == null) {
            _state.update { it.with(pack, ModelState.Failed("Could not remove existing model files")) }
          }
        }
        return
      }
      backupDir(pack).deleteRecursively()
      synchronized(lock) {
        if (jobs[pack] == null) {
          _state.update { it.with(pack, ModelState.NotDownloaded) }
        }
      }
    }
  }

  private suspend fun installKokoro(pack: ModelPackId, gen: Long, stage: File) {
    val archive = File(stage, "kokoro.tar.bz2")
    val outDir = File(stage, "unpacked").apply {
      if (!mkdirs() && !isDirectory) throw IOException("Could not create unpack directory")
    }
    downloadTo(pack, gen, urls.kokoroTarBz2, archive, 0L, reportTotal = true)
    updateIfCurrent(pack, gen, ModelState.Extracting)
    extractTarBz2(archive, outDir)
    archive.delete()
    val payload = locateKokoroPayload(outDir)
      ?: throw IOException("Archive did not contain expected non-empty Kokoro model files")
    File(payload, READY_FILE).writeText("kokoro-int8-multi-lang-v1_0\n")
    val prepared = File(stage, "payload")
    if (payload != outDir) {
      if (!payload.renameTo(prepared)) {
        throw IOException("Could not prepare unpacked Kokoro files")
      }
      outDir.deleteRecursively()
    } else if (!outDir.renameTo(prepared)) {
      throw IOException("Could not prepare unpacked Kokoro files")
    }
  }

  private suspend fun installTinyAsr(pack: ModelPackId, gen: Long, stage: File) {
    val asrGz = File(stage, "en-ru-uk.tzf.gz")
    val vadGz = File(stage, "silero_vad.onnx.gz")
    val payload = File(stage, "payload").apply {
      if (!mkdirs() && !isDirectory) throw IOException("Could not create unpack directory")
    }
    // Keep bytesTotal null across the two separate HTTP downloads so progress never jumps backwards.
    val asrBytes = downloadTo(pack, gen, urls.tinyAsrGz, asrGz, 0L, reportTotal = false)
    downloadTo(pack, gen, urls.sileroVadGz, vadGz, asrBytes, reportTotal = false)
    updateIfCurrent(pack, gen, ModelState.Extracting)
    extractGzip(asrGz, File(payload, TINYASR_MODEL))
    extractGzip(vadGz, File(payload, SILERO_VAD))
    asrGz.delete()
    vadGz.delete()
    if (!nonEmptyFile(payload, TINYASR_MODEL) || !nonEmptyFile(payload, SILERO_VAD)) {
      throw IOException("Unpacked TinyASR files are missing or empty")
    }
    File(payload, READY_FILE).writeText("tinyasr-en-v10\n")
  }

  private suspend fun downloadTo(
    pack: ModelPackId,
    gen: Long,
    url: String,
    dest: File,
    baseDone: Long,
    reportTotal: Boolean,
  ): Long {
    val req = Request.Builder().url(url).build()
    val call = client.newCall(req)
    val ctx = currentCoroutineContext()
    synchronized(lock) {
      ctx.ensureActive()
      if (generations[pack] != gen) throw CancellationException("Download replaced")
      calls[pack] = call
    }
    call.execute().use { resp ->
      if (!resp.isSuccessful) throw IOException("Server returned HTTP ${resp.code}")
      val body = resp.body
      val total = if (reportTotal) body.contentLength().takeIf { it > 0 }?.let { baseDone + it } else null
      var done = baseDone
      var lastEmit = System.nanoTime() - PROGRESS_INTERVAL_NS
      val buf = ByteArray(16 * 1024)
      body.byteStream().use { input ->
        FileOutputStream(dest).use { out ->
          while (true) {
            currentCoroutineContext().ensureActive()
            if (!isCurrent(pack, gen)) throw CancellationException("Download cancelled")
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
            val now = System.nanoTime()
            if (now - lastEmit >= PROGRESS_INTERVAL_NS) {
              lastEmit = now
              updateIfCurrent(pack, gen, ModelState.Downloading(done, total))
            }
          }
        }
      }
      updateIfCurrent(pack, gen, ModelState.Downloading(done, if (reportTotal) total ?: done else null))
      return done
    }
  }

  private suspend fun extractGzip(src: File, dest: File) {
    val buf = ByteArray(16 * 1024)
    GZIPInputStream(BufferedInputStream(FileInputStream(src))).use { input ->
      FileOutputStream(dest).use { out ->
        while (true) {
          currentCoroutineContext().ensureActive()
          val n = input.read(buf)
          if (n < 0) break
          out.write(buf, 0, n)
        }
      }
    }
  }

  private suspend fun extractTarBz2(archive: File, destDir: File) {
    val destCanonical = destDir.canonicalFile
    val buf = ByteArray(16 * 1024)
    TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)), true)).use { tar ->
      while (true) {
        currentCoroutineContext().ensureActive()
        val entry = tar.nextEntry ?: break
        val target = File(destDir, entry.name).canonicalFile
        if (target != destCanonical && !target.path.startsWith(destCanonical.path + File.separator)) {
          throw IOException("Refusing unsafe archive entry: ${entry.name}")
        }
        when {
          entry.isDirectory -> {
            if (!target.mkdirs() && !target.isDirectory) {
              throw IOException("Could not create archive directory: ${entry.name}")
            }
          }
          entry.isSymbolicLink || entry.isLink -> {
            throw IOException("Refusing link entry in archive: ${entry.name}")
          }
          entry.isFile -> {
            if (target == destCanonical) {
              throw IOException("Refusing file entry overwriting archive root: ${entry.name}")
            }
            target.parentFile?.let { parent ->
              if (!parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Could not create parent directory for ${entry.name}")
              }
            }
            FileOutputStream(target).use { out ->
              while (true) {
                currentCoroutineContext().ensureActive()
                val n = tar.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
              }
            }
          }
          else -> throw IOException("Refusing non-regular entry in archive: ${entry.name}")
        }
      }
    }
  }

  private fun locateKokoroPayload(unpacked: File): File? {
    if (isKokoroFilesPresent(unpacked)) return unpacked
    return unpacked.listFiles()?.firstOrNull { it.isDirectory && isKokoroFilesPresent(it) }
  }

  private fun swapDirectory(stage: File, finalDir: File, backup: File) {
    val payload = File(stage, "payload")
    if (!payload.isDirectory) throw IOException("Prepared model directory is missing")
    if (backup.exists() && !backup.deleteRecursively()) {
      throw IOException("Could not clear previous backup directory")
    }
    if (finalDir.exists() && !finalDir.renameTo(backup)) {
      throw IOException("Could not replace existing model directory")
    }
    if (!payload.renameTo(finalDir)) {
      val restored = !backup.exists() || backup.renameTo(finalDir)
      val detail = if (restored) {
        "Could not activate downloaded model directory"
      } else {
        "Could not activate downloaded model directory and could not restore previous pack"
      }
      throw IOException(detail)
    }
    backup.deleteRecursively()
    stage.deleteRecursively()
  }

  companion object {
    const val READY_FILE = ".ready"
    const val KOKORO_MODEL = "model.int8.onnx"
    const val KOKORO_VOICES = "voices.bin"
    const val KOKORO_TOKENS = "tokens.txt"
    const val KOKORO_LEXICON_US = "lexicon-us-en.txt"
    const val KOKORO_LEXICON_GB = "lexicon-gb-en.txt"
    const val TINYASR_MODEL = "en-ru-uk.tzf"
    const val SILERO_VAD = "silero_vad.onnx"
    private const val PROGRESS_INTERVAL_NS = 120_000_000L
  }
}
