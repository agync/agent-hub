package dev.agync.agenthub.voice

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KokoroPipelineTest {
  private val audio = SynthesizedAudio(floatArrayOf(0.5f, -0.5f), 24_000)

  @Test fun `prepare pre-synthesizes phrases so speak gets an instant cache hit`() {
    val calls = AtomicInteger(0)
    val started = CountDownLatch(1)
    val pipeline = SynthesisPipeline(
      synthesize = { _, _, _ ->
        calls.incrementAndGet()
        started.countDown()
        audio
      },
    )
    try {
      val key = CacheKey("Hello.", sid = 0, speed = 1f)
      pipeline.prefetch(listOf("Hello."), sid = 0, speed = 1f)
      assertTrue(started.await(5, TimeUnit.SECONDS))
      assertEquals(audio, pipeline.request(key, urgent = false).get(5, TimeUnit.SECONDS))

      val hit = pipeline.request(key, urgent = true)
      assertTrue(hit.isDone)
      assertEquals(audio, hit.get())
      assertEquals(1, calls.get())
    } finally {
      pipeline.shutdown(now = true)
    }
  }

  @Test fun `concurrent speak attaches to an in-flight prepare future without double-synthesis`() {
    val calls = AtomicInteger(0)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val pipeline = SynthesisPipeline(
      synthesize = { _, _, _ ->
        calls.incrementAndGet()
        entered.countDown()
        release.await(5, TimeUnit.SECONDS)
        audio
      },
    )
    try {
      val key = CacheKey("Briefing.", sid = 1, speed = 1f)
      val prefetched = pipeline.request(key, urgent = false)
      assertTrue(entered.await(5, TimeUnit.SECONDS))

      val urgent = pipeline.request(key, urgent = true)
      assertSame(prefetched, urgent)

      release.countDown()
      assertEquals(audio, urgent.get(5, TimeUnit.SECONDS))
      assertEquals(1, calls.get())
    } finally {
      release.countDown()
      pipeline.shutdown(now = true)
    }
  }

  @Test fun `urgent request preempts queued prefetch items`() {
    val order = Collections.synchronizedList(mutableListOf<String>())
    val firstEntered = CountDownLatch(1)
    val releaseFirst = CountDownLatch(1)
    val pipeline = SynthesisPipeline(
      synthesize = { phrase, _, _ ->
        order += phrase
        if (phrase == "blocker") {
          firstEntered.countDown()
          releaseFirst.await(5, TimeUnit.SECONDS)
        }
        audio
      },
    )
    try {
      val blocker = pipeline.request(CacheKey("blocker", sid = 0, speed = 1f), urgent = false)
      assertTrue(firstEntered.await(5, TimeUnit.SECONDS))

      pipeline.prefetch(listOf("stale-1", "stale-2"), sid = 0, speed = 1f)
      val urgent = pipeline.request(CacheKey("now-1", sid = 0, speed = 1f), urgent = true)
      val promoted = pipeline.request(CacheKey("stale-2", sid = 0, speed = 1f), urgent = true)

      releaseFirst.countDown()
      assertEquals(audio, blocker.get(5, TimeUnit.SECONDS))
      assertEquals(audio, urgent.get(5, TimeUnit.SECONDS))
      assertEquals(audio, promoted.get(5, TimeUnit.SECONDS))
      assertEquals(audio, pipeline.request(CacheKey("stale-1", sid = 0, speed = 1f), urgent = false).get(5, TimeUnit.SECONDS))
      assertEquals(listOf("blocker", "now-1", "stale-2", "stale-1"), order.toList())
    } finally {
      releaseFirst.countDown()
      pipeline.shutdown(now = true)
    }
  }

  @Test fun `bounded LRU eviction drops the oldest unused entry once maxCachedPhrases is exceeded`() {
    val counts = ConcurrentHashMap<String, AtomicInteger>()
    val pipeline = SynthesisPipeline(
      synthesize = { phrase, _, _ ->
        counts.computeIfAbsent(phrase) { AtomicInteger(0) }.incrementAndGet()
        audio
      },
      maxCachedPhrases = 2,
    )
    try {
      val k1 = CacheKey("one", sid = 0, speed = 1f)
      val k2 = CacheKey("two", sid = 0, speed = 1f)
      val k3 = CacheKey("three", sid = 0, speed = 1f)

      assertEquals(audio, pipeline.request(k1, urgent = true).get(5, TimeUnit.SECONDS))
      assertEquals(audio, pipeline.request(k2, urgent = true).get(5, TimeUnit.SECONDS))

      // Touch k1 so k2 becomes the least recently used entry.
      assertTrue(pipeline.request(k1, urgent = true).isDone)

      assertEquals(audio, pipeline.request(k3, urgent = true).get(5, TimeUnit.SECONDS))

      assertTrue(pipeline.request(k1, urgent = true).isDone)
      assertEquals(1, counts["one"]?.get())

      assertEquals(audio, pipeline.request(k2, urgent = true).get(5, TimeUnit.SECONDS))
      assertEquals(2, counts["two"]?.get())
    } finally {
      pipeline.shutdown(now = true)
    }
  }

  @Test fun `shutdown now cancels pending futures cleanly without hanging`() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val shutdownCalls = AtomicInteger(0)
    val shutdownThread = AtomicReference<String?>()
    val pipeline = SynthesisPipeline(
      synthesize = { _, _, _ ->
        entered.countDown()
        release.await(5, TimeUnit.SECONDS)
        audio
      },
      onShutdown = {
        shutdownCalls.incrementAndGet()
        shutdownThread.set(Thread.currentThread().name)
      },
    )
    try {
      val f1 = pipeline.request(CacheKey("running", sid = 0, speed = 1f), urgent = true)
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      val f2 = pipeline.request(CacheKey("queued-urgent", sid = 0, speed = 1f), urgent = true)
      val f3 = pipeline.request(CacheKey("queued-prefetch", sid = 0, speed = 1f), urgent = false)

      pipeline.shutdown(now = true)
      assertTrue(f1.isCancelled)
      assertTrue(f2.isCancelled)
      assertTrue(f3.isCancelled)
      assertTrue(pipeline.request(CacheKey("after", sid = 0, speed = 1f), urgent = true).isCancelled)

      release.countDown()
      assertTrue(pipeline.awaitTermination(5_000))
      assertEquals(1, shutdownCalls.get())
      assertEquals("kokoro-synth", shutdownThread.get())
    } finally {
      release.countDown()
      pipeline.shutdown(now = true)
    }
  }
}
