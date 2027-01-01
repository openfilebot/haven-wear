package haven.mobile.core.cache

import android.content.Context
import cloud.filecoin.foc.cache.AutoQuota
import cloud.filecoin.foc.cache.Config
import cloud.filecoin.foc.cache.FocChain
import cloud.filecoin.foc.cache.PieceTransform
import cloud.filecoin.foc.cache.RawContentReader
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import cloud.filecoin.foc.cache.FocCache
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.PieceVerificationMode
import cloud.filecoin.foc.cache.SpaceInfo
import timber.log.Timber
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thin facade over `foc-cache`.
 *
 * Three jobs, all boring on purpose:
 *  1. namespace the cache directory per wallet (`<filesDir>/foc/<address>/`) so a disconnect wipes
 *     exactly one wallet's content;
 *  2. apply the user's quota and TTL, rebuilding the cache when either changes;
 *  3. translate foc failures into the app's [HavenError] taxonomy.
 *
 * **Content integrity is foc's job, per ref.** The catalog is mixed: gated records carry
 * PieceCIDv2 (`bafkzcib…`) while clear records are IPFS-only (`bafkre…`). foc-cache 0.5.1's
 * `verificationMode` is `WHEN_PIECE_CID_V2` below, so v2 pieces are FRC-0069-verified while
 * IPFS-only refs retrieve without a commitment check (HTTP/range/length checks still apply).
 * Nothing verifies in this layer itself.
 */
