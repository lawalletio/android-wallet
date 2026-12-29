@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.ui.components.providerName
import io.lawallet.wallet.ui.components.clipboardText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.Tone
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.LeaveWhenGone
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.ColumnScope
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.Fees
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.OnchainDraft
import io.lawallet.wallet.app.OnchainException
import io.lawallet.wallet.app.OnchainRepository
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.SendOutcome
import io.lawallet.wallet.core.btc.Bip21
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.ui.components.ConfirmDialog
import io.lawallet.wallet.core.ln.DestinationParser
import io.lawallet.wallet.core.ln.Destination
import io.lawallet.wallet.core.btc.Bip353
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.Payjoin
import io.lawallet.wallet.core.btc.PsbtCodec
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.AmountKeypad
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.Callout
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.ModalAction
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.PaymentReceipt
import io.lawallet.wallet.ui.components.Pill
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.Spinner
import io.lawallet.wallet.ui.components.SwipeButton
import io.lawallet.wallet.ui.components.TextPrompt
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.CopyValue
import io.lawallet.wallet.ui.components.copyToClipboard
import io.lawallet.wallet.ui.components.keypadDisplay
import io.lawallet.wallet.ui.components.LwField
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.qrBitmap
import io.lawallet.wallet.ui.components.shareText
import io.lawallet.wallet.ui.components.toast
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import com.composables.icons.lucide.R as L

/*
 * Onchain payments: receive to a rotating address, send with a fee tier and RBF on, follow a pending tx and speed it
 * up, and pass PSBTs between signers (multisig, watch-only). The engine is OnchainRepository; these are its screens.
 */

/** Wallets on [chain] that can build a payment (all but a single watched address). */
internal fun payingWallets(c: AppContainer, chain: Chain) = c.onchain.wallets.value.filter { it.chain == chain && it.canSend }

/** The wallet to suggest for [b] when the selected one is on another chain: the primary there, else the first. */
internal fun chainPayer(c: AppContainer, b: Bip21) = Descriptors.chainOf(b.address)?.let { chain ->
    payingWallets(c, chain).filter { it.seed || !SilentPayment.isAddress(b.address) }.let { w -> w.firstOrNull { it.isPrimary } ?: w.firstOrNull() }
}

/**
 * Starts an onchain send to [b] from [preferred] when it's on the address's chain, else the primary (or first) wallet
 * there; the route to go to, or null if no wallet can pay it.
 */
fun startOnchainSend(c: AppContainer, b: Bip21, preferred: String? = null): String? {
    val ref = c.onchain.wallets.value.let { ws -> ws.firstOrNull { it.id == preferred } ?: ws.firstOrNull { it.isPrimary } }
    val chain = Descriptors.chainOf(b.address, ref?.chain) ?: return null
    // A silent payment is derived from the spending keys: only a wallet whose keys are on this phone can make one.
    val wallets = payingWallets(c, chain).filter { it.seed || !SilentPayment.isAddress(b.address) }
    val from = wallets.firstOrNull { it.id == preferred } ?: wallets.firstOrNull { it.isPrimary } ?: wallets.firstOrNull() ?: return null
    c.flow.onchainSend = FlowStore.OnchainSend(from.id, b.address, b.sats, b.label, payjoin = b.pj)
    return if (b.sats != null) R0.ONCHAIN_SEND_REVIEW else R0.ONCHAIN_SEND_AMOUNT
}

/**
 * The wallet an ARS cash-out pays from (Bull Bitcoin's onchain order): [preferred] when it can sign alone on mainnet,
 * else the primary or first such. The order's rate is locked for minutes: no time for other signers.
 */
internal fun cashOutPayer(c: AppContainer, preferred: String? = null) =
    payingWallets(c, Chain.MAINNET).filter { !it.watchOnly && !it.multisig }.let { w -> w.firstOrNull { it.id == preferred } ?: w.firstOrNull { it.isPrimary } ?: w.firstOrNull() }

/** An onchain failure in the user's words. */
@Composable
internal fun onchainError(e: Throwable?): String? = when {
    e == null -> null
    e is OnchainException -> stringResource(when (e.reason) {
        OnchainException.Reason.NO_FUNDS -> R.string.onchain_err_noFunds
        OnchainException.Reason.DUST -> R.string.onchain_err_dust
        OnchainException.Reason.FEE_TOO_LOW -> R.string.onchain_err_feeTooLow
        OnchainException.Reason.NO_KEY -> R.string.onchain_err_noKey
        OnchainException.Reason.WRONG_WALLET -> R.string.onchain_err_wrongPsbt
        OnchainException.Reason.GAP -> R.string.onchain_receive_gap
        OnchainException.Reason.NOT_READY -> R.string.onchain_err_offline
    })
    else -> stringResource(R.string.onchain_err_offline)
}

/** "bc1q w508 d6qe …": an address in groups of four, easier to check against the other screen. */
internal fun grouped(address: String) = address.chunked(4).joinToString(" ")

internal fun short(address: String) = if (address.length > 20) address.take(10) + "…" + address.takeLast(8) else address

// ---- receive ----------------------------------------------------------------------------------------------------

/** One wallet's receive screen (from its detail): the same body as Receive's Onchain page. */
@Composable
fun OnchainReceiveScreen(id: String) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.onchain_receive_title), { nav.popBackStack() }, close = true)
        OnchainReceiveBody(id)
    }
}

/** Receive's Onchain page: the primary onchain wallet's address (its chip switches wallet), or the ways to get a wallet. */
@Composable
internal fun ColumnScope.OnchainReceivePage() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val wallets by c.onchain.wallets.collectAsState()
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val w = wallets.firstOrNull { it.id == picked } ?: wallets.firstOrNull { it.isPrimary }
    if (w != null) { OnchainReceiveBody(w.id) { picked = it }; return }
    Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        IconDisc(L.drawable.lucide_ic_bitcoin, size = 72.dp, tint = Tone.Bitcoin.base)
        Txt(stringResource(R.string.onchain_cta_title), align = TextAlign.Center, style = LwType.Title)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LwButton(stringResource(R.string.onchain_create), { nav.navigate(R0.ONCHAIN_CREATE) }, Modifier.weight(1f), BtnVariant.Glass, icon = L.drawable.lucide_ic_plus)
            LwButton(stringResource(R.string.onchain_import), { nav.navigate(R0.ONCHAIN_IMPORT) }, Modifier.weight(1f), BtnVariant.Glass, icon = L.drawable.lucide_ic_import)
        }
    }
}

/**
 * One wallet's receive: its chip (tap to pick another wallet when [onPick] is set), the big QR of its unused address
 * (BIP-21 with the amount, when one is set), the address in groups of four, and Copy / Share / Amount / New address.
 */
