package haven.wear.playback

import android.content.Context
import android.media.MediaMetadataRetriever
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.ic.kotlin.crypto.fee.Fee
import dev.ic.kotlin.crypto.fee.FeeRangeSource
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PieceByteSource
import haven.mobile.core.crypto.HavenCipher
import haven.mobile.core.crypto.stripCarContainer
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.wallet.WalletSession
import haven.wear.di.AppScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Playable media access on the watch.
 *
 * Uses foc-cache 0.8.0's demand-prioritized seekable streaming (`openSeekablePiece`) and
 * chunk-by-chunk FRC-0120 FEE (Scheme 2) decryption (`FeeDataSource` + `StreamingSession`),
 * so playback starts immediately while the piece downloads in the background and seeking
 * only fetches/decrypts the needed chunks.
 *
 * Once a piece is cached whole in foc, `CarFeeRangeSource` + `FeeDataSource` plays it directly
 * from disk with O(1) seeking and no second plaintext copy. Scheme 1 (single-shot) blobs or
 * envelopes without a declared plaintext length fall back to decrypting to a staged file.
 */
@Singleton
class TrackFiles @Inject constructor(
    @ApplicationContext context: Context,
    private val havenAol: HavenAol,
    private val wallet: WalletSession,
    private val cache: HavenCache,
    private val cipher: HavenCipher,
    private val artwork: ArtworkStore,
    @AppScope private val scope: CoroutineScope,
) {
    /** How one track should be opened by ExoPlayer: a local file or a seekable stream. */
    sealed interface StreamingPreparation {
        data class PlayFile(val file: File) : StreamingPreparation

        /** Gated audio decrypted chunk-by-chunk from a shared [StreamingSession]. */
        class FeeStream(val session: StreamingSession) : StreamingPreparation

        /** Clear (unencrypted) audio served straight from a shared [StreamingSession]. */
        class PlainStream(val session: StreamingSession) : StreamingPreparation
    }

    /** Small covers pulled from each track's embedded picture. Pruned along with evicted tracks. */
    private val artDir = File(context.filesDir, "art").apply { mkdirs() }

    /** Fallback directory for non-seekable (Scheme 1) decrypted tracks. */
    private val stagedDir = File(context.cacheDir, "staged").apply { mkdirs() }

    private data class Request(
        val read: QueueRead,
        val gate: haven.mobile.core.domain.TokenGate?,
        val seal: haven.mobile.core.domain.GateMetadata?,
        val encrypted: Boolean,
        val generation: Long,
        val trackId: String,
    )

    private data class Active(val request: Request, val session: StreamingSession)

    private val streamingSessions = mutableMapOf<String, Active>()
    private var generation = 0L
    // Only in-flight opens are retained. Compatible seeks share ownership; a new
    // identity or forget invalidates the old request even if its IO finishes last.
    private class Opening(val request: Request, var waiters: Int = 0)
    private val openings = mutableMapOf<String, Opening>()

    private fun checkRequest(request: Request) {
        val expired = synchronized(streamingSessions) {
            request.generation != generation || openings[request.trackId]?.request !== request
        }
        if (expired || request.read.wallet != wallet.address.value) {
            throw CancellationException("Playback request expired")
        }
    }

    /** Parsed ID3 chapters per track id, populated directly from the decrypted stream prefix. */
    private val _chaptersByTrack = MutableStateFlow<Map<String, List<AudioChapter>>>(emptyMap())
    val chaptersByTrack: StateFlow<Map<String, List<AudioChapter>>> = _chaptersByTrack.asStateFlow()

    /** Tracks whose ID3 metadata probe has already been launched. */
    private val probedTracks = ConcurrentHashMap.newKeySet<String>()

    private val queue = QueuePrefetch(scope + Dispatchers.IO, cache) { wallet.address.value }

    fun artFile(pieceCid: String): File = File(artDir, "$pieceCid.jpg")

    /**
     * Prepares [item] for progressive seekable playback when possible, falling back to a
     * local file otherwise. Repeat opens for one track reuse its [StreamingSession], so
     * ExoPlayer's seek `close()`/`open()` cycles cost no re-fetch, re-parse, or re-unwrap.
     */
    suspend fun prepareStreaming(item: MediaItem): StreamingPreparation = withContext(Dispatchers.IO) {
        val piece = item.pieceRef ?: throw HavenError.CacheMiss("This track has no stored content.")
        val address = wallet.address.value ?: throw HavenError.WalletNotConnected("No wallet connected")
        val policy = RetrievalPolicy.LocalFirst
        val opening = synchronized(streamingSessions) {
            val requested = Request(
                QueueRead(address, piece, policy), item.gate, item.encryptionMetadata,
                item.isEncrypted, generation, item.id,
            )
            val current = openings[item.id]?.takeIf { it.request == requested }
                ?: Opening(requested).also { openings[item.id] = it }
            current.waiters++
            current
        }
        try {
            prepare(item, opening.request)
        } finally {
            synchronized(streamingSessions) {
                if (--opening.waiters == 0 && openings[item.id] === opening) openings.remove(item.id)
            }
        }
    }

    private suspend fun prepare(item: MediaItem, request: Request): StreamingPreparation {
        val piece = request.read.piece
        val existing = synchronized(streamingSessions) {
            checkRequest(request)
            streamingSessions[item.id]?.takeIf { it.request == request }?.session
        }
        if (existing != null && !existing.isClosed) {
            probeSessionMetadataAsync(item, existing)
            return preparationFor(existing, item.isEncrypted)
        }

        // Acquire and verify the decryption key BEFORE downloading the piece so an
        // unauthorized or unavailable gate fails fast without wasting watch bandwidth.
        val contentKey = if (item.isEncrypted) {
            havenAol.decrypt(item, wallet).getOrThrow()
        } else {
            null
        }

        checkRequest(request)
        if (item.isEncrypted) {
            cache.openMultipart(piece, null, requireNotNull(contentKey), request.read.policy)?.let { player ->
                return sessionPreparation(item, request, null, AuthenticatedSource(player), null)
            }
        }
        cache.knownContent(piece)?.let { known ->
            return prepareRaw(item, known, contentKey, request)
        }

        // Seekable streaming first for not-yet-cached pieces: foc's demand-prioritized
        // transfer serves the head, trailing index, and playhead on demand while the rest
        // downloads and verifies in the background.
        if (item.isEncrypted && !cache.exists(piece.pieceCid)) {
            checkRequest(request)
            trySeekableStreaming(item, request, contentKey)?.let { return it }
        }

        // Already cached whole (or seekable streaming unavailable): open the raw cached piece
        // with CarFeeRangeSource so Scheme 2 tracks still play directly with O(1) seeking.
        checkRequest(request)
        val rawFile = cache.file(piece).getOrThrow()
        checkRequest(request)
        val indexed = CarFeeRangeSource(rawFile)
        val multipart: Boolean
        val candidate = try {
            multipart = indexed.manifestCandidate()
            indexed.singleRawCandidate(piece)
        } catch (e: Exception) {
            indexed.close()
            throw e
        }
        if (multipart) {
            indexed.close()
            if (!item.isEncrypted || candidate == null) throw java.io.IOException("Unsupported manifest layout")
            checkRequest(request)
            val player = requireNotNull(cache.openMultipart(piece, candidate, requireNotNull(contentKey), request.read.policy))
            return sessionPreparation(item, request, null, AuthenticatedSource(player), null)
        }
        if (candidate != null) {
            indexed.close()
            return prepareRaw(item, candidate, contentKey, request)
        }
        return runCatching {
            sessionPreparation(item, request, contentKey, indexed, pieceSource = null)
        }.getOrElse { err ->
            if (err is CancellationException || err is java.io.InterruptedIOException || err !is Exception) throw err
            Timber.i("Progressive FEE playback unavailable for %s", item.id)
            if (!item.isEncrypted) {
                probeFileMetadataAsync(item, rawFile)
                StreamingPreparation.PlayFile(rawFile)
            } else {
                val staged = decryptToStagedFile(piece.pieceCid, rawFile, requireNotNull(contentKey))
                checkRequest(request)
                probeFileMetadataAsync(item, staged)
                StreamingPreparation.PlayFile(staged)
            }
        }
    }

    private suspend fun prepareRaw(
        item: MediaItem,
        ref: RawContentRef,
        contentKey: ByteArray?,
        request: Request,
    ): StreamingPreparation {
        checkRequest(request)
        require(ref.carPiece == request.read.piece)
        val pieceCid = request.read.piece.pieceCid
        if (item.isEncrypted) {
            val player = cache.openAuthenticated(ref, requireNotNull(contentKey), request.read.policy)
            return sessionPreparation(item, request, null, AuthenticatedSource(player), null)
        }
        // Clear tracks cannot authenticate provisional LAN ranges. Select a whole-CAR
        // source before opening, never retry a failed read under a wider policy.
        val policy = when {
            request.read.policy == RetrievalPolicy.RemoteOnly -> RetrievalPolicy.RemoteOnly
            request.read.policy != RetrievalPolicy.LocalFirst || cache.exists(pieceCid) -> RetrievalPolicy.DeviceOnly
            else -> RetrievalPolicy.RemoteOnly
        }
        checkRequest(request)
        val prepared = if (policy == RetrievalPolicy.DeviceOnly) queue.take(request.read, ref) else null
        val verified = DeviceRawSource(prepared ?: run {
            checkRequest(request)
            cache.openVerifiedContent(ref, policy)
        })
        return sessionPreparation(item, request, null, verified, null)
    }

    /**
     * Only clear device readers can transfer to the foreground. FEE playback owns its
     * reader: warming a separate descriptor could fetch the entire track twice.
     */
    fun prefetch(current: MediaItem?, next: MediaItem?, policy: RetrievalPolicy) {
        val address = wallet.address.value
        fun key(item: MediaItem?) = item?.takeIf { !it.isEncrypted && policy != RetrievalPolicy.RemoteOnly }?.pieceRef?.let { piece ->
            address?.let { QueueRead(it, piece, policy) }
        }
        queue.update(key(current), key(next))
    }

    /** Closes and forgets the active streaming session for [trackId], if any. */
    fun forget(trackId: String) {
        val old = synchronized(streamingSessions) {
            openings.remove(trackId)
            streamingSessions.remove(trackId)
        }
        old?.session?.let { runCatching { it.close() } }
    }

    /** Closes all active streaming sessions (e.g. when PlaybackService is destroyed). */
    fun closeSessions() {
        queue.update(null, null)
        val sessions = synchronized(streamingSessions) {
            generation++
            openings.clear()
            streamingSessions.values.map { it.session }.also { streamingSessions.clear() }
        }
        sessions.forEach { runCatching { it.close() } }
    }

    /** Drops covers whose track foc has evicted. */
    suspend fun pruneArt() = withContext(Dispatchers.IO) {
        artDir.listFiles()?.forEach { f ->
            if (!cache.exists(f.nameWithoutExtension)) f.delete()
        }
    }

    private fun preparationFor(session: StreamingSession, encrypted: Boolean): StreamingPreparation =
        if (encrypted && session.source !is AuthenticatedSource) StreamingPreparation.FeeStream(session)
        else StreamingPreparation.PlainStream(session)

    private suspend fun trySeekableStreaming(
        item: MediaItem,
        request: Request,
        contentKey: ByteArray?,
    ): StreamingPreparation? {
        val piece = item.pieceRef ?: return null
        val pieceSource = try {
            cache.openSeekablePiece(piece)
        } catch (e: Exception) {
            if (e is CancellationException || e is java.io.InterruptedIOException) throw e
            null
        } ?: return null
        val source = ProgressiveCarFeeRangeSource(pieceSource)
        return try {
            sessionPreparation(item, request, contentKey, source, pieceSource = pieceSource)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is java.io.InterruptedIOException) throw e
            Timber.i("Seekable streaming unavailable for %s", item.id)
            null
        }
    }

    private fun sessionPreparation(
        item: MediaItem,
        request: Request,
        contentKey: ByteArray?,
        source: FeeRangeSource,
        pieceSource: PieceByteSource?,
    ): StreamingPreparation {
        try {
            checkRequest(request)
            val pieceCid = request.read.piece.pieceCid
            val session = if (item.isEncrypted && source !is AuthenticatedSource) {
                val key = contentKey ?: throw IllegalStateException("encrypted piece without a key")
                val env = Fee.readEnvelope(source)
                val plaintextLength = env.plaintextLengthLong
                require(env.alg == Fee.ALG_STREAM && plaintextLength != null) {
                    "not a seekable Scheme 2 blob"
                }
                val cek = if (env.tag == FEE_TAG_ENCRYPT) env.unwrapCek(key) else key.copyOf()
                StreamingSession(
                    recordKey = item.id,
                    pieceCid = pieceCid,
                    source = source,
                    envelope = env,
                    cek = cek,
                    lengthBytes = plaintextLength,
                    pieceSource = pieceSource,
                )
            } else {
                StreamingSession(
                    recordKey = item.id,
                    pieceCid = pieceCid,
                    source = source,
                    envelope = null,
                    cek = null,
                    lengthBytes = source.sizeLong(),
                    pieceSource = pieceSource,
                )
            }
            var retired: StreamingSession? = null
            val selected = synchronized(streamingSessions) {
                try {
                    checkRequest(request)
                } catch (e: CancellationException) {
                    session.cek?.fill(0)
                    throw e
                }
                val previous = streamingSessions[item.id]
                if (previous != null && previous.request == request && !previous.session.isClosed) {
                    previous.session
                } else {
                    retired = previous?.session
                    streamingSessions[item.id] = Active(request, session)
                    session
                }
            }
            retired?.let { runCatching { it.close() } }
            if (selected !== session) {
                session.close()
                probeSessionMetadataAsync(item, selected)
                return preparationFor(selected, item.isEncrypted)
            }
            probeSessionMetadataAsync(item, session)
            return preparationFor(session, item.isEncrypted)
        } catch (e: Exception) {
            runCatching { (source as? Closeable)?.close() }
            throw e
        }
    }

    /**
     * Reads only the leading ID3v2 tag bytes from [session]'s decrypted stream to populate
     * chapter cues and embedded `APIC` album art without downloading the rest of the piece.
     */
    private fun probeSessionMetadataAsync(item: MediaItem, session: StreamingSession) {
        if (!probedTracks.add(item.id)) return
        scope.launch(Dispatchers.IO) {
            if (session.isClosed) {
                probedTracks.remove(item.id)
                return@launch
            }
            try {
                session.acquire()
            } catch (_: Exception) {
                probedTracks.remove(item.id)
                return@launch
            }
            try {
                val tag = readId3TagFromRange(session.lengthBytes) { offset, len ->
                    val env = session.envelope
                    val cek = session.cek
                    if (env != null && cek != null) {
                        Fee.decryptRangeWithCek(session.source, env, offset, len, cek)
                    } else {
                        session.source.readAt(offset, len)
                    }
                }
                if (tag != null) {
                    val chapters = parseId3Chapters(tag)
                    if (chapters.isNotEmpty()) {
                        _chaptersByTrack.update { it + (item.id to chapters) }
                    }
                    val cid = item.pieceRef?.pieceCid
                    if (cid != null && !artFile(cid).isFile) {
                        parseId3Picture(tag)?.let { pic -> artwork.save(item.id, pic, artFile(cid)) }
                    }
                }
            } catch (e: Exception) {
                Timber.d(e, "ID3 prefix probe skipped for %s", item.id)
                probedTracks.remove(item.id)
            } finally {
                session.release()
            }
        }
    }

    private fun probeFileMetadataAsync(item: MediaItem, audio: File) {
        if (!probedTracks.add(item.id)) return
        scope.launch(Dispatchers.IO) {
            val chapters = readId3Chapters(audio)
            if (chapters.isNotEmpty()) {
                _chaptersByTrack.update { it + (item.id to chapters) }
            }
            val cid = item.pieceRef?.pieceCid
            if (cid != null && !artFile(cid).isFile) saveCover(item, audio)
        }
    }

    /** Stage non-seekable audio separately; never replace a cached piece with plaintext. */
    private suspend fun decryptToStagedFile(
        pieceCid: String,
        rawFile: File,
        key: ByteArray,
    ): File {
        val out = File(stagedDir, "$pieceCid.bin")
        val tmp = File.createTempFile("track-", ".tmp", stagedDir)
        return try {
            val ciphertext = flow {
                rawFile.inputStream().use { input ->
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        emit(buf.copyOf(n))
                    }
                }
            }.stripCarContainer()
            var written = 0L
            tmp.outputStream().use { output ->
                cipher.decryptStream(key, ciphertext, null).collect { chunk ->
                    written += chunk.size
                    if (written > MAX_TRACK_BYTES) {
                        throw HavenError.PlaybackStreamError("This track is too large for a watch.")
                    }
                    output.write(chunk)
                }
            }
            if (!tmp.renameTo(out)) {
                throw java.io.IOException("Cannot publish decrypted track")
            }
            out
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** Embedded cover → a small image, so the library shows it before playback. */
    private fun saveCover(item: MediaItem, audio: File) {
        val cid = item.pieceRef?.pieceCid ?: return
        val picture = runCatching {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(audio.path)
                    embeddedPicture
                } finally {
                    release()
                }
            }
        }.getOrNull() ?: return
        artwork.save(item.id, picture, artFile(cid))
    }

    private companion object {
        const val CHUNK = 256 * 1024
        const val MAX_TRACK_BYTES = 512L * 1024 * 1024
        const val FEE_TAG_ENCRYPT = 96L
    }
}
