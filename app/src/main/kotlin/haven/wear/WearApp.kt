package haven.wear

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavHostState
import com.google.android.horologist.annotations.ExperimentalHorologistApi
import com.google.android.horologist.audio.ui.VolumeViewModel
import com.google.android.horologist.audio.ui.material3.VolumeScreen
import com.google.android.horologist.audio.ui.volumeRotaryBehavior
import com.google.android.horologist.media.ui.material3.screens.playerlibrarypager.PlayerLibraryPagerScreen
import haven.mobile.core.collections.gateKeyOrNull
import haven.mobile.core.domain.havenChain
import haven.wear.funding.FundableGate
import haven.wear.funding.UnlockTier
import haven.wear.library.Library
import haven.wear.library.shortAddress
import haven.wear.ui.HavenViewModel
import haven.wear.ui.components.pretty
import haven.wear.ui.funding.FundPickerScreen
import haven.wear.ui.funding.FundScreen
import haven.wear.ui.library.ArtistsScreen
import haven.wear.ui.library.CollectionsScreen
import haven.wear.ui.library.LibraryHome
import haven.wear.ui.library.TrackListScreen
import haven.wear.ui.locked.LockedScreen
import haven.wear.ui.player.ChaptersScreen
import haven.wear.ui.player.NowPlayingScreen
import haven.wear.ui.player.QueueScreen
import haven.wear.ui.settings.RecoveryPhraseScreen
import haven.wear.ui.settings.SettingsScreen
import haven.wear.ui.setup.AddressScreen
import haven.wear.ui.theme.HavenTheme
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private object Routes {
    const val HOME = "home"
    const val VOLUME = "volume"
    const val QUEUE = "queue"
    const val CHAPTERS = "chapters"
    const val UNLOCKED = "unlocked"
    const val COLLECTIONS = "collections"
    const val COLLECTION = "collection/{key}"
    const val ARTISTS = "artists"
    const val ARTIST = "artist/{key}"
    const val SONGS = "songs"
    const val LOCKED = "locked/{id}"
    const val SETTINGS = "settings"
    const val ADDRESS = "address"
    const val RECOVERY = "recovery"
    const val FUND = "fund"
    const val FUND_GATE = "fund_gate/{key}?threshold={threshold}"

    fun collection(key: String) = "collection/${Uri.encode(key)}"
    fun artist(key: String) = "artist/${Uri.encode(key)}"
    fun locked(id: String) = "locked/${Uri.encode(id)}"
    fun fund(key: String, threshold: Double? = null): String {
        val base = "fund_gate/${Uri.encode(key)}"
        return if (threshold != null && threshold > 0.0) "$base?threshold=$threshold" else base
    }
}

/**
 * Root Wear OS navigation: opens directly on the Player ⇄ Library pager so music and live wallet
 * balances are immediately visible without a dead-end setup screen.
 */