@Composable
private fun ColumnScope.OnchainReceiveBody(id: String, onPick: ((String) -> Unit)? = null) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wallets by c.onchain.wallets.collectAsState()
    val states by c.onchainWallets.states.collectAsState()
    val w = wallets.find { it.id == id }
    if (w == null) { LeaveWhenGone(); return }
    val address = states[id]?.receive
    var sats by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    var amountOpen by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var credit by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    val copied = stringResource(R.string.common_copied)
    val gap = stringResource(R.string.onchain_receive_gap)
    val offline = stringResource(R.string.onchain_err_offline)
    LaunchedEffect(id) { c.onchainWallets.received.filter { it.first.id == id }.collect { credit = it.second.amount; delay(3000); credit = null } }
    val request = address?.let { Bip21(it, sats) }
    val copyValue = if (sats == null) address else request?.uri()
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        val choosable = onPick != null && wallets.size > 1
        Row(
            Modifier.clip(CircleShape).glass(CircleShape, GlassLevel.Thin).then(if (choosable) Modifier.clickable { picking = true } else Modifier)
                .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp).testTag("receive-wallet"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OnchainMark(w, 28)
            Txt(w.name, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1)
            if (w.chain.test) Pill(chainName(w.chain), chainTone(w.chain).light)
            if (choosable) LwIcon(L.drawable.lucide_ic_chevrons_up_down, size = 16.dp, tint = Lw.Text2)
        }
        // Upper-cased in the QR (alphanumeric mode, a smaller code); copied and shared as typed.
        BigQr(request?.uri(qr = true), chainTone(w.chain).base, L.drawable.lucide_ic_bitcoin, credit?.let { "+" + Currencies.formatSats(it) + " sats" }) { copyValue?.let { context.copyToClipboard(it, copied) } }
        if (address != null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(
                grouped(address), Modifier.clip(LwShape.Control).clickable { context.copyToClipboard(address, copied) }.padding(horizontal = 12.dp, vertical = 4.dp).testTag("onchain-address"),
                size = 16.sp, mono = true, align = TextAlign.Center, lineHeight = 24.sp,
            )
            if (sats != null) Row(
                Modifier.clip(CircleShape).background(LocalTone.current.base.copy(alpha = 0.16f)).clickable { sats = null }.padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(stringResource(R.string.common_sats, Currencies.formatSats(sats!!)), size = 15.sp, weight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                LwIcon(L.drawable.lucide_ic_x, size = 14.dp, tint = Lw.Text2)
            }
        }
        ReceiveActions(buildList {
            add(ReceiveAction(R.drawable.ic_copy, stringResource(R.string.common_copy), "onchain-copy") { copyValue?.let { context.copyToClipboard(it, copied) } })
            add(ReceiveAction(L.drawable.lucide_ic_share_2, stringResource(R.string.common_share), "onchain-share") { copyValue?.let { context.shareText(it) } })
            add(ReceiveAction(L.drawable.lucide_ic_hash, stringResource(R.string.receive_action_amount), "onchain-receive-amount") { amountOpen = true })
            if (w.descriptors != null) add(ReceiveAction(L.drawable.lucide_ic_refresh_cw, stringResource(R.string.onchain_receive_newAddress), "onchain-new-address", busy) {
                busy = true
                scope.launch {
                    runCatching { c.onchainWallets.newAddress(id) }.onFailure { context.toast(if ((it as? OnchainException)?.reason == OnchainException.Reason.GAP) gap else offline) }
                    busy = false
                }
            })
        })
        MutedText(stringResource(when { w.silent -> R.string.onchain_receive_spHint; w.chain == Chain.SIGNET -> R.string.onchain_receive_signetHint; w.chain == Chain.SHRINCSNET -> R.string.onchain_receive_shrincsHint; else -> R.string.onchain_receive_hint }), Modifier.padding(horizontal = 12.dp), align = TextAlign.Center, size = 12.sp)
        Spacer(Modifier.height(16.dp))
    }
    if (amountOpen) AmountSheet(sats, { amountOpen = false }) { sats = it; amountOpen = false }
    if (picking) OnchainWalletSheet(wallets, id, "receive-wallet-sheet", { picking = false }, balances = false) { onPick?.invoke(it) }
}

/** Which of [wallets] to use; [balances]: with what each one holds. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun OnchainWalletSheet(wallets: List<OnchainWallet>, selected: String?, tag: String, onDismiss: () -> Unit, balances: Boolean = true, onPick: (String) -> Unit) {
    val states by LocalContainer.current.onchainWallets.states.collectAsState()
    LwBottomSheet(onDismiss, tag) {
        wallets.forEach { o ->
            SettingsRow(o.name, { onDismiss(); onPick(o.id) }, leading = { OnchainMark(o, 36) }, subtitle = onchainSubtitle(o),
                value = states[o.id]?.balance?.takeIf { balances }?.let { Currencies.formatSats(it.total) },
                trailing = { if (o.id == selected) LwIcon(L.drawable.lucide_ic_check, size = 18.dp, tint = LocalTone.current.light) })
        }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
}

/** The keypad in a sheet, for a receive request's amount (0 clears it). */
@Composable
private fun AmountSheet(initial: Long?, onDismiss: () -> Unit, onDone: (Long?) -> Unit) {
    val c = LocalContainer.current
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    var code by rememberSaveable { mutableStateOf(currencies.selected.takeIf { it in currencies.active } ?: "SAT") }
    var raw by rememberSaveable { mutableStateOf(Currencies.inputFromSats(initial, code, rates)) }
    val sats = Currencies.parseToSats(raw, code, rates)
    LwBottomSheet(onDismiss, "onchain-amount-sheet") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AmountDisplay(keypadDisplay(raw, code), Currencies.unitLabel(code))
            if (code != "SAT") MutedText(stringResource(R.string.common_sats, Currencies.formatSats(sats ?: 0)))
            CurrencyToggle(currencies.active, code, { next -> raw = Currencies.inputFromSats(sats, next, rates); code = next })
            AmountKeypad(raw, { raw = it }, Currencies.keypadMode(code), Modifier.fillMaxWidth().height(300.dp))
            LwButton(stringResource(R.string.common_done), { onDone(sats?.takeIf { it > 0 }) }, Modifier.fillMaxWidth().padding(bottom = 16.dp), BtnVariant.Primary, size = BtnSize.Lg)
        }
    }
}

// ---- send -------------------------------------------------------------------------------------------------------

/**
 * Where to: an address, `bitcoin:` link or BIP-353 name (`₿user@domain`), typed, pasted or scanned; or, where the
 * instance has Bull Bitcoin, an Argentine bank account (CBU/CVU or alias, resolved as on Lightning's Send) to get pesos.
 */
