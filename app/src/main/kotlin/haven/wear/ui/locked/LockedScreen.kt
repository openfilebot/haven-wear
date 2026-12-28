package haven.wear.ui.locked

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.ScrollInfoProvider
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import haven.mobile.core.domain.havenChain
import haven.wear.library.Access
import haven.wear.library.Track
import haven.wear.ui.components.Glyphs
import haven.wear.ui.components.ProgressRing
import haven.wear.ui.components.pretty
import haven.wear.ui.theme.HavenColors

/**
 * Why a song won't play yet, your exact current balance on this watch, and a one-tap path to
 * either fund the exact missing token amount or re-check your balance.
 */
@Composable
fun LockedScreen(
    track: Track,
    refreshing: Boolean,
    onFund: () -> Unit,
    onCheckAgain: () -> Unit,
    onPlay: () -> Unit,
) {
    val access = track.access
    val scroll = rememberScrollState()
    val chainName = track.item.gate?.havenChain()?.label
    ScreenScaffold(
        scrollInfoProvider = ScrollInfoProvider(scroll),
        timeText = {},
        edgeButton = {
            when (access) {
                Access.Open -> EdgeButton(onClick = onPlay) { Text("Play") }
                is Access.NeedsMore -> {
                    val sym = access.symbol ?: "tokens"
                    val label = if (access.shortfall.signum() > 0) "Add ${access.shortfall.pretty()} $sym" else "Add $sym"
                    EdgeButton(onClick = onFund) { Text(label) }
                }
                is Access.Drip -> EdgeButton(onClick = onCheckAgain, enabled = !refreshing) {
                    Text(if (refreshing) "Checking…" else "Check again")
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.verticalScroll(scroll).padding(padding).padding(horizontal = 18.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    when (access) {
                        Access.Open -> Icon(
                            Glyphs.Unlock,
                            contentDescription = null,
                            tint = HavenColors.Mint,
                            modifier = Modifier.size(28.dp),
                        )
                        is Access.Drip -> {
                            ProgressRing(progress = { access.progress }, stroke = 4.dp)
                            Text(
                                "${(access.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = HavenColors.Ink,
                            )
                        }
                        is Access.NeedsMore -> Icon(
                            Glyphs.Lock,
                            contentDescription = null,
                            tint = HavenColors.Ember,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                Text(
                    track.title,
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Text(
                    text = listOfNotNull(track.artistName, chainName).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = HavenColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HavenColors.Surface)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (access) {
                        Access.Open -> {
                            Text(
                                "✓ Unlocked & ready to play",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = HavenColors.Mint,
                                textAlign = TextAlign.Center,
                            )
                        }
                        is Access.NeedsMore -> {
                            val sym = access.symbol ?: "tokens"
                            Text(
                                "Required: ${access.required.pretty()} $sym",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = HavenColors.Ink,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                "Your balance: ${access.held.pretty()} $sym",
                                style = MaterialTheme.typography.bodySmall,
                                color = HavenColors.Muted,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                "Missing: ${access.shortfall.pretty()} $sym",
                                style = MaterialTheme.typography.bodySmall,
                                color = HavenColors.Ember,
                                textAlign = TextAlign.Center,
                            )
                        }
                        is Access.Drip -> {
                            Text(
                                access.actual
                                    ?.let { "Premieres at ${access.required} ETH cap\nNow at $it ETH" }
                                    ?: "Premieres at ${access.required} ETH market cap",
                                style = MaterialTheme.typography.bodySmall,
                                color = HavenColors.Ink,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                if (access is Access.NeedsMore) {
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(HavenColors.SurfaceHigh)
                            .clickable(enabled = !refreshing, onClick = onCheckAgain)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Glyphs.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = HavenColors.Muted,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (refreshing) "Checking…" else "Re-check balance",
                                style = MaterialTheme.typography.labelSmall,
                                color = HavenColors.Ink,
                            )
                        }
                    }
                }
            }
        }
    }
}
