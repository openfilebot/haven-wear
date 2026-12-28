package haven.wear.settings

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which networks the watch checks gates on. On by default: a testnet deployment (rabdi) has all
 * its gates on Sepolia, and [HavenChain.mainnets] alone would hide every one of them. Turn it off
 * when pointed at a mainnet Arkiv so testnet gates stop appearing.
 *
 * This only filters discovery and balance reads — a gate that names a testnet still parses and
 * still shows its chain label; it just isn't looked up while the toggle is off.
 */
@Singleton
class ChainSettings @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    private val _includeTestnets = MutableStateFlow(prefs.getBoolean(KEY_INCLUDE_TESTNETS, true))
    val includeTestnets: StateFlow<Boolean> = _includeTestnets.asStateFlow()

    private val _allowWatchSpeaker = MutableStateFlow(prefs.getBoolean(KEY_ALLOW_SPEAKER, false))
    val allowWatchSpeaker: StateFlow<Boolean> = _allowWatchSpeaker.asStateFlow()

    fun setIncludeTestnets(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INCLUDE_TESTNETS, enabled).apply()
        _includeTestnets.value = enabled
    }

    fun setAllowWatchSpeaker(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_SPEAKER, enabled).apply()
        _allowWatchSpeaker.value = enabled
    }

    private companion object {
        const val KEY_INCLUDE_TESTNETS = "include_testnets"
        const val KEY_ALLOW_SPEAKER = "allow_watch_speaker"
    }
}
