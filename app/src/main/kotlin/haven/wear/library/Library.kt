package haven.wear.library

import haven.mobile.core.collections.Holding
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaItem
import java.math.BigDecimal
import java.math.BigInteger

/** One playable-or-not song, with everything the library screens need to decide how to show it. */
data class Track(
    val item: MediaItem,
    val access: Access,
    /** Gate key (`chain:token`) of the collection it belongs to; null for ungated items. */
    val collectionKey: String?,
) {
    val id: String get() = item.id
    val title: String get() = item.title.ifBlank { "Untitled" }
    val artistKey: String
        get() = (item.creatorHandle?.takeIf { it.isNotBlank() }
            ?: inferArtistFromTitle(item.title)
            ?: item.creatorAddress
            ?: item.owner).lowercase()
    val artistName: String
        get() = item.creatorHandle?.takeIf { it.isNotBlank() }
            ?: inferArtistFromTitle(item.title)
            ?: shortAddress(item.owner)
    val pieceCid: String? get() = item.pieceRef?.pieceCid
    val isPlayable: Boolean get() = access is Access.Open

    val durationLabel: String?
        get() = item.durationSeconds?.takeIf { it > 0 }?.let(::formatDuration)
}

/**
 * Whether this watch can open a track right now. Decided from public data (balances, the canister's
 * market-cap read) so the library can say "not yet" without asking the canister for a key it would
 * refuse. The signed unlock remains the authority: [Open] is a prediction, not a promise.
 */
sealed interface Access {
    data object Open : Access

    /** Below the gate's threshold. Amounts are whole units (tokens, or items for a collection). */
    data class NeedsMore(val required: BigDecimal, val held: BigDecimal, val symbol: String?) : Access {
        val shortfall: BigDecimal
            get() = (required - held).max(BigDecimal.ZERO).stripTrailingZeros()
    }

    /** A drip stage: opens when the token's market cap reaches [required] whole reserve units (ETH). */
    data class Drip(val required: BigInteger, val actual: BigInteger?) : Access {
        val progress: Float
            get() = when {
                actual == null || required.signum() <= 0 -> 0f
                else -> (actual.toDouble() / required.toDouble()).coerceIn(0.0, 1.0).toFloat()
            }
    }
}

data class TrackCollection(
    val key: String,
    val title: String,
    val chain: HavenChain?,
    val tracks: List<Track>,
    val holding: Holding? = null,
) {
    val playableCount: Int get() = tracks.count { it.isPlayable }
    val lockedCount: Int get() = tracks.size - playableCount
}

data class Artist(val key: String, val name: String, val tracks: List<Track>) {
    val playableCount: Int get() = tracks.count { it.isPlayable }
}

data class Library(
    val tracks: List<Track>,
    val collectionTitles: Map<String, String>,
    val updatedAtMillis: Long,
    val holdings: Map<String, Holding> = emptyMap(),
) {
    private val byId: Map<String, Track> = tracks.associateBy { it.id }

    fun track(id: String): Track? = byId[id]

    val playableCount: Int by lazy { tracks.count { it.isPlayable } }
    val lockedCount: Int get() = tracks.size - playableCount

    val playableSongs: List<Track> by lazy { songs.filter { it.isPlayable } }

    val collections: List<TrackCollection> by lazy {
        tracks.filter { it.collectionKey != null }
            .groupBy { it.collectionKey!! }
            .map { (key, list) ->
                val holding = holdings[key]
                TrackCollection(
                    key = key,
                    title = collectionTitles[key] ?: holding?.symbol ?: defaultCollectionTitle(key),
                    chain = HavenChain.entries.firstOrNull { key.startsWith(it.aolVariant + ":") },
                    tracks = list.sortedWith(trackOrder),
                    holding = holding,
                )
            }
            .sortedWith(compareByDescending<TrackCollection> { it.playableCount > 0 }.thenBy { it.title.lowercase() })
    }

    val artists: List<Artist> by lazy {
        tracks.groupBy { it.artistKey }
            .map { (key, list) -> Artist(key, list.first().artistName, list.sortedWith(trackOrder)) }
            .sortedWith(compareByDescending<Artist> { it.playableCount > 0 }.thenBy { it.name.lowercase() })
    }

    val songs: List<Track> by lazy { tracks.sortedWith(trackOrder) }

    companion object {
        val EMPTY = Library(emptyList(), emptyMap(), 0L)

        /** Playable first, then lowest required threshold, then title. */
        private val trackOrder = compareByDescending<Track> { it.isPlayable }
            .thenBy { it.item.gate?.threshold ?: 0.0 }
            .thenBy { it.title.lowercase() }
    }
}

fun shortAddress(address: String): String {
    val a = address.trim()
    return if (a.length > 12 && a.startsWith("0x")) "${a.take(6)}…${a.takeLast(4)}" else a
}

private fun defaultCollectionTitle(key: String): String = shortAddress(key.substringAfter(':'))

/** Extracts `"Artist"` from `"Artist - Album (Year)"` when no explicit `creator` handle was published. */
internal fun inferArtistFromTitle(title: String): String? {
    val idx = title.indexOf(" - ")
    if (idx <= 0) return null
    return title.substring(0, idx).trim().takeIf { it.length in 2..48 }
}

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return ""
    val mins = seconds / 60
    val secs = seconds % 60
    val hours = mins / 60
    return when {
        hours > 0 -> "${hours}h ${mins % 60}m"
        mins >= 10 -> "$mins min"
        else -> "$mins:${secs.toString().padStart(2, '0')}"
    }
}

/** True for sealed v4 drip stages. */
internal val MediaItem.isDrip: Boolean
    get() = (encryptionMetadata as? GateMetadata.Sealed)?.isMarketCapDrip == true
