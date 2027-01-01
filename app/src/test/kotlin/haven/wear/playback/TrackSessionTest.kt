package haven.wear.playback

import android.content.Context
import cloud.filecoin.foc.cache.FblCids
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentReader
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.TokenGate
import haven.mobile.core.wallet.WalletSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TrackSessionTest {
    @TempDir lateinit var dir: File
    private val address = MutableStateFlow<String?>("first")
    private val cache = mockk<HavenCache>()
    private val piece = PieceRef("synthetic-piece", 100, emptyList())
    private val ref = RawContentRef(FblCids.encode(byteArrayOf(1, 0x55, 0x12, 32) + ByteArray(32)), 12, piece)
    private val track = mockk<MediaItem> {
        every { id } returns "synthetic"
        every { pieceRef } returns piece
        every { isEncrypted } returns false
        every { gate } returns null
        every { encryptionMetadata } returns null
    }

    private fun reader() = mockk<RawContentReader> {
        every { length } returns 12L
        every { close() } returns Unit
    }

    private val aol = mockk<haven.mobile.core.haven.aol.HavenAol>()
    private val key = ByteArray(32)

    private fun files(): TrackFiles {
        val context = mockk<Context> {
            every { filesDir } returns dir
            every { cacheDir } returns dir
        }
        val session = mockk<WalletSession> { every { address } returns this@TrackSessionTest.address }
        coEvery { cache.exists(piece.pieceCid) } returns true
        coEvery { cache.openMultipart(piece, null, key, RetrievalPolicy.LocalFirst) } returns null
        coEvery { cache.knownContent(piece) } returns ref
        // Isolate foreground session ownership from asynchronous artwork probing.
        val background = CoroutineScope(Job().apply { cancel() })
        coEvery { aol.decrypt(track, session) } returns Result.success(key)
        return TrackFiles(context, aol, session, cache, mockk(), mockk(), background)
    }

    @Test fun missingManifestLeafCannotFallThroughToRawPlayback() = runBlocking {
        val files = files()
        every { track.isEncrypted } returns true
        val failure = java.io.IOException("missing leaf")
        coEvery { cache.openMultipart(piece, null, key, RetrievalPolicy.LocalFirst) } throws failure
        val error = runCatching { files.prepareStreaming(track) }.exceptionOrNull()
        assertTrue(error is java.io.IOException && error.message == failure.message)
        coVerify(exactly = 1) { cache.openMultipart(piece, null, key, RetrievalPolicy.LocalFirst) }
        coVerify(exactly = 0) { cache.knownContent(any()) }
        coVerify(exactly = 0) { cache.file(any()) }
    }

    @Test fun authenticatedSeeksUsePlaintextPositionsAndOneLibrarySession() = runBlocking {
        val files = files()
        every { track.isEncrypted } returns true
        val playback = mockk<cloud.filecoin.foc.cache.FeePlayback>()
        every { playback.length } returns 100L
        every { playback.close() } returns Unit
        coEvery { playback.readAt(87L, 3) } returns byteArrayOf(1, 2, 3)
        coEvery { cache.openAuthenticated(ref, key, RetrievalPolicy.LocalFirst) } returns playback
        suspend fun open() = (files.prepareStreaming(track) as TrackFiles.StreamingPreparation.PlainStream).session
        val session = open()
        assertTrue(session.lengthBytes == 100L && session.cek == null && session.envelope == null)
        assertTrue(session.source.readAt(87L, 3).contentEquals(byteArrayOf(1, 2, 3)))
        assertSame(session, open())
        session.acquire()
        files.forget(track.id)
        verify(exactly = 0) { playback.close() }
        session.release()
        verify(exactly = 1) { playback.close() }
        coVerify(exactly = 1) { cache.openAuthenticated(ref, key, RetrievalPolicy.LocalFirst) }
        coVerify(exactly = 0) { cache.openVerifiedContent(any(), any()) }
    }

    @Test fun failedAuthenticationDoesNotRestartOnTheLegacyPath() = runBlocking {
        val files = files()
        every { track.isEncrypted } returns true
        val failure = java.security.GeneralSecurityException()
        coEvery { cache.openAuthenticated(ref, key, RetrievalPolicy.LocalFirst) } throws failure
        val thrown = runCatching { files.prepareStreaming(track) }.exceptionOrNull()
        // Coroutine stack recovery can wrap an exception in another of the same type.
        assertTrue(thrown is java.security.GeneralSecurityException)
        assertTrue(generateSequence(thrown) { it.cause }.any { it === failure })
        coVerify(exactly = 1) { cache.openAuthenticated(ref, key, RetrievalPolicy.LocalFirst) }
        coVerify(exactly = 0) { cache.openSeekablePiece(any()) }
        coVerify(exactly = 0) { cache.file(any(), any()) }
        coVerify(exactly = 0) { cache.openVerifiedContent(any(), any()) }
    }

    @Test fun clearMissRequiresVerifiedRemoteCarInsteadOfProvisionalLan() = runBlocking {
        val files = files()
        coEvery { cache.exists(piece.pieceCid) } returns false
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.RemoteOnly) } returns reader()
        files.prepareStreaming(track)
        files.closeSessions()
        coVerify(exactly = 0) { cache.openVerifiedContent(ref, RetrievalPolicy.LocalFirst) }
        coVerify(exactly = 0) { cache.openSeekablePiece(any()) }
    }

    @Test fun `seeks reuse a session only while wallet and gate match`() = runBlocking {
        val files = files()
        val readers = listOf(reader(), reader(), reader())
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) } returnsMany readers
        suspend fun open() = (files.prepareStreaming(track) as TrackFiles.StreamingPreparation.PlainStream).session
        val first = open()
        assertSame(first, open())
        address.value = "second"
        val second = open()
        assertNotSame(first, second)
        assertTrue(first.isClosed)
        every { track.gate } returns TokenGate("BaseMainnet", "0x" + "aa".repeat(20), 1.0)
        val third = open()
        assertNotSame(second, third)
        assertTrue(second.isClosed)
        files.closeSessions()
        assertTrue(third.isClosed)
        coVerify(exactly = 3) { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) }
        readers.forEach { reader -> verify(exactly = 1) { reader.close() } }
    }

    @Test fun forgottenOpenCannotReplaceANewerSessionForTheSameTrack() = runBlocking {
        val files = files()
        val late = reader()
        val live = reader()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) } coAnswers {
            if (started.complete(Unit)) {
                finish.await()
                late
            } else live
        }
        withTimeout(5000) {
            val first = async { runCatching { files.prepareStreaming(track) } }
            started.await()
            files.forget(track.id)
            val replacement = (files.prepareStreaming(track) as TrackFiles.StreamingPreparation.PlainStream).session
            finish.complete(Unit)
            assertTrue(first.await().exceptionOrNull() is CancellationException)
            assertSame(replacement, (files.prepareStreaming(track) as TrackFiles.StreamingPreparation.PlainStream).session)
            verify(exactly = 1) { late.close() }
            verify(exactly = 0) { live.close() }
            files.closeSessions()
        }
    }

    @Test fun `late reader after service shutdown is closed and never published`() = runBlocking {
        val files = files()
        val pending = reader()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly) } coAnswers {
            started.complete(Unit)
            finish.await()
            pending
        }
        withTimeout(5000) {
            val open = async { runCatching { files.prepareStreaming(track) } }
            started.await()
            files.closeSessions()
            finish.complete(Unit)
            assertTrue(open.await().exceptionOrNull() is CancellationException)
        }
        verify(exactly = 1) { pending.close() }
        coVerify(exactly = 0) { cache.openSeekablePiece(any()) }
        coVerify(exactly = 0) { cache.file(any(), any()) }
    }
}
