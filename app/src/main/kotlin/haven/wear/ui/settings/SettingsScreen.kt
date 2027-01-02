package haven.wear.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.BuildConfig
import haven.wear.library.shortAddress
import haven.wear.ui.components.Glyphs
import haven.wear.ui.theme.HavenColors

/**
 * Wallet & balances, audio output preference, test networks, recovery phrase, and manual sync.
 */
@Composable
fun SettingsScreen(
    address: String?,
    refreshing: Boolean,
    includeTestnets: Boolean,
    allowWatchSpeaker: Boolean,
    onAddress: () -> Unit,
    onRecovery: () -> Unit,
    onFund: () -> Unit,
    onRefresh: () -> Unit,
    onToggleTestnets: () -> Unit,
    onToggleSpeaker: () -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text("Settings")
                }
            }
            item {
                Button(
                    onClick = onFund,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = { Icon(Glyphs.Wallet, contentDescription = null, modifier = Modifier.size(18.dp), tint = HavenColors.Ember) },
                    secondaryLabel = { Text("Balances & QR", color = HavenColors.Muted) },
                ) {
                    Text("Unlock tokens")
                }
            }
            item {
                Button(
                    onClick = onAddress,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = { Icon(Glyphs.Qr, contentDescription = null, modifier = Modifier.size(18.dp), tint = HavenColors.Muted) },
                    secondaryLabel = { Text(address?.let(::shortAddress) ?: "Loading…", color = HavenColors.Muted) },
                ) {
                    Text("Address QR")
                }
            }
            item {
                Button(
                    onClick = onToggleSpeaker,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).semantics {
                        role = Role.Switch
                        toggleableState = ToggleableState(allowWatchSpeaker)
                    },
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = {
                        Icon(
                            if (allowWatchSpeaker) Glyphs.Speaker else Glyphs.Headphones,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (allowWatchSpeaker) HavenColors.Mint else HavenColors.Muted,
                        )
                    },
                    secondaryLabel = {
                        Text(
                            if (allowWatchSpeaker) "On · speaker & Bluetooth" else "Off · headphones only",
                            color = if (allowWatchSpeaker) HavenColors.Mint else HavenColors.Muted,
                        )
                    },
                ) {
                    Text("Watch speaker")
                }
            }
            item {
                Button(
                    onClick = onToggleTestnets,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).semantics {
                        role = Role.Switch
                        toggleableState = ToggleableState(includeTestnets)
                    },
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    secondaryLabel = {
                        Text(
                            if (includeTestnets) "On · Sepolia + mainnets" else "Off · mainnets only",
                            color = HavenColors.Muted,
                        )
                    },
                ) {
                    Text("Test networks")
                }
            }
            item {
                Button(
                    onClick = onRecovery,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = { Icon(Glyphs.Lock, contentDescription = null, modifier = Modifier.size(18.dp), tint = HavenColors.Ember) },
                ) {
                    Text("Recovery phrase")
                }
            }
            item {
                Button(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = { Icon(Glyphs.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = HavenColors.Muted) },
                ) {
                    Text(if (refreshing) "Syncing…" else "Refresh music & balances")
                }
            }
            item {
                Text(
                    "Version ${BuildConfig.VERSION_NAME}\nMusic streams and caches automatically on this watch.",
                    style = MaterialTheme.typography.bodyExtraSmall,
                    color = HavenColors.Muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
    }
}
