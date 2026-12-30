@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.ui.components.clipboardText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.Callout
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.card
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.TokenState
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.app.UsdtPlan
import io.lawallet.wallet.app.Way
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.core.ln.Destination
import io.lawallet.wallet.core.ln.DestinationParser
import io.lawallet.wallet.core.ln.LnurlException
import io.lawallet.wallet.core.token.Family
import io.lawallet.wallet.core.token.Quote
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTarget
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.core.token.isAddress
import io.lawallet.wallet.core.token.nativeToSats
import io.lawallet.wallet.core.token.parseNative
import io.lawallet.wallet.core.token.parseTokenTarget
import io.lawallet.wallet.core.token.toSats
import io.lawallet.wallet.ui.LeaveWhenGone
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.AmountKeypad
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.CopyValue
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.toast
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwField
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.Spinner
import io.lawallet.wallet.ui.components.StatusMark
import io.lawallet.wallet.ui.components.SwipeButton
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.copyToClipboard
import io.lawallet.wallet.ui.components.keypadDisplay
import io.lawallet.wallet.ui.components.providerName
import io.lawallet.wallet.ui.components.shareText
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import com.composables.icons.lucide.R as L

/*
 * USDT payments: receive to the wallet's one address, top up its fee coin at that same address, send in three steps
 * (where, how much, review with the exact network fee), and a transfer's details.
 */

internal fun nativeText(w: TokenWallet, units: java.math.BigInteger) = w.network.formatNative(units) + " " + w.network.native

/** What a transfer cost its sender: nothing, when a service sent it. */
@Composable
private fun feePaid(w: TokenWallet, fee: java.math.BigInteger) = if (w.network.family == Family.EVM && fee.signum() == 0) stringResource(R.string.usdt_free) else nativeText(w, fee)

// ---- receive ----------------------------------------------------------------------------------------------------

/** The wallet chip; tap to pick another USDT wallet when there is one. */
@Composable
internal fun WalletChip(w: TokenWallet, choosable: Boolean, onClick: () -> Unit) = Row(
    Modifier.clip(CircleShape).glass(CircleShape, GlassLevel.Thin).then(if (choosable) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp).testTag("usdt-receive-wallet"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    UsdtMark(w.network, 28)
    Txt(w.name, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1)
    if (choosable) LwIcon(L.drawable.lucide_ic_chevrons_up_down, size = 16.dp, tint = Lw.Text2)
}

@Composable
internal fun UsdtWalletSheet(wallets: List<TokenWallet>, selected: String?, tag: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val states by LocalContainer.current.tokenWallets.states.collectAsState()
    LwBottomSheet(onDismiss, tag) {
        wallets.forEach { o ->
            SettingsRow(o.name, { onDismiss(); onPick(o.id) }, leading = { UsdtMark(o.network, 36) }, subtitle = "${o.network.label} · ${o.network.standard}",
                value = states[o.id]?.let { Usdt.format(it.usdt) },
                trailing = { if (o.id == selected) LwIcon(L.drawable.lucide_ic_check, size = 18.dp, tint = LocalTone.current.light) })
        }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
}

@Composable
fun UsdtReceiveScreen(id: String) {
    val nav = LocalNav.current
    var current by rememberSaveable { mutableStateOf(id) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.usdt_receive_title), { nav.popBackStack() }, close = true)
        UsdtReceiveBody(current) { current = it }
    }
}

