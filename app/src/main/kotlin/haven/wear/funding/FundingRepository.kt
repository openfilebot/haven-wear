package haven.wear.funding

import haven.mobile.core.arkiv.ArkivClient
import haven.mobile.core.collections.GateAccessChecker
import haven.mobile.core.collections.Holding
import haven.mobile.core.collections.gateKeyOrNull
import haven.mobile.core.collections.requiredUnits
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.TokenGate
import haven.mobile.core.domain.TokenStandard
import haven.mobile.core.domain.havenChain
import haven.wear.di.AppScope
import haven.wear.library.LibraryRepository
import haven.wear.library.shortAddress
import haven.wear.settings.ChainSettings
import haven.wear.wallet.WatchWallet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal
import java.math.BigInteger
import javax.inject.Inject
import javax.inject.Singleton

/** One threshold tier among the audio items gated on a token contract. */
data class UnlockTier(
    val threshold: Double,
    /** Total audio tracks unlocked once this tier's threshold is met. */
    val cumulativeTracks: Int,
)

/**
 * Live funding & balance watch state for one gating token contract on this watch's wallet.
 *
 * Keeps [initialBalance] from the first balance observation so an already-funded wallet shows its
 * real balance and unlock status cleanly instead of flashing the QR code and hiding behind
 * `"It's here."`. [arrived] only fires when new tokens actually land on-chain during the session.
 */
data class Deposit(
    val gate: TokenGate,
    val owner: String,
    /** Latest balance read. Null until the first successful `balanceOf`. */
    val reading: Holding? = null,
    /** Balance when this watch session started, used to detect newly arrived transfers. */
    val initialBalance: BigInteger? = null,
    /** The last RPC read failed; any earlier [reading] still stands. */
    val trouble: Boolean = false,
    /** True only when [reading]'s balance has increased above [initialBalance] during this session. */
    val arrived: Boolean = false,
    /** True while an RPC `balanceOf` check is actively in flight. */
    val checking: Boolean = false,
    val tiers: List<UnlockTier> = emptyList(),
    val totalTracks: Int = 0,
) {
    val chain: HavenChain? get() = gate.havenChain()

    /** Threshold in base units; null until the first successful `balanceOf`. */
    val needed: BigInteger?
        get() = reading?.let { requiredUnits(gate.threshold) }

    /** Missing base units for EIP-681 prefill (clamped to >= 1 base unit for transfer link syntax). */
    val missing: BigInteger?
        get() = needed?.let { (it - (reading?.balance ?: BigInteger.ZERO)).max(BigInteger.ONE) }

    /** True when the wallet already holds enough to satisfy [gate.threshold]. */
    val isSatisfied: Boolean
        get() {
            val n = needed ?: return false
            val bal = reading?.balance ?: return false
            return bal >= n
        }

    /** True exact shortfall in base units (0 when already satisfied). */
    val shortfallBase: BigInteger?
        get() = needed?.let { (it - (reading?.balance ?: BigInteger.ZERO)).max(BigInteger.ZERO) }

    /** True exact shortfall in whole human units (0 when already satisfied). */
    val shortfallWhole: BigDecimal?
        get() = reading?.let { r -> shortfallBase?.let { r.unitsOf(it).stripTrailingZeros() } }

    /** Amount newly received during this watch session, in whole units, when [arrived] is true. */
    val receivedWhole: BigDecimal?
        get() {
            val r = reading ?: return null
            val base = initialBalance ?: return null
            if (r.balance <= base) return null
            return r.unitsOf(r.balance - base).stripTrailingZeros()
        }

    /** How many audio tracks on this token are currently unlocked by [reading]. */
    val unlockedTracks: Int
        get() {
            val r = reading ?: return 0
            if (tiers.isEmpty()) return if (isSatisfied) totalTracks else 0
            return tiers.lastOrNull { r.meets(it.threshold) }?.cumulativeTracks ?: 0
        }

    /**
     * Canonical EIP-681 transfer URI with missing amount prefilled.
     * Kept exact for EIP-681 wallet scanners and unit tests.
     */
    val link: String
        get() {
            val network = chain?.chainId
            val amount = missing
            return when {
                gate.tokenStandard == TokenStandard.ERC20 && network != null ->
                    "ethereum:${gate.tokenAddress}@$network/transfer?address=$owner" +
                        (amount?.let { "&uint256=$it" } ?: "")
                network != null -> "ethereum:$owner@$network"
                else -> owner
            }
        }

    /**
     * Practical QR payload for UI: when already satisfied, omits `&uint256=1` so scanning to top
     * up more doesn't prefill `0.000001` tokens in the phone wallet.
     */
    val qrTransferLink: String
        get() {
            if (!isSatisfied) return link
            val network = chain?.chainId
            return when {
                gate.tokenStandard == TokenStandard.ERC20 && network != null ->
                    "ethereum:${gate.tokenAddress}@$network/transfer?address=$owner"
                network != null -> "ethereum:$owner@$network"
                else -> owner
            }
        }
}

