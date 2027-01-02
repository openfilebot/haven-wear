package haven.wear.ui.player

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.google.android.horologist.media.ui.material3.screens.player.PlayerScreen
import haven.wear.playback.AudioChapter
import haven.wear.playback.NowPlaying
import haven.wear.playback.chapterIndexAt
import haven.wear.ui.components.Glyphs
import haven.wear.ui.components.ProgressRing
import haven.wear.ui.components.averageColor
import haven.wear.ui.components.coverColors
import haven.wear.ui.theme.HavenColors
import kotlinx.coroutines.delay

/**
 * Now Playing: album-tinted radial glow, marquee title & artist, chapter pill for merged albums,
 * real-time unlock/buffering spinner, explicit error retry, and crown volume control.
 */
@Composable
fun NowPlayingScreen(
    state: NowPlaying,
    art: Bitmap?,
    positionMs: () -> Long,
    onTogglePlay: () -> Unit,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onQueue: () -> Unit,
    onLibrary: () -> Unit,
    chapters: List<AudioChapter> = emptyList(),
    onChapters: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (state.isEmpty && state.queue.isEmpty() && !state.waitingForOutput &&
        !state.isBuffering && state.error == null
    ) {
        Column(
            modifier = modifier.fillMaxSize().background(HavenColors.Black),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Icon(Glyphs.Note, contentDescription = null, tint = HavenColors.Ember, modifier = Modifier.size(24.dp))
            Text("Not playing", style = MaterialTheme.typography.titleMedium, color = HavenColors.Ink)
            Button(onClick = onLibrary, modifier = Modifier.fillMaxWidth(0.74f)) {
                Text("Open library", Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
        }
        return
    }

    var progress by remember { mutableFloatStateOf(0f) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var chapterIndex by remember { mutableIntStateOf(-1) }
    LaunchedEffect(state.mediaId, state.isPlaying, state.durationMs, chapters) {
        while (true) {
            val position = positionMs().coerceAtLeast(0L)
            elapsedMs = position
            progress = if (state.durationMs > 0) (position.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
            chapterIndex = chapterIndexAt(chapters, position)
            if (!state.isPlaying) break
            delay(500)
        }
    }

    val glowTarget = when {
        art != null -> remember(art) { art.averageColor() }
        state.mediaId != null -> coverColors(state.mediaId).first
        else -> HavenColors.Black
    }
    val glow by animateColorAsState(glowTarget, animationSpec = tween(700), label = "glow")

    val chapterLabel = chapters.getOrNull(chapterIndex)?.let { ch ->
        nowPlayingChapter(chapterIndex, chapters.size, ch.title)
    }

    PlayerScreen(
        modifier = modifier,
        background = {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(listOf(glow.copy(alpha = 0.45f), Color.Black), radius = 520f),
                ),
            )
        },
        mediaDisplay = {
            MediaText(
                state = state,
                elapsedMs = elapsedMs,
                chapterTitle = chapterLabel,
                onChapters = onChapters?.takeIf { chapters.isNotEmpty() },
                onRetry = onRetry,
            )
        },
        controlButtons = {
            Transport(
                state = state,
                progress = { progress },
                onTogglePlay = if (state.error != null) onRetry else onTogglePlay,
                onNext = onNext,
                onPrevious = onPrevious,
            )
        },
        buttons = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallToggle(Glyphs.Shuffle, shuffleLabel(state.shuffle), state.shuffle, enabled = !state.isEmpty, onClick = onShuffle)
                SmallToggle(Glyphs.Queue, queueHeading(state.shuffle), active = false, enabled = state.queue.size > 1, onClick = onQueue)
                SmallToggle(
                    glyph = if (state.repeatMode == Player.REPEAT_MODE_ONE) Glyphs.RepeatOne else Glyphs.Repeat,
                    label = repeatLabel(state.repeatMode),
                    active = state.repeatMode != Player.REPEAT_MODE_OFF,
                    enabled = !state.isEmpty,
                    onClick = onRepeat,
                )
            }
        },
    )
}