@Composable
private fun ColumnScope.UsdtReceiveBody(id: String, onPick: (String) -> Unit) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val w = wallets.find { it.id == id }
    if (w == null) { LeaveWhenGone(); return }
    val s = states[id]
    val n = w.network
    var picking by remember { mutableStateOf(false) }
    var topUp by remember { mutableStateOf(false) }
    var credit by remember { mutableStateOf<Long?>(null) }
    val copied = stringResource(R.string.common_copied)
    LaunchedEffect(id) { c.tokenWallets.received.filter { it.first.id == id }.collect { credit = it.second.amount; delay(3000); credit = null } }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        WalletChip(w, wallets.size > 1) { picking = true }
        BigQr(w.address, LocalTone.current.base, R.drawable.ic_usdt_mark, credit?.let { "+" + Usdt.format(it) + " USDT" }) { context.copyToClipboard(w.address, copied) }
        Txt(
            grouped(w.address), Modifier.clip(LwShape.Control).clickable { context.copyToClipboard(w.address, copied) }.padding(horizontal = 12.dp, vertical = 4.dp).testTag("usdt-address"),
            size = 16.sp, mono = true, align = TextAlign.Center, lineHeight = 24.sp,
        )
        ReceiveActions(listOf(
            ReceiveAction(R.drawable.ic_copy, stringResource(R.string.common_copy), "usdt-copy") { context.copyToClipboard(w.address, copied) },
            ReceiveAction(L.drawable.lucide_ic_share_2, stringResource(R.string.common_share), "usdt-share") { context.shareText(w.address) },
            ReceiveAction(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_topUp, n.native), "usdt-receive-topup") { topUp = true },
        ))
        Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(n.mark), null, Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            MutedText(stringResource(R.string.usdt_receive_hint, n.label, n.standard), size = 12.sp)
        }
        Spacer(Modifier.height(16.dp))
    }
    if (picking) UsdtWalletSheet(wallets, id, "usdt-wallet-sheet", { picking = false }, onPick)
    if (topUp) TopUpSheet(w, s) { topUp = false }
}

/**
 * Topping up the fee coin: the same address as a QR in the network's colour, what to send and how much a transfer
 * takes, and the live gauge, so the user sees the top-up land without leaving the sheet. [buy]: offer to buy it instead.
 */
@Composable
internal fun TopUpSheet(w: TokenWallet, s: TokenState?, buy: Boolean = true, onDismiss: () -> Unit) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val n = w.network
    val copied = stringResource(R.string.common_copied)
    var credit by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(w.id) { c.tokenWallets.toppedUp.filter { it.first.id == w.id }.collect { credit = "+" + nativeText(w, it.second); delay(3000); credit = null } }
    LwBottomSheet(onDismiss, "usdt-topup-sheet") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            DialogTitle(stringResource(R.string.usdt_topUp_title, n.native))
            if (buy) BuyGasButton(w, Modifier.fillMaxWidth(), before = onDismiss)
            BigQr(w.address, LocalTone.current.base, L.drawable.lucide_ic_fuel, credit, markTint = n.tone) { context.copyToClipboard(w.address, copied) }
            CopyValue(short(w.address), w.address, Modifier.testTag("usdt-topup-address"))
            val per = s?.fees?.perTransfer
            MutedText(
                if (per != null) stringResource(R.string.usdt_topUp_body, n.native, n.label, n.formatNative(per, 2)) else stringResource(R.string.usdt_topUp_bodyPlain, n.native, n.label),
                align = TextAlign.Center, size = 13.sp,
            )
            FuelLine(w, s)
            Callout(L.drawable.lucide_ic_triangle_alert, stringResource(R.string.usdt_topUp_warning, n.native, n.label), Lw.Warning, null)
        }
    }
}

// ---- send -------------------------------------------------------------------------------------------------------

/**
 * Where to: an address or payment link (`tron:`, `ethereum:` EIP-681), typed, pasted or scanned, or a `user@domain`
 * (`$user@domain`) whose LNURL-pay lists UMA settlement options with USDT, as Tether Wallet's tether.me usernames do.
 */
