package haven.wear

import android.content.Intent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import dagger.hilt.android.AndroidEntryPoint
import haven.wear.library.LibraryRepository
import haven.wear.playback.PlayerConnection
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var playbackCache: haven.mobile.core.cache.HavenCacheImpl

    private val localNetwork = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { playbackCache.refreshLanPermission() }

    private fun requestPlaybackLan() {
        if (!playbackCache.needsLanPermission.value || android.os.Build.VERSION.SDK_INT < 37) return
        val history = getSharedPreferences("playback-permissions", 0)
        if (history.getBoolean("lan-requested", false)) return
        history.edit().putBoolean("lan-requested", true).apply()
        localNetwork.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    @Inject lateinit var player: PlayerConnection
    @Inject lateinit var library: LibraryRepository

    /** Bumped when the Tile asks to resume, so the UI can jump to Now Playing. */
    private val resumeRequests = MutableStateFlow(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        player.connect()
        handle(intent)
        setContent {
            val pending = playbackCache.needsLanPermission.collectAsStateWithLifecycle().value
            val track = player.state.collectAsStateWithLifecycle().value
            val wantsMedia = track.isPlaying || track.isBuffering
            androidx.compose.runtime.LaunchedEffect(pending, wantsMedia) {
                if (pending && wantsMedia) requestPlaybackLan()
            }
            WearApp(
                navController = rememberSwipeDismissableNavController(),
                resumeRequests = resumeRequests,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        playbackCache.refreshLanPermission()
        library.refreshIfStale()
    }

    private fun handle(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_RESUME, false) == true) {
            intent.removeExtra(EXTRA_RESUME)
            player.resume()
            resumeRequests.value += 1
        }
    }

    companion object {
        const val EXTRA_RESUME = "haven.resume"
    }
}