@Composable
fun OnchainSendScreen(from: String? = null) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf(false) }
    val wallets by c.onchain.wallets.collectAsState()
    val request = remember(text) { Bip21.parse(text)?.takeIf { Descriptors.chainOf(it.address) != null } }
    val name = remember(text) { if (request == null) Bip353.parse(text) else null }
    // What the name resolved to; one that isn't DNSSEC-signed waits in [unsigned] for the user's say.
    var resolved by remember(text) { mutableStateOf<Bip21?>(null) }
    var unsigned by remember(text) { mutableStateOf<Bip21?>(null) }
    // Only Lightning pays it: an invoice or LNURL, or a name with no Bitcoin record that is a Lightning address.
    var lnName by remember(text) { mutableStateOf<Destination?>(null) }
    val lightning = remember(text) { if (request == null && name == null) lightningOnly(text) else null } ?: lnName
    val target = request ?: resolved
    // An address on another chain than the wallet this send started from: say so, and offer one that can pay it.
    val current = wallets.firstOrNull { it.id == from } ?: wallets.firstOrNull { it.isPrimary }
    val chain = target?.let { Descriptors.chainOf(it.address, current?.chain) }
    val otherChain = chain != null && current != null && current.chain != chain
    val invalid = stringResource(R.string.onchain_send_invalid)
    val noWallet = stringResource(R.string.onchain_send_noWallet)
    val nameErrors = name?.display.orEmpty().let { n ->
        mapOf(
            Bip353.Reason.NOT_FOUND to stringResource(R.string.onchain_send_name_notFound, n),
            Bip353.Reason.INVALID to stringResource(R.string.onchain_send_name_invalid, n),
            Bip353.Reason.AMBIGUOUS to stringResource(R.string.onchain_send_name_ambiguous, n),
            Bip353.Reason.OFFLINE to stringResource(R.string.onchain_send_name_offline, n),
        )
    }
    val noOnchain = stringResource(R.string.onchain_send_name_noOnchain, name?.display.orEmpty())
    // Pesos to a bank account, paid onchain through Bull Bitcoin. Not while an address is being typed: it'd look up its start.
    val settings by c.session.settings.collectAsState()
    val payer = if (settings?.onchainSwapsEnabled == true) cashOutPayer(c, from) else null
    val addressish = request != null || listOf("bc1", "tb1", "bcrt1", "bitcoin:").any { text.startsWith(it, ignoreCase = true) }
    val bankKind = if (payer != null && !addressish && '@' !in text) BankDestination.kind(text) else null
    fun cashOut(account: BankAccount, holder: String?) { nav.navigate(startCashOut(c, account, holder, payer!!.id)) }
    fun go(b: Bip21, wallet: String? = from) { startOnchainSend(c, b, wallet)?.let { nav.navigate(it) } ?: run { error = noWallet } }
    fun accept(b: Bip21) { resolved = b; if (current == null || Descriptors.chainOf(b.address, current.chain) == current.chain) go(b) }
    fun lookUp(n: Bip353.Name) {
        if (resolving) return
        resolving = true; error = null
        scope.launch {
            try {
                val found = c.bip353.resolve(n)
                // The name stands in for the address on the next screens: it's what the user typed and checks.
                val b = Bip21.parse(found.uri)?.takeIf { Descriptors.chainOf(it.address) != null }?.copy(label = n.display)
                when {
                    b == null -> error = noOnchain
                    found.dnssec -> accept(b)
                    else -> unsigned = b
                }
            } catch (e: Bip353.Bip353Exception) {
                // A Lightning address isn't a payment name: offer to pay it over Lightning instead.
                lnName = if (e.reason == Bip353.Reason.NOT_FOUND) lightningOnly(text) else null
                if (lnName == null) error = nameErrors[e.reason]
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                io.lawallet.wallet.app.Diagnostics.nonFatal(e)
                error = invalid
            } finally { resolving = false }
        }
    }
    fun next() {
        if (bankKind == BankDestination.Kind.Cbu) {
            // A CBU typed in full: its holder when the lookup knows it, else typed on the review.
            resolving = true
            scope.launch { cashOut(runCatching { c.swaps.lookup(text) }.getOrNull() ?: BankAccount(text), null); resolving = false }
            return
        }
        request?.let(::go) ?: resolved?.let(::accept) ?: name?.let(::lookUp)
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(stringResource(R.string.onchain_send_title), { nav.popBackStack() }, close = true)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).animateContentSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (scanning) QrCamera({ error = it; scanning = false }) { raw ->
                if (!scanning) return@QrCamera
                scanning = false
                text = raw.trim()
                Bip21.parse(text)?.takeIf { Descriptors.chainOf(it.address) != null }?.let { b -> if (current == null || Descriptors.chainOf(b.address, current.chain) == current.chain) go(b) }
                    ?: Bip353.parse(text)?.let(::lookUp)
            }
            LwField(
                text, { text = it.trim(); error = null }, Modifier.fillMaxWidth().testTag("onchain-send-field"), enabled = !resolving,
                placeholder = { Txt(stringResource(R.string.onchain_send_field), size = 15.sp, color = Lw.Text3) },
                minLines = 2, maxLines = 4,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                textStyle = LwType.Mono.copy(fontSize = 15.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LwButton(stringResource(R.string.onchain_import_paste), {
                    context.clipboardText()?.let { text = it }
                }, Modifier.weight(1f).testTag("onchain-send-paste"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_clipboard_paste)
                LwButton(stringResource(if (scanning) R.string.common_cancel else R.string.shared_nav_scan), { scanning = !scanning }, Modifier.weight(1f),
                    BtnVariant.Glass, size = BtnSize.Md, icon = if (scanning) L.drawable.lucide_ic_x else L.drawable.lucide_ic_scan_qr_code)
            }
            when {
                lightning != null -> NetworkSwitchCard(PayNetwork.LIGHTNING, {
                    switchHome(PayNetwork.LIGHTNING)
                    val here = nav.currentDestination?.id
                    scope.launch {
                        runCatching { startSend(c, lightning) }
                            .onSuccess { route -> nav.navigate(route) { here?.let { popUpTo(it) { inclusive = true } } } }
                            .onFailure { error = it.message ?: invalid }
                    }
                }, body = if (lnName != null) stringResource(R.string.network_name_lightning, name?.display.orEmpty()) else null)
                otherChain -> {
                    val b = target!!
                    val payer = chainPayer(c, b)
                    val chainName = chainName(chain!!)
                    SwitchCard(
                        L.drawable.lucide_ic_wallet, chainTone(chain), stringResource(R.string.onchain_send_otherChain_title, chainName),
                        if (payer != null) stringResource(R.string.onchain_send_otherChain_body, current!!.name, chainName(current.chain), chainName) else stringResource(R.string.onchain_send_otherChain_none, chainName),
                        if (payer != null) stringResource(R.string.onchain_send_otherChain_use, payer.name) else stringResource(R.string.onchain_add_title),
                        { if (payer != null) { c.onchain.setPrimary(payer.id); go(b, payer.id) } else nav.navigate(R0.ONCHAIN_ADD) },
                    )
                }
                target != null -> {
                    Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin, tint = Lw.Success.copy(alpha = 0.10f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        LwIcon(L.drawable.lucide_ic_circle_check, size = 18.dp, tint = Lw.Success)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            if (resolved != null) Txt(resolved!!.label.orEmpty(), size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
                            Txt(short(target.address), size = 14.sp, mono = true, maxLines = 1)
                        }
                        if (chain?.test == true) Pill(chainName(chain), chainTone(chain).light)
                    }
                }
                name != null -> Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin, tint = LocalTone.current.base.copy(alpha = 0.08f)).padding(14.dp).testTag("onchain-send-name"), verticalAlignment = Alignment.CenterVertically) {
                    LwIcon(L.drawable.lucide_ic_shield_check, size = 18.dp, tint = LocalTone.current.light)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Txt(name.display, size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
                        MutedText(stringResource(R.string.onchain_send_name_lookup), size = 12.sp)
                    }
                }
                text.length > 20 && bankKind == null -> ErrorText(invalid)
            }
            ErrorText(error)
            if (payer != null && !addressish && !scanning) BankSuggestions(text, enabled = !resolving, ::cashOut)
        }
        LwButton(stringResource(R.string.common_continue), ::next, Modifier.fillMaxWidth().padding(16.dp).testTag("onchain-send-continue"), BtnVariant.Primary,
            enabled = ((target != null || name != null) && !otherChain && lightning == null) || bankKind == BankDestination.Kind.Cbu, loading = resolving, size = BtnSize.Lg)
    }
    unsigned?.let { b ->
        ConfirmDialog(
            stringResource(R.string.onchain_send_name_insecure, name?.display.orEmpty()), stringResource(R.string.onchain_send_name_payAnyway),
            { unsigned = null; accept(b) }, { unsigned = null },
            Modifier.testTag("onchain-send-insecure"), title = stringResource(R.string.onchain_send_name_insecure_title), destructive = true,
        )
    }
}