/** One audio-gating token contract on a readable chain, with its live balance and tier breakdown. */
data class FundableGate(
    val key: String,
    val title: String,
    val chainLabel: String,
    val balanceLabel: String,
    val unlockLabel: String,
    val detail: String,
    /** Strictest threshold gate for this token, so funding to it opens every track on this token. */
    val gate: TokenGate,
    val holding: Holding? = null,
    val tiers: List<UnlockTier> = emptyList(),
    val unlockedTracks: Int = 0,
    val totalTracks: Int = 0,
) {
    val isFullyUnlocked: Boolean
        get() = holding != null && holding.meets(gate.threshold)
}

@Singleton
class FundingRepository @Inject constructor(
    private val arkiv: ArkivClient,
    private val access: GateAccessChecker,
    private val wallet: WatchWallet,
    private val library: LibraryRepository,
    private val chainSettings: ChainSettings,
    @AppScope private val scope: CoroutineScope,
) {
    private val _deposit = MutableStateFlow<Deposit?>(null)
    val deposit: StateFlow<Deposit?> = _deposit.asStateFlow()

    private var watching: Job? = null
    private val nudge = Channel<Unit>(Channel.CONFLATED)

    /**
     * Every token contract that gates audio on Arkiv (excluding ERC-1155 and video-only spam gates),
     * enriched with live wallet balance and multi-tier track unlock counts (e.g. `0.01 USDC` for 6
     * albums, `1 USDC` for all 16 albums).
     */
    suspend fun fundableGates(): List<FundableGate> {
        val address = wallet.address.value ?: wallet.ensureCreated()
        val chains = activeChains()

        val audioItems = arkiv.listAudioMedia(chains).getOrNull()
            ?: library.library.value?.tracks?.map { it.item }.orEmpty()

        // Pair each gated audio item with its contract key so we count exact tracks per tier.
        val gatedAudio = audioItems.mapNotNull { item ->
            val gate = item.gate?.takeIf { it.tokenStandard != TokenStandard.ERC1155 } ?: return@mapNotNull null
            val key = gate.gateKeyOrNull() ?: return@mapNotNull null
            Triple(key, gate, item.id)
        }

        // Fall back to general gate discovery only when no audio items exist yet.
        val fallbackGates = if (gatedAudio.isEmpty()) {
            arkiv.discoverGates(chains).getOrDefault(emptyList())
                .filter { it.tokenStandard != TokenStandard.ERC1155 }
                .mapNotNull { g -> g.gateKeyOrNull()?.let { Triple(it, g, "") } }
        } else {
            emptyList()
        }

        val entries = gatedAudio + fallbackGates
        if (entries.isEmpty()) return emptyList()

        val allGates = entries.map { it.second }
        val holdings = access.holdings(address, allGates, chains)
        if (holdings.isNotEmpty()) {
            library.updateHoldings(holdings)
        }

        return entries.groupBy { it.first }
            .mapNotNull { (key, group) ->
                val gatesInGroup = group.map { it.second }
                val maxGate = gatesInGroup.maxByOrNull { it.threshold } ?: return@mapNotNull null
                val chain = maxGate.havenChain() ?: return@mapNotNull null
                val holding = holdings[key]
                val symbol = holding?.symbol
                val displaySymbol = symbol ?: shortAddress(maxGate.tokenAddress)

                val trackThresholds = group.filter { it.third.isNotEmpty() }
                    .distinctBy { it.third }
                    .map { it.second.threshold }
                    .sorted()
                val totalTracks = trackThresholds.size
                val tiers = trackThresholds
                    .distinct()
                    .map { t -> UnlockTier(threshold = t, cumulativeTracks = trackThresholds.count { it <= t }) }

                val unlockedTracks = if (holding == null) {
                    0
                } else if (totalTracks > 0) {
                    trackThresholds.count { holding.meets(it) }
                } else if (holding.meets(maxGate.threshold)) {
                    1
                } else {
                    0
                }

                val heldText = holding?.let {
                    "${formatAmount(it.wholeUnits)} ${symbol ?: ""}".trim()
                } ?: "—"
                val maxReqText = holding?.let {
                    "${formatAmount(it.requiredWhole(maxGate.threshold))} ${symbol ?: ""}".trim()
                }
                val fullyUnlocked = holding != null && holding.meets(maxGate.threshold)

                val balanceLabel = if (holding != null) "Have $heldText" else "${chain.label} · balance unavailable"
                val unlockLabel = when {
                    totalTracks > 0 && fullyUnlocked ->
                        "All $totalTracks unlocked" + (maxReqText?.let { " (min $it)" } ?: "")
                    totalTracks > 0 && unlockedTracks > 0 ->
                        "$unlockedTracks/$totalTracks open · need ${maxReqText ?: "more"} for all"
                    totalTracks > 0 && tiers.size > 1 && holding != null -> {
                        val minReq = formatAmount(holding.requiredWhole(tiers.first().threshold))
                        val maxReq = formatAmount(holding.requiredWhole(tiers.last().threshold))
                        "0/$totalTracks open · $minReq–$maxReq ${symbol ?: ""}".trim()
                    }
                    totalTracks > 0 ->
                        "0/$totalTracks open" + (maxReqText?.let { " · need $it" } ?: "")
                    fullyUnlocked -> "Unlocked · $heldText"
                    else -> listOfNotNull(chain.label, maxReqText?.let { "need $it" }).joinToString(" · ")
                }

                FundableGate(
                    key = key,
                    title = displaySymbol,
                    chainLabel = chain.label,
                    balanceLabel = balanceLabel,
                    unlockLabel = unlockLabel,
                    detail = "$balanceLabel · $unlockLabel",
                    gate = maxGate,
                    holding = holding,
                    tiers = tiers,
                    unlockedTracks = unlockedTracks,
                    totalTracks = totalTracks,
                )
            }
            .sortedWith(
                compareBy<FundableGate> { it.isFullyUnlocked }
                    .thenByDescending { it.totalTracks }
                    .thenBy { it.title.lowercase() },
            )
    }

    /**
     * Watches [fundable]'s contract on this watch's wallet.
     *
     * Optional [targetThresholdOverride] lets a single locked track open funding targeted at that
     * specific track's threshold while still keeping the full tier list visible.
     */
    fun watchFor(fundable: FundableGate, targetThresholdOverride: Double? = null) {
        val targetGate = if (targetThresholdOverride != null && targetThresholdOverride > 0.0) {
            fundable.gate.copy(threshold = targetThresholdOverride)
        } else {
            fundable.gate
        }
        watchGate(
            gateKey = fundable.key,
            gate = targetGate,
            seedHolding = fundable.holding,
            tiers = fundable.tiers,
            totalTracks = fundable.totalTracks,
        )
    }

    /** Compatibility entry point for watching a bare [TokenGate]. */
    fun watchFor(gateKey: String, gate: TokenGate) {
        val cachedHolding = library.library.value?.holdings?.get(gateKey)
        watchGate(gateKey, gate, seedHolding = cachedHolding, tiers = emptyList(), totalTracks = 0)
    }

    private fun watchGate(
        gateKey: String,
        gate: TokenGate,
        seedHolding: Holding?,
        tiers: List<UnlockTier>,
        totalTracks: Int,
    ) {
        scope.launch {
            val owner = wallet.address.value ?: wallet.ensureCreated()
            val key = gate.gateKeyOrNull() ?: return@launch
            if (key != gateKey) return@launch
            if (_deposit.value?.gate == gate && _deposit.value?.owner == owner && watching?.isActive == true) {
                nudge.trySend(Unit)
                return@launch
            }
            stopWatching()
            _deposit.value = Deposit(
                gate = gate,
                owner = owner,
                reading = seedHolding,
                initialBalance = seedHolding?.balance,
                checking = true,
                tiers = tiers,
                totalTracks = totalTracks,
            )
            val chain = gate.havenChain() ?: return@launch
            watching = scope.launch {
                var misses = 0
                var lastRefreshedBalance: BigInteger? = seedHolding?.balance
                while (true) {
                    _deposit.value = _deposit.value?.copy(checking = true)
                    val read = runCatching {
                        access.holdings(owner, listOf(gate), setOf(chain))[key]
                    }.getOrElse { if (it is CancellationException) throw it else null }
                    val before = _deposit.value ?: return@launch
                    if (read == null) {
                        misses++
                        _deposit.value = before.copy(trouble = true, checking = false)
                    } else {
                        misses = 0
                        library.updateHoldings(mapOf(key to read))
                        val baseline = before.initialBalance ?: read.balance
                        val newlyArrived = before.arrived || read.balance > baseline
                        _deposit.value = before.copy(
                            reading = read,
                            initialBalance = baseline,
                            trouble = false,
                            arrived = newlyArrived,
                            checking = false,
                        )
                        if (read.balance != lastRefreshedBalance && (read.balance > baseline || lastRefreshedBalance == null)) {
                            lastRefreshedBalance = read.balance
                            if (read.balance > baseline) {
                                scope.launch { library.refresh() }
                            }
                        }
                    }
                    val waitMs = WAITS[misses.coerceAtMost(WAITS.lastIndex)]
                    withTimeoutOrNull(waitMs) { nudge.receive() }
                }
            }
        }
    }

    /** Triggers an immediate balance re-read on the active [deposit] without waiting for the poll timer. */
    fun checkNow() {
        nudge.trySend(Unit)
    }

    fun stopWatching() {
        watching?.cancel()
        watching = null
        _deposit.value = null
    }

    private fun activeChains(): Set<HavenChain> =
        if (chainSettings.includeTestnets.value) HavenChain.entries.toSet() else HavenChain.mainnets.toSet()

    private companion object {
        val WAITS = longArrayOf(4_000L, 6_000L, 10_000L, 15_000L)

        fun formatAmount(value: BigDecimal): String {
            val plain = value.stripTrailingZeros()
            return if (plain.scale() <= 0) {
                plain.toBigInteger().toString()
            } else {
                plain.setScale(minOf(plain.scale(), 4), java.math.RoundingMode.DOWN).toPlainString()
            }
        }
    }
}
