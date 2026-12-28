package haven.wear.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.wear.funding.Deposit
import haven.wear.funding.FundableGate
import haven.wear.funding.FundingRepository
import haven.wear.library.Library
import haven.wear.library.LibraryRepository
import haven.wear.library.Track
import haven.wear.playback.ArtworkStore
import haven.wear.playback.AudioChapter
import haven.wear.playback.NowPlaying
import haven.wear.playback.PlayerConnection
import haven.wear.playback.TrackFiles
import haven.wear.settings.ChainSettings
import haven.wear.wallet.WatchWallet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Shared state for the watch app: music catalog, live token balances, artwork, and player state.
 */
@HiltViewModel
class HavenViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val fundingRepository: FundingRepository,
    private val player: PlayerConnection,
    private val wallet: WatchWallet,
    private val artworkStore: ArtworkStore,
    private val trackFiles: TrackFiles,
    private val chainSettings: ChainSettings,
) : ViewModel() {

    val library: StateFlow<Library?> = libraryRepository.library
    val refreshing: StateFlow<Boolean> = libraryRepository.refreshing
    val lastError: StateFlow<String?> = libraryRepository.lastError
    val art: StateFlow<Map<String, Bitmap>> = artworkStore.art
    val nowPlaying: StateFlow<NowPlaying> = player.state
    val address: StateFlow<String?> = wallet.address
    val deposit: StateFlow<Deposit?> = fundingRepository.deposit
    val includeTestnets: StateFlow<Boolean> = chainSettings.includeTestnets
    val allowWatchSpeaker: StateFlow<Boolean> = chainSettings.allowWatchSpeaker

    private val _fundableGates = MutableStateFlow<List<FundableGate>>(emptyList())
    val fundableGates: StateFlow<List<FundableGate>> = _fundableGates.asStateFlow()
    private val _fundableLoading = MutableStateFlow(true)
    val fundableLoading: StateFlow<Boolean> = _fundableLoading.asStateFlow()

    val hasAnything: StateFlow<Boolean> = library
        .map { !it?.tracks.isNullOrEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val positionMs: Long get() = player.positionMs

    /**
     * ID3 chapter cues for the playing track, populated directly from the decrypted stream prefix
     * in [TrackFiles] without re-downloading full album blobs.
     */
    val chapters: StateFlow<List<AudioChapter>> = combine(
        player.state.map { it.mediaId }.distinctUntilChanged(),
        trackFiles.chaptersByTrack,
    ) { mediaId, byTrack ->
        mediaId?.let { byTrack[it] }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        refreshFundable()
        viewModelScope.launch(Dispatchers.IO) {
            trackFiles.pruneArt()
            library.collect { lib ->
                artworkStore.load(
                    lib?.tracks.orEmpty().mapNotNull { t -> t.pieceCid?.let { t.id to trackFiles.artFile(it) } },
                )
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            libraryRepository.refresh()
            refreshFundable()
        }
    }

    /** Flips which chains gates are discovered on, then re-reads everything that depends on it. */
    fun setIncludeTestnets(enabled: Boolean) {
        chainSettings.setIncludeTestnets(enabled)
        refresh()
    }

    fun setAllowWatchSpeaker(enabled: Boolean) {
        chainSettings.setAllowWatchSpeaker(enabled)
    }

    /** Re-reads which audio gates Arkiv knows and what this address holds of each. */
    fun refreshFundable() {
        viewModelScope.launch {
            _fundableLoading.value = true
            _fundableGates.value = runCatching { fundingRepository.fundableGates() }.getOrDefault(emptyList())
            _fundableLoading.value = false
        }
    }

    /** Starts watching [fundable]'s contract on this watch's wallet, optionally targeting a track's threshold. */
    fun watchFunding(fundable: FundableGate, targetThresholdOverride: Double? = null) {
        fundingRepository.watchFor(fundable, targetThresholdOverride)
    }

    /** Forces an immediate RPC balance check on the active funding screen. */
    fun checkFundingNow() {
        fundingRepository.checkNow()
    }

    fun stopFunding() = fundingRepository.stopWatching()

    /** Bumped whenever music is chosen, so Home turns to Now Playing. */
    private val _showPlayer = MutableStateFlow(0)
    val showPlayer: StateFlow<Int> = _showPlayer.asStateFlow()

    fun play(tracks: List<Track>, start: Track? = null) {
        player.play(tracks, startIndex = start?.let { tracks.indexOf(it) }?.coerceAtLeast(0) ?: 0)
        _showPlayer.value += 1
    }

    fun shuffle(tracks: List<Track>) {
        player.play(tracks, shuffle = true)
        _showPlayer.value += 1
    }

    suspend fun recoveryWords(): List<String> = wallet.recoveryWords()

    fun togglePlay() = player.togglePlay()
    fun retryPlayback() = player.retry()
    fun next() = player.next()
    fun previous() = player.previous()
    fun toggleShuffle() = player.toggleShuffle()
    fun cycleRepeat() = player.cycleRepeat()
    fun skipTo(index: Int) = player.skipTo(index)
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)
}
