package com.bitchat.android.x369.coins

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * A payment request or receipt inside a chat message. A receipt is only a
 * claim by whoever typed it, so the card shows no amount until "Check" has
 * asked the network. That happens on tap, so reading a chat contacts nobody.
 */
@Composable
fun PaymentCard(
    link: PaymentLink,
    fromMe: Boolean,
    modifier: Modifier = Modifier,
    onOpen: (PaymentLink) -> Unit = CoinWalletLauncher::open,
) {
    Row(
        modifier = modifier
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            when (link) {
                is PaymentLink.Request -> {
                    Text(
                        "Request for " + (link.amount?.let(link.coin::format) ?: link.coin.code),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Detail("to ${link.address.take(8)}…${link.address.takeLast(6)}")
                }
                is PaymentLink.Receipt -> {
                    Text(
                        "${link.coin.code} payment",
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Detail("test coins, not checked yet")
                }
            }
        }
        when (link) {
            is PaymentLink.Request -> if (!fromMe) Button(onClick = { onOpen(link) }) { Text("Pay") }
            is PaymentLink.Receipt -> OutlinedButton(onClick = { onOpen(link) }) { Text("Check") }
        }
    }
}

@Composable
private fun Detail(text: String) = Text(
    text,
    fontFamily = FontFamily.Monospace,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)