/** What only Lightning pays: an invoice, or LNURL / a Lightning address. */
internal fun lightningOnly(text: String): Destination? =
    runCatching { DestinationParser.parse(text) }.getOrNull()?.takeIf { it is Destination.Invoice || it is Destination.LnurlPay }

/** Who's paid; [payjoin]: the request offers one, badged so it's noticed from the first screen. */
@Composable
private fun RecipientRow(address: String, label: String?, payjoin: Boolean = false, full: Boolean = false) =
    Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconDisc(L.drawable.lucide_ic_bitcoin, tint = LocalTone.current.light)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(label ?: stringResource(R.string.send_to), size = 13.sp, color = Lw.Text2, maxLines = 1)
            Txt(if (full) grouped(address) else short(address), Modifier.testTag("onchain-recipient"), size = 15.sp, mono = true, maxLines = if (full) Int.MAX_VALUE else 1)
        }
        if (payjoin) Box(Modifier.testTag("onchain-payjoin-badge")) { Pill(stringResource(R.string.onchain_payjoin), Lw.Success) }
    }

/** What a payjoin is, on a payment to a `pj=` request; [joins]: this wallet can make one, else it says why not. */
@Composable
internal fun PayjoinNote(joins: Boolean, body: String = stringResource(R.string.onchain_payjoin_body)) =
    Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin, tint = Lw.Success.copy(alpha = if (joins) 0.10f else 0.04f)).padding(14.dp).testTag("onchain-payjoin")) {
        IconDisc(L.drawable.lucide_ic_users, tint = Lw.Success)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(stringResource(R.string.onchain_payjoin_title), size = 15.sp, weight = FontWeight.SemiBold)
            MutedText(if (joins) body else stringResource(R.string.onchain_payjoin_unavailable), size = 13.sp)
        }
    }

@Composable
fun OnchainSendAmountScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s = c.flow.onchainSend
    if (s == null) { LeaveWhenGone(); return }
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    val states by c.onchainWallets.states.collectAsState()
    var code by rememberSaveable { mutableStateOf(currencies.selected.takeIf { it in currencies.active } ?: "SAT") }
    var raw by rememberSaveable { mutableStateOf(Currencies.inputFromSats(s.sats, code, rates)) }
    val sats = Currencies.parseToSats(raw, code, rates)
    val balance = states[s.walletId]?.balance?.total
    val over = balance != null && sats != null && sats > balance
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.send_amountTitle), { nav.popBackStack() })
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RecipientRow(s.address, s.label, s.payjoin != null)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountDisplay(keypadDisplay(raw, code), Currencies.unitLabel(code))
                if (code != "SAT") MutedText(stringResource(R.string.common_sats, Currencies.formatSats(sats ?: 0)))
                CurrencyToggle(currencies.active, code, { next -> raw = Currencies.inputFromSats(sats, next, rates); code = next })
                if (balance != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MutedText("${stringResource(R.string.claim_available)}: ${stringResource(R.string.common_sats, Currencies.formatSats(balance))}", size = 13.sp)
                    if (balance > 0) LwButton(
                        stringResource(R.string.send_amount_max),
                        // Max is "everything, minus whatever the fee turns out to be": decided on the next screen.
                        { c.flow.onchainSend = s.copy(sats = null, max = true); nav.navigate(R0.ONCHAIN_SEND_REVIEW) },
                        Modifier.testTag("amount-max"), BtnVariant.Outline, size = BtnSize.Sm,
                    )
                }
                if (over) ErrorText(stringResource(R.string.send_preview_notEnoughBalance))
            }
            AmountKeypad(raw, { raw = it }, Currencies.keypadMode(code), Modifier.weight(1f).fillMaxWidth())
        }
        LwButton(stringResource(R.string.common_continue), {
            c.flow.onchainSend = s.copy(sats = sats, max = false)
            nav.navigate(R0.ONCHAIN_SEND_REVIEW)
        }, Modifier.fillMaxWidth().padding(16.dp).testTag("amount-continue"), BtnVariant.Primary, enabled = (sats ?: 0) > 0 && !over, size = BtnSize.Lg)
    }
}

/** Fast / normal / slow from the server's estimates, or a custom rate; [floor] is the least allowed (a bump's). */
@Composable
internal fun FeeTiers(fees: Fees?, selected: Int, onSelect: (Int) -> Unit, custom: Double?, onCustom: (Double) -> Unit, floor: Double = OnchainRepository.MIN_RATE) {
    var asking by remember { mutableStateOf(false) }
    val labels = listOf(R.string.onchain_fee_fast to R.string.onchain_fee_fastEta, R.string.onchain_fee_medium to R.string.onchain_fee_mediumEta, R.string.onchain_fee_slow to R.string.onchain_fee_slowEta)
    val rates = fees?.let { listOf(it.fast, it.medium, it.slow).map { r -> r.coerceAtLeast(floor) } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, (name, eta) ->
            FeeChip(stringResource(name), stringResource(eta), rates?.get(i), selected == i, Modifier.weight(1f).testTag("fee-$i")) { onSelect(i) }
        }
        FeeChip(stringResource(R.string.onchain_fee_custom), null, custom, selected == 3, Modifier.weight(1f).testTag("fee-custom")) { asking = true }
    }
    if (asking) TextPrompt(stringResource(R.string.onchain_fee_customTitle), custom?.let(::rateText) ?: "", { asking = false }, saveLabel = stringResource(R.string.common_done)) { v ->
        asking = false
        v.replace(',', '.').toDoubleOrNull()?.takeIf { it in floor..10_000.0 }?.let { onCustom(it); onSelect(3) }
    }
}

/** The server's fee rates for [chain]: null while they load, a failure when it can't be reached. A new [attempt] asks again. */
@Composable
internal fun fees(chain: Chain, attempt: Int): Result<Fees>? {
    val c = LocalContainer.current
    return produceState<Result<Fees>?>(null, chain, attempt) { value = null; value = runCatching { c.onchainWallets.fees(chain) } }.value
}

