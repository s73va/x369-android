package com.bitchat.android.x369.coins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import java.math.BigDecimal

/**
 * The self-custody coin wallet, opened with `/wallet` or from a payment card.
 *
 * [onSendToChat] posts into the private chat behind the sheet, or is null when
 * none is open: addresses and receipts are never posted to a public channel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoinWalletSheet(
    link: PaymentLink?,
    onDismiss: () -> Unit,
    onSendToChat: ((String) -> Unit)?,
    walletViewModel: CoinWalletViewModel = viewModel(),
) {
    val state by walletViewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(link, state.hasWallet) {
        if (!state.hasWallet) return@LaunchedEffect
        if (link is PaymentLink.Receipt) {
            walletViewModel.checkPayment(link.coin, link.txId)
        } else {
            walletViewModel.refresh()
        }
    }

    BitchatBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("x369 wallet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "Test coins only. Nothing here is real money.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

            val phrase = state.shownPhrase
            when {
                state.loading -> Text("Opening…")
                phrase != null -> PhraseSection(phrase, walletViewModel::hidePhrase)
                !state.hasWallet -> SetupSection(
                    state.busy, walletViewModel::createWallet, walletViewModel::restoreWallet,
                )
                else -> {
                    state.coins.forEach { coin ->
                        CoinSection(coin, state.busy, onSendToChat, walletViewModel::refresh)
                    }
                    if (!state.backedUp) {
                        BackupReminder(walletViewModel::showPhrase)
                    }
                    HorizontalDivider()
                    SendSection(link as? PaymentLink.Request, state, walletViewModel, onSendToChat)
                    if (state.sent.isNotEmpty()) {
                        HorizontalDivider()
                        SentSection(state.sent, state.busy, walletViewModel::checkPayment)
                    }
                    if (state.backedUp) {
                        TextButton(onClick = walletViewModel::showPhrase) { Text("Show recovery phrase") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SetupSection(busy: Boolean, onCreate: () -> Unit, onRestore: (String) -> Unit) {
    var restoring by rememberSaveable { mutableStateOf(false) }
    // Not saveable: a recovery phrase must not be written into saved UI state.
    var words by remember { mutableStateOf("") }

    Text("Your coins live on this phone. No bank, no account, and nobody else holds the keys.")
    if (!restoring) {
        Button(enabled = !busy, onClick = onCreate, modifier = Modifier.fillMaxWidth()) { Text("Create wallet") }
        TextButton(onClick = { restoring = true }) { Text("I already have a recovery phrase") }
        return
    }
    OutlinedTextField(
        value = words,
        onValueChange = { words = it },
        label = { Text("Recovery phrase") },
        minLines = 3,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = !busy && words.isNotBlank(), onClick = { onRestore(words) }) { Text("Restore") }
        TextButton(onClick = { restoring = false; words = "" }) { Text("Back") }
    }
}

@Composable
private fun PhraseSection(phrase: String, onDone: (Boolean) -> Unit) {
    Text("Recovery phrase", style = MaterialTheme.typography.titleMedium)
    Text("Write these 24 words on paper, in order. Anyone who has them has your coins.")
    phrase.split(" ").chunked(3).forEachIndexed { row, words ->
        Row(Modifier.fillMaxWidth()) {
            words.forEachIndexed { column, word ->
                Text(
                    "${row * 3 + column + 1}. $word",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onDone(true) }) { Text("I wrote it down") }
        TextButton(onClick = { onDone(false) }) { Text("Later") }
    }
}

@Composable
private fun BackupReminder(onShow: () -> Unit) {
    Card {
        Column(Modifier.padding(12.dp)) {
            Text("If you lose this phone, or use the emergency wipe, only your recovery phrase brings the coins back.")
            TextButton(onClick = onShow) { Text("Back up now") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoinSection(
    item: CoinBalance,
    busy: Boolean,
    onSendToChat: ((String) -> Unit)?,
    onRefresh: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val browser = LocalUriHandler.current

    Text("${item.coin.title} on ${item.coin.network}", style = MaterialTheme.typography.labelMedium)
    Text(
        item.balance?.let(item.coin::format) ?: "…",
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold,
    )
    Text(item.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(item.address)) }) { Text("Copy address") }
        if (onSendToChat != null) {
            OutlinedButton(onClick = {
                onSendToChat(CoinWalletViewModel.requestMessage(item.coin, item.address, null))
            }) { Text("Ask in chat") }
        }
        OutlinedButton(onClick = {
            clipboard.setText(AnnotatedString(item.address))
            browser.openUri(StableTestnet.FAUCET)
        }) { Text("Get test coins") }
        TextButton(enabled = !busy, onClick = onRefresh) { Text("Refresh") }
    }
}

@Composable
private fun SendSection(
    request: PaymentLink.Request?,
    state: CoinWalletState,
    walletViewModel: CoinWalletViewModel,
    onSendToChat: ((String) -> Unit)?,
) {
    val coin = request?.coin ?: Coin.USDT
    var to by rememberSaveable(request?.raw) { mutableStateOf(request?.address.orEmpty()) }
    var amount by rememberSaveable(request?.raw) { mutableStateOf(request?.amount?.toPlainString().orEmpty()) }
    var confirming by remember(request?.raw) { mutableStateOf(false) }
    val parsed = coin.parseAmount(amount)
    val address = walletViewModel.normalizeAddress(coin, to)

    Text("Send ${coin.code}", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = to,
        onValueChange = { to = it; confirming = false },
        label = { Text("Their address") },
        singleLine = true,
        isError = to.isNotBlank() && address == null,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = amount,
        onValueChange = { amount = it; confirming = false },
        label = { Text("Amount (${coin.code})") },
        singleLine = true,
        isError = amount.isNotBlank() && parsed == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
    if (!confirming) {
        Button(
            enabled = !state.busy && parsed != null && address != null,
            onClick = { confirming = true; walletViewModel.loadFee(coin) },
        ) { Text("Review payment") }
        return
    }
    if (parsed == null || address == null) return
    Card {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Send ${coin.format(parsed)}?", fontWeight = FontWeight.SemiBold)
            Text(address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Text(feeText(coin, state.fee), style = MaterialTheme.typography.bodySmall)
            Text("Payments can't be reversed.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !state.busy, onClick = {
                    confirming = false
                    walletViewModel.send(coin, address, parsed) { receipt -> onSendToChat?.invoke(receipt) }
                    amount = ""
                }) { Text("Send now") }
                TextButton(onClick = { confirming = false }) { Text("Cancel") }
            }
        }
    }
}

private fun feeText(coin: Coin, fee: BigDecimal?): String = when {
    fee == null -> "Network fee: checking…"
    fee < BigDecimal("0.01") -> "Network fee: less than 0.01 ${coin.code}"
    else -> "Network fee: about ${coin.format(fee)}"
}

@Composable
private fun SentSection(sent: List<SentPayment>, busy: Boolean, onCheck: (Coin, String) -> Unit) {
    Text("Sent from this phone", style = MaterialTheme.typography.titleMedium)
    sent.take(5).forEach { payment ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(payment.amount)
                Text(
                    "to ${payment.to.take(8)}…${payment.to.takeLast(6)}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(enabled = !busy, onClick = { onCheck(payment.coin, payment.txId) }) { Text("Check") }
        }
    }
}
