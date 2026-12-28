package haven.wear.ui.library

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.library.Library
import haven.wear.library.Track
import haven.wear.ui.components.Cover
import haven.wear.ui.components.Glyphs
import haven.wear.ui.components.NavRow
import haven.wear.ui.components.TrackRow
import haven.wear.ui.components.pretty
import haven.wear.ui.theme.HavenColors

/**
 * Library home — the page beside Now Playing.
 *
 * Immediately shows your live token balance & how many tracks are unlocked right at the top,
 * followed by one-tap Shuffle, browse categories, and your music catalog.
 */
@Composable
fun LibraryHome(
    library: Library?,
    refreshing: Boolean,
    lastError: String?,
    art: Map<String, Bitmap>,
    currentId: String?,
    onShuffleAll: () -> Unit,
    onUnlocked: () -> Unit,
    onCollections: () -> Unit,
    onArtists: () -> Unit,
    onSongs: () -> Unit,
    onTrack: (Track) -> Unit,
    onWallet: () -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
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
                    Text("Haven Music")
                }
            }

            val lib = library
            if (lib == null || (lib.tracks.isEmpty() && refreshing)) {
                item {
                    LoadingLibraryCard()
                }
            } else if (lib.tracks.isEmpty()) {
                item {
                    EmptyLibrary(
                        error = lastError,
                        refreshing = refreshing,
                        onWallet = onWallet,
                        onRetry = onRefresh,
                    )
                }
            } else {
                // Live Wallet & Unlock Status Pill — always tells you your balance & unlock count!
                item {
                    val allOpen = lib.playableCount == lib.tracks.size
                    val anyOpen = lib.playableCount > 0
                    val balanceSummary = summarizeHoldings(lib)
                    Button(
                        onClick = onWallet,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        icon = {
                            Icon(
                                imageVector = if (allOpen) Glyphs.Check else Glyphs.Wallet,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (anyOpen) HavenColors.Mint else HavenColors.Ember,
                            )
                        },
                        secondaryLabel = {
                            Text(
                                text = balanceSummary ?: if (allOpen) "Manage wallet & tokens" else "Tap to check balance or add tokens",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (anyOpen) HavenColors.Mint else HavenColors.Ember,
                            )
                        },
                    ) {
                        Text(
                            text = when {
                                refreshing -> "Syncing (${lib.playableCount}/${lib.tracks.size} open)…"
                                allOpen -> "All ${lib.tracks.size} unlocked"
                                anyOpen -> "${lib.playableCount} of ${lib.tracks.size} unlocked"
                                else -> "0 of ${lib.tracks.size} unlocked"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (lib.playableCount > 0) {
                    item {
                        Button(
                            onClick = onShuffleAll,
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                            icon = { Icon(Glyphs.Shuffle, contentDescription = null, modifier = Modifier.size(20.dp)) },
                        ) {
                            Text("Shuffle unlocked (${lib.playableCount})")
                        }
                    }
                }

                if (lib.playableCount in 1 until lib.tracks.size) {
                    item {
                        NavRow(
                            label = "Unlocked",
                            glyph = Glyphs.Unlock,
                            spec = spec,
                            onClick = onUnlocked,
                            detail = "${lib.playableCount} ready to play",
                            tint = HavenColors.Mint,
                        )
                    }
                }

                item {
                    NavRow(
                        label = "All Music",
                        glyph = Glyphs.Note,
                        spec = spec,
                        onClick = onSongs,
                        detail = "${lib.playableCount} open · ${lib.tracks.size} total",
                    )
                }
                item {
                    NavRow(
                        label = "Collections",
                        glyph = Glyphs.Album,
                        spec = spec,
                        onClick = onCollections,
                        detail = count(lib.collections.size),
                    )
                }
                item {
                    NavRow(
                        label = "Artists",
                        glyph = Glyphs.Person,
                        spec = spec,
                        onClick = onArtists,
                        detail = count(lib.artists.size),
                    )
                }

                val featured = if (lib.playableSongs.isNotEmpty()) {
                    lib.playableSongs.take(PREVIEW_COUNT)
                } else {
                    lib.songs.take(PREVIEW_COUNT)
                }
                if (featured.isNotEmpty()) {
                    item {
                        ListHeader(
                            modifier = Modifier.transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                        ) {
                            Text(if (lib.playableSongs.isNotEmpty()) "Ready to play" else "Music catalog")
                        }
                    }
                    items(featured, key = { "featured:" + it.id }) { track ->
                        TrackRow(
                            track = track,
                            art = art[track.id],
                            spec = spec,
                            onClick = { onTrack(track) },
                            isCurrent = track.id == currentId,
                        )
                    }
                }
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                ) {
                    FilledTonalIconButton(onClick = onWallet) {
                        Icon(Glyphs.Wallet, contentDescription = "Wallet & Tokens", modifier = Modifier.size(20.dp))
                    }
                    FilledTonalIconButton(onClick = onRefresh, enabled = !refreshing) {
                        Icon(Glyphs.Refresh, contentDescription = "Refresh", modifier = Modifier.size(20.dp))
                    }
                    FilledTonalIconButton(onClick = onSettings) {
                        Icon(Glyphs.Settings, contentDescription = "Settings", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

private fun summarizeHoldings(library: Library): String? {
    if (library.holdings.isEmpty()) return null
    val parts = library.holdings.entries.mapNotNull { (key, holding) ->
        val sym = holding.symbol ?: library.collectionTitles[key] ?: return@mapNotNull null
        "${holding.wholeUnits.pretty()} $sym"
    }
    if (parts.isEmpty()) return null
    return parts.joinToString(" · ")
}

@Composable
private fun LoadingLibraryCard() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            "Loading music & balances…",
            style = MaterialTheme.typography.bodySmall,
            color = HavenColors.Muted,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun EmptyLibrary(
    error: String?,
    refreshing: Boolean,
    onWallet: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Cover(seed = "haven", title = "♪", art = null, size = 44.dp)
        Text(
            text = if (error != null) "Can't reach network" else "No music found yet",
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp),
        )
        Text(
            text = error ?: "Check your watch connection or open Wallet & Tokens to inspect balances.",
            style = MaterialTheme.typography.bodySmall,
            color = HavenColors.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        Button(
            onClick = onRetry,
            enabled = !refreshing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (refreshing) "Checking…" else "Try again")
        }
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = onWallet,
            colors = ButtonDefaults.filledTonalButtonColors(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Wallet & Tokens")
        }
    }
}

private fun count(n: Int): String? = if (n == 0) null else n.toString()

private const val PREVIEW_COUNT = 8
