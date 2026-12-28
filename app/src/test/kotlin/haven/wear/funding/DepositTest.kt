package haven.wear.funding

import haven.mobile.core.collections.Holding
import haven.mobile.core.domain.TokenGate
import haven.mobile.core.domain.TokenStandard
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

class DepositTest {

    private val owner = "0x1111111111111111111111111111111111111111"
    private val token = "0x2222222222222222222222222222222222222222"

    private fun gate(
        chain: String = "BaseMainnet",
        standard: TokenStandard = TokenStandard.ERC20,
        threshold: Double = 10.0,
    ) = TokenGate(chain = chain, tokenAddress = token, threshold = threshold, tokenStandard = standard)

    @Test
    fun `erc20 link carries contract network and missing amount`() {
        // gate_threshold is already base units: 10_000_000 is 10 USDC at 6 decimals, 3 held → 7 missing.
        val deposit = Deposit(
            gate = gate(threshold = 10_000_000.0),
            owner = owner,
            reading = Holding(BigInteger("3000000"), 6, "USDC"),
        )
        assertEquals(
            "ethereum:$token@8453/transfer?address=$owner&uint256=7000000",
            deposit.link,
        )
    }

    @Test
    fun `missing never drops below one base unit`() {
        val deposit = Deposit(
            gate = gate(threshold = 1_000_000.0),
            owner = owner,
            reading = Holding(BigInteger("2000000"), 6, "USDC"),
        )
        assertEquals(
            "ethereum:$token@8453/transfer?address=$owner&uint256=1",
            deposit.link,
        )
    }

    @Test
    fun `collection link is the bare address on its network`() {
        val deposit = Deposit(
            gate = gate(standard = TokenStandard.ERC721, threshold = 1.0),
            owner = owner,
            reading = Holding(BigInteger.ONE, null, null),
        )
        assertEquals("ethereum:$owner@8453", deposit.link)
    }

    @Test
    fun `unreadable chain falls back to the address alone`() {
        val deposit = Deposit(gate = gate(chain = "not-a-chain"), owner = owner)
        assertEquals(owner, deposit.link)
    }

    @Test
    fun `erc20 without a reading yet still prefills contract and address`() {
        val deposit = Deposit(gate = gate(), owner = owner)
        // No decimals yet → no amount, but the token and network still make the send one tap.
        assertEquals("ethereum:$token@8453/transfer?address=$owner", deposit.link)
    }

    @Test
    fun `already satisfied deposit omits dummy 1-unit prefill in qrTransferLink and tracks tiers`() {
        val tiers = listOf(UnlockTier(10_000.0, 6), UnlockTier(1_000_000.0, 16))
        val partial = Deposit(
            gate = gate(threshold = 1_000_000.0),
            owner = owner,
            reading = Holding(BigInteger("50000"), 6, "USDC"),
            initialBalance = BigInteger("50000"),
            tiers = tiers,
            totalTracks = 16,
        )
        assertEquals(false, partial.isSatisfied)
        assertEquals(6, partial.unlockedTracks)
        assertEquals("0.95", partial.shortfallWhole?.toPlainString())
        assertEquals(
            "ethereum:$token@8453/transfer?address=$owner&uint256=950000",
            partial.qrTransferLink,
        )

        val full = partial.copy(
            reading = Holding(BigInteger("1500000"), 6, "USDC"),
            arrived = true,
        )
        assertEquals(true, full.isSatisfied)
        assertEquals(16, full.unlockedTracks)
        assertEquals("0", full.shortfallWhole?.toPlainString())
        assertEquals("1.45", full.receivedWhole?.toPlainString())
        assertEquals("ethereum:$token@8453/transfer?address=$owner", full.qrTransferLink)
    }
}
