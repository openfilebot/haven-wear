package haven.wear.playback

import cloud.filecoin.foc.cache.FblCids
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentReader
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import haven.mobile.core.cache.HavenCache
import io.mockk.coEvery
import kotlinx.coroutines.async
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QueuePrefetchTest {
    private val cache = mockk<HavenCache>()
    private val reader = mockk<RawContentReader>().also { every { it.close() } returns Unit }
    private val piece = PieceRef("synthetic-piece", 100, emptyList())
    private val key = QueueRead("watch", piece, RetrievalPolicy.LocalOnly)
    private val ref = RawContentRef(FblCids.encode(byteArrayOf(1, 0x55, 0x12, 32) + ByteArray(32)), 12, piece)

    @Test fun playbackLookaheadCannotStartASecondDownload() = runTest {
        val playback = key.copy(policy = RetrievalPolicy.LocalFirst)
        val queue = QueuePrefetch(this, cache) { "watch" }
        coEvery { cache.knownContent(piece) } returns ref
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) } returns reader
        queue.update(null, playback)
        runCurrent()
        assertSame(reader, queue.take(playback, ref))
        coVerify(exactly = 0) { cache.openVerifiedContent(ref, RetrievalPolicy.LocalFirst) }
        reader.close()
    }

    @Test fun `local only handoff is single use and never attaches a broader reader`() = runTest {
        val queue = QueuePrefetch(this, cache) { "watch" }
        coEvery { cache.knownContent(piece) } returns ref
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) } returns reader
        queue.update(null, key)
        queue.update(null, key)
        runCurrent()
        queue.update(key, null)
        assertNull(queue.take(key.copy(policy = RetrievalPolicy.LocalFirst), ref))
        assertNull(queue.take(key, ref.copy(logicalSize = 13)))
        assertSame(reader, queue.take(key, ref))
        assertNull(queue.take(key, ref))
        queue.update(null, null)
        verify(exactly = 0) { reader.close() }
        coVerify(exactly = 1) { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) }
        coVerify(exactly = 0) { cache.fetch(any()) }
    }

    @Test fun `cancelling a waiting player preserves the shared queue acquisition`() = runTest {
        val queue = QueuePrefetch(this, cache) { "watch" }
        val ready = CompletableDeferred<Unit>()
        coEvery { cache.knownContent(piece) } returns ref
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) } coAnswers {
            ready.await()
            reader
        }
        queue.update(null, key)
        val abandoned = async { queue.take(key, ref) }
        runCurrent()
        abandoned.cancel()
        val successor = async { queue.take(key, ref) }
        runCurrent()
        ready.complete(Unit)
        assertSame(reader, successor.await())
        coVerify(exactly = 1) { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) }
        verify(exactly = 0) { reader.close() }
        reader.close()
    }

    @Test fun `queue replacement cancels work without retry or promotion`() = runTest {
        val queue = QueuePrefetch(this, cache) { "watch" }
        val cancelled = CompletableDeferred<Unit>()
        coEvery { cache.knownContent(piece) } returns ref
        coEvery { cache.openVerifiedContent(ref, any()) } coAnswers {
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        queue.update(null, key)
        runCurrent()
        queue.update(null, null)
        runCurrent()
        assertTrue(cancelled.isCompleted)
        assertNull(queue.take(key, ref))
        coVerify(exactly = 1) { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) }
        coVerify(exactly = 0) { cache.fetch(any()) }
    }

    @Test fun `missing identity and independent checks never start a speculative transfer`() = runTest {
        val queue = QueuePrefetch(this, cache) { "watch" }
        coEvery { cache.knownContent(piece) } returns null
        queue.update(null, key.copy(policy = RetrievalPolicy.RemoteOnly))
        runCurrent()
        queue.update(null, key)
        runCurrent()
        coVerify(exactly = 1) { cache.knownContent(piece) }
        coVerify(exactly = 0) { cache.openVerifiedContent(any(), any()) }
        coVerify(exactly = 0) { cache.fetch(any()) }
    }

    @Test fun `wallet switch prevents reuse and discarded reader closes once`() = runTest {
        var wallet = "watch"
        val queue = QueuePrefetch(this, cache) { wallet }
        coEvery { cache.knownContent(piece) } returns ref
        coEvery { cache.openVerifiedContent(ref, any()) } returns reader
        queue.update(null, key)
        runCurrent()
        wallet = "other"
        assertNull(queue.take(key, ref))
        queue.update(null, null)
        queue.update(null, null)
        verify(exactly = 1) { reader.close() }
    }
}
