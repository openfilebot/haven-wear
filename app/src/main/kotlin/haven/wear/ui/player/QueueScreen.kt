package haven.wear.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.playback.NowPlaying
import haven.wear.ui.components.Cover
import haven.wear.ui.components.Glyphs
import haven.wear.ui.theme.HavenColors

internal fun queueHeading(shuffle: Boolean) = if (shuffle) "Queue · Shuffle on" else "Up next"

internal fun queueDetail(index: Int, count: Int, current: Boolean, artist: String): String {
    val position = "${index + 1}/$count"
    return when {
        current -> "$position · Current"
        artist.isBlank() -> position
        else -> "$position · $artist"
    }
}

/** The controller gives us playlist order, not shuffled playback order. */
@Composable
fun QueueScreen(state: NowPlaying, art: Map<String, Bitmap>, onBack: () -> Unit, onSkipTo: (Int) -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    // Open on the playing song, not the top of a long queue.
    androidx.compose.runtime.LaunchedEffect(state.queue.isNotEmpty()) {
        if (state.queueIndex > 0 && state.queueIndex in state.queue.indices) {
            listState.scrollToItem(state.queueIndex + 1)
        }
    }
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = listState) { padding ->
        TransformingLazyColumn(state = listState, contentPadding = padding) {
            item {
                ListHeader(modifier = Modifier.transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(if (state.queue.isEmpty()) "Queue empty" else queueHeading(state.shuffle))
                }
            }
            if (state.queue.isEmpty()) {
                item { Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Back to player") } }
            }
            itemsIndexed(state.queue, key = { index, entry -> "$index:${entry.mediaId}" }) { index, entry ->
                val current = index == state.queueIndex
                val artwork = art[entry.mediaId]
                Button(
                    onClick = { onSkipTo(index) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).semantics { selected = current },
                    transformation = SurfaceTransformation(spec),
                    colors = if (current) ButtonDefaults.filledTonalButtonColors(contentColor = HavenColors.Ember) else ButtonDefaults.filledTonalButtonColors(),
                    icon = if (artwork == null) null else {
                        { Cover(seed = entry.mediaId, title = entry.title, art = artwork, size = 30.dp) }
                    },
                    secondaryLabel = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (current && state.shuffle) {
                                Icon(
                                    Glyphs.Shuffle,
                                    contentDescription = "Shuffle on",
                                    modifier = Modifier.size(14.dp),
                                    tint = HavenColors.Ember,
                                )
                            }
                            Text(
                                queueDetail(index, state.queue.size, current, entry.artist),
                                maxLines = if (current) 2 else 1,
                                overflow = TextOverflow.Ellipsis,
                                color = HavenColors.Muted,
                            )
                        }
                    },
                ) {
                    Text(entry.title.ifBlank { "Untitled" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
