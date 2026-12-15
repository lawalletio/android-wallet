package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.card
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.OnchainPayin
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.core.token.Family
import io.lawallet.wallet.core.token.Quote
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.core.token.toSats
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.SwipeButton
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.providerName
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.theme.Lw
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.composables.icons.lucide.R as L

/** The USDT wallet to pay a cash-out on [n] from: [preferred] when it's there, else the network's primary, else its first. */
internal fun usdtCashOutPayer(c: AppContainer, n: TokenNetwork, preferred: String? = null) =
    c.tokens.wallets.value.filter { it.network == n }.let { w -> w.firstOrNull { it.id == preferred } ?: w.firstOrNull { it.isPrimary } ?: w.firstOrNull() }

/**
 * Paying a Wapu USDT order: the pesos and the order's deadline on top, who gets them, then the USDT side like any USDT
 * send (paying wallet, the exact USDT, the network fee from the fee coin, a top-up when it's short). Sends exactly the
 * order's amount to its deposit address, then the order screen follows the deposit on chain and Wapu's bank transfer.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun UsdtCashOutReview(f: FlowStore.CashOut, order: Swap, account: BankAccount) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val rates by c.rates.rates.collectAsState()
    val slideToPay by c.prefs.slideToPay.collectAsState()
    val n = order.usdtNetwork
    var walletId by rememberSaveable { mutableStateOf(n?.let { usdtCashOutPayer(c, it, f.usdtWallet)?.id }) }
    val w = wallets.firstOrNull { it.id == walletId && it.network == n }
    val address = order.payinAddress
    val micro = BankDestination.usdtMicro(order)
    if (n == null || w == null || address == null || micro == null) { LaunchedEffect(Unit) { nav.goHome() }; return }
    val st = states[w.id]
    val short = st != null && st.usdt < micro
    // Quoted again when the fee balance changes, so a top-up landing while this screen is open unlocks the swipe.
    val quote by produceState<Result<Quote>?>(null, w.id, address, micro, st?.native) {
        value = runCatching { c.tokenWallets.quote(w.id, address, micro) }
    }
    val q = quote?.getOrNull()
    // Never a micro-USDT more or less than the order asks, nor anywhere else: Wapu matches the deposit to its order.
    val mismatch = q != null && !BankDestination.exactUsdtPayin(order, q.to, q.amount)
    var picking by remember { mutableStateOf(false) }
    var topUp by remember { mutableStateOf(false) }
    var paying by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    val paymentGate = rememberPaymentGate()
    val deadline = BankDestination.epochMs(order.expiresAt)
    val now by produceState(System.currentTimeMillis(), deadline) { while (deadline != null) { delay(1000); value = System.currentTimeMillis() } }
    val leftMs = deadline?.minus(now)
    val expired = leftMs != null && leftMs <= 0
    // Backing out of an unpaid order releases it; a paid one is the status screen's.
    fun leave() {
        if (!done) c.scope.launch { c.swaps.cancel(order.id) }
        c.flow.cashOut = f.copy(order = null)
        nav.popBackStack()
    }
    BackHandler(!paying) { leave() }
    fun pay() {
        val qq = q?.takeIf { it.enough && !mismatch } ?: return
        paying = true; error = null
        scope.launch {
            // The lock's threshold is in sats: USDT counts at the going rate, and always asks when there's none.
            if (!paymentGate(Usdt.toSats(micro, rates) ?: Long.MAX_VALUE)) { paying = false; return@launch }
            runCatching { c.tokenWallets.send(w.id, qq) }
                .onSuccess { txid ->
                    c.swaps.paidOnchain(order.id, OnchainPayin(txid, w.id))
                    done = true
                    delay(450) // the swipe lands on its check before the screen moves on
                    c.flow.cashOut = FlowStore.CashOut()
                    nav.navigate(R0.cashOutOrder(order.id)) { popUpTo(R0.HOME) }
                }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = it; paying = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.swap_reviewTitle), { if (!paying) leave() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().card().padding(vertical = 24.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ExchangeFlow(order.provider, account.icon, active = !done, usdt = n)
                Spacer(Modifier.height(18.dp))
                Txt(stringResource(R.string.cashOut_theyReceive), size = 14.sp, color = Lw.Text3)
                AmountDisplay(ars(order.amountArs), "ARS", figureTag = "cashout-review-amount")
                MutedText("${stringResource(R.string.cashOut_youPay)} ${Usdt.format(micro)} USDT", modifier = Modifier.testTag("cashout-review-usdt"))
                if (leftMs != null) {
                    Spacer(Modifier.height(10.dp))
                    if (expired) Txt(stringResource(R.string.swap_rateExpired), size = 13.sp, color = Lw.Danger)
                    else Txt(stringResource(R.string.swap_lockedFor, "%d:%02d".format(leftMs / 60_000, leftMs / 1000 % 60)), size = 13.sp, color = if (leftMs < 60_000) Lw.Warning else Lw.Text3, modifier = Modifier.testTag("cashout-countdown"))
                }
            }
            RecipientCard(account, order.holderName ?: f.holderName)
            SettingsGroup {
                val others = wallets.count { it.network == n } > 1
                SettingsRow(
                    stringResource(R.string.onchain_send_from), if (others && !paying) ({ picking = true }) else null, Modifier.testTag("cashout-usdt-wallet"),
                    leading = { UsdtMark(n, 32) }, value = w.name, subtitle = st?.let { "${stringResource(R.string.claim_available)}: ${Usdt.format(it.usdt)} USDT" },
                    trailing = if (others) null else ({}),
                )
            }
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyValueRow(stringResource(R.string.cashOut_via), providerName(order.provider)) { ProviderInline(order.provider, usdt = n) }
                BankDestination.arsPerUsdt(order)?.let { KeyValueRow(stringResource(R.string.swap_rateLabel), stringResource(R.string.swap_rateUsdt, arsPerUsdtText(it))) }
                KeyValueRow(stringResource(R.string.swap_depositAddress), "") { Txt(short(address), size = 14.sp, mono = true, maxLines = 1) }
                // An EVM quote is gas × max fee per gas: the most it can cost, usually less.
                val fee = q?.let { if (n.family == Family.EVM) stringResource(R.string.usdt_send_feeMax, n.formatNative(it.fee), n.native) else "${n.formatNative(it.fee)} ${n.native}" }
                KeyValueRow(stringResource(R.string.send_networkFee), fee ?: "…")
            }
            if (q != null && !q.enough) {
                Row(Modifier.padding(horizontal = 6.dp).testTag("cashout-usdt-nofee")) {
                    LwIcon(L.drawable.lucide_ic_fuel, Modifier.padding(top = 2.dp), size = 15.dp, tint = Lw.Warning)
                    Spacer(Modifier.width(8.dp))
                    Txt(stringResource(R.string.usdt_send_notEnoughFee, n.native, n.formatNative(q.missing)), size = 13.sp, color = Lw.Warning, lineHeight = 18.sp)
                }
                LwButton(stringResource(R.string.usdt_topUp, n.native), { topUp = true }, Modifier.fillMaxWidth().testTag("cashout-usdt-topup"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_plus)
            } else Row(Modifier.padding(horizontal = 6.dp)) {
                LwIcon(L.drawable.lucide_ic_shield_check, Modifier.padding(top = 2.dp), size = 15.dp, tint = Lw.Text2)
                Spacer(Modifier.width(8.dp))
                MutedText(stringResource(R.string.swap_usdtExact, providerName(order.provider)), size = 12.sp)
            }
            ErrorText(
                when {
                    short -> stringResource(R.string.usdt_err_noUsdt)
                    mismatch -> stringResource(R.string.swap_amountMismatchUsdt)
                    else -> usdtError(error ?: quote?.exceptionOrNull(), n)
                },
                Modifier.fillMaxWidth(),
            )
            if (expired && !paying && !done) LwButton(stringResource(R.string.swap_newQuote), { leave() }, Modifier.fillMaxWidth(), BtnVariant.Glass)
            Spacer(Modifier.height(4.dp))
        }
        val ready = q != null && q.enough && !mismatch && !short && !expired && !done
        if (slideToPay) SwipeButton(stringResource(R.string.swap_slideToSend), ::pay, loading = paying, done = done, modifier = Modifier.navigationBarsPadding().padding(16.dp).testTag("cashout-usdt-swipe"), enabled = ready)
        else Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LwButton(stringResource(R.string.common_cancel), { leave() }, variant = BtnVariant.Glass, enabled = !paying && !done)
            LwButton(stringResource(R.string.swap_payUsdt, Usdt.format(micro)), ::pay, Modifier.weight(1f).testTag("cashout-pay"), BtnVariant.Primary, enabled = ready, loading = paying)
        }
    }
    if (picking) LwBottomSheet({ picking = false }, "cashout-usdt-wallet-sheet") {
        wallets.filter { it.network == n }.forEach { o ->
            SettingsRow(o.name, { walletId = o.id; picking = false }, leading = { UsdtMark(o.network, 36) }, subtitle = "${o.network.label} · ${o.network.standard}",
                value = states[o.id]?.let { Usdt.format(it.usdt) }, trailing = { if (o.id == walletId) LwIcon(L.drawable.lucide_ic_check, size = 18.dp, tint = LocalTone.current.light) })
        }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
    if (topUp) TopUpSheet(w, st) { topUp = false }
}