@Composable
fun UsdtSendScreen(from: String?) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val tone = LocalTone.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wallets by c.tokens.wallets.collectAsState()
    var text by rememberSaveable { mutableStateOf(c.flow.usdtSend?.let { it.handle ?: it.address }.orEmpty()) }
    var scanning by remember { mutableStateOf(false) }
    var seenCbu by remember { mutableStateOf<String?>(null) } // the last CBU the camera read, until scanning stops
    var error by remember { mutableStateOf<String?>(null) }
    val current = wallets.firstOrNull { it.id == from } ?: wallets.firstOrNull { it.isPrimary } ?: wallets.firstOrNull()
    if (current == null) { LeaveWhenGone(); return }
    val handle = remember(text) { text.removePrefix("$").takeIf { DestinationParser.isLightningAddress(it) }?.lowercase() }
    // This wallet's network first, then the user's other wallets', then the rest (so "add a wallet on X" can show).
    val layers = (listOf(current.network) + wallets.map { it.network } + TokenNetwork.entries).distinct()
    val resolved by produceState<Result<TokenTarget?>?>(null, handle, layers) {
        value = null
        val h = handle ?: return@produceState
        delay(400) // typing
        value = runCatching {
            val url = (DestinationParser.parse(h) as Destination.LnurlPay).lnurlpUrl
            c.lnurl.settlementAddress(url, "usdt", layers.mapNotNull { it.umaLayer })?.let { (layer, address) ->
                val n = TokenNetwork.ofUmaLayer(layer) ?: throw LnurlException("Recipient settles on an unknown network", "unknownLayer")
                if (!n.isAddress(address)) throw LnurlException("Recipient returned an invalid address", "invalidAddress")
                TokenTarget(n, address)
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }
    val target = remember(text) { parseTokenTarget(text) } ?: resolved?.getOrNull()
    val other = target != null && target.network != current.network
    val self = target != null && !other && target.address.equals(current.address, ignoreCase = true)
    val payer = if (other) wallets.firstOrNull { it.network == target!!.network && it.isPrimary } ?: wallets.firstOrNull { it.network == target!!.network } else null
    // Pesos to a bank account, paid in USDT through Wapu: Polygon wallets only. Not while an address is being typed.
    val settings by c.session.settings.collectAsState()
    val bankable = settings?.usdtSwapsEnabled == true && current.network == TokenNetwork.POLYGON
    val bank = bankable && target == null && handle == null && !text.startsWith("0x", ignoreCase = true)
    val bankKind = if (bank) BankDestination.kind(text) else null
    var resolving by remember { mutableStateOf(false) }
    fun cashOut(account: BankAccount, holder: String?) { nav.navigate(startCashOut(c, account, holder, usdtWallet = current.id)) }
    fun go(walletId: String) {
        if (bankKind == BankDestination.Kind.Cbu) {
            // A CBU typed in full: its holder when the lookup knows it, else typed on the review.
            resolving = true
            scope.launch { cashOut(runCatching { c.swaps.lookup(text) }.getOrNull() ?: BankAccount(text), null); resolving = false }
            return
        }
        val t = target ?: return
        c.flow.usdtSend = FlowStore.UsdtSend(walletId, t.address, t.amount, handle = handle)
        nav.navigate(if (t.amount != null) R0.USDT_SEND_REVIEW else R0.USDT_SEND_AMOUNT)
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(stringResource(R.string.usdt_send_title), { nav.popBackStack() }, close = true)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).animateContentSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            WalletChip(current, false) {}
            if (scanning) QrCamera({ error = it; scanning = false }, readText = if (bankable) BankDestination::findCbu else null, onRead = { seenCbu = it }) { raw ->
                if (!scanning) return@QrCamera
                scanning = false
                text = raw.trim()
            }
            LaunchedEffect(scanning) { if (!scanning) seenCbu = null }
            if (scanning) seenCbu?.let { cbu -> SeenText(true, cbu) { scanning = false; text = cbu } }
            LwField(
                text, { text = it.trim(); error = null }, Modifier.fillMaxWidth().testTag("usdt-send-field"),
                placeholder = { Txt(stringResource(R.string.usdt_send_field, current.network.label), color = Lw.Text3) },
                minLines = 2, maxLines = 4,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                textStyle = LwType.Mono.copy(fontSize = 15.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LwButton(stringResource(R.string.onchain_import_paste), {
                    context.clipboardText()?.let { text = it }
                }, Modifier.weight(1f).testTag("usdt-send-paste"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_clipboard_paste)
                LwButton(stringResource(if (scanning) R.string.common_cancel else R.string.shared_nav_scan), { scanning = !scanning }, Modifier.weight(1f),
                    BtnVariant.Glass, size = BtnSize.Md, icon = if (scanning) L.drawable.lucide_ic_x else L.drawable.lucide_ic_scan_qr_code)
            }
            when {
                other -> {
                    val n = target!!.network
                    SwitchCard(
                        n.mark, tone, stringResource(R.string.usdt_send_otherNetwork, n.label),
                        if (payer != null) payer.name else stringResource(R.string.usdt_send_noWallet, n.label),
                        if (payer != null) stringResource(R.string.onchain_send_otherChain_use, payer.name) else stringResource(R.string.usdt_add_title),
                        { if (payer != null) go(payer.id) else nav.navigate(R0.USDT_ADD) }, mark = n.tone,
                    )
                }
                self -> ErrorText(stringResource(R.string.usdt_send_self))
                target != null -> Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin, tint = Lw.Success.copy(alpha = 0.10f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    LwIcon(L.drawable.lucide_ic_circle_check, size = 18.dp, tint = Lw.Success)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        handle?.let { Txt(it, size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1) }
                        Txt(short(target.address), size = 14.sp, mono = true, maxLines = 1)
                    }
                    target.amount?.let { Txt(Usdt.format(it) + " USDT", size = 14.sp, weight = FontWeight.SemiBold) }
                }
                handle != null && resolved == null -> Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spinner(16.dp)
                    Spacer(Modifier.width(10.dp))
                    MutedText(stringResource(R.string.usdt_send_lookingUp, handle), size = 13.sp)
                }
                handle != null -> ErrorText(stringResource(if (resolved?.isSuccess == true) R.string.usdt_send_noUsdt else R.string.usdt_send_lookupFailed, handle))
                text.length > 20 && bankKind == null -> ErrorText(stringResource(R.string.usdt_send_invalid, current.network.label))
            }
            ErrorText(error)
            if (bank && !scanning) BankSuggestions(text, enabled = !resolving, ::cashOut)
        }
        LwButton(stringResource(R.string.common_continue), { go(current.id) }, Modifier.fillMaxWidth().padding(16.dp).testTag("usdt-send-continue"), BtnVariant.Primary,
            enabled = (target != null && !other && !self) || bankKind == BankDestination.Kind.Cbu, loading = resolving, size = BtnSize.Lg)
    }
}