/** Under [FeeTiers] when the rates couldn't be had. */
@Composable
internal fun FeesRetry(onRetry: () -> Unit) = Column(Modifier.fillMaxWidth().testTag("fees-error"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    ErrorText(stringResource(R.string.onchain_err_offline))
    LwButton(stringResource(R.string.common_retry), onRetry, Modifier.testTag("fees-retry"), BtnVariant.Glass, icon = L.drawable.lucide_ic_rotate_ccw, size = BtnSize.Sm)
}

internal fun rateText(r: Double) = if (r >= 10) "%.0f".format(r) else "%.1f".format(r).removeSuffix(".0").removeSuffix(",0")

@Composable
private fun FeeChip(name: String, eta: String?, rate: Double?, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = LwShape.Control
    val tone = LocalTone.current
    Column(
        modifier.glass(shape, if (on) GlassLevel.Strong else GlassLevel.Thin, tint = if (on) tone.base.copy(alpha = 0.16f) else null)
            .border(1.dp, if (on) tone.base.copy(alpha = 0.6f) else Color.Transparent, shape).clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Txt(name, size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1)
        Txt(rate?.let { stringResource(R.string.onchain_fee_rate, rateText(it)) } ?: "—", size = 12.sp, color = if (on) tone.light else Lw.Text2, maxLines = 1)
        Txt(eta ?: " ", size = 11.sp, color = Lw.Text3, maxLines = 1)
    }
}

@Composable
fun OnchainSendReviewScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s0 = c.flow.onchainSend
    if (s0 == null) { LeaveWhenGone(); return }
    val wallets by c.onchain.wallets.collectAsState()
    val chain = Descriptors.chainOf(s0.address, wallets.find { it.id == s0.walletId }?.chain) ?: Chain.MAINNET
    var walletId by rememberSaveable { mutableStateOf(s0.walletId) }
    val w = wallets.find { it.id == walletId }
    var feesAttempt by remember { mutableStateOf(0) }
    val feesResult = fees(chain, feesAttempt)
    val fees = feesResult?.getOrNull()
    var tier by rememberSaveable { mutableStateOf(1) }
    var custom by rememberSaveable { mutableStateOf<Double?>(null) }
    val rate = when (tier) { 0 -> fees?.fast; 1 -> fees?.medium; 2 -> fees?.slow; else -> custom }
    // A send the wallet refused drafts again: what it signed (a quantum wallet's counters, our coins) may have moved on.
    var attempt by remember { mutableStateOf(0) }
    val draft by produceState<Result<OnchainDraft>?>(null, walletId, rate, attempt) {
        value = null
        val r = rate ?: return@produceState
        value = runCatching { c.onchainWallets.draft(walletId, s0.address, if (s0.max) null else s0.sats, r) }
    }
    var picking by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    // After any other error the transaction may be out: a new draft could take other coins and pay twice, so no more from here.
    var unclear by rememberSaveable { mutableStateOf(false) }
    val maybeSent = unclear || s0.maybeSent
    val d = draft?.getOrNull()
    val failed = draft?.exceptionOrNull()
    if (w == null) { LeaveWhenGone(); return }
    val canSign = !w.watchOnly
    val payjoin = s0.payjoin?.let { Payjoin.endpoint(it) } != null
    val joins = payjoin && c.onchainWallets.canPayjoin(w, s0.address)
    // The most the receiver may take from our change for its input: one input's worth at our rate.
    val joinFee = d?.takeIf { joins }?.let { dr -> w.script?.let { kotlin.math.ceil(dr.feeRate * Payjoin.inputVbytes(it)).toLong() } }
    val send = rememberAppSend<Pair<OnchainDraft, SendOutcome?>> { result ->
        val (dr, outcome) = result.getOrElse { error = it; if (it is OnchainException) attempt++ else unclear = true; return@rememberAppSend }
        when (outcome) {
            // A payjoin takes up to a minute and several steps: its own screen shows them as they happen.
            null -> { sent = true; nav.navigate(R0.ONCHAIN_PAYJOIN) { popUpTo(R0.HOME) } }
            is SendOutcome.Sent -> {
                sent = true
                c.flow.onchainSend = s0.copy(walletId = walletId, draft = dr.copy(fee = dr.fee + outcome.extraFee), txid = outcome.txid, joined = outcome.payjoin)
                nav.navigate(R0.ONCHAIN_SENT) { popUpTo(R0.HOME) }
            }
            is SendOutcome.NeedsSignatures -> { c.flow.psbt = outcome.psbt; nav.navigate(R0.onchainPsbt(walletId)) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.onchain_send_title), if (!send.busy) ({ nav.popBackStack() }) else null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val amount = d?.amount ?: s0.sats
                if (amount != null) AmountDisplay(Currencies.formatSats(amount), "sats") else Box(Modifier.height(58.dp), contentAlignment = Alignment.Center) { Spinner() }
            }
            RecipientRow(s0.address, s0.label, payjoin, full = true)
            if (payjoin) PayjoinNote(joins)
            SettingsGroup {
                val others = payingWallets(c, chain).size > 1
                SettingsRow(
                    stringResource(R.string.onchain_send_from), if (others && !send.busy && !maybeSent) ({ picking = true }) else null, Modifier.testTag("onchain-send-from"),
                    leading = { OnchainMark(w, 32) }, value = w.name,
                    trailing = if (others) null else ({}),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FieldCaption(stringResource(R.string.send_networkFee))
                FeeTiers(fees, tier, { tier = it }, custom, { custom = it })
                if (feesResult?.isFailure == true) FeesRetry { feesAttempt++ }
            }
            Column(Modifier.fillMaxWidth().card().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                KeyValueRow(stringResource(R.string.send_networkFee), d?.let { stringResource(R.string.common_sats, Currencies.formatSats(it.fee)) } ?: "…")
                if (joinFee != null && joinFee > 0) KeyValueRow(stringResource(R.string.onchain_payjoin_fee), stringResource(R.string.onchain_payjoin_feeUpTo, Currencies.formatSats(joinFee)))
                KeyValueRow(stringResource(R.string.onchain_send_total), d?.let { stringResource(R.string.common_sats, Currencies.formatSats(it.amount + it.fee)) } ?: "…")
            }
            // A P2MR send isn't replaceable (a replacement needs fresh SHRINCS counters): no speed-up to promise.
            if (!w.p2mr) Row(Modifier.padding(horizontal = 6.dp)) {
                LwIcon(L.drawable.lucide_ic_rocket, Modifier.padding(top = 2.dp), size = 15.dp, tint = Lw.Text2)
                Spacer(Modifier.width(8.dp))
                MutedText(stringResource(if (canSign && !w.multisig) R.string.onchain_send_rbf else R.string.onchain_send_psbtNote), size = 12.sp)
            }
            ErrorText(if (maybeSent) stringResource(R.string.pay_maybeSent) else onchainError(error ?: failed))
        }
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            if (canSign) SwipeButton(stringResource(R.string.onchain_send_swipe), {
                val dr = d?.takeIf { !maybeSent } ?: return@SwipeButton
                error = null
                send.start(dr.amount + dr.fee) {
                    if (joins) {
                        c.flow.onchainSend = s0.copy(walletId = walletId, draft = dr)
                        c.onchainWallets.startPayjoin(dr, s0.payjoin!!)
                    }
                    dr to if (joins) null else c.onchainWallets.send(dr, s0.payjoin)
                }
            }, loading = send.busy, done = sent, enabled = d != null && !maybeSent)
            else LwButton(stringResource(R.string.onchain_send_psbt), {
                val dr = d ?: return@LwButton
                c.flow.psbt = dr.psbt
                nav.navigate(R0.onchainPsbt(walletId))
            }, Modifier.fillMaxWidth().testTag("onchain-create-psbt"), BtnVariant.Primary, enabled = d != null && !maybeSent, icon = L.drawable.lucide_ic_file_pen_line, size = BtnSize.Lg)
        }
    }
    if (picking) OnchainWalletSheet(payingWallets(c, chain), walletId, "onchain-from-sheet", { picking = false }) { walletId = it }
}

