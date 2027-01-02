package haven.wear.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.library.Access
import haven.wear.library.Track
import haven.wear.ui.theme.HavenColors
import java.math.BigDecimal

/**
 * One song or album row. Unlocked rows show cover, title, artist and runtime; locked rows overlay
 * a subtle lock badge on the cover and state the exact missing or required token balance.
 */
@Composable
fun TransformingLazyColumnItemScope.TrackRow(
    track: Track,
    art: Bitmap?,
    spec: TransformationSpec,
    onClick: () -> Unit,
    isCurrent: Boolean = false,
) {
    val locked = !track.isPlayable
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        transformation = SurfaceTransformation(spec),
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = {
            Box(contentAlignment = Alignment.BottomEnd) {
                Cover(seed = track.id, title = track.title, art = art, size = 32.dp)
                if (locked) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .background(HavenColors.Black.copy(alpha = 0.85f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Glyphs.Lock,
                            contentDescription = "Locked",
                            tint = HavenColors.Ember,
                            modifier = Modifier.size(10.dp),
                        )
                    }
                }
            }
        },
        secondaryLabel = {
            Text(
                text = accessLine(track) ?: openSubtitle(track),
                maxLines = if (locked) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                color = when {
                    isCurrent -> HavenColors.Ember
                    locked -> HavenColors.Ember
                    else -> HavenColors.Muted
                },
            )
        },
    ) {
        Text(
            text = track.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = when {
                isCurrent -> HavenColors.Ember
                locked -> HavenColors.Muted
                else -> HavenColors.Ink
            },
        )
    }
}

/** A row that opens a list: glyph, label, count/detail. */
@Composable
fun TransformingLazyColumnItemScope.NavRow(
    label: String,
    glyph: androidx.compose.ui.graphics.vector.ImageVector,
    spec: TransformationSpec,
    onClick: () -> Unit,
    detail: String? = null,
    tint: Color = HavenColors.Ember,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        transformation = SurfaceTransformation(spec),
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = { Icon(glyph, contentDescription = null, modifier = Modifier.size(22.dp), tint = tint) },
        secondaryLabel = detail?.let { { Text(it, color = HavenColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    ) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun openSubtitle(track: Track): String {
    val dur = track.durationLabel
    return if (dur != null) "${track.artistName} · $dur" else track.artistName
}

fun accessLine(track: Track): String? = when (val a = track.access) {
    Access.Open -> null
    is Access.NeedsMore -> {
        val sym = a.symbol ?: "tokens"
        if (a.held.signum() > 0 && a.shortfall.signum() > 0) {
            "${a.shortfall.pretty()} $sym short\n${a.required.pretty()} required"
        } else {
            "Hold ${a.required.pretty()} $sym"
        }
    }
    is Access.Drip -> "Premiere · ${(a.progress * 100).toInt()}% of ${a.required} ETH"
}

fun BigDecimal.pretty(): String {
    val plain = stripTrailingZeros()
    return if (plain.scale() <= 0) "%,d".format(plain.toBigInteger()) else plain.setScale(minOf(plain.scale(), 4), java.math.RoundingMode.DOWN).toPlainString()
}