/** Who's paid, on which network. */
@Composable
private fun UsdtRecipientRow(w: TokenWallet, address: String, handle: String?, full: Boolean = false) =
    Row(Modifier.fillMaxWidth().card(LwShape.Panel).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(w.network.mark), null, Modifier.size(40.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(stringResource(R.string.send_to), size = 13.sp, color = Lw.Text3, maxLines = 1)
            handle?.let { Txt(it, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1) }
            Txt(if (full) grouped(address) else short(address), Modifier.testTag("usdt-recipient"), size = if (handle != null) 13.sp else 15.sp, mono = true, maxLines = if (full) Int.MAX_VALUE else 1, color = if (handle != null) Lw.Text2 else Lw.Text)
        }
    }

/** A keypad amount ("12.50", two decimals) for [micro] USDT. */
private fun keypadRaw(micro: Long?) = micro?.let { BigDecimal.valueOf(it, Usdt.DECIMALS).setScale(2, RoundingMode.DOWN).toPlainString() } ?: ""

@Composable
fun UsdtSendAmountScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s = c.flow.usdtSend
    if (s == null) { LeaveWhenGone(); return }
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val w = wallets.find { it.id == s.walletId }
    if (w == null) { LeaveWhenGone(); return }
    var raw by rememberSaveable { mutableStateOf(keypadRaw(s.amount)) }
    val amount = Usdt.parse(raw)
    val balance = states[w.id]?.usdt
    val over = balance != null && amount != null && amount > balance
    fun review(micro: Long) { c.flow.usdtSend = s.copy(amount = micro, quote = null); nav.navigate(R0.USDT_SEND_REVIEW) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.send_amountTitle), { nav.popBackStack() })
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            UsdtRecipientRow(w, s.address, s.handle)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountDisplay(keypadDisplay(raw, "USD"), stringResource(R.string.usdt_send_amount))
                if (balance != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MutedText("${stringResource(R.string.claim_available)}: ${Usdt.format(balance)} USDT", size = 13.sp)
                    // Fees come out of the fee coin, so Max really is every USDT.
                    if (balance > 0) LwButton(stringResource(R.string.send_amount_max), { review(balance) }, Modifier.testTag("amount-max"), BtnVariant.Outline, size = BtnSize.Sm)
                }
                if (over) ErrorText(stringResource(R.string.usdt_err_noUsdt))
            }
            AmountKeypad(raw, { raw = it }, Currencies.keypadMode("USD"), Modifier.weight(1f).fillMaxWidth())
        }
        LwButton(stringResource(R.string.common_continue), { amount?.let(::review) }, Modifier.fillMaxWidth().padding(16.dp).testTag("amount-continue"), BtnVariant.Primary,
            enabled = (amount ?: 0) > 0 && !over, size = BtnSize.Lg)
    }
}