// Wear stores original pieces in filesDir with AutoQuota. Playback decrypts outside the
// piece store. Legacy transformed files are not proof that the original piece is present.
@Singleton
class HavenCacheImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
    private val defaults: CacheConfig,
    private val settings: CacheSettingsSource,
) : HavenCache {
    override suspend fun openMultipart(
        piece: PieceRef,
        candidate: RawContentRef?,
        key: ByteArray,
        policy: RetrievalPolicy,
    ): cloud.filecoin.foc.cache.FeePlayback? {
        val cache = requireFocCache()
        cache.knownManifest(piece)?.let { return it.open(cache, key, policy) }
        if (candidate == null) {
            // First play: let the existing track parser inspect a verified local CAR.
            // Do not materialize a full piece for a known seekable stream.
            if (policy == RetrievalPolicy.LocalFirst && !cache.exists(piece.pieceCid) &&
                RawIdentityStore(cache.config.cacheDir).lookup(piece) == null) {
                cache.recoverVaultPiece(piece, policy)
            }
            return null
        }
        require(candidate.carPiece == piece && policy == RetrievalPolicy.LocalFirst)
        return cache.openDeviceManifest(candidate, key, policy)
    }

    override suspend fun openAuthenticated(ref: RawContentRef, key: ByteArray, policy: RetrievalPolicy): cloud.filecoin.foc.cache.FeePlayback {
        val cache = requireFocCache()
        val index = RawIdentityStore(cache.config.cacheDir)
        val known = index.lookup(requireNotNull(ref.carPiece)) == ref
        val player = cache.openFeePlayback(ref, key, openingPolicy(known, policy))
        try {
            // openFeePlayback has already verified the device CAR and authenticated chunk zero.
            if (!known) remember(index, ref)
            return player
        } catch (failure: Throwable) {
            player.close()
            throw failure
        }
    }

    private fun remember(index: RawIdentityStore, ref: RawContentRef) {
        try {
            index.rememberVerified(ref)
        } catch (_: java.io.IOException) {
            Timber.w("Playback identity could not be saved")
        }
    }

    override suspend fun knownContent(piece: PieceRef): RawContentRef? =
        RawIdentityStore(requireFocCache().config.cacheDir).lookup(piece)

    override suspend fun openVerifiedContent(ref: RawContentRef, policy: RetrievalPolicy): RawContentReader {
        val cache = requireFocCache()
        require(ref.logicalSize > 0)
        val piece = requireNotNull(ref.carPiece)
        val index = RawIdentityStore(cache.config.cacheDir)
        val known = index.lookup(piece) == ref
        val reader = cache.openRawContent(ref, openingPolicy(known, policy))
        try {
            // Only a DeviceOnly read proves a new CAR mapping. LAN ranges are provisional.
            reader.readAt(0, 1)
            if (!known) remember(index, ref)
            return reader
        } catch (failure: Throwable) {
            reader.close()
            throw failure
        }
    }


    /** What the live instance was built for. A change in any field means it has to be rebuilt. */
    private data class CacheKey(
        val walletAddress: String,
        val quotaBytes: Long,
        val ttlDays: Int,
    )

    private val lock = Mutex()
    private var key: CacheKey? = null
    private var focCache: FocCache? = null
    @Volatile private var wifiMonitor: TrustedWifi? = null
    private val permissionPending = kotlinx.coroutines.flow.MutableStateFlow(false)
    val needsLanPermission: kotlinx.coroutines.flow.StateFlow<Boolean> = permissionPending
    fun refreshLanPermission() { wifiMonitor?.refreshPermission() }

    /**
     * Suspending because it reads the current preferences.
     *
     * `foc` takes its `Config` at construction, so applying a new quota or TTL means building a new
     * instance — which is why this compares a key rather than caching one instance forever. The mutex
     * keeps two concurrent reads from each building one.
     */
    private suspend fun requireFocCache(): FocCache {
        val walletAddress = walletSession.address.value
            ?: throw HavenError.WalletNotConnected("No wallet connected")

        val desired = CacheKey(
            walletAddress = walletAddress,
            quotaBytes = settings.quotaBytes.first(),
            ttlDays = settings.ttlDays.first(),
        )

        lock.withLock {
            val existing = focCache
            if (existing != null && key == desired) return existing

            val cacheDir = File(context.filesDir, "foc/$walletAddress")
            cacheDir.mkdirs()
            val created = FocCache(
                context,
                Config(
                    // A single callback orders network invalidation before discovery reauthorization.
                    autoMonitorConnectivity = false,
                    cacheDir = cacheDir,
                    quotaBytes = desired.quotaBytes,
                    autoQuota = AutoQuota(),
                    blockTtl = Duration.ofDays(desired.ttlDays.toLong()),
                    chunkSize = defaults.chunkSize,
                    maxParallelFetches = defaults.maxParallelFetches,
                    hedgeDelay = Duration.ofMillis(defaults.hedgeDelayMillis),
                    probeConcurrency = 64,
                    probeTimeout = Duration.ofSeconds(5),
                    registryCacheTtl = Duration.ofDays(365_000),
                    // See class KDoc: mixed v2/IPFS catalog, verified per ref.
                    verificationMode = PieceVerificationMode.WHEN_PIECE_CID_V2,
                ),
            )
            val previous = focCache
            wifiMonitor?.close()
            wifiMonitor = TrustedWifi.attach(context, created) { permissionPending.value = it }
            focCache = created
            key = desired
            if (previous !== created) runCatching { previous?.close() }
            return created
        }
    }

    override suspend fun warmupProviders(chains: List<FocChain>) = withContext(Dispatchers.IO) {
        if (walletSession.address.value == null) return@withContext
        runCatching { requireFocCache().warmupProviders(chains) }
            .onFailure { Timber.w(it, "foc registry warmup failed — first miss pays for the read") }
        Unit
    }

    override suspend fun get(ref: PieceRef): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().get(ref) }
            .recoverToHavenError("Fetch failed for ${ref.pieceCid}")
    }

    override fun stream(ref: PieceRef): Flow<ByteArray> = flow {
        requireFocCache().stream(ref).collect { chunk -> emit(chunk) }
    }.flowOn(Dispatchers.IO)

    override fun streamLive(ref: PieceRef): Flow<ByteArray> = flow {
        requireFocCache().streamLive(ref).collect { chunk -> emit(chunk) }
    }.flowOn(Dispatchers.IO)

    override suspend fun file(ref: PieceRef, transform: PieceTransform?): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching { requireFocCache().file(ref, transform) }
                .recoverToHavenError("Fetch failed for ${ref.pieceCid}")
        }

    override suspend fun openSeekablePiece(ref: PieceRef): PieceByteSource? =
        withContext(Dispatchers.IO) {
            if (runCatching { requireFocCache().exists(ref.pieceCid) }.getOrDefault(false)) {
                return@withContext null
            }
            SeekablePieceSource(requireFocCache().openSeekable(ref))
        }

    override suspend fun isAvailable(ref: PieceRef): Boolean = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().isAvailable(ref) }.getOrDefault(false)
    }

    override suspend fun exists(pieceCid: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().exists(pieceCid) }.getOrDefault(false)
    }

    override suspend fun fetch(ref: PieceRef): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().fetch(ref) }
            .map { }
            .recoverToHavenError("Prefetch failed for ${ref.pieceCid}")
    }

    override suspend fun remove(pieceCid: String) {
        withContext(Dispatchers.IO) {
            runCatching { requireFocCache().remove(pieceCid) }
        }
    }

    override suspend fun space(): CacheSpace = withContext(Dispatchers.IO) {
        val info: SpaceInfo? = runCatching { requireFocCache().space() }.getOrNull()
        CacheSpace(
            quotaBytes = info?.quotaMaxBytes ?: settings.quotaBytes.first(),
            usedBytes = info?.quotaUsedBytes ?: 0L,
            itemCount = info?.totalPieces?.toInt() ?: 0,
        )
    }

    /**
     * TTL eviction is foc's job — it holds the per-block timestamps and the quota accounting, and runs
     * eviction as part of its own read/write path. There is no selective "drop the expired ones" call
     * to make from here, and the previous implementation quietly delegated to [clearFor], so "clear
     * expired" deleted the entire cache.
     */
    override suspend fun clearExpiredFor(walletAddress: String) = Unit

    override suspend fun clearFor(walletAddress: String) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    File(context.filesDir, "foc/$walletAddress").deleteRecursively()
                    if (key?.walletAddress == walletAddress) {
                        wifiMonitor?.close()
                        wifiMonitor = null
                        runCatching { focCache?.close() }
                        focCache = null
                        key = null
                    }
                }
            }
        }
    }
}

/** Keep [HavenError]s as themselves; wrap anything else so callers only handle one taxonomy. */
private fun <T> Result<T>.recoverToHavenError(fallbackMessage: String): Result<T> =
    recoverCatching { throwable ->
        throw when (throwable) {
            is HavenError -> throwable
            else -> HavenError.CacheReadFailed(throwable.message ?: fallbackMessage, throwable)
        }
    }

/** A new identity must be proven by a complete, verified device CAR. */
internal fun openingPolicy(known: Boolean, requested: RetrievalPolicy): RetrievalPolicy {
    if (known) return requested
    require(requested != RetrievalPolicy.RemoteOnly) { "Remote checks need a known identity" }
    return RetrievalPolicy.DeviceOnly
}
