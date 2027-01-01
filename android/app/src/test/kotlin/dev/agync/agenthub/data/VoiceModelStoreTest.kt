package dev.agync.agenthub.data

import dev.agync.agenthub.model.ModelPackId
import dev.agync.agenthub.model.ModelState
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceModelStoreTest {
  private val client = OkHttpClient()

  private fun gzip(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
  }

  private fun kokoroTarBz2(
    entries: Map<String, ByteArray>,
    symlinks: Map<String, String> = emptyMap(),
  ): ByteArray {
    val out = ByteArrayOutputStream()
    TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
      tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
      for ((name, data) in entries) {
        val entry = TarArchiveEntry(name)
        entry.size = data.size.toLong()
        tar.putArchiveEntry(entry)
        tar.write(data)
        tar.closeArchiveEntry()
      }
      for ((name, linkTarget) in symlinks) {
        val entry = TarArchiveEntry(name, TarConstants.LF_SYMLINK)
        entry.linkName = linkTarget
        tar.putArchiveEntry(entry)
        tar.closeArchiveEntry()
      }
    }
    return out.toByteArray()
  }

  private fun scratchDir(name: String): File =
    Files.createTempDirectory(
      File("build/tmp").apply { mkdirs() }.toPath(),
      name,
    ).toFile()

  private fun urlsFor(server: MockWebServer) = ModelUrls(
    kokoroTarBz2 = server.url("/kokoro.tar.bz2").toString(),
    tinyAsrGz = server.url("/asr.tzf.gz").toString(),
    sileroVadGz = server.url("/vad.onnx.gz").toString(),
  )

  private fun withStore(
    name: String,
    block: suspend (File, MockWebServer, FileVoiceModelManager, CoroutineScope) -> Unit,
  ) = runBlocking {
    val root = scratchDir(name)
    val server = MockWebServer()
    val scope = CoroutineScope(SupervisorJob())
    server.start()
    try {
      val mgr = FileVoiceModelManager(root, client, scope, urlsFor(server))
      block(root, server, mgr, scope)
    } finally {
      scope.coroutineContext.job.cancelAndJoin()
      server.close()
      root.deleteRecursively()
    }
  }

  @Test fun `downloads extracts verifies and deletes tinyasr pack`() = withStore("tinyasr-ok-") { root, server, mgr, scope ->
    server.enqueue(MockResponse.Builder().body(Buffer().write(gzip("asr-data".toByteArray()))).build())
    server.enqueue(MockResponse.Builder().body(Buffer().write(gzip("vad-data".toByteArray()))).build())
    assertNull(mgr.tinyAsrFiles())
    mgr.download(ModelPackId.TinyAsrEn)
    val ready = withTimeout(5_000) {
      mgr.state.first { it.tinyAsr is ModelState.Ready || it.tinyAsr is ModelState.Failed }
    }
    assertTrue("expected Ready, got ${ready.tinyAsr}", ready.tinyAsr is ModelState.Ready)
    val files = mgr.tinyAsrFiles()
    assertNotNull(files)
    assertEquals("asr-data", files!!.first.readText())
    assertEquals("vad-data", files.second.readText())

    val reloaded = FileVoiceModelManager(root, client, scope, urlsFor(server))
    assertTrue(reloaded.state.value.tinyAsr is ModelState.Ready)

    reloaded.delete(ModelPackId.TinyAsrEn)
    assertNull(reloaded.tinyAsrFiles())
    assertEquals(ModelState.NotDownloaded, reloaded.state.value.tinyAsr)
  }

  @Test fun `downloads and unpacks kokoro tar bz2 with top-level folder`() = withStore("kokoro-ok-") { _, server, mgr, _ ->
    val archive = kokoroTarBz2(
      mapOf(
        "kokoro-int8-multi-lang-v1_0/model.int8.onnx" to "model".toByteArray(),
        "kokoro-int8-multi-lang-v1_0/voices.bin" to "voices".toByteArray(),
        "kokoro-int8-multi-lang-v1_0/tokens.txt" to "tokens".toByteArray(),
        "kokoro-int8-multi-lang-v1_0/lexicon-us-en.txt" to "lex-us".toByteArray(),
        "kokoro-int8-multi-lang-v1_0/lexicon-gb-en.txt" to "lex-gb".toByteArray(),
      ),
    )
    server.enqueue(MockResponse.Builder().body(Buffer().write(archive)).build())
    mgr.download(ModelPackId.KokoroEn)
    val done = withTimeout(5_000) {
      mgr.state.first { it.kokoro is ModelState.Ready || it.kokoro is ModelState.Failed }
    }
    assertTrue("expected Ready, got ${done.kokoro}", done.kokoro is ModelState.Ready)
    val dir = mgr.kokoroDir()
    assertNotNull(dir)
    assertEquals("model", File(dir!!, FileVoiceModelManager.KOKORO_MODEL).readText())
    assertEquals("lex-us", File(dir, FileVoiceModelManager.KOKORO_LEXICON_US).readText())
    assertEquals("lex-gb", File(dir, FileVoiceModelManager.KOKORO_LEXICON_GB).readText())
  }

  @Test fun `rejects corrupt archive and leaves no partial pack`() = withStore("kokoro-bad-") { root, server, mgr, _ ->
    server.enqueue(MockResponse.Builder().body("not a bzip2 archive").build())
    mgr.download(ModelPackId.KokoroEn)
    val done = withTimeout(5_000) {
      mgr.state.first { it.kokoro is ModelState.Ready || it.kokoro is ModelState.Failed }
    }
    assertTrue("expected Failed, got ${done.kokoro}", done.kokoro is ModelState.Failed)
    assertNull(mgr.kokoroDir())
    assertFalse(File(root, ModelPackId.KokoroEn.dirName).exists())
    assertTrue(File(root, "tmp").listFiles().orEmpty().isEmpty())
  }

  @Test fun `rejects non-2xx http response`() = withStore("kokoro-500-") { _, server, mgr, _ ->
    server.enqueue(MockResponse.Builder().code(503).body("unavailable").build())
    mgr.download(ModelPackId.KokoroEn)
    val done = withTimeout(5_000) {
      mgr.state.first { it.kokoro is ModelState.Ready || it.kokoro is ModelState.Failed }
    }
    assertTrue("expected Failed, got ${done.kokoro}", done.kokoro is ModelState.Failed)
    assertTrue((done.kokoro as ModelState.Failed).reason.contains("503"))
  }

  @Test fun `rejects zip-slip path traversal in tar bz2`() = withStore("kokoro-slip-") { root, server, mgr, _ ->
    val archive = kokoroTarBz2(mapOf("../escape.txt" to "bad".toByteArray()))
    server.enqueue(MockResponse.Builder().body(Buffer().write(archive)).build())
    mgr.download(ModelPackId.KokoroEn)
    val done = withTimeout(5_000) {
      mgr.state.first { it.kokoro is ModelState.Ready || it.kokoro is ModelState.Failed }
    }
    assertTrue("expected Failed, got ${done.kokoro}", done.kokoro is ModelState.Failed)
    assertFalse(File(root, "escape.txt").exists())
  }

  @Test fun `rejects symlink entry in tar bz2`() = withStore("kokoro-symlink-") { _, server, mgr, _ ->
    val archive = kokoroTarBz2(
      entries = mapOf("kokoro-int8-en-v0_19/model.int8.onnx" to "model".toByteArray()),
      symlinks = mapOf("kokoro-int8-en-v0_19/link" to "model.int8.onnx"),
    )
    server.enqueue(MockResponse.Builder().body(Buffer().write(archive)).build())
    mgr.download(ModelPackId.KokoroEn)
    val done = withTimeout(5_000) {
      mgr.state.first { it.kokoro is ModelState.Ready || it.kokoro is ModelState.Failed }
    }
    assertTrue("expected Failed, got ${done.kokoro}", done.kokoro is ModelState.Failed)
    assertTrue((done.kokoro as ModelState.Failed).reason.contains("link"))
  }

  @Test fun `rejects empty gzip payload for tinyasr`() = withStore("tinyasr-empty-") { _, server, mgr, _ ->
    server.enqueue(MockResponse.Builder().body(Buffer().write(gzip(ByteArray(0)))).build())
    server.enqueue(MockResponse.Builder().body(Buffer().write(gzip("vad-data".toByteArray()))).build())
    mgr.download(ModelPackId.TinyAsrEn)
    val done = withTimeout(5_000) {
      mgr.state.first { it.tinyAsr is ModelState.Ready || it.tinyAsr is ModelState.Failed }
    }
    assertTrue("expected Failed, got ${done.tinyAsr}", done.tinyAsr is ModelState.Failed)
    assertNull(mgr.tinyAsrFiles())
  }

  @Test fun `preserves existing valid pack when replacement download fails`() = withStore("tinyasr-keep-") { _, server, mgr, _ ->
    server.enqueue(MockResponse.Builder().body(Buffer().write(gzip("asr-v1".toByteArray()))).build())
    server.enqueue(MockResponse.Builder().body(Buffer().write(gzip("vad-v1".toByteArray()))).build())
    mgr.download(ModelPackId.TinyAsrEn)
    withTimeout(5_000) { mgr.state.first { it.tinyAsr is ModelState.Ready } }

    server.enqueue(MockResponse.Builder().code(500).body("boom").build())
    mgr.download(ModelPackId.TinyAsrEn)
    val failed = withTimeout(5_000) { mgr.state.first { it.tinyAsr is ModelState.Failed } }
    assertTrue(failed.tinyAsr is ModelState.Failed)
    val kept = mgr.tinyAsrFiles()
    assertNotNull(kept)
    assertEquals("asr-v1", kept!!.first.readText())
  }

  @Test fun `cancel clears in-flight state and leaves no partial pack`() = withStore("tinyasr-cancel-") { root, server, mgr, _ ->
    server.enqueue(MockResponse.Builder().bodyDelay(5, TimeUnit.SECONDS).body(Buffer().write(gzip("asr-data".toByteArray()))).build())
    mgr.download(ModelPackId.TinyAsrEn)
    mgr.cancel(ModelPackId.TinyAsrEn)
    assertEquals(ModelState.NotDownloaded, mgr.state.value.tinyAsr)
    assertNull(mgr.tinyAsrFiles())
    assertFalse(File(root, ModelPackId.TinyAsrEn.dirName).exists())
  }
}
