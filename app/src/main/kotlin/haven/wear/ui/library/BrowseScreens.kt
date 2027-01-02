package haven.wear.ui.library

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.library.Artist
import haven.wear.library.Track
import haven.wear.library.TrackCollection
import haven.wear.ui.components.Cover
import haven.wear.ui.components.Glyphs
import haven.wear.ui.components.TrackRow
import haven.wear.ui.components.pretty
import haven.wear.ui.theme.HavenColors

@Composable
fun CollectionsScreen(
    collections: List<TrackCollection>,
    art: Map<String, Bitmap>,
    onOpen: (TrackCollection) -> Unit,
) {
    GroupList(
        title = "Collections",
        entries = collections.map { c ->
            val heldText = c.holding?.let { "${it.wholeUnits.pretty()} ${it.symbol ?: c.title}".trim() }
            GroupEntry(
                key = c.key,
                title = c.title,
                subtitle = "${c.playableCount} of ${c.tracks.size} open",
                context = listOfNotNull(c.chain?.label, heldText).joinToString(" · ").ifEmpty { null },
                art = c.tracks.firstOrNull { art[it.id] != null }?.let { art[it.id] },
            )
        },
        onOpen = { key -> collections.firstOrNull { it.key == key }?.let(onOpen) },
    )
}

@Composable
fun ArtistsScreen(
    artists: List<Artist>,
    art: Map<String, Bitmap>,
    onOpen: (Artist) -> Unit,
) {
    GroupList(
        title = "Artists",
        entries = artists.map { a ->
            GroupEntry(
                key = a.key,
                title = a.name,
                subtitle = "${a.playableCount} of ${a.tracks.size} open",
                titleLines = 2,
                art = a.tracks.firstOrNull { art[it.id] != null }?.let { art[it.id] },
            )
        },
        onOpen = { key -> artists.firstOrNull { it.key == key }?.let(onOpen) },
    )
}

private data class GroupEntry(
    val key: String,
    val title: String,
    val subtitle: String,
    val art: Bitmap?,
    val context: String? = null,
    val titleLines: Int = 1,
)

@Composable
private fun GroupList(title: String, entries: List<GroupEntry>, onOpen: (String) -> Unit) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text(title)
                }
            }
            items(entries, key = { it.key }) { entry ->
                Button(
                    onClick = { onOpen(entry.key) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = if (entry.art == null && (entry.context != null || entry.titleLines > 1)) null else {
                        { Cover(seed = entry.key, title = entry.title, art = entry.art, size = 32.dp) }
                    },
                    secondaryLabel = { Text(entry.subtitle, color = HavenColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                ) {
                    Column {
                        entry.context?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = HavenColors.Ember,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(entry.title, maxLines = entry.titleLines, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * A null seed keeps aggregate lists text-first instead of borrowing one track's cover.
 * Artist and collection lists retain their cover. Play & Shuffle for unlocked
 * tracks (or a Fund Collection button if none are unlocked yet), then every track in order.
 */
@Composable
fun TrackListScreen(
    title: String,
    subtitle: String?,
    seed: String?,
    tracks: List<Track>,
    art: Map<String, Bitmap>,
    currentId: String?,
    onPlay: (Track?) -> Unit,
    onShuffle: () -> Unit,
    onLocked: (Track) -> Unit,
    onFundCollection: (() -> Unit)? = null,
) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val playableCount = tracks.count { it.isPlayable }
    val anyPlayable = playableCount > 0
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (seed != null) {
                        Cover(seed = seed, title = title, art = tracks.firstNotNullOfOrNull { art[it.id] }, size = 48.dp)
                    }
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp, start = 16.dp, end = 16.dp),
                    )
                    val count = when {
                        tracks.isEmpty() -> "No tracks yet"
                        seed == null && onFundCollection == null && playableCount == tracks.size ->
                            if (playableCount == 1) "1 track" else "$playableCount tracks"
                        else -> "$playableCount of ${tracks.size} unlocked"
                    }
                    val meta = listOfNotNull(subtitle, count).joinToString(" · ")
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playableCount == tracks.size && tracks.isNotEmpty()) HavenColors.Mint else HavenColors.Muted,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (anyPlayable) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledIconButton(onClick = { onPlay(null) }) {
                            Icon(Glyphs.Play, contentDescription = "Play", modifier = Modifier.size(24.dp))
                        }
                        FilledTonalIconButton(onClick = onShuffle) {
                            Icon(Glyphs.Shuffle, contentDescription = "Shuffle", modifier = Modifier.size(22.dp))
                        }
                        if (onFundCollection != null && playableCount < tracks.size) {
                            FilledTonalIconButton(onClick = onFundCollection) {
                                Icon(Glyphs.Wallet, contentDescription = "Add unlock tokens", modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            } else if (onFundCollection != null) {
                item {
                    Button(
                        onClick = onFundCollection,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        icon = { Icon(Glyphs.Wallet, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    ) {
                        Text("Add unlock tokens")
                    }
                }
            }
            items(tracks, key = { it.id }) { track ->
                TrackRow(
                    track = track,
                    art = art[track.id],
                    spec = spec,
                    isCurrent = track.id == currentId,
                    onClick = { if (track.isPlayable) onPlay(track) else onLocked(track) },
                )
            }
        }
    }
}