@Composable
fun UsdtSendReviewScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s = c.flow.usdtSend
    if (s?.amount == null) { LeaveWhenGone(); return }
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val w = wallets.find { it.id == s.walletId }
    if (w == null) { LeaveWhenGone(); return }
    val n = w.network
    val st = states[w.id]
    // Quoted again when the fee balance changes, so a top-up landing while this screen is open unlocks the swipe.
    var topUp by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    /** The fee coin was bought, or is being. */
    var bought by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    val send = rememberAppSend<Pair<Quote, String>> { result ->
        val (qq, txid) = result.getOrElse { error = it; tries++; bought = false; return@rememberAppSend }
        sent = true
        c.flow.usdtSend = s.copy(quote = qq, txid = txid)
        nav.navigate(R0.USDT_SENT) { popUpTo(R0.HOME) }
    }
    val plan by produceState<Result<UsdtPlan>?>(null, w.id, s.address, s.amount, st?.native, tries, send.busy) {
        if (send.busy) return@produceState
        while (true) {
            value = runCatching { c.usdtSends.plan(w.id, s.address, s.amount) }.onFailure { if (it is CancellationException) throw it }
            // Only a price for the coin goes stale.
            delay((value?.getOrNull()?.way as? Way.TopUp)?.quote?.let { (it.expiresAt - System.currentTimeMillis() - 5_000).coerceAtLeast(5_000) } ?: return@produceState)
        }
    }
    val q = plan?.getOrNull()?.quote
    val way = plan?.getOrNull()?.way
    val toppingUp = c.usdtSends.toppingUp.collectAsState().value == w.id
    LaunchedEffect(toppingUp) { if (toppingUp) bought = true }
    val rates by c.rates.rates.collectAsState()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.usdt_send_title), if (!send.busy) ({ nav.popBackStack() }) else null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AmountDisplay(Usdt.format(s.amount), "USDT")
            }
            UsdtRecipientRow(w, s.address, s.handle, full = true)
            SettingsGroup {
                SettingsRow(stringResource(R.string.onchain_send_from), null, Modifier.testTag("usdt-send-from"), leading = { UsdtMark(n, 32) }, value = w.name, trailing = {})
            }
            Column(Modifier.fillMaxWidth().card().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // An EVM quote is gas × max fee per gas: the most it can cost, usually less.
                val feeText = q?.let { if (n.family == Family.EVM) stringResource(R.string.usdt_send_feeMax, n.formatNative(it.fee), n.native) else nativeText(w, it.fee) }
                KeyValueRow(stringResource(R.string.send_networkFee), if (way is Way.Free) stringResource(R.string.usdt_free) else feeText ?: "…")
                when (way) {
                    is Way.Free -> ViaRow(way.service.id, R.string.usdt_free_by, enabled = !send.busy)
                    is Way.TopUp -> KeyValueRow(pluralStringResource(R.plurals.usdt_auto_gas, way.transfers, n.native, way.transfers), Usdt.format(way.quote.send) + " USDT")
                    else -> KeyValueRow(stringResource(R.string.usdt_send_feeLeft), q?.let { if (it.enough) nativeText(w, it.native - it.fee) else "—" } ?: "…")
                }
            }
            if (way is Way.TopUp && send.busy) StepTimeline(
                listOf(stringResource(R.string.usdt_auto_step_buy, n.native) to stringResource(R.string.usdt_auto_step_buy_live).takeIf { toppingUp }, stringResource(R.string.usdt_auto_step_send, Usdt.format(s.amount)) to null),
                if (toppingUp || !bought) 0 else 1, stopped = false, failed = false,
            )
            else if (way is Way.Free) Note(L.drawable.lucide_ic_fuel, if (send.busy) stringResource(R.string.usdt_free_wait, providerName(way.service.id)) else stringResource(R.string.usdt_free_note, n.native, providerName(way.service.id), n.label), Lw.Text2, Modifier.testTag("usdt-send-free"))
            else if (way is Way.TopUp) {
                Note(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_auto_note, n.native, Usdt.format(way.quote.send)), Lw.Text2, Modifier.testTag("usdt-send-auto"))
                if (way.heavy(s.amount)) {
                    Note(L.drawable.lucide_ic_triangle_alert, stringResource(R.string.usdt_auto_heavy, (way.quote.send * 100 / s.amount).toInt().coerceAtLeast(1), n.native), Lw.Warning, Modifier.testTag("usdt-send-heavy"))
                    BuyGasButton(w, Modifier.fillMaxWidth(), BtnSize.Md)
                }
            } else if (q != null && way == null) {
                Row(Modifier.padding(horizontal = 6.dp).testTag("usdt-send-nofee")) {
                    LwIcon(L.drawable.lucide_ic_fuel, Modifier.padding(top = 2.dp), size = 15.dp, tint = Lw.Warning)
                    Spacer(Modifier.width(8.dp))
                    Txt(stringResource(R.string.usdt_send_notEnoughFee, n.native, n.formatNative(q.missing)), size = 13.sp, color = Lw.Warning, lineHeight = 18.sp)
                }
                LwButton(stringResource(R.string.usdt_topUp, n.native), { topUp = true }, Modifier.fillMaxWidth().testTag("usdt-send-topup"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_plus)
            } else Row(Modifier.padding(horizontal = 6.dp)) {
                LwIcon(L.drawable.lucide_ic_fuel, Modifier.padding(top = 2.dp), size = 15.dp, tint = Lw.Text2)
                Spacer(Modifier.width(8.dp))
                MutedText(stringResource(R.string.usdt_send_feeNote, n.native), size = 12.sp)
            }
            ErrorText(usdtError(error ?: plan?.exceptionOrNull(), n))
        }
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            SwipeButton(stringResource(R.string.usdt_send_title), {
                val p = plan?.getOrNull()?.takeIf { it.way != null } ?: return@SwipeButton
                error = null
                // The lock's threshold is in sats: USDT counts at the going rate, and always asks when there's none.
                send.start(Usdt.toSats(p.quote.amount + ((p.way as? Way.TopUp)?.quote?.send ?: 0), rates) ?: Long.MAX_VALUE) { c.usdtSends.send(w.id, p) }
            }, loading = send.busy, done = sent, enabled = way != null, modifier = Modifier.testTag("usdt-send-swipe"))
        }
    }
    if (topUp) TopUpSheet(w, st) { topUp = false }
}

