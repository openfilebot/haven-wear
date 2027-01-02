package haven.wear.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.ScrollInfoProvider
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import haven.wear.library.shortAddress
import haven.wear.ui.components.QrCode
import haven.wear.ui.theme.HavenColors

/**
 * This watch's address and nothing else: scan the code from a phone wallet and send it the tokens
 * the music is gated on. The watch holds its OWN wallet — tokens in a phone or browser wallet
 * unlock nothing here.
 *
 * The same screen is reachable from Settings and from every locked track, so there is nothing to
 * remember from here.
 */
@Composable
fun AddressScreen(
    address: String?,
    onDone: () -> Unit,
    caption: String = "Scan with your phone wallet, then send the gating token here.",
) {
    val scroll = rememberScrollState()
    if (address == null) {
        ScreenScaffold(scrollInfoProvider = ScrollInfoProvider(scroll), timeText = {}) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                Text(
                    text = "Loading watch address…",
                    style = MaterialTheme.typography.labelMedium,
                    color = HavenColors.Ink,
                    textAlign = TextAlign.Center,
                )
                Button(onClick = onDone) { Text("Back") }
            }
        }
        return
    }
    ScreenScaffold(
        scrollInfoProvider = ScrollInfoProvider(scroll),
        timeText = {},
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Column(
            modifier = Modifier.verticalScroll(scroll).padding(padding).padding(horizontal = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            QrCode(text = address, size = 104.dp, description = "Watch address QR code")
            Spacer(Modifier.height(6.dp))
            Text(
                text = shortAddress(address),
                style = MaterialTheme.typography.titleSmall,
                color = HavenColors.Ink,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = HavenColors.Muted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "This watch has its own wallet — other wallets' tokens don't count.",
                style = MaterialTheme.typography.bodySmall,
                color = HavenColors.Ink,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onDone) { Text("Done") }
        } }
    }
}
