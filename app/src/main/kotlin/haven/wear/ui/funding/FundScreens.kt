package haven.wear.ui.funding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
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
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import haven.wear.funding.Deposit
import haven.wear.ui.HavenViewModel
import haven.wear.ui.components.QrCode
import haven.wear.ui.components.pretty
import haven.wear.ui.theme.HavenColors
import java.math.BigDecimal

/** A collection whose gate this watch could fund: its token, on a chain the app can read. */
data class FundableGate(
    val key: String,
    val title: String,
    val detail: String,
)

/** Which token to send — one row per gated collection in the library. */
@Composable
fun FundPickerScreen(
    gates: List<FundableGate>,
    loading: Boolean,
    onSelect: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(
        scrollState = state,
        edgeButton = { EdgeButton(onClick = onBack) { Text("Back") } },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                ListHeader(modifier = Modifier.transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text("Add unlock tokens")
                }
            }
            if (gates.isEmpty() && loading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            } else if (gates.isEmpty()) {
                item {
                    Text(
                        "No gated music yet.\nSettings → Check for new music, then look again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HavenColors.Muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                    )
                }
            }
            items(gates, key = { it.key }) { gate ->
                Button(
                    onClick = { onSelect(gate.key) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    secondaryLabel = { Text(gate.detail, color = HavenColors.Muted, maxLines = 1) },
                ) { Text(gate.title, maxLines = 1) }
            }
        }
    }
}

/**
 * The QR and the balance, watched live. The code is an EIP-681 link — token contract, network and
 * amount already filled in — so scanning it in a phone wallet opens a prefilled send to this watch.
 */
@Composable
fun FundScreen(
    gateKey: String,
    title: String,
    vm: HavenViewModel = hiltViewModel(),
    onDone: () -> Unit,
) {
    val deposit by vm.deposit.collectAsStateWithLifecycle()
    LaunchedEffect(gateKey) { vm.watchFunding(gateKey) }
    androidx.compose.runtime.DisposableEffect(gateKey) {
        onDispose { vm.stopFunding() }
    }

    val scroll = rememberScrollState()
    ScreenScaffold(
        scrollInfoProvider = ScrollInfoProvider(scroll),
        timeText = {},
        edgeButton = { EdgeButton(onClick = onDone) { Text("Done") } },
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Column(
            modifier = Modifier.verticalScroll(scroll).padding(padding).padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val current = deposit
            when {
                current == null -> {
                    CircularProgressIndicator()
                    Text("Looking up this token…", style = MaterialTheme.typography.bodySmall, color = HavenColors.Muted)
                }
                current.arrived -> {
                    Text("It's here.", style = MaterialTheme.typography.titleSmall, color = HavenColors.Ink)
                    Text(
                        "The library is refreshing — your music opens as soon as it lands.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HavenColors.Muted,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> {
                    QrCode(text = current.link, size = 96.dp, description = "Token funding QR code")
                    Spacer(Modifier.height(8.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall, color = HavenColors.Ink, textAlign = TextAlign.Center, maxLines = 2)
                    Text(
                        text = progress(current),
                        style = MaterialTheme.typography.bodySmall,
                        color = HavenColors.Ink,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Send on ${current.chain?.label ?: "the right network"} only — tokens on another network don't arrive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HavenColors.Muted,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(current.owner, style = MaterialTheme.typography.bodySmall, color = HavenColors.Faint, textAlign = TextAlign.Center)
                }
            }
        } }
    }
}

private fun progress(deposit: Deposit): String {
    val reading = deposit.reading
    val symbol = reading?.symbol
    val need = deposit.gate.threshold.let { BigDecimal.valueOf(it) }
    val held = reading?.wholeUnits
    return when {
        reading == null && deposit.trouble -> "Cannot reach ${deposit.chain?.label}. Still trying."
        reading == null -> "Looking at this wallet…"
        else -> "Have ${held?.pretty() ?: "0"} of ${need.pretty()} ${symbol.orEmpty()}".trim() +
            ". Watching ${deposit.chain?.label}."
    }
}