@Composable
fun OnchainSentScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s = c.flow.onchainSend
    val d = s?.draft
    if (s?.txid == null || d == null) { LaunchedEffect(Unit) { nav.goHome() }; return }
    val to = stringResource(R.string.send_to)
    val rows = listOf(
        to to short(s.address),
        stringResource(R.string.send_networkFee) to stringResource(R.string.onchain_tx_feeRate, Currencies.formatSats(d.fee), rateText(d.feeRate)),
        stringResource(R.string.onchain_tx_status) to stringResource(R.string.onchain_tx_unconfirmed),
    ) + listOfNotNull(s.joined?.let { stringResource(R.string.onchain_payjoin) to stringResource(if (it) R.string.onchain_payjoin_joined else R.string.onchain_payjoin_regular) })
    Column(Modifier.fillMaxSize()) {
        PaymentReceipt(stringResource(R.string.send_summary_title), "pending", d.amount, rows, listOf(stringResource(R.string.onchain_tx_id) to s.txid),
            PaddingValues(horizontal = 16.dp, vertical = 32.dp), onDone = {
                // Back to where the payment started: Home as it was (its page, the wallet list closed), not a fresh one.
                c.flow.onchainSend = null
                if (!nav.popBackStack(R0.HOME, inclusive = false)) nav.goHome()
            }, valueNodes = mapOf(to to { CopyValue(short(s.address), s.address, Modifier.testTag("onchain-sent-address")) }))
    }
}

// ---- a transaction ----------------------------------------------------------------------------------------------

@Composable
fun OnchainTxScreen(walletId: String, txid: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val wallets by c.onchain.wallets.collectAsState()
    val states by c.onchainWallets.states.collectAsState()
    val w = wallets.find { it.id == walletId }
    val tx = states[walletId]?.txs?.find { it.txid == txid }
    // The rate to beat. Kept here: the replaced tx drops out of the wallet before the sheet hears how it went.
    var speeding by remember { mutableStateOf<Double?>(null) }
    var explaining by remember { mutableStateOf(false) }
    val sp = remember(txid) { if (tx?.incoming == false) c.onchainWallets.silentPayment(txid) else null }
    if (w == null) { LeaveWhenGone(); return }
    val tip by c.onchainWallets.tip(w.chain).collectAsState()
    val addressKey = stringResource(if (tx?.incoming == true) R.string.onchain_tx_address else R.string.send_to)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        if (tx == null) {
            // A replaced (sped-up) tx drops out of the wallet; its replacement is in the list.
            Column(Modifier.weight(1f).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (states[walletId]?.syncing == true || states[walletId]?.balance == null) Spinner() else MutedText(stringResource(R.string.onchain_tx_gone), align = TextAlign.Center)
            }
            return@Column
        }
        // A cash-out's payin: its order says where the pesos are.
        if (!tx.incoming) c.swaps.byHash(txid)?.let { sw ->
            Callout(L.drawable.lucide_ic_landmark, stringResource(R.string.swap_txOrder, sw.holderName ?: stringResource(R.string.swap_bankAccount)), LocalTone.current.light,
                { nav.navigate(R0.cashOutOrder(sw.id)) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("onchain-tx-swap"))
        }
        c.convert.byTx(txid)?.let { o ->
            Callout(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_txOrder, providerName(o.quote.provider)), LocalTone.current.light,
                { nav.navigate(R0.convertOrder(o.id)) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("onchain-tx-convert"))
        }
        if (tx.pending && !tx.incoming && tx.rbf && w.canSend) Callout(
            L.drawable.lucide_ic_rocket, stringResource(R.string.onchain_speedup_body), LocalTone.current.light, { speeding = tx.feeRate ?: OnchainRepository.MIN_RATE },
            Modifier.padding(horizontal = 16.dp).testTag("onchain-speedup"),
        )
        val confirmations = tx.confirmations(tip)
        val rows = buildList {
            add(stringResource(R.string.onchain_tx_status) to if (tx.pending) stringResource(R.string.onchain_tx_unconfirmed) else if (confirmations >= 6) stringResource(R.string.onchain_tx_confirmed6) else pluralStringResource(R.plurals.onchain_confirmations, confirmations, confirmations))
            tx.counterpart?.let { add(addressKey to short(it)) }
            add(stringResource(R.string.onchain_tx_wallet) to w.name)
            if (!tx.incoming && tx.fee != null) add(stringResource(R.string.send_networkFee) to stringResource(R.string.onchain_tx_feeRate, Currencies.formatSats(tx.fee), rateText(tx.feeRate ?: 0.0)))
            add(stringResource(R.string.send_summary_time) to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(tx.time)))
            add(stringResource(R.string.onchain_tx_explorer) to "")
        }
        val explorer = stringResource(R.string.onchain_tx_explorer)
        val statusKey = stringResource(R.string.onchain_tx_status)
        val statusText = rows.first().second
        PaymentReceipt(
            stringResource(if (tx.incoming) R.string.shared_tx_received else R.string.shared_tx_sent), if (tx.pending) "pending" else "settled", tx.amount, rows,
            listOf(stringResource(R.string.onchain_tx_id) to tx.txid), PaddingValues(horizontal = 16.dp, vertical = 16.dp), onDone = { nav.popBackStack() },
            valueNodes = (if (confirmations >= SAFE_CONFIRMATIONS) emptyMap() else mapOf<String, @Composable () -> Unit>(statusKey to {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BlockStrip(confirmations, if (tx.incoming) Lw.Success else LocalTone.current.base, block = 14.dp)
                    Txt(statusText, size = 14.sp, align = TextAlign.End)
                }
            })) + listOfNotNull(tx.counterpart?.let { a -> addressKey to @Composable {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (sp != null) Box(Modifier.clip(CircleShape).clickable { explaining = true }.testTag("onchain-tx-sp")) { Pill(stringResource(R.string.onchain_sp_badge), LocalTone.current.light) }
                    CopyValue(short(a), a, Modifier.testTag("onchain-tx-address"))
                }
            } }) + mapOf(explorer to {
                Txt(
                    "mempool.space ↗", Modifier.clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(w.chain.txUrl(tx.txid)))) } }.testTag("onchain-explorer"),
                    size = 14.sp, weight = FontWeight.Medium, color = LocalTone.current.light,
                )
            }),
        )
    }
    if (explaining && sp != null) SilentPaymentSheet(sp) { explaining = false }
    speeding?.let { rate -> SpeedUpSheet(w, txid, rate, { speeding = null }) { newTxid ->
        speeding = null
        nav.navigate(R0.onchainTx(walletId, newTxid)) { popUpTo(R0.onchainTx(walletId, txid)) { inclusive = true } }
    } }
}

/** What the SP badge means: a one-time address made from [sp], which the user pays again instead. */
@Composable
private fun SilentPaymentSheet(sp: String, onDismiss: () -> Unit) = LwBottomSheet(onDismiss, "onchain-sp-sheet") {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        DialogTitle(stringResource(R.string.onchain_sp_title))
        @Composable fun Point(icon: Int, tone: androidx.compose.ui.graphics.Color, title: String, body: String, extra: (@Composable () -> Unit)? = null) =
            Row(verticalAlignment = Alignment.Top) {
                IconDisc(icon, size = 36.dp, tint = tone)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Txt(title, size = 15.sp, weight = FontWeight.SemiBold)
                    MutedText(body, size = 14.sp)
                    extra?.invoke()
                }
            }
        Point(L.drawable.lucide_ic_eye_off, LocalTone.current.light, stringResource(R.string.onchain_sp_private_title), stringResource(R.string.onchain_sp_private))
        Point(L.drawable.lucide_ic_ban, Lw.Danger, stringResource(R.string.onchain_sp_once_title), stringResource(R.string.onchain_sp_once))
        Point(L.drawable.lucide_ic_repeat, Lw.Success, stringResource(R.string.onchain_sp_again_title), stringResource(R.string.onchain_sp_again)) {
            CopyValue(short(sp), sp, Modifier.padding(top = 4.dp).testTag("onchain-sp-address"))
        }
        ModalAction(stringResource(R.string.onchain_sp_ok), onDismiss, Modifier.testTag("onchain-sp-ok"))
    }
}

