package haven.wear.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.wear.tiles.TileService
import cloud.filecoin.foc.cache.RetrievalPolicy
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.MoreExecutors
import haven.wear.library.Library
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.SupervisorJob
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import haven.mobile.core.domain.error.HavenError
import haven.wear.MainActivity
import haven.wear.di.AppScope
import haven.wear.library.Access
import haven.wear.library.LibraryRepository
import haven.wear.settings.ChainSettings
import haven.wear.tile.ResumeTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Playback lives here, not in a screen: music keeps going with the app closed, and the session is
 * what the system media controls, the watch face complication and the Tile talk to.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject lateinit var dataSourceFactory: HavenDataSource.Factory
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var files: TrackFiles
    @Inject lateinit var lastPlayed: LastPlayedStore
    @Inject lateinit var chainSettings: ChainSettings
    @Inject @AppScope lateinit var appScope: CoroutineScope

    private val resolutionJob = SupervisorJob()
    private var session: MediaSession? = null
    private var speakerJob: Job? = null
    private var speakerApplied: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        val player = buildPlayer()
        speakerApplied = chainSettings.allowWatchSpeaker.value

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(SessionCallback())
            .build()

        speakerJob = appScope.launch(Dispatchers.Main) {
            chainSettings.allowWatchSpeaker.collect { allowSpeaker ->
                if (allowSpeaker != speakerApplied) {
                    speakerApplied = allowSpeaker
                    swapPlayer()
                }
            }
        }
    }

    // Media3 only exposes suppressPlaybackOnUnsuitableOutput on ExoPlayer.Builder, so a
    // speaker-setting change means building a fresh player and handing it to the session.
    private fun buildPlayer(): ExoPlayer {
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Wear OS: suppress watch speaker unless the user explicitly enabled it in Settings.
            .setSuppressPlaybackOnUnsuitableOutput(!chainSettings.allowWatchSpeaker.value)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player.addListener(PlayerEvents(player))
        return player
    }

    private fun swapPlayer() {
        val mediaSession = session ?: return
        val old = mediaSession.player
        val items = (0 until old.mediaItemCount).map { old.getMediaItemAt(it) }
        val index = old.currentMediaItemIndex
        val position = old.currentPosition
        val playWhenReady = old.playWhenReady

        val fresh = buildPlayer()
        if (items.isEmpty()) fresh.setMediaItems(items) else fresh.setMediaItems(items, index, position)
        fresh.playWhenReady = playWhenReady
        fresh.prepare()
        mediaSession.setPlayer(fresh)
        old.release()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        resolutionJob.cancel()
        speakerJob?.cancel()
        speakerJob = null
        saveQueue()
        session?.run {
            player.release()
            release()
        }
        session = null
        files.closeSessions()
        super.onDestroy()
    }

    private fun saveQueue() {
        val player = session?.player ?: return
        if (player.mediaItemCount == 0) return
        val current = player.currentMediaItem ?: return
        lastPlayed.save(
            LastPlayedStore.LastPlayed(
                queue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
                index = player.currentMediaItemIndex,
                positionMs = player.currentPosition,
                title = current.mediaMetadata.title?.toString().orEmpty(),
                artist = current.mediaMetadata.artist?.toString().orEmpty(),
            ),
        )
        TileService.getUpdater(this).requestUpdate(ResumeTileService::class.java)
    }

    private inner class PlayerEvents(private val player: Player) : Player.Listener {

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            saveQueue()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (session?.player !== player || !events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                )
            ) return
            val current = player.currentMediaItem?.let { library.track(it.mediaId)?.item }
            val index = player.nextMediaItemIndex
            val next = if (index == C.INDEX_UNSET) null else {
                library.track(player.getMediaItemAt(index).mediaId)?.takeIf { it.isPlayable }?.item
            }
            files.prefetch(current, next, RetrievalPolicy.LocalFirst)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) saveQueue()
        }

        /**
         * A track the library thought was open turned out not to be (a drip fell back under its
         * target, the token was sold). Mark it locked and move on, rather than stopping the music.
         */
        override fun onPlayerError(error: PlaybackException) {
            val reason = generateSequence(error as Throwable) { it.cause }
                .filterIsInstance<TrackUnavailableException>().firstOrNull()?.reason
            val id = player.currentMediaItem?.mediaId
            if (id != null && reason is HavenError.MarketCapNotReached) {
                library.markLocked(id, Access.Drip(reason.required, reason.actual))
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    /** Cold-start controllers wait for the on-disk snapshot, never a catalog request. */
    private fun <T> withLibrary(resolve: (Library) -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val work = appScope.launch(resolutionJob + Dispatchers.Main.immediate) {
            try {
                result.set(resolve(library.library.filterNotNull().first()))
            } catch (e: kotlinx.coroutines.CancellationException) {
                result.cancel(false)
                throw e
            } catch (e: Exception) {
                result.setException(e)
            }
        }
        work.invokeOnCompletion { if (it != null) result.cancel(false) }
        result.addListener({ if (result.isCancelled) work.cancel() }, MoreExecutors.directExecutor())
        return result
    }

    private inner class SessionCallback : MediaSession.Callback {

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            withLibrary { MediaItems.resolve(mediaItems, it).toMutableList() }

        /** "Resume" from the system media controls after the process was gone. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = withLibrary { snapshot ->
            val saved = lastPlayed.read() ?: throw UnsupportedOperationException("Nothing to resume")
            val (resolved, index) = resolveSavedQueue(saved.queue, saved.index) { id ->
                snapshot.track(id)?.takeIf { it.isPlayable }?.let { MediaItems.from(it, snapshot) }
            } ?: throw UnsupportedOperationException("Saved track is unavailable")
            MediaSession.MediaItemsWithStartPosition(resolved, index, saved.positionMs.coerceAtLeast(0L))
        }
    }

}