@OptIn(ExperimentalHorologistApi::class)
@Composable
fun WearApp(navController: NavHostController, resumeRequests: StateFlow<Int>) {
    val vm: HavenViewModel = hiltViewModel()
    val volumeViewModel: VolumeViewModel = viewModel(factory = VolumeViewModel.Factory)

    val library by vm.library.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val lastError by vm.lastError.collectAsStateWithLifecycle()
    val art by vm.art.collectAsStateWithLifecycle()
    val nowPlaying by vm.nowPlaying.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val address by vm.address.collectAsStateWithLifecycle()
    val fundableGates by vm.fundableGates.collectAsStateWithLifecycle()
    val fundableLoading by vm.fundableLoading.collectAsStateWithLifecycle()
    val includeTestnets by vm.includeTestnets.collectAsStateWithLifecycle()
    val allowWatchSpeaker by vm.allowWatchSpeaker.collectAsStateWithLifecycle()
    val resume by resumeRequests.collectAsStateWithLifecycle()
    val showPlayer by vm.showPlayer.collectAsStateWithLifecycle()

    HavenTheme {
        AppScaffold {
            SwipeDismissableNavHost(
                navController = navController,
                startDestination = Routes.HOME,
                state = rememberSwipeDismissableNavHostState(),
                modifier = Modifier.background(Color.Black),
            ) {
                composable(Routes.HOME) { backStack ->
                    val volumeState by volumeViewModel.volumeUiState.collectAsStateWithLifecycle()
                    val pagerState = rememberPagerState(initialPage = if (nowPlaying.isEmpty) 1 else 0, pageCount = { 2 })
                    val scope = rememberCoroutineScope()
                    var handled by rememberSaveable { mutableIntStateOf(0) }
                    LaunchedEffect(resume + showPlayer) {
                        val signal = resume + showPlayer
                        if (signal > handled) {
                            handled = signal
                            pagerState.animateScrollToPage(0)
                        }
                    }
                    val focus = remember { FocusRequester() }

                    PlayerLibraryPagerScreen(
                        pagerState = pagerState,
                        volumeUiState = { volumeState },
                        displayVolumeIndicatorEvents = volumeViewModel.displayIndicatorEvents,
                        playerScreen = {
                            NowPlayingScreen(
                                state = nowPlaying,
                                art = nowPlaying.mediaId?.let { art[it] },
                                positionMs = { vm.positionMs },
                                onTogglePlay = vm::togglePlay,
                                onRetry = vm::retryPlayback,
                                onNext = vm::next,
                                onPrevious = vm::previous,
                                onShuffle = vm::toggleShuffle,
                                onRepeat = vm::cycleRepeat,
                                onQueue = { navController.navigate(Routes.QUEUE) },
                                onLibrary = { scope.launch { pagerState.scrollToPage(1) } },
                                chapters = chapters,
                                onChapters = { navController.navigate(Routes.CHAPTERS) },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .requestFocusOnHierarchyActive()
                                    .rotaryScrollable(
                                        volumeRotaryBehavior(
                                            volumeUiStateProvider = { volumeState },
                                            onRotaryVolumeInput = { volumeViewModel.setVolume(it) },
                                        ),
                                        focusRequester = focus,
                                    ),
                            )
                        },
                        libraryScreen = {
                            LibraryHome(
                                library = library,
                                refreshing = refreshing,
                                lastError = lastError,
                                art = art,
                                currentId = nowPlaying.mediaId,
                                onShuffleAll = { library?.let { vm.shuffle(it.playableSongs) } },
                                onUnlocked = { navController.navigate(Routes.UNLOCKED) },
                                onCollections = { navController.navigate(Routes.COLLECTIONS) },
                                onArtists = { navController.navigate(Routes.ARTISTS) },
                                onSongs = { navController.navigate(Routes.SONGS) },
                                onTrack = { track ->
                                    if (track.isPlayable) {
                                        val queue = library?.playableSongs.orEmpty().ifEmpty { listOf(track) }
                                        vm.play(queue, track)
                                    } else {
                                        navController.navigate(Routes.locked(track.id))
                                    }
                                },
                                onWallet = { navController.navigate(Routes.FUND) },
                                onRefresh = vm::refresh,
                                onSettings = { navController.navigate(Routes.SETTINGS) },
                            )
                        },
                        backStack = backStack,
                    )
                }

                composable(Routes.VOLUME) {
                    ScreenScaffold(timeText = {}) { VolumeScreen(volumeViewModel = volumeViewModel) }
                }

                composable(Routes.QUEUE) {
                    QueueScreen(state = nowPlaying, art = art, onBack = { navController.popBackStack() }, onSkipTo = { index ->
                        vm.skipTo(index)
                        navController.popBackStack()
                    })
                }

                composable(Routes.CHAPTERS) {
                    ChaptersScreen(
                        chapters = chapters,
                        onBack = { navController.popBackStack() },
                        positionMs = { vm.positionMs },
                        isPlaying = nowPlaying.isPlaying,
                        onSeekTo = { startMs ->
                            vm.seekTo(startMs)
                            navController.popBackStack()
                        },
                    )
                }

                composable(Routes.UNLOCKED) {
                    val unlocked = library?.playableSongs.orEmpty()
                    TrackListScreen(
                        title = "Unlocked",
                        subtitle = null,
                        seed = null,
                        tracks = unlocked,
                        art = art,
                        currentId = nowPlaying.mediaId,
                        onPlay = { start -> vm.play(unlocked, start); navController.popToHome() },
                        onShuffle = { vm.shuffle(unlocked); navController.popToHome() },
                        onLocked = { navController.navigate(Routes.locked(it.id)) },
                    )
                }

                composable(Routes.COLLECTIONS) {
                    CollectionsScreen(library?.collections.orEmpty(), art) {
                        navController.navigate(Routes.collection(it.key))
                    }
                }
                composable(Routes.COLLECTION) { entry ->
                    val key = entry.arguments?.getString("key")?.let(Uri::decode)
                    val collection = library?.collections?.firstOrNull { it.key == key }
                    if (collection != null) {
                        TrackListScreen(
                            title = collection.title,
                            subtitle = collection.chain?.label,
                            seed = collection.key,
                            tracks = collection.tracks,
                            art = art,
                            currentId = nowPlaying.mediaId,
                            onPlay = { start -> vm.play(collection.tracks, start); navController.popToHome() },
                            onShuffle = { vm.shuffle(collection.tracks); navController.popToHome() },
                            onLocked = { navController.navigate(Routes.locked(it.id)) },
                            onFundCollection = { navController.navigate(Routes.fund(collection.key)) },
                        )
                    }
                }

                composable(Routes.ARTISTS) {
                    ArtistsScreen(library?.artists.orEmpty(), art) {
                        navController.navigate(Routes.artist(it.key))
                    }
                }
                composable(Routes.ARTIST) { entry ->
                    val key = entry.arguments?.getString("key")?.let(Uri::decode)
                    val artist = library?.artists?.firstOrNull { it.key == key }
                    if (artist != null) {
                        TrackListScreen(
                            title = artist.name,
                            subtitle = null,
                            seed = artist.key,
                            tracks = artist.tracks,
                            art = art,
                            currentId = nowPlaying.mediaId,
                            onPlay = { start -> vm.play(artist.tracks, start); navController.popToHome() },
                            onShuffle = { vm.shuffle(artist.tracks); navController.popToHome() },
                            onLocked = { navController.navigate(Routes.locked(it.id)) },
                        )
                    }
                }

                composable(Routes.SONGS) {
                    val songs = library?.songs.orEmpty()
                    TrackListScreen(
                        title = "All Music",
                        subtitle = null,
                        seed = null,
                        tracks = songs,
                        art = art,
                        currentId = nowPlaying.mediaId,
                        onPlay = { start -> vm.play(songs, start); navController.popToHome() },
                        onShuffle = { vm.shuffle(songs); navController.popToHome() },
                        onLocked = { navController.navigate(Routes.locked(it.id)) },
                        onFundCollection = { navController.navigate(Routes.FUND) },
                    )
                }

                composable(Routes.LOCKED) { entry ->
                    val id = entry.arguments?.getString("id")?.let(Uri::decode)
                    val track = id?.let { library?.track(it) }
                    if (track != null) {
                        val fundKey = track.item.gate?.gateKeyOrNull()
                        val threshold = track.item.gate?.threshold
                        LockedScreen(
                            track = track,
                            refreshing = refreshing,
                            onFund = {
                                if (fundKey != null) navController.navigate(Routes.fund(fundKey, threshold))
                                else navController.navigate(Routes.ADDRESS)
                            },
                            onCheckAgain = vm::refresh,
                            onPlay = { vm.play(listOf(track)); navController.popToHome() },
                        )
                    }
                }

                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        address = address,
                        refreshing = refreshing,
                        includeTestnets = includeTestnets,
                        allowWatchSpeaker = allowWatchSpeaker,
                        onAddress = { navController.navigate(Routes.ADDRESS) },
                        onRecovery = { navController.navigate(Routes.RECOVERY) },
                        onFund = { navController.navigate(Routes.FUND) },
                        onRefresh = vm::refresh,
                        onToggleTestnets = { vm.setIncludeTestnets(!includeTestnets) },
                        onToggleSpeaker = { vm.setAllowWatchSpeaker(!allowWatchSpeaker) },
                    )
                }

                composable(Routes.FUND) {
                    LaunchedEffect(Unit) { vm.refreshFundable() }
                    FundPickerScreen(
                        address = address,
                        gates = fundableGates,
                        loading = fundableLoading,
                        onSelect = { navController.navigate(Routes.fund(it)) },
                        onShowAddress = { navController.navigate(Routes.ADDRESS) },
                        onRefresh = vm::refresh,
                        onBack = { navController.popBackStack() },
                    )
                }

                composable(
                    route = Routes.FUND_GATE,
                    arguments = listOf(
                        navArgument("key") { type = NavType.StringType },
                        navArgument("threshold") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
                ) { entry ->
                    val key = entry.arguments?.getString("key")?.let(Uri::decode)
                    val targetThreshold = entry.arguments?.getString("threshold")?.toDoubleOrNull()
                    val fundable = remember(key, fundableGates, library) {
                        key?.let { k ->
                            fundableGates.firstOrNull { it.key == k } ?: fallbackFundableFromLibrary(k, library)
                        }
                    }
                    LaunchedEffect(key, fundable == null) {
                        if (fundable == null) vm.refreshFundable()
                    }
                    if (fundable != null) {
                        FundScreen(
                            fundable = fundable,
                            initialTargetThreshold = targetThreshold,
                            onOpenMusic = { navController.popToHome() },
                            onDone = { navController.popBackStack() },
                        )
                    } else {
                        FundingLookupScreen(
                            loading = fundableLoading,
                            onRetry = vm::refreshFundable,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }

                composable(Routes.ADDRESS) {
                    AddressScreen(address = address, onDone = { navController.popBackStack() })
                }

                composable(Routes.RECOVERY) {
                    RecoveryPhraseScreen(loadWords = vm::recoveryWords, onDone = { navController.popBackStack() })
                }
            }
        }
    }
}

@Composable
internal fun FundingLookupScreen(loading: Boolean, onRetry: () -> Unit, onBack: () -> Unit) {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(
        scrollState = state,
        edgeButton = { EdgeButton(onClick = onBack) { Text("Back") } },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                Text(
                    if (loading) "Checking token details…" else "Token details unavailable",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            item {
                Button(onClick = onRetry, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                    Text(if (loading) "Checking…" else "Try again", Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

private fun fallbackFundableFromLibrary(key: String, library: Library?): FundableGate? {
    val tracks = library?.tracks?.filter { it.collectionKey == key }.orEmpty()
    val gates = tracks.mapNotNull { it.item.gate }
    val maxGate = gates.maxByOrNull { it.threshold } ?: return null
    val chain = maxGate.havenChain() ?: return null
    val holding = library?.holdings?.get(key)
    val symbol = holding?.symbol ?: library?.collectionTitles?.get(key) ?: shortAddress(maxGate.tokenAddress)
    val thresholds = gates.map { it.threshold }.sorted()
    val tiers = thresholds.distinct().map { t -> UnlockTier(t, thresholds.count { it <= t }) }
    val unlocked = if (holding == null) 0 else thresholds.count { holding.meets(it) }
    val balanceLabel = holding?.let { "Have ${it.wholeUnits.pretty()} $symbol" } ?: chain.label
    val unlockLabel = "$unlocked/${tracks.size} open"
    return FundableGate(
        key = key,
        title = symbol,
        chainLabel = chain.label,
        balanceLabel = balanceLabel,
        unlockLabel = unlockLabel,
        detail = "$balanceLabel · $unlockLabel",
        gate = maxGate,
        holding = holding,
        tiers = tiers,
        unlockedTracks = unlocked,
        totalTracks = tracks.size,
    )
}

/** After choosing music, land on Home. */
private fun NavHostController.popToHome() {
    popBackStack(Routes.HOME, inclusive = false)
}
