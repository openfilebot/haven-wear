package haven.wear.funding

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
import haven.wear.wallet.WatchWallet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.math.BigInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Watching this watch's address for the token that opens a gate — the wear counterpart of the
 * quest app's `Account.watchFor` / `Deposit`.
 *
 * The QR encodes an EIP-681 transfer link (contract, network, amount already filled in) so a phone
 * wallet opens a prefilled send instead of the bare address. Balances are read with the same
 * `eth_call` batch the library uses — only this one contract, on a widening interval, until the
 * threshold is met. Arrival triggers one library refresh; nothing else polls.
 */
data class Deposit(
    val gate: TokenGate,
    val owner: String,
    /** Latest balance read. Null until the first successful `balanceOf`. */
    val reading: Holding? = null,
    /** The last look failed. What was read before still stands. */
    val trouble: Boolean = false,
    val arrived: Boolean = false,
) {
    val chain: HavenChain? get() = gate.havenChain()

    /** Threshold in base units; null until decimals are known (collections count items instead). */
    val needed: BigInteger?
        get() = reading?.let { requiredUnits(gate.threshold, it.decimals) }

    val missing: BigInteger?
        get() = needed?.let { (it - (reading?.balance ?: BigInteger.ZERO)).max(BigInteger.ONE) }

    /**
     * What a wallet app opens to send exactly this, already filled in (EIP-681). A collection's
     * items each have their own token id nobody here can know, so there it is only the address.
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
}

@Singleton
class FundingRepository @Inject constructor(
    private val access: GateAccessChecker,
    private val wallet: WatchWallet,
    private val library: LibraryRepository,
    @AppScope private val scope: CoroutineScope,
) {
    private val _deposit = MutableStateFlow<Deposit?>(null)
    val deposit: StateFlow<Deposit?> = _deposit.asStateFlow()

    private var watching: Job? = null

    /** Watches [gateKey]'s contract on this watch's address until the threshold is met. */
    fun watchFor(gateKey: String, gate: TokenGate) {
        val owner = wallet.address.value ?: return
        val key = gate.gateKeyOrNull() ?: return
        if (key != gateKey) return
        if (_deposit.value?.gate == gate && _deposit.value?.owner == owner && watching?.isActive == true) return
        stopWatching()
        _deposit.value = Deposit(gate, owner)
        val chain = gate.havenChain() ?: return
        watching = scope.launch {
            var misses = 0
            while (true) {
                val read = runCatching {
                    access.holdings(owner, listOf(gate), setOf(chain))[key]
                }.getOrElse { if (it is CancellationException) throw it else null }
                val before = _deposit.value ?: return@launch
                if (read == null) {
                    misses++
                    _deposit.value = before.copy(trouble = true)
                } else {
                    misses = 0
                    _deposit.value = before.copy(reading = read, trouble = false)
                    val now = _deposit.value ?: return@launch
                    val need = now.needed
                    if (need != null && read.balance >= need) {
                        _deposit.value = now.copy(arrived = true)
                        library.refresh()
                        return@launch
                    }
                }
                delay(WAITS[misses.coerceAtMost(WAITS.lastIndex)])
            }
        }
    }

    fun stopWatching() {
        watching?.cancel()
        watching = null
        _deposit.value = null
    }

    private companion object {
        /** Quick while someone is looking at it, slower each time the node does not answer. */
        val WAITS = longArrayOf(4_000L, 6_000L, 10_000L, 15_000L)
    }
}