/** RBF: the same payment again at a higher rate (at least the old one plus 1 sat/vB, BIP-125's increment). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedUpSheet(w: OnchainWallet, txid: String, oldRate: Double, onDismiss: () -> Unit, onSent: (String) -> Unit) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val floor = oldRate + 1.0
    var feesAttempt by remember { mutableStateOf(0) }
    val feesResult = fees(w.chain, feesAttempt)
    val fees = feesResult?.getOrNull()
    var tier by remember { mutableStateOf(0) }
    var custom by remember { mutableStateOf<Double?>(null) }
    val rate = (when (tier) { 0 -> fees?.fast; 1 -> fees?.medium; 2 -> fees?.slow; else -> custom })?.coerceAtLeast(floor)
    val draft by produceState<Result<OnchainDraft>?>(null, rate) {
        value = null
        val r = rate ?: return@produceState
        value = runCatching { c.onchainWallets.bump(w.id, txid, r) }
    }
    var error by remember { mutableStateOf<Throwable?>(null) }
    val d = draft?.getOrNull()
    val send = rememberAppSend<SendOutcome> { result ->
        when (val o = result.getOrElse { error = it; return@rememberAppSend }) {
            is SendOutcome.Sent -> onSent(o.txid)
            is SendOutcome.NeedsSignatures -> { onDismiss(); c.flow.psbt = o.psbt; nav.navigate(R0.onchainPsbt(w.id)) }
        }
    }
    val busy by rememberUpdatedState(send.busy)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !busy })
    LwBottomSheet({ if (!busy) onDismiss() }, "onchain-speedup-sheet", sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            DialogTitle(stringResource(R.string.onchain_speedup_title))
            MutedText(stringResource(R.string.onchain_speedup_now, rateText(oldRate)), size = 13.sp)
            FeeTiers(fees, tier, { tier = it }, custom, { custom = it }, floor)
            if (feesResult?.isFailure == true) FeesRetry { feesAttempt++ }
            Txt(d?.let { stringResource(R.string.onchain_speedup_newFee, Currencies.formatSats(it.fee), rateText(it.feeRate)) } ?: "…", size = 14.sp, weight = FontWeight.Medium)
            ErrorText(onchainError(error ?: draft?.exceptionOrNull()))
            ModalAction(stringResource(R.string.onchain_speedup), {
                val dr = d ?: return@ModalAction
                error = null
                send.start(dr.amount + dr.fee) { c.onchainWallets.send(dr).also { if (it is SendOutcome.Sent) { c.swaps.replaced(txid, it.txid); c.convert.replaced(txid, it.txid) } } }
            }, Modifier.testTag("onchain-speedup-confirm"), enabled = d != null, loading = send.busy)
        }
    }
}

// ---- PSBT -------------------------------------------------------------------------------------------------------

/** An animated `ur:crypto-psbt` QR (a static one when it fits in a frame). */
@Composable
private fun PsbtQr(psbt: String) {
    val frame by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, psbt) {
        val enc = PsbtCodec.encoder(psbt)
        while (true) {
            value = withContext(Dispatchers.Default) { qrBitmap(enc.nextPart().uppercase()).asImageBitmap() }
            if (enc.isSinglePart) break
            delay(250)
        }
    }
    Box(Modifier.glass(LwShape.Card, GlassLevel.Regular).padding(12.dp)) {
        Box(Modifier.clip(RoundedCornerShape(22.dp)).background(Color.White).padding(16.dp)) {
            frame?.let { Image(it, null, Modifier.size(232.dp).testTag("psbt-qr"), filterQuality = FilterQuality.None) } ?: Spacer(Modifier.size(232.dp))
        }
    }
}

/**
 * A transaction waiting for signatures: show it to the other signers (animated QR, file, text), take theirs back
 * (scan, paste, file), sign here when this phone holds a key, and broadcast once there are enough.
 */
@Composable
fun OnchainPsbtScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wallets by c.onchain.wallets.collectAsState()
    val w = wallets.find { it.id == id }
    var psbt by remember { mutableStateOf(c.flow.psbt) }
    var adding by remember { mutableStateOf(psbt == null) }
    // Loaded here, not from a send of ours: this phone signs it only once it's been seen.
    var toSign by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    if (w == null) { LeaveWhenGone(); return }
    val status = remember(psbt) { psbt?.let { runCatching { c.onchainWallets.status(id, it) }.getOrNull() } }
    val wrong = stringResource(R.string.onchain_err_wrongPsbt)
    val invalid = stringResource(R.string.onchain_psbt_invalid)
    val saved = stringResource(R.string.onchain_psbt_saved)
    val maybeSent = stringResource(R.string.pay_maybeSent)
    val copied = stringResource(R.string.common_copied)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val p = psbt ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(PsbtCodec.bytes(p)) } } }.onSuccess { context.toast(saved) }
        }
    }
    val send = rememberAppSend<String> { result ->
        val txid = result.getOrElse {
            // It may be out: this same transaction can go again, but the review this came from must not build another.
            if (it is OnchainException) error = it.message else { error = maybeSent; c.flow.onchainSend = c.flow.onchainSend?.copy(maybeSent = true) }
            return@rememberAppSend
        }
        done = true
        c.flow.psbt = null
        nav.navigate(R0.onchainTx(id, txid)) { popUpTo(R0.HOME) }
    }
    /** Another copy of this PSBT (or the first one), merged in. */
    fun take(incoming: String) {
        error = null
        busy = true
        scope.launch {
            runCatching {
                val merged = psbt?.let { c.onchainWallets.combine(it, incoming) } ?: incoming
                c.onchainWallets.status(id, merged) // throws for a PSBT this wallet can't read
                merged
            }.onSuccess { if (psbt == null) toSign = !w.watchOnly; psbt = it; c.flow.psbt = it; adding = false }.onFailure { error = if (psbt == null) invalid else wrong }
            busy = false
        }
    }
    val paymentGate = rememberPaymentGate()
    // What leaves the wallet, for the lock's threshold; it always asks when the PSBT doesn't tell.
    val total = status?.fee?.let { fee -> status.sends.sumOf { it.second } + fee } ?: Long.MAX_VALUE
    fun sign() {
        val seen = psbt ?: return
        busy = true; error = null
        scope.launch {
            // A signature is this phone's yes: another signer can send it from there.
            if (paymentGate(total)) runCatching { c.onchainWallets.sign(id, seen) }.onSuccess { psbt = it; c.flow.psbt = it; toSign = false }.onFailure { error = it.message }
            busy = false
        }
    }
    val needsUs = toSign && status?.complete == false
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.onchain_psbt_title), if (!send.busy) ({ nav.popBackStack() }) else null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).animateContentSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (status != null) {
                SignatureDots(status.signed.coerceAtMost(status.required), status.required)
                Txt(
                    if (status.complete) stringResource(R.string.onchain_psbt_ready) else stringResource(R.string.onchain_psbt_signatures, status.signed, status.required),
                    size = 15.sp, weight = FontWeight.SemiBold, color = if (status.complete) Lw.Success else Lw.Text,
                )
                Column(Modifier.fillMaxWidth().card().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    status.sends.forEach { (to, sats) ->
                        Txt(grouped(to), Modifier.testTag("psbt-to"), size = 14.sp, mono = true)
                        KeyValueRow(stringResource(R.string.send_amountTitle), stringResource(R.string.common_sats, Currencies.formatSats(sats)))
                    }
                    KeyValueRow(stringResource(R.string.send_networkFee), status.fee?.let { stringResource(R.string.common_sats, Currencies.formatSats(it)) } ?: stringResource(R.string.onchain_psbt_feeUnknown))
                }
                if (needsUs) MutedText(stringResource(R.string.onchain_psbt_check), align = TextAlign.Center, size = 13.sp)
                else if (!status.complete) {
                    MutedText(stringResource(R.string.onchain_psbt_body), align = TextAlign.Center, size = 13.sp)
                    PsbtQr(psbt!!)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LwButton(stringResource(R.string.common_copy), { context.copyToClipboard(psbt!!, copied) }, Modifier.weight(1f), BtnVariant.Glass, icon = R.drawable.ic_copy)
                        LwButton(stringResource(R.string.common_share), { context.shareText(psbt!!) }, Modifier.weight(1f), BtnVariant.Glass, icon = L.drawable.lucide_ic_share_2)
                        LwButton(stringResource(R.string.onchain_psbt_save), { save.launch("lawallet-${System.currentTimeMillis() / 1000}.psbt") }, Modifier.weight(1f), BtnVariant.Glass, icon = L.drawable.lucide_ic_download)
                    }
                }
            } else if (psbt == null) MutedText(stringResource(R.string.onchain_psbt_load), Modifier.padding(top = 8.dp), align = TextAlign.Center)
            if (adding || psbt == null) PsbtInput(busy, ::take, { error = it })
            ErrorText(error)
        }
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            if (status?.complete == true) SwipeButton(stringResource(R.string.onchain_psbt_broadcast), {
                val signed = psbt!!
                error = null
                send.start(total) { c.onchainWallets.broadcast(id, signed) }
            }, loading = send.busy, done = done)
            else if (needsUs && !adding) LwButton(stringResource(R.string.onchain_psbt_sign), ::sign, Modifier.fillMaxWidth().testTag("psbt-sign"), BtnVariant.Primary, loading = busy, icon = L.drawable.lucide_ic_file_pen_line, size = BtnSize.Lg)
            else if (psbt != null && !adding) LwButton(stringResource(R.string.onchain_psbt_add), { adding = true }, Modifier.fillMaxWidth().testTag("psbt-add"), BtnVariant.Primary, icon = L.drawable.lucide_ic_scan_qr_code, size = BtnSize.Lg)
        }
    }
}