/**
 * Withdrawing the fee coin (TRX, POL) to another address: an amount or Max (all of it less the fee), quoted live,
 * sent by swipe. The USDT stays; with no fee coin left, USDT can't move until a top-up.
 */
@Composable
fun UsdtWithdrawScreen(id: String, prefill: String = "") {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val w = wallets.find { it.id == id }
    if (w == null) { LeaveWhenGone(); return }
    val n = w.network
    val st = states[id]
    var to by rememberSaveable { mutableStateOf(prefill) }
    var raw by rememberSaveable { mutableStateOf("") }
    var max by rememberSaveable { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    val target = remember(to) { parseTokenTarget(to)?.takeIf { it.network == n } }
    val amount = if (max) null else n.parseNative(raw)?.takeIf { it.signum() > 0 }
    val quote by produceState<Result<Quote>?>(null, target?.address, amount, max, st?.native) {
        value = null
        val t = target ?: return@produceState
        if (amount == null && !max) return@produceState
        value = runCatching { c.tokenWallets.quoteNative(id, t.address, amount) }
    }
    val q = quote?.getOrNull()
    val ready = q != null && q.enough && (q.value?.signum() ?: 0) > 0
    val doneText = stringResource(R.string.usdt_withdraw_sent, n.native)
    val rates by c.rates.rates.collectAsState()
    val prices by c.tokenWallets.nativeUsd.collectAsState()
    LaunchedEffect(Unit) { runCatching { c.tokenWallets.refreshPrices() } }
    val send = rememberAppSend<String> { result ->
        result.onSuccess { sent = true; context.toast(doneText); nav.popBackStack() }.onFailure { error = it }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(stringResource(R.string.usdt_withdraw, n.native), if (!send.busy) ({ nav.popBackStack() }) else null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            WalletChip(w, false) {}
            LwField(
                to, { to = it.trim(); error = null }, Modifier.fillMaxWidth().testTag("usdt-withdraw-to"),
                placeholder = { Txt(stringResource(R.string.usdt_withdraw_to, n.native, n.label), color = Lw.Text3) },
                minLines = 2, maxLines = 4,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                textStyle = LwType.Mono.copy(fontSize = 15.sp),
            )
            LwButton(stringResource(R.string.onchain_import_paste), {
                context.clipboardText()?.let { to = it }
            }, Modifier.fillMaxWidth(), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_clipboard_paste)
            if (to.length > 20 && target == null) ErrorText(stringResource(R.string.usdt_send_invalid, n.label))
            LwField(
                if (max) q?.value?.let { n.formatNative(it, 8) } ?: "" else raw, { raw = it; max = false; error = null }, Modifier.fillMaxWidth().testTag("usdt-withdraw-amount"),
                placeholder = { Txt("0", color = Lw.Text3) }, singleLine = true,
                suffix = { Txt(n.native, color = Lw.Text3) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MutedText("${stringResource(R.string.claim_available)}: ${st?.let { nativeText(w, it.native) } ?: "—"}", size = 13.sp)
                LwButton(stringResource(R.string.send_amount_max), { max = true; raw = "" }, Modifier.testTag("usdt-withdraw-max"), BtnVariant.Outline, size = BtnSize.Sm)
            }
            if (q != null) Column(Modifier.fillMaxWidth().card().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                KeyValueRow(stringResource(R.string.send_networkFee), if (n.family == Family.EVM) stringResource(R.string.usdt_send_feeMax, n.formatNative(q.fee), n.native) else nativeText(w, q.fee))
                KeyValueRow(stringResource(R.string.usdt_withdraw_left, n.native), if (q.enough) nativeText(w, q.native - q.fee - (q.value ?: java.math.BigInteger.ZERO)) else "—")
            }
            if (q != null && !q.enough) ErrorText(stringResource(R.string.usdt_withdraw_tooMuch, n.native))
            if ((st?.usdt ?: 0) > 0) Row(Modifier.padding(horizontal = 6.dp)) {
                LwIcon(L.drawable.lucide_ic_fuel, Modifier.padding(top = 2.dp), size = 15.dp, tint = Lw.Warning)
                Spacer(Modifier.width(8.dp))
                Txt(stringResource(R.string.usdt_withdraw_note, n.native), size = 12.sp, color = Lw.Warning, lineHeight = 17.sp)
            }
            ErrorText(usdtError(error ?: quote?.exceptionOrNull(), n))
        }
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            SwipeButton(stringResource(R.string.usdt_withdraw, n.native), {
                val qq = q ?: return@SwipeButton
                error = null
                send.start(n.nativeToSats(qq.value ?: java.math.BigInteger.ZERO, prices[n], rates)?.toLong() ?: Long.MAX_VALUE) { c.tokenWallets.send(id, qq) }
            }, loading = send.busy, done = sent, enabled = ready, modifier = Modifier.testTag("usdt-withdraw-swipe"))
        }
    }
}

/** The receipt's layout for a USDT transfer: status, amount, rows. */
@Composable
private fun UsdtReceipt(title: String, status: String, amount: Long, rows: List<Pair<String, @Composable () -> Unit>>, onDone: () -> Unit, note: String? = null) =
    UsdtReceipt(title, status, Usdt.format(amount), "USDT", rows, onDone, note)

/** [UsdtReceipt] for any figure: a fee top-up shows TRX/POL. */
@Composable
private fun UsdtReceipt(title: String, status: String, figure: String, unit: String, rows: List<Pair<String, @Composable () -> Unit>>, onDone: () -> Unit, note: String? = null) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.fillMaxWidth().card().padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            StatusMark(status, 64.dp)
            Txt(title, style = LwType.Title)
            AmountDisplay(figure, unit, size = 44.sp, figureTag = "receipt-amount")
            note?.let { MutedText(it, align = TextAlign.Center, size = 13.sp) }
        }
        Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            rows.forEach { (k, v) -> KeyValueRow(k, "", content = v) }
        }
        LwButton(stringResource(R.string.common_done), onDone, Modifier.fillMaxWidth().testTag("receipt-done"), BtnVariant.Primary, size = BtnSize.Lg)
    }
}

