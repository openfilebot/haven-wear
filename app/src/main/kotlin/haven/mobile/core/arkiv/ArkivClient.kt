package haven.mobile.core.arkiv

import haven.mobile.core.domain.Community
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.LaunchStage
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.TokenGate

interface ArkivClient {
    /**
     * Items **published by** [owner].
     *
     * Parity with `haven-dapp`'s `fetchAllVideos(ownerAddress)`. A creator sees their own uploads through
     * this, whether or not they still hold the asset they gated on.
     */
    suspend fun listMediaForOwner(
        owner: String,
        pageSize: Int = 20,
        cursor: String? = null,
        atBlock: Long? = null,
    ): Result<ArkivPage<MediaItem>>

    /** Items **gated by** [gate], whoever published them. */
    suspend fun listMediaForCommunity(
        gate: TokenGate,
        pageSize: Int = 20,
        cursor: String? = null,
        atBlock: Long? = null,
    ): Result<ArkivPage<MediaItem>>

    /**
     * Every distinct gate condition recorded on Arkiv, optionally narrowed to [chains].
     *
     * The right-hand side of the intersection that decides what a wallet can read: Arkiv stores what each
     * archive requires, the wallet's holdings say what it has, and the overlap is the library. Without
     * this the app can only ask about gates it already knows of — a bundled roster, or gates the wallet
     * itself published under — and a reader who holds an asset nobody hard-coded sees nothing.
     */
    suspend fun discoverGates(
        chains: Set<HavenChain> = HavenChain.mainnets.toSet(),
    ): Result<List<TokenGate>>

    /**
     * The communities this address has **published under**.
     *
     * `haven-dapp`'s own discovery, which derives gates from entities you own. Kept for parity and for
     * creators; it answers "nothing" for a reader who has never published, which is why
     * [discoverGates] exists.
     */
    suspend fun discoverUserCommunities(address: String): Result<List<Community>>

    /**
     * Every live drip-launch stage on Arkiv, whoever published it.
     *
     * Parity with `haven-dapp`'s `UpcomingDrops`: drip PART entities joined to their SERIES header
     * per `drip_id` (parts carry no title, token or chain of their own), stages past an expiry gap
     * trimmed reader-side. Global discovery — no wallet, no gate membership — so a reader who holds
     * nothing can still find launches to pump.
     */
    suspend fun listLaunches(): Result<List<LaunchStage>>

    suspend fun getMedia(id: String): Result<MediaItem?>

    /**
     * Every active audio [MediaItem] on Arkiv across [chains] (plus ungated audio).
     *
     * Default delegates to [discoverGates] + [listMediaForCommunity] so lightweight test fakes work
     * out of the box; [ArkivClientImpl] overrides with a single indexed `grp` scan so unindexed
     * `gate_token`/`gate_chain` schemas (`haven-full`) return every audio entity with its own
     * per-track threshold intact.
     */
    suspend fun listAudioMedia(
        chains: Set<HavenChain> = HavenChain.mainnets.toSet(),
    ): Result<List<MediaItem>> {
        val gates = discoverGates(chains).getOrElse { return Result.failure(it) }
        val out = LinkedHashMap<String, MediaItem>()
        for (gate in gates) {
            var cursor: String? = null
            var pages = 0
            do {
                val page = listMediaForCommunity(gate, 50, cursor).getOrNull() ?: break
                for (item in page.items) {
                    if (item.kind == MediaKind.AUDIO && item.pieceRef != null) {
                        out.putIfAbsent(item.id, item)
                    }
                }
                cursor = page.nextCursor
            } while (cursor != null && ++pages < 20)
        }
        return Result.success(out.values.toList())
    }
}