@Composable
private fun SignatureDots(signed: Int, required: Int) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
    repeat(required) { i ->
        val on = i < signed
        IconDisc(if (on) L.drawable.lucide_ic_check else L.drawable.lucide_ic_key_round, size = 36.dp, tint = if (on) Lw.Success else Lw.Text2)
    }
}

/** Takes a PSBT in: scanned (animated UR frames or a plain one), pasted, or opened from a file. */
@Composable
private fun PsbtInput(busy: Boolean, onPsbt: (String) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    val invalid = stringResource(R.string.onchain_psbt_invalid)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val p = runCatching { withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } }.getOrNull()?.let(PsbtCodec::fromBytes)
            if (p != null) onPsbt(p) else onError(invalid)
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (scanning) QrReader({ scanning = false }) { text ->
            if (scanning) PsbtCodec.parse(text)?.let { scanning = false; onPsbt(it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LwButton(stringResource(if (scanning) R.string.common_cancel else R.string.scan_short), { scanning = !scanning }, Modifier.weight(1f).testTag("psbt-scan"),
                BtnVariant.Glass, size = BtnSize.Md, icon = if (scanning) L.drawable.lucide_ic_x else L.drawable.lucide_ic_scan_qr_code, enabled = !busy)
            LwButton(stringResource(R.string.onchain_import_paste), {
                val t = context.clipboardText().orEmpty()
                PsbtCodec.parse(t)?.let(onPsbt) ?: onError(invalid)
            }, Modifier.weight(1f).testTag("psbt-paste"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_clipboard_paste, enabled = !busy)
            LwButton(stringResource(R.string.onchain_psbt_file), { open.launch(arrayOf("*/*")) }, Modifier.weight(1f), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_folder_open, enabled = !busy)
        }
    }
}

/** Confirmations an onchain tx needs before the app calls it settled (and stops showing its blocks). */
internal const val SAFE_CONFIRMATIONS = 6

/**
 * Six blocks in a row, one per confirmation: the confirmed ones solid, the rest at half strength, and the one being mined
 * breathing in and out. When a block lands it springs in (a small pop as it fills). Animated values are read in the
 * draw/layer phase only. [active] is false while the strip sits on a page that is not in front.
 */
@Composable
internal fun BlockStrip(confirmed: Int, tone: Color, modifier: Modifier = Modifier, block: androidx.compose.ui.unit.Dp = 12.dp, active: Boolean = true) {
    // Mining breathes only while the strip is in front ([active]) and a block is still due.
    val pulse = if (active && confirmed < SAFE_CONFIRMATIONS) androidx.compose.animation.core.rememberInfiniteTransition(label = "mining")
        .animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(950, easing = androidx.compose.animation.core.FastOutSlowInEasing), androidx.compose.animation.core.RepeatMode.Reverse), label = "pulse") else null
    Row(modifier.testTag("block-strip"), horizontalArrangement = Arrangement.spacedBy(block / 3), verticalAlignment = Alignment.CenterVertically) {
        repeat(SAFE_CONFIRMATIONS) { i ->
            val fill = androidx.compose.animation.core.animateFloatAsState(
                if (i < confirmed) 1f else 0f,
                androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = androidx.compose.animation.core.Spring.StiffnessLow), label = "block$i",
            )
            val mined = i == confirmed
            Box(
                Modifier.size(block).graphicsLayer {
                    val f = fill.value.coerceIn(0f, 1.2f)
                    val p = if (mined) pulse?.value ?: 0f else 0f
                    alpha = (0.5f + 0.5f * f.coerceAtMost(1f)).coerceAtLeast(0.5f + 0.42f * p)
                    // Landing: overshoots a little past full size; mining: breathes slightly.
                    val pop = if (f > 0f && f < 1.2f) 1f + 0.22f * kotlin.math.sin(Math.PI * f.coerceAtMost(1f)).toFloat() else 1f
                    scaleX = pop * (1f - 0.08f * (1f - p) * (if (mined) 1f else 0f)); scaleY = scaleX
                }.drawBehind {
                    val r = androidx.compose.ui.geometry.CornerRadius(size.minDimension * 0.28f)
                    drawRoundRect(tone, cornerRadius = r)
                    // A lit top edge: reads as a block, not a dot.
                    drawRoundRect(Color.White.copy(alpha = 0.28f), size = androidx.compose.ui.geometry.Size(size.width, size.height * 0.34f), cornerRadius = r)
                },
            )
        }
    }
}

/** For the activity list: a pending row's second line. */
@Composable
internal fun pendingLine(tx: io.lawallet.wallet.app.OnchainTx) =
    if (tx.incoming) stringResource(R.string.onchain_tx_unconfirmed)
    else tx.feeRate?.let { stringResource(R.string.onchain_pending_outSub, rateText(it)) } ?: stringResource(R.string.onchain_tx_unconfirmed)

