package com.bitchat.android.x369.payments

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet

/**
 * The x369 sandbox wallet: connect to the sandbox backend, open a GBP or USD
 * test account, add test money and pay another account. Opened with `/wallet`.
 *
 * [onSendToChat] posts text into the conversation that is open behind the
 * sheet (a payment receipt or this account's ID), or is null when no
 * conversation can receive it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SandboxWalletSheet(
    onDismiss: () -> Unit,
    onSendToChat: ((String) -> Unit)?,
    walletViewModel: SandboxWalletViewModel = viewModel(),
) {
    val state by walletViewModel.state.collectAsStateWithLifecycle()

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
                "Sandbox: test money only. USDC is testnet USDC, with no real value.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

            ServerSection(state, walletViewModel::saveServer)
            HorizontalDivider()

            val account = state.account
            if (account == null) {
                Text("Open a test account", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SandboxAsset.entries.forEach { asset ->
                        Button(enabled = !state.busy, onClick = { walletViewModel.openAccount(asset) }) {
                            Text("${asset.code} account")
                        }
                    }
                }
            } else {
                AccountSection(account, state.busy, onSendToChat, walletViewModel)
                HorizontalDivider()
                PaySection(account, state.busy) { to, amount, note ->
                    walletViewModel.pay(to, amount, note) { receipt -> onSendToChat?.invoke(receipt) }
                }
                if (account.asset == SandboxAsset.USDC.code) {
                    HorizontalDivider()
                    WithdrawSection(state.busy, walletViewModel::withdrawUsdc)
                }
                HorizontalDivider()
                HistorySection(account, state.entries)
                TextButton(onClick = walletViewModel::forgetAccount) {
                    Text("Use a different account")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ServerSection(state: SandboxWalletState, onSave: (String, String) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(state.apiKey.isBlank()) }
    var server by rememberSaveable { mutableStateOf(state.serverUrl) }
    var key by rememberSaveable { mutableStateOf(state.apiKey) }

    if (!editing) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                "Server: ${state.serverUrl}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { editing = true }) { Text("Change") }
        }
        return
    }
    Text("Sandbox server", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = server,
        onValueChange = { server = it },
        label = { Text("Server address") },
        placeholder = { Text("http://192.168.1.20:8080") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text("API key") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        enabled = server.isNotBlank() && key.isNotBlank(),
        onClick = {
            onSave(server, key)
            editing = false
        },
    ) { Text("Save") }
}

@Composable
private fun AccountSection(
    account: SandboxAccount,
    busy: Boolean,
    onSendToChat: ((String) -> Unit)?,
    walletViewModel: SandboxWalletViewModel,
) {
    val clipboard = LocalClipboardManager.current
    val asset = SandboxAsset.fromCode(account.asset) ?: SandboxAsset.GBP
    var topUp by rememberSaveable { mutableStateOf("100.00") }

    Text("Balance", style = MaterialTheme.typography.labelMedium)
    Text(
        Money.display(account.balance, asset),
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold,
    )
    Text("Account ID", style = MaterialTheme.typography.labelMedium)
    Text(account.id, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(account.id)) }) { Text("Copy ID") }
        if (onSendToChat != null) {
            OutlinedButton(onClick = { onSendToChat("$ACCOUNT_SHARE_PREFIX ${account.id}") }) {
                Text("Share in chat")
            }
        }
        TextButton(enabled = !busy, onClick = walletViewModel::refresh) { Text("Refresh") }
    }
    val depositAddress = account.depositAddress
    if (asset.onChain) {
        if (depositAddress != null) {
            Text("Deposit address (${account.chain ?: "testnet"})", style = MaterialTheme.typography.labelMedium)
            Text(depositAddress, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Text(
                "Send testnet USDC on this network only. It shows here once confirmed; tap Refresh.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(depositAddress)) }) { Text("Copy address") }
        }
        return
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = topUp,
            onValueChange = { topUp = it },
            label = { Text("Test money (${asset.code})") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
        )
        Button(enabled = !busy, onClick = { walletViewModel.addTestMoney(topUp) }) { Text("Add") }
    }
}

@Composable
private fun PaySection(account: SandboxAccount, busy: Boolean, onPay: (String, String, String) -> Unit) {
    var to by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    val asset = SandboxAsset.fromCode(account.asset) ?: SandboxAsset.GBP
    val normalized = Money.normalize(amount, asset)

    Text("Pay someone", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = to,
        onValueChange = { to = it; confirming = false },
        label = { Text("Their account ID") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = amount,
        onValueChange = { amount = it; confirming = false },
        label = { Text("Amount (${asset.code})") },
        singleLine = true,
        isError = amount.isNotBlank() && normalized == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = note,
        onValueChange = { note = it },
        label = { Text("Note (optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    val ready = !busy && to.isNotBlank() && normalized != null
    if (!confirming) {
        Button(enabled = ready, onClick = { confirming = true }) { Text("Review payment") }
    } else {
        Text(
            "Send ${Money.display(normalized ?: "", asset)} to ${to.trim().take(8)}…? Payments can't be cancelled once sent.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = ready, onClick = {
                onPay(to, amount, note)
                confirming = false
                amount = ""
                note = ""
            }) { Text("Send") }
            TextButton(onClick = { confirming = false }) { Text("Cancel") }
        }
    }
}

@Composable
private fun WithdrawSection(busy: Boolean, onWithdraw: (String, String) -> Unit) {
    var to by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    val normalized = Money.normalize(amount, SandboxAsset.USDC)

    Text("Send to a wallet", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = to,
        onValueChange = { to = it; confirming = false },
        label = { Text("Wallet address") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = amount,
        onValueChange = { amount = it; confirming = false },
        label = { Text("Amount (USDC)") },
        singleLine = true,
        isError = amount.isNotBlank() && normalized == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
    val ready = !busy && to.isNotBlank() && normalized != null
    if (!confirming) {
        OutlinedButton(enabled = ready, onClick = { confirming = true }) { Text("Review send") }
    } else {
        Text(
            "Send ${Money.display(normalized ?: "", SandboxAsset.USDC)} on-chain to ${to.trim().take(10)}…? On-chain sends can't be undone.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = ready, onClick = {
                onWithdraw(to, amount)
                confirming = false
                amount = ""
            }) { Text("Send") }
            TextButton(onClick = { confirming = false }) { Text("Cancel") }
        }
    }
}

@Composable
private fun HistorySection(account: SandboxAccount, entries: List<SandboxEntry>) {
    val asset = SandboxAsset.fromCode(account.asset) ?: SandboxAsset.GBP
    Text("History", style = MaterialTheme.typography.titleMedium)
    if (entries.isEmpty()) {
        Text("No payments yet", style = MaterialTheme.typography.bodySmall)
        return
    }
    entries.take(20).forEach { entry ->
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(entry.createdAt.take(16).replace('T', ' '), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(
                (if (entry.amount.startsWith("-")) "" else "+") + Money.display(entry.amount, asset),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

const val ACCOUNT_SHARE_PREFIX = "x369 sandbox account:"