@Composable
private fun Value(text: String) = Txt(text, size = 14.sp, align = TextAlign.End, maxLines = 2)

@Composable
fun UsdtSentScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s = c.flow.usdtSend
    val q = s?.quote
    val w = s?.let { c.tokens.wallet(it.walletId) }
    if (s?.txid == null || q == null || w == null) { LaunchedEffect(Unit) { nav.backToUsdt(c) }; return }
    val pending = stringResource(R.string.usdt_tx_pending)
    UsdtReceipt(
        stringResource(R.string.send_summary_title), "pending", q.amount,
        buildList {
            add(stringResource(R.string.send_to) to { CopyValue(short(s.address), s.address, Modifier.testTag("usdt-sent-address")) })
            add(stringResource(R.string.usdt_network) to { Value("${w.network.label} · ${w.network.standard}") })
            add(stringResource(R.string.send_networkFee) to { Value(feePaid(w, q.fee)) })
            add(stringResource(R.string.onchain_tx_status) to { Value(pending) })
            if (!s.txid.startsWith(TokenTx.FREE)) add(stringResource(R.string.onchain_tx_id) to { CopyValue(short(s.txid), s.txid) })
        },
        onDone = { c.flow.usdtSend = null; nav.backToUsdt(c) },
    )
}

@Composable
fun UsdtTxScreen(walletId: String, txid: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val tone = LocalTone.current
    val context = LocalContext.current
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val w = wallets.find { it.id == walletId }
    if (w == null) { LeaveWhenGone(); return }
    val st = states[walletId]
    val tx = st?.txs?.find { it.txid == txid }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        if (tx == null) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                when {
                    st?.error != null -> MutedText(stringResource(R.string.usdt_err_offline, w.network.label), align = TextAlign.Center)
                    st == null || st.syncing || !st.synced -> Spinner()
                    else -> MutedText(stringResource(R.string.usdt_tx_gone), Modifier.testTag("usdt-tx-gone"), align = TextAlign.Center)
                }
            }
            return@Column
        }
        // A cash-out's deposit: its order says where the pesos are.
        if (!tx.incoming) c.swaps.byHash(txid)?.let { sw ->
            io.lawallet.wallet.ui.components.Callout(L.drawable.lucide_ic_landmark, stringResource(R.string.swap_txOrder, sw.holderName ?: stringResource(R.string.swap_bankAccount)), tone.light,
                { nav.navigate(R0.cashOutOrder(sw.id)) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("usdt-tx-swap"))
        }
        c.convert.byTx(txid)?.let { o ->
            Callout(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_txOrder, providerName(o.quote.provider)), tone.light,
                { nav.navigate(R0.convertOrder(o.id)) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("usdt-tx-convert"))
        }
        val statusText = stringResource(when (tx.state) { TxState.PENDING -> R.string.usdt_tx_pending; TxState.CONFIRMED -> R.string.usdt_tx_confirmed; TxState.FAILED -> R.string.usdt_tx_failed })
        val fee = tx.fee?.toBigIntegerOrNull()
        val native = tx.native?.toBigIntegerOrNull()
        UsdtReceipt(
            txTitle(tx, w.network),
            when (tx.state) { TxState.PENDING -> "pending"; TxState.FAILED -> "failed"; TxState.CONFIRMED -> "settled" },
            native?.let { w.network.formatNative(it.abs()) } ?: Usdt.format(kotlin.math.abs(tx.amount)), if (native != null) w.network.native else "USDT",
            buildList {
                add(stringResource(R.string.onchain_tx_status) to { Value(statusText) })
                if (tx.counterpart.isNotEmpty()) add(stringResource(if (tx.incoming) R.string.onchain_tx_address else R.string.send_to) to { CopyValue(short(tx.counterpart), tx.counterpart, Modifier.testTag("usdt-tx-address")) })
                add(stringResource(R.string.onchain_tx_wallet) to { Value(w.name) })
                add(stringResource(R.string.usdt_network) to { Value("${w.network.label} · ${w.network.standard}") })
                if (!tx.incoming && fee != null) add(stringResource(R.string.send_networkFee) to { Value(feePaid(w, fee)) })
                add(stringResource(R.string.send_summary_time) to { Value(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(tx.time))) })
                if (!tx.inferred && !tx.handed) add(stringResource(R.string.onchain_tx_id) to { CopyValue(short(tx.txid), tx.txid) })
                if (!tx.inferred && !tx.handed) add(stringResource(R.string.usdt_tx_explorer) to {
                    Txt(
                        w.network.txUrl(tx.txid).toUri().host.orEmpty() + " ↗",
                        Modifier.clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(w.network.txUrl(tx.txid)))) } }.testTag("usdt-explorer"),
                        size = 14.sp, weight = FontWeight.Medium, color = tone.light,
                    )
                })
            },
            onDone = { nav.popBackStack() },
            note = if (tx.state == TxState.FAILED && !tx.incoming) stringResource(if (fee != null && fee.signum() > 0) R.string.usdt_tx_failedFee else R.string.usdt_tx_lost) else null,
        )
    }
}

private fun String.toUri(): Uri = Uri.parse(this)
