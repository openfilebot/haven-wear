package haven.wear.library

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.arkiv.ArkivClient
import haven.mobile.core.collections.GateAccessChecker
import haven.mobile.core.collections.Holding
import haven.mobile.core.collections.gateKeyOrNull
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.haven.aol.HavenAol
import haven.wear.di.AppScope
import haven.wear.settings.ChainSettings
import haven.wear.wallet.WatchWallet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The watch's music catalog and unlock state: every audio item on Arkiv paired with live
 * on-chain token holdings for this watch's wallet.
 *
 * Unlike the earlier design (which hid communities when balance was 0 and broke completely
 * whenever `gate_token` wasn't indexed on Arkiv), the watch discovers all audio tracks in a
 * single indexed scan, checks balances across every referenced token contract, surfaces unlocked
 * tracks at the top ready to play, and keeps locked tracks visible with their exact token
 * shortfall so the listener always sees what music exists and what balance opens it.
 */
@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val arkiv: ArkivClient,
    private val access: GateAccessChecker,
    private val wallet: WatchWallet,
    private val havenAol: HavenAol,
    private val chainSettings: ChainSettings,
    @AppScope private val scope: CoroutineScope,
) {
    private val file = File(context.filesDir, "library.v1.json")
    private val refreshLock = Mutex()

    private val _library = MutableStateFlow<Library?>(null)
    /** Null only until the snapshot has been read at startup. */
    val library: StateFlow<Library?> = _library.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            val snapshot = runCatching { file.takeIf { it.isFile }?.readText()?.let(LibraryCodec::decode) }.getOrNull()
            if (_library.value == null) _library.value = snapshot ?: Library.EMPTY
        }
    }

    fun track(id: String): Track? = _library.value?.track(id)

    /** Refreshes unless the library is younger than [maxAgeMillis]. Never throws. */
    fun refreshIfStale(maxAgeMillis: Long = STALE_AFTER_MILLIS) {
        scope.launch {
            val current = _library.value
            val age = System.currentTimeMillis() - (current?.updatedAtMillis ?: 0L)
            if (age >= maxAgeMillis || current?.tracks.isNullOrEmpty()) refresh()
        }
    }

    /** Rebuilds the library. Returns false if nothing could be reached (the old library stays). */
    suspend fun refresh(): Boolean = refreshLock.withLock {
        _refreshing.value = true
        try {
            val address = wallet.address.value ?: wallet.ensureCreated()
            val built = build(address)
            if (built == null) {
                if (_lastError.value == null) _lastError.value = "Couldn't reach Arkiv network."
                return false
            }
            _lastError.value = null
            _library.value = built
            persistSnapshot(built)
            true
        } catch (e: Exception) {
            Timber.w(e, "library refresh failed")
            _lastError.value = e.message ?: "Refresh failed."
            false
        } finally {
            _refreshing.value = false
        }
    }

    private suspend fun build(address: String): Library? = coroutineScope {
        val chains = checkedChains()
        val reached = java.util.concurrent.atomic.AtomicBoolean(false)
        var failureMessage: String? = null

        val audioDeferred = async {
            arkiv.listAudioMedia(chains)
                .onSuccess { reached.set(true) }
                .onFailure { failureMessage = it.message }
                .getOrDefault(emptyList())
        }
        val ownDeferred = async {
            arkiv.listMediaForOwner(address, PAGE_SIZE, null)
                .onSuccess { reached.set(true) }
                .getOrNull()?.items.orEmpty()
        }

        val items = (ownDeferred.await() + audioDeferred.await())
            .filter { it.kind == MediaKind.AUDIO && it.pieceRef != null }
            .distinctBy { it.id }

        if (!reached.get()) {
            _lastError.value = failureMessage ?: "Couldn't reach Arkiv network."
            return@coroutineScope null
        }

        val gates = items.mapNotNull { it.gate }
        val holdings = if (gates.isEmpty()) emptyMap() else access.holdings(address, gates, chains)

        val precheckSemaphore = Semaphore(PRECHECK_PARALLELISM)
        val tracks = items.map { item ->
            async {
                val key = item.gate?.gateKeyOrNull()
                Track(item, accessFor(item, key?.let { holdings[it] }, precheckSemaphore), key)
            }
        }.awaitAll()

        val titles = holdings.mapNotNull { (key, holding) -> holding.symbol?.let { key to it } }.toMap()
        Library(
            tracks = tracks,
            collectionTitles = titles,
            updatedAtMillis = System.currentTimeMillis(),
            holdings = holdings,
        )
    }

    private fun checkedChains(): Set<HavenChain> =
        if (chainSettings.includeTestnets.value) HavenChain.entries.toSet() else HavenChain.mainnets.toSet()

    private suspend fun accessFor(item: MediaItem, holding: Holding?, precheckGate: Semaphore): Access {
        val gate = item.gate
        if (!item.isEncrypted || gate == null) return Access.Open
        // The canister checks the signer's balance even for the creator's own uploads, so only the
        // balance decides. An unreadable balance (null) is not a "no": the unlock decides.
        if (holding != null && !holding.meets(gate.threshold)) {
            return Access.NeedsMore(
                required = holding.requiredWhole(gate.threshold).stripTrailingZeros(),
                held = holding.wholeUnits.stripTrailingZeros(),
                symbol = holding.symbol,
            )
        }
        if (item.isDrip) {
            return when (val blocked = precheckGate.withPermit { havenAol.precheck(item) }) {
                is HavenError.MarketCapNotReached -> Access.Drip(blocked.required, blocked.actual)
                else -> Access.Open
            }
        }
        return Access.Open
    }

    /**
     * Updates a live balance read from the wallet/funding watcher and immediately re-evaluates
     * track unlock status in memory so tracks unlock the instant tokens arrive.
     */
    fun updateHoldings(fresh: Map<String, Holding>) {
        if (fresh.isEmpty()) return
        val current = _library.value ?: return
        val mergedHoldings = current.holdings + fresh
        val mergedTitles = current.collectionTitles +
            fresh.mapNotNull { (key, h) -> h.symbol?.let { key to it } }.toMap()
        val updatedTracks = current.tracks.map { track ->
            val key = track.collectionKey ?: return@map track
            val holding = mergedHoldings[key] ?: return@map track
            val gate = track.item.gate ?: return@map track
            if (!track.item.isEncrypted) return@map track
            val nextAccess = when {
                !holding.meets(gate.threshold) -> Access.NeedsMore(
                    required = holding.requiredWhole(gate.threshold).stripTrailingZeros(),
                    held = holding.wholeUnits.stripTrailingZeros(),
                    symbol = holding.symbol,
                )
                track.access is Access.Drip -> track.access
                else -> Access.Open
            }
            if (nextAccess == track.access) track else track.copy(access = nextAccess)
        }
        val next = current.copy(
            tracks = updatedTracks,
            collectionTitles = mergedTitles,
            holdings = mergedHoldings,
        )
        _library.value = next
        scope.launch { persistSnapshot(next) }
    }

    /** Called by playback when the canister says otherwise (a drip that fell back, a sold token). */
    fun markLocked(id: String, access: Access) {
        val current = _library.value ?: return
        val updated = current.tracks.map { if (it.id == id) it.copy(access = access) else it }
        _library.value = current.copy(tracks = updated)
    }

    private suspend fun persistSnapshot(built: Library) = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(LibraryCodec.encode(built))
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val PRECHECK_PARALLELISM = 3
        const val STALE_AFTER_MILLIS = 5 * 60 * 1000L
    }
}