@Composable
private fun MediaText(
    state: NowPlaying,
    elapsedMs: Long,
    chapterTitle: String?,
    onChapters: (() -> Unit)?,
    onRetry: () -> Unit,
) {
    // The whole metadata block is a stationary target, even when the title scrolls.
    val chapterAction = if (onChapters != null && chapterTitle != null &&
        !state.isEmpty && !state.waitingForOutput && state.error == null
    ) {
        Modifier.clickable(onClickLabel = "Show chapters", role = Role.Button, onClick = onChapters)
    } else {
        Modifier
    }
    Column(
        Modifier.fillMaxWidth().then(chapterAction).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            state.isEmpty -> {
                Text("Not playing", style = MaterialTheme.typography.titleMedium, color = HavenColors.Ink)
                Text("Swipe left for library", style = MaterialTheme.typography.bodySmall, color = HavenColors.Muted)
            }
            state.waitingForOutput -> {
                Icon(Glyphs.Headphones, contentDescription = null, tint = HavenColors.Ember, modifier = Modifier.size(18.dp))
                Text(
                    "Connect headphones",
                    style = MaterialTheme.typography.titleSmall,
                    color = HavenColors.Ink,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "Or enable Watch speaker in Settings",
                    style = MaterialTheme.typography.bodyExtraSmall,
                    color = HavenColors.Muted,
                    textAlign = TextAlign.Center,
                )
            }
            state.error != null -> {
                Text(
                    state.title.orEmpty().ifBlank { "Untitled" },
                    style = MaterialTheme.typography.labelMedium,
                    color = HavenColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    state.error,
                    style = MaterialTheme.typography.bodyExtraSmall,
                    color = HavenColors.Warning,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HavenColors.SurfaceHigh)
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Text("Tap to retry", style = MaterialTheme.typography.labelSmall, color = HavenColors.Ember)
                }
            }
            else -> {
                Text(
                    state.title.orEmpty().ifBlank { "Untitled" },
                    style = MaterialTheme.typography.titleMedium,
                    color = HavenColors.Ink,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1500),
                )
                if (state.isBuffering) {
                    Text("Unlocking & streaming…", style = MaterialTheme.typography.bodySmall, color = HavenColors.Ember)
                } else {
                    // Measure the clock first. A long artist name can yield space, but
                    // the elapsed time must remain readable without waiting for a scroll.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                            Text(
                                artist,
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.bodySmall,
                                color = HavenColors.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.durationMs > 0) {
                            Text(
                                playbackClock(elapsedMs, state.durationMs),
                                modifier = Modifier.padding(start = if (state.artist.isNullOrBlank()) 0.dp else 4.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = HavenColors.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (chapterTitle != null) {
                    Text(
                        chapterTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = HavenColors.Ember,
                        maxLines = 1,
                        modifier = Modifier
                            .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1500),
                    )
                }
            }
        }
    }
}

@Composable
private fun Transport(
    state: NowPlaying,
    progress: () -> Float,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious, enabled = state.hasPrevious) {
            Icon(Glyphs.Previous, contentDescription = "Previous", modifier = Modifier.size(26.dp))
        }
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            if (state.isBuffering) {
                CircularProgressIndicator(modifier = Modifier.fillMaxSize(), strokeWidth = 3.dp)
            } else {
                ProgressRing(progress = progress, stroke = 3.dp)
            }
            FilledIconButton(
                onClick = onTogglePlay,
                enabled = !state.isEmpty,
                modifier = Modifier.size(52.dp),
            ) {
                val icon = when {
                    state.error != null -> Glyphs.Refresh
                    state.isPlaying || state.isBuffering -> Glyphs.Pause
                    else -> Glyphs.Play
                }
                val label = when {
                    state.error != null -> "Retry"
                    state.isPlaying || state.isBuffering -> "Pause"
                    else -> "Play"
                }
                Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp))
            }
        }
        IconButton(onClick = onNext, enabled = state.hasNext) {
            Icon(Glyphs.Next, contentDescription = "Next", modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun SmallToggle(
    glyph: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp),
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (active) HavenColors.Ember else HavenColors.Muted,
        ),
    ) {
        Icon(glyph, contentDescription = label, modifier = Modifier.size(20.dp))
    }
}

internal fun nowPlayingChapter(index: Int, count: Int, title: String): String =
    if (title.isBlank()) "Chapter ${index + 1} of $count" else "${index + 1}/$count · $title"

internal fun shuffleLabel(enabled: Boolean) = if (enabled) "Shuffle on" else "Shuffle off"

internal fun repeatLabel(mode: Int) = when (mode) {
    Player.REPEAT_MODE_ONE -> "Repeat one"
    Player.REPEAT_MODE_ALL -> "Repeat all"
    else -> "Repeat off"
}

internal fun playbackClock(elapsedMs: Long, durationMs: Long): String =
    "${formatClock(elapsedMs)} / ${formatClock(durationMs)}"

private fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val sec = totalSec % 60
    val min = (totalSec / 60) % 60
    val hr = totalSec / 3600
    return if (hr > 0) {
        "$hr:${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    } else {
        "$min:${sec.toString().padStart(2, '0')}"
    }
}
