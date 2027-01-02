package haven.wear.ui.funding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.ScrollInfoProvider
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.funding.Deposit
import haven.wear.funding.FundableGate
import haven.wear.library.shortAddress
import haven.wear.ui.HavenViewModel
import haven.wear.ui.components.Glyphs
import haven.wear.ui.components.QrCode
import haven.wear.ui.components.pretty
import haven.wear.ui.theme.HavenColors

/**
 * Wallet & Unlock Tokens hub: shows the watch's wallet address, every music-gating token contract,
 * your live balance on each chain, and how many tracks each balance unlocks right now.
 */
@Composable
fun FundPickerScreen(
    address: String?,
    gates: List<FundableGate>,
    loading: Boolean,
    onSelect: (String) -> Unit,
    onShowAddress: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(
        scrollState = state,
        edgeButton = { EdgeButton(onClick = onBack) { Text("Done") } },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text("Wallet & Tokens")
                }
            }

            item {
                Button(
                    onClick = onShowAddress,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = { Icon(Glyphs.Qr, contentDescription = null, modifier = Modifier.size(20.dp), tint = HavenColors.Ember) },
                    secondaryLabel = {
                        Text(
                            text = address?.let(::shortAddress) ?: "Creating wallet…",
                            color = HavenColors.Muted,
                            maxLines = 1,
                        )
                    },
                ) {
                    Text("Watch wallet QR", maxLines = 1)
                }
            }

            if (gates.isEmpty() && loading) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Reading tokens & balances…",
                            style = MaterialTheme.typography.bodySmall,
                            color = HavenColors.Muted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else if (gates.isEmpty()) {
                item {
                    Text(
                        "No token-gated music found yet.\nTap Refresh below to check Arkiv.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HavenColors.Muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
            }

            items(gates, key = { it.key }) { gate ->
                val unlockedAll = gate.isFullyUnlocked
                Button(
                    onClick = { onSelect(gate.key) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = {
                        Icon(
                            imageVector = if (unlockedAll) Glyphs.Check else Glyphs.Wallet,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (unlockedAll) HavenColors.Mint else HavenColors.Ember,
                        )
                    },
                    secondaryLabel = {
                        Column {
                            Text(
                                text = gate.chainLabel,
                                color = HavenColors.Ink,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                text = gate.balanceLabel,
                                color = if (unlockedAll) HavenColors.Mint else HavenColors.Ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = gate.unlockLabel,
                                color = HavenColors.Muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                ) {
                    Text(
                        text = gate.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            item {
                Button(
                    onClick = onRefresh,
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    icon = { Icon(Glyphs.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = HavenColors.Muted) },
                ) {
                    Text(if (loading) "Refreshing…" else "Refresh balances")
                }
            }
        }
    }
}

/**
 * Live Token Balance & QR Funding screen.
 *
 * Designed so the QR code NEVER flashes or disappears behind `"It's here."` on open:
 * - Always displays your current balance, required tier threshold(s), and how many tracks are open.
 * - Lets you switch between multi-tier targets (e.g. `0.01 USDC` vs `1 USDC`) and between an
 *   EIP-681 prefilled transfer QR and a plain `0x…` wallet address QR (for faucets & exchanges).
 * - Celebrates newly arrived deposits inline while keeping your balance and controls visible.
 */
@Composable
fun FundScreen(
    fundable: FundableGate,
    initialTargetThreshold: Double? = null,
    vm: HavenViewModel = hiltViewModel(),
    onOpenMusic: () -> Unit,
    onDone: () -> Unit,
) {
    val deposit by vm.deposit.collectAsStateWithLifecycle()
    var selectedThreshold by remember(fundable.key, initialTargetThreshold) {
        mutableStateOf(initialTargetThreshold ?: fundable.gate.threshold)
    }
    var plainAddressQr by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(fundable.key, selectedThreshold) {
        vm.watchFunding(fundable, selectedThreshold)
    }
    DisposableEffect(fundable.key) {
        onDispose { vm.stopFunding() }
    }

    val scroll = rememberScrollState()
    ScreenScaffold(
        scrollInfoProvider = ScrollInfoProvider(scroll),
        timeText = {},
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(padding)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val current = deposit
            val reading = current?.reading ?: fundable.holding
            val symbol = reading?.symbol ?: fundable.title
            val chainLabel = current?.chain?.label ?: fundable.chainLabel
            val satisfied = current?.isSatisfied ?: (reading?.meets(selectedThreshold) == true)

            Text(
                text = "$symbol · $chainLabel",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = HavenColors.Ink,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(6.dp))

            // Live Balance & Unlock Requirement Card — always visible, never hidden!
            BalanceStatusCard(
                deposit = current,
                fundable = fundable,
                targetThreshold = selectedThreshold,
                symbol = symbol,
                chainLabel = chainLabel,
                onOpenMusic = onOpenMusic,
            )

            // Tier picker when a token has multiple unlock tiers (e.g. 0.01 USDC for 6, 1 USDC for all 16)
            if (fundable.tiers.size > 1 && reading != null) {
                Spacer(Modifier.height(6.dp))
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    fundable.tiers.forEach { tier ->
                        val active = tier.threshold == selectedThreshold
                        val met = reading.meets(tier.threshold)
                        val amountLabel = reading.requiredWhole(tier.threshold).pretty()
                        val chipBg = when {
                            active -> HavenColors.EmberContainer
                            met -> HavenColors.MintContainer
                            else -> HavenColors.Surface
                        }
                        val chipBorder = when {
                            active -> HavenColors.Ember
                            met -> HavenColors.Mint
                            else -> HavenColors.SurfaceHigh
                        }
                        val chipText = when {
                            active -> HavenColors.Ember
                            met -> HavenColors.Mint
                            else -> HavenColors.Muted
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(chipBg)
                                .border(1.dp, chipBorder, RoundedCornerShape(12.dp))
                                .selectable(active, role = Role.RadioButton) { selectedThreshold = tier.threshold }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "$amountLabel $symbol",
                                style = MaterialTheme.typography.labelSmall,
                                color = chipText,
                                textAlign = TextAlign.Center,
                            )
                            val count = if (tier.cumulativeTracks == 1) "1 track" else "${tier.cumulativeTracks} tracks"
                            Text(
                                text = when {
                                    active -> "Selected · $count"
                                    met -> "Met · $count"
                                    else -> count
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = HavenColors.Ink,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            val qrPayload = when {
                current == null -> null
                plainAddressQr -> current.owner
                else -> current.qrTransferLink
            }
            if (qrPayload != null) {
                QrCode(
                    text = qrPayload,
                    size = 124.dp,
                    description = if (plainAddressQr) "Watch wallet address QR" else "Token funding QR",
                )
            } else {
                Box(Modifier.size(124.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = if (plainAddressQr) {
                    "Plain wallet QR (for faucets & exchanges)"
                } else if (satisfied) {
                    "Token transfer QR (optional top-up)"
                } else {
                    "Prefilled $symbol transfer QR"
                },
                style = MaterialTheme.typography.labelSmall,
                color = HavenColors.Muted,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(6.dp))

            // Toggle between EIP-681 prefilled transfer QR and plain 0x address QR
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(HavenColors.SurfaceHigh)
                    .clickable { plainAddressQr = !plainAddressQr }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (plainAddressQr) "Switch to prefilled transfer QR" else "Need plain address QR? Tap here",
                    style = MaterialTheme.typography.labelSmall,
                    color = HavenColors.Ember,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(6.dp))

            // Manual balance check button
            val checking = current?.checking == true
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(HavenColors.Surface)
                    .clickable(enabled = !checking) {
                        vm.checkFundingNow()
                        vm.refresh()
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Glyphs.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (checking) HavenColors.Faint else HavenColors.Ink,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (checking) "Checking $chainLabel…" else "Check balance",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (checking) HavenColors.Muted else HavenColors.Ink,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = "Send on $chainLabel only.",
                style = MaterialTheme.typography.bodySmall,
                color = HavenColors.Ink,
                textAlign = TextAlign.Center,
            )
            if (current != null) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = formatReadableAddress(current.owner),
                    style = MaterialTheme.typography.bodyExtraSmall,
                    color = HavenColors.Faint,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = onDone) { Text("Done") }
        }
    }
}

@Composable
private fun BalanceStatusCard(
    deposit: Deposit?,
    fundable: FundableGate,
    targetThreshold: Double,
    symbol: String,
    chainLabel: String,
    onOpenMusic: () -> Unit,
) {
    val reading = deposit?.reading ?: fundable.holding
    val arrived = deposit?.arrived == true
    val satisfied = reading?.meets(targetThreshold) == true
    val totalTracks = deposit?.totalTracks?.takeIf { it > 0 } ?: fundable.totalTracks
    val unlockedTracks = if (reading == null) {
        0
    } else if (fundable.tiers.isNotEmpty()) {
        fundable.tiers.lastOrNull { reading.meets(it.threshold) }?.cumulativeTracks ?: 0
    } else if (satisfied) {
        totalTracks
    } else {
        0
    }

    val containerColor = when {
        arrived || satisfied -> HavenColors.MintContainer
        deposit?.trouble == true && reading == null -> HavenColors.EmberContainer
        else -> HavenColors.Surface
    }
    val borderColor = when {
        arrived || satisfied -> HavenColors.Mint.copy(alpha = 0.55f)
        else -> HavenColors.SurfaceHigh
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (reading == null) {
            Text(
                text = if (deposit?.trouble == true) {
                    "Can't reach $chainLabel RPC · retrying…"
                } else {
                    "Reading $chainLabel balance…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (deposit?.trouble == true) HavenColors.Warning else HavenColors.Muted,
                textAlign = TextAlign.Center,
            )
            return@Column
        }

        val held = reading.wholeUnits.pretty()
        val targetWhole = reading.requiredWhole(targetThreshold).pretty()
        val shortfall = (reading.requiredWhole(targetThreshold) - reading.wholeUnits)
            .max(java.math.BigDecimal.ZERO)
            .pretty()

        if (arrived) {
            val delta = deposit?.receivedWhole?.pretty()
            Text(
                text = if (delta != null) "Received +$delta $symbol" else "Deposit received",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = HavenColors.Mint,
                textAlign = TextAlign.Center,
            )
        }

        Text(
            text = "Balance: $held $symbol",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (satisfied) HavenColors.Mint else HavenColors.Ink,
            textAlign = TextAlign.Center,
        )

        val statusLine = when {
            satisfied && totalTracks > 0 ->
                "✓ Ready · $unlockedTracks of $totalTracks unlocked (min $targetWhole)"
            satisfied ->
                "✓ Ready · Meets $targetWhole $symbol requirement"
            totalTracks > 0 && unlockedTracks > 0 ->
                "$unlockedTracks/$totalTracks open · Need $shortfall more for $targetWhole"
            totalTracks > 0 ->
                "0/$totalTracks open · Need $shortfall $symbol (target $targetWhole)"
            else ->
                "Need $shortfall more $symbol (target $targetWhole)"
        }

        Text(
            text = statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = if (satisfied) HavenColors.Ink else HavenColors.Ember,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp),
        )

        if (unlockedTracks > 0 || satisfied) {
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(HavenColors.Mint)
                    .clickable(onClick = onOpenMusic)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (totalTracks > 0) "Open Music ($unlockedTracks)" else "Open Music",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = HavenColors.OnMint,
                )
            }
        }
    }
}

private fun formatReadableAddress(address: String): String {
    val clean = address.trim()
    if (clean.length != 42 || !clean.startsWith("0x")) return clean
    return clean.chunked(6).joinToString(" ")
}
