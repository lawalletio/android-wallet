package io.lawallet.wallet.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.OnchainException
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.core.ln.BankDestination.Phase
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.core.token.toSats
import io.lawallet.wallet.ui.LeaveWhenGone
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.AmountKeypad
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.ConfirmDialog
import io.lawallet.wallet.ui.components.Countdown
import io.lawallet.wallet.ui.components.EmptyState
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.GlassIconButton
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MonoLabel
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.PayBar
import io.lawallet.wallet.ui.components.Pill
import io.lawallet.wallet.ui.components.ProviderLogo
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.keypadDisplay
import io.lawallet.wallet.ui.components.providerName
import io.lawallet.wallet.ui.components.rememberTimeLeft
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.Tone
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import com.composables.icons.lucide.R as L

/*
 * Swap: moving funds between the user's own wallets on different networks (onchain, Lightning, USDT) through a
 * provider. One form (from, to, how much), a review that says what it costs and who is trusted with it, then the
 * order's progress. `Convert` in code: `Swap` is the ARS cash-out. The engine is ConvertRepository.
 */

/** A wallet a swap starts from or lands in. [walletId]: null on Lightning (the wallet in use). [balance]: base units. */
internal data class ConvertSide(val rail: Rail, val walletId: String?, val name: String, val balance: Long?) {
    val key get() = "${rail.key}|${walletId.orEmpty()}"
}

internal val Rail.unit get() = if (kind == Rail.Kind.USDT) "USDT" else "sats"
internal fun Rail.text(amount: Long) = (if (kind == Rail.Kind.USDT) Usdt.format(amount) else Currencies.formatSats(amount)) + " " + unit
private fun ConvertQuote.receiveText() = (if (fixed) "" else "≈ ") + to.text(receive)

/** A network by its name, the asset first where it isn't bitcoin: "Lightning", "Bitcoin", "USDT · Tron". */
@Composable
internal fun railLabel(rail: Rail): String = when (rail.kind) {
    Rail.Kind.LIGHTNING -> stringResource(R.string.network_lightning)
    Rail.Kind.ONCHAIN -> stringResource(R.string.network_onchain)
    Rail.Kind.USDT -> "USDT · ${rail.network?.label}"
}

/** A network's own mark, in its own colour: the one place a swap page shows a second tone. */
@Composable
internal fun RailMark(rail: Rail, size: Int) = when (rail.kind) {
    Rail.Kind.USDT -> UsdtMark(rail.network ?: TokenNetwork.TRON, size)
    Rail.Kind.ONCHAIN -> IconDisc(L.drawable.lucide_ic_bitcoin, size = size.dp, tint = Tone.Bitcoin.base)
    Rail.Kind.LIGHTNING -> IconDisc(L.drawable.lucide_ic_zap, size = size.dp, tint = Tone.Lightning.base)
}

private fun trustLabel(t: Trust) = when (t) { Trust.EXCHANGE -> R.string.convert_trust_EXCHANGE; Trust.BRIDGE -> R.string.convert_trust_BRIDGE; Trust.ATOMIC -> R.string.convert_trust_ATOMIC }
private fun trustBody(t: Trust) = when (t) { Trust.EXCHANGE -> R.string.convert_trust_EXCHANGE_body; Trust.BRIDGE -> R.string.convert_trust_BRIDGE_body; Trust.ATOMIC -> R.string.convert_trust_ATOMIC_body }

/**
 * The wallets a swap can use: the Lightning wallet in use, mainnet onchain wallets and USDT wallets, primaries first.
 * [paying]: only those that can sign alone (an order's price holds for minutes: no time for other signers).
 */
@Composable
private fun convertSides(paying: Boolean): List<ConvertSide> {
    val c = LocalContainer.current
    val ln by c.wallet.client.collectAsState()
    val lnBalance by c.wallet.balance.collectAsState()
    val onchain by c.onchain.wallets.collectAsState()
    val onchainStates by c.onchainWallets.states.collectAsState()
    val usdt by c.tokens.wallets.collectAsState()
    val usdtStates by c.tokenWallets.states.collectAsState()
    val lightning = stringResource(R.string.convert_lightningWallet)
    return buildList {
        if (ln != null) add(ConvertSide(Rail.Lightning, null, lightning, lnBalance))
        onchain.filter { if (paying) it.paysSwaps else it.chain == Chain.MAINNET }.sortedByDescending { it.isPrimary }
            .forEach { add(ConvertSide(Rail.Onchain, it.id, it.name, onchainStates[it.id]?.balance?.total)) }
        usdt.sortedByDescending { it.isPrimary }.forEach { add(ConvertSide(Rail.usdt(it.network), it.id, it.name, usdtStates[it.id]?.usdt)) }
    }
}

/** Whether the instance has a swap provider switched on: every way into a swap hides without one. */
@Composable
internal fun convertAvailable(): Boolean {
    val c = LocalContainer.current
    val settings by c.session.settings.collectAsState()
    return remember(settings) { c.convert.enabled(settings).isNotEmpty() }
}

/** An onchain wallet a swap can be paid from: mainnet and signing alone (a price holds for minutes: no time for other signers). */
internal val OnchainWallet.paysSwaps get() = chain == Chain.MAINNET && canSend && !watchOnly && !multisig

/** A swap opened from Home: from the primary wallet of the page in front. */
internal fun convertFromHome(c: AppContainer): String = when (HomePager.page) {
    ONCHAIN -> c.onchain.wallets.value.firstOrNull { it.isPrimary && it.paysSwaps }?.let { R0.convert(Rail.Onchain.key, it.id) }
    USDT -> c.tokens.wallets.value.firstOrNull { it.isPrimary }?.let { R0.convert(Rail.usdt(it.network).key, it.id) }
    else -> R0.convert(Rail.Lightning.key)
} ?: R0.convert()

// ---------- form ----------

/** From, to and how much, with what it gives right now. [fromKey] and [fromWallet]: the side the user came from. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConvertScreen(fromKey: String?, fromWallet: String?) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val tone = LocalTone.current
    val payers = convertSides(paying = true)
    val receivers = convertSides(paying = false)
    var fromSel by rememberSaveable { mutableStateOf(fromKey?.let { "$it|${fromWallet.orEmpty()}" }) }
    var toSel by rememberSaveable { mutableStateOf<String?>(null) }
    val from = payers.firstOrNull { it.key == fromSel } ?: payers.firstOrNull { it.rail.key == fromKey } ?: payers.firstOrNull()
    // Lands on another network: the one picked, else the other asset (bitcoin ↔ dollars) before the other Bitcoin layer.
    val to = from?.let { f ->
        receivers.filter { it.rail != f.rail }.let { r -> r.firstOrNull { it.key == toSel } ?: r.firstOrNull { (it.rail.kind == Rail.Kind.USDT) != (f.rail.kind == Rail.Kind.USDT) } ?: r.firstOrNull() }
    }
    var picking by remember { mutableStateOf<Boolean?>(null) } // true: the From side
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.convert_title), { nav.popBackStack() })
        if (from == null || to == null) {
            EmptyState(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_empty_title), stringResource(R.string.convert_empty_body), Modifier.padding(horizontal = 32.dp, vertical = 48.dp).testTag("convert-empty"))
            return@Column
        }
        val usdt = from.rail.kind == Rail.Kind.USDT
        var raw by rememberSaveable(usdt) { mutableStateOf("0") }
        val amount = (if (usdt) Usdt.parse(raw) else raw.toLongOrNull()) ?: 0L
        // The pair's limits, from the providers that turned an amount down: they stay while the next amount is asked.
        var limits by remember(from.rail, to.rail) { mutableStateOf<Pair<Long, Long>?>(null) }
        val quotes by produceState<List<Result<ConvertQuote>>?>(null, from.rail, to.rail, amount) {
            value = null
            nav.awaitSettled()
            delay(300) // still typing
            while (true) {
                val got = c.convert.quotes(from.rail, to.rail, amount)
                val refused = got.mapNotNull { it.exceptionOrNull() as? ConvertException }
                val lo = refused.mapNotNull { it.min }.minOrNull()
                val hi = refused.mapNotNull { it.max }.maxOrNull()
                if (lo != null && hi != null) limits = lo to hi
                value = got
                delay(REQUOTE_MS)
            }
        }
        val got = quotes
        val good = got.orEmpty().mapNotNull { it.getOrNull() }
        // The offer in use: the one picked while it still answers, else the best (the most received).
        var pick by rememberSaveable(from.rail, to.rail) { mutableStateOf<String?>(null) }
        var offers by remember { mutableStateOf(false) }
        val best = good.firstOrNull { it.provider == pick } ?: good.firstOrNull()
        val lim = limits
        val over = from.balance != null && amount > from.balance
        val outside = lim != null && amount > 0 && (amount < lim.first || amount > lim.second)
        val problem = when {
            over -> stringResource(if (usdt) R.string.usdt_err_noUsdt else R.string.send_preview_notEnoughBalance)
            got == null || best != null || outside -> null
            got.isEmpty() -> stringResource(R.string.convert_noProvider)
            amount == 0L -> null
            got.all { it.exceptionOrNull() is IOException } -> stringResource(R.string.convert_offline)
            else -> stringResource(R.string.convert_noProvider)
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Column(Modifier.fillMaxWidth().card()) {
                    SideRow(stringResource(R.string.convert_from), from, "convert-from") { picking = true }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.06f)))
                    SideRow(stringResource(R.string.convert_to), to, "convert-to") { picking = false }
                }
                // Only when what's on the To side can pay too.
                if (payers.any { it.key == to.key }) GlassIconButton(L.drawable.lucide_ic_arrow_up_down, { fromSel = to.key; toSel = from.key }, Modifier.testTag("convert-flip"), size = 36.dp)
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AmountDisplay(keypadDisplay(raw, if (usdt) "USD" else "SAT"), from.rail.unit, figureTag = "convert-amount")
                Txt(best?.let { stringResource(R.string.convert_receive, it.receiveText()) } ?: " ", Modifier.testTag("convert-receive"), size = 17.sp, weight = FontWeight.SemiBold, color = tone.light, maxLines = 1)
                when {
                    problem != null -> ErrorText(problem, Modifier.testTag("convert-problem"))
                    // Several answered: the line says this is the best of them, and opens them all.
                    best != null -> Row(Modifier.clickable(enabled = good.size > 1) { offers = true }.testTag("convert-via"), verticalAlignment = Alignment.CenterVertically) {
                        val via = stringResource(R.string.convert_viaEta, providerName(best.provider), best.etaMinutes)
                        MutedText(if (good.size > 1 && best == good.first()) "${stringResource(R.string.convert_bestOf, good.size)} · $via" else via, size = 13.sp)
                        if (good.size > 1) LwIcon(L.drawable.lucide_ic_chevron_down, Modifier.padding(start = 4.dp), size = 14.dp, tint = Lw.Text3)
                    }
                    lim != null -> Txt(stringResource(R.string.convert_limits, from.rail.text(lim.first), from.rail.text(lim.second)), Modifier.testTag("convert-limits"), size = 13.sp, color = if (outside) Lw.Warning else Lw.Text3, maxLines = 1)
                    else -> MutedText(" ", size = 13.sp)
                }
            }
            AmountKeypad(raw, { raw = it }, Currencies.keypadMode(if (usdt) "USD" else "SAT"), Modifier.weight(1f).fillMaxWidth())
        }
        LwButton(
            stringResource(R.string.common_continue), {
                best?.let { c.flow.startConvert(FlowStore.Convert(from.rail, from.walletId, to.rail, to.walletId, it, good)); nav.navigate(R0.CONVERT_REVIEW) }
            }, Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding().testTag("convert-continue"), BtnVariant.Primary, enabled = best != null && !over, size = BtnSize.Lg,
        )
        if (offers) LwBottomSheet({ offers = false }, "convert-offers") {
            MonoLabel(stringResource(R.string.convert_offers), Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp))
            Offers(good, best?.provider) { offers = false; pick = it.provider }
            Spacer(Modifier.height(16.dp).navigationBarsPadding())
        }
        picking?.let { isFrom ->
            SideSheet(if (isFrom) payers else receivers, (if (isFrom) from else to).key, if (isFrom) "convert-from-sheet" else "convert-to-sheet", { picking = null }) { s ->
                // The other side's network: the two trade places (or From moves on, when what was there can't pay).
                if (isFrom) { if (s.rail == to.rail) toSel = from.key; fromSel = s.key }
                else {
                    if (s.rail == from.rail) fromSel = (payers.firstOrNull { it.key == to.key } ?: payers.firstOrNull { it.rail != s.rail })?.key ?: return@SideSheet
                    toSel = s.key
                }
            }
        }
    }
}

@Composable
private fun SideRow(caption: String, s: ConvertSide, tag: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp).testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
) {
    RailMark(s.rail, 36)
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
        Txt(caption, size = 12.sp, color = Lw.Text3)
        Txt(railLabel(s.rail), size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
    }
    Column(horizontalAlignment = Alignment.End) {
        if (s.walletId != null) Txt(s.name, size = 13.sp, color = Lw.Text2, maxLines = 1)
        s.balance?.let { Txt(s.rail.text(it), size = 13.sp, color = Lw.Text3, maxLines = 1) }
    }
    Spacer(Modifier.width(6.dp))
    LwIcon(L.drawable.lucide_ic_chevron_down, size = 16.dp, tint = Lw.Text3)
}

/** The wallets to pick a side from, under their network. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SideSheet(sides: List<ConvertSide>, selected: String, tag: String, onDismiss: () -> Unit, onPick: (ConvertSide) -> Unit) = LwBottomSheet(onDismiss, tag) {
    sides.groupBy { it.rail }.forEach { (rail, list) ->
        MonoLabel(railLabel(rail), Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp))
        list.forEach { s ->
            SettingsRow(
                s.name, { onDismiss(); onPick(s) }, Modifier.testTag("convert-side-${s.rail.key}"), leading = { RailMark(s.rail, 36) }, value = s.balance?.let { s.rail.text(it) },
                trailing = { if (s.key == selected) LwIcon(L.drawable.lucide_ic_check, size = 18.dp, tint = LocalTone.current.light) },
            )
        }
    }
    Spacer(Modifier.height(16.dp).navigationBarsPadding())
}

/** Every provider's offer for this swap, the most received first: the first is the best rate, the check is the one in use. */
@Composable
private fun Offers(quotes: List<ConvertQuote>, selected: String?, enabled: Boolean = true, onPick: (ConvertQuote) -> Unit) = quotes.forEachIndexed { i, o ->
    val mine = o.provider == selected
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = enabled) { onPick(o) }.alpha(if (enabled || mine) 1f else 0.4f)
            .padding(horizontal = 14.dp, vertical = 8.dp).testTag("convert-offer-${o.provider}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderLogo(o.provider, 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(providerName(o.provider), Modifier.weight(1f), size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                Txt(o.receiveText(), Modifier.padding(start = 8.dp), size = 15.sp, weight = FontWeight.Medium, maxLines = 1)
                Box(Modifier.width(26.dp), contentAlignment = Alignment.CenterEnd) {
                    if (mine) LwIcon(L.drawable.lucide_ic_check, Modifier.testTag("convert-offer-picked"), size = 18.dp, tint = LocalTone.current.light)
                }
            }
            // The mark drops to a line of its own where a long label leaves it no room: nothing here is cut short.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Txt("${stringResource(trustLabel(o.trust))} · ${stringResource(R.string.convert_etaValue, o.etaMinutes)}", size = 13.sp, color = Lw.Text3, maxLines = 1)
                if (i == 0) Pill(stringResource(R.string.swap_bestRate), Lw.Success, Modifier.testTag("convert-offer-best"))
            }
        }
    }
}

// ---------- review ----------

/** From → provider → to, with chevrons drifting toward where it lands while [active]. */
@Composable
private fun ConvertMarks(q: ConvertQuote, active: Boolean) {
    val t = if (active) rememberInfiniteTransition(label = "flow").animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "drift") else null
    Row(verticalAlignment = Alignment.CenterVertically) {
        RailMark(q.from, 44)
        Chevrons(t)
        ProviderLogo(q.provider, 44.dp)
        Chevrons(t)
        RailMark(q.to, 44)
    }
}

@Composable
private fun Note(icon: Int, text: String, color: Color, modifier: Modifier = Modifier) = Row(modifier.padding(horizontal = 6.dp)) {
    LwIcon(icon, Modifier.padding(top = 2.dp), size = 15.dp, tint = color)
    Spacer(Modifier.width(8.dp))
    Txt(text, size = 13.sp, color = color, lineHeight = 18.sp)
}

/** A swap's failure in the user's words: each wallet's own for its payment, the order's for the rest. */
@Composable
private fun convertError(e: Throwable?, from: Rail): String? = when (e) {
    null -> null
    is ConvertException -> stringResource(when (e.reason) { ConvertException.Reason.EXPIRED -> R.string.convert_quoteExpired; ConvertException.Reason.MISMATCH -> R.string.convert_err_mismatch; else -> R.string.convert_noProvider })
    is OnchainException -> onchainError(e)
    is TokenException -> usdtError(e, from.network ?: TokenNetwork.TRON)
    is IOException -> stringResource(R.string.convert_offline)
    else -> payError(e, stringResource(R.string.convert_err_failed))
}

private fun pct(share: Double) = BankDestination.formatPct(share.coerceAtLeast(0.0) * 100)

/**
 * What a swap gives and costs, who carries it out and how far they're trusted, then the swipe. The swipe opens the
 * order (saved before anything moves) and pays its deposit from the From wallet; a second try pays that same order.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConvertReviewScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val f = c.flow.convert.collectAsState().value
    if (f == null) { LeaveWhenGone(); return }
    val q = f.quote
    val run = c.flow.convertRun
    val order = c.convert.orders.collectAsState().value.firstOrNull { it.id == f.orderId }
    val rates by c.rates.rates.collectAsState()
    val name = providerName(q.provider)
    val onchainWallet = c.onchain.wallets.collectAsState().value.firstOrNull { it.id == f.fromWallet }?.takeIf { q.from.kind == Rail.Kind.ONCHAIN }
    val usdtWallet = c.tokens.wallets.collectAsState().value.firstOrNull { it.id == f.fromWallet }?.takeIf { q.from.kind == Rail.Kind.USDT }
    val usdtState = c.tokenWallets.states.collectAsState().value[f.fromWallet]
    val onchainState = c.onchainWallets.states.collectAsState().value[f.fromWallet]
    val lnBalance by c.wallet.balance.collectAsState()
    val balance = when (q.from.kind) { Rail.Kind.LIGHTNING -> lnBalance; Rail.Kind.ONCHAIN -> onchainState?.balance?.total; Rail.Kind.USDT -> usdtState?.usdt }
    val short = balance != null && balance < q.send
    var feesAttempt by remember { mutableStateOf(0) }
    val feesResult = if (onchainWallet != null) fees(Chain.MAINNET, feesAttempt) else null
    val fees = feesResult?.getOrNull()
    var tier by rememberSaveable { mutableStateOf(1) }
    var custom by rememberSaveable { mutableStateOf<Double?>(null) }
    val rate = when (tier) { 0 -> fees?.fast; 1 -> fees?.medium; 2 -> fees?.slow; else -> custom }
    // What a USDT transfer takes from the fee coin, as the wallet last saw it; the real quote is made when it pays.
    val gas = usdtState?.fees?.perTransfer?.takeIf { usdtWallet != null }
    val gasShort = usdtState != null && gas != null && usdtState.native < gas
    val paymentGate = rememberPaymentGate()
    val leftMs = rememberTimeLeft(order?.expiresAt ?: q.expiresAt)
    val expired = leftMs != null && leftMs <= 0
    val maybePaid = order?.maybePaid == true && !run.paying // marked while it's being sent, too
    var requoting by remember { mutableStateOf(false) }
    var requoteFailed by remember { mutableStateOf(false) }
    var trust by remember { mutableStateOf(false) }
    var topUp by remember { mutableStateOf(false) }
    var costOpen by rememberSaveable { mutableStateOf(false) }
    // Backing out of an order nobody paid drops it; a paid one is the status screen's.
    fun leave() {
        if (run.paying) return // asked of the run, not of what was last drawn: back can come right after the tap
        f.orderId?.let { c.convert.abandon(it) }
        nav.popBackStack()
    }
    BackHandler { if (!run.done) leave() }
    fun pay() {
        if (onchainWallet != null && rate == null) return
        // The lock's threshold is in sats: USDT counts at the going rate, and always asks when there's none.
        val sats = if (q.from.kind == Rail.Kind.USDT) Usdt.toSats(q.send, rates) ?: Long.MAX_VALUE else q.send
        run.start(scope, c.scope, { paymentGate(sats) }) {
            val id = f.orderId ?: c.convert.create(q, f.fromWallet, f.toWallet).id.also { c.flow.convert.value = f.copy(orderId = it) }
            c.convert.pay(id, rate)
        }
    }
    fun requote() {
        if (requoting) return
        requoting = true
        scope.launch {
            f.orderId?.let { c.convert.abandon(it) }
            val fresh = c.convert.quotes(q.from, q.to, q.send).mapNotNull { it.getOrNull() }
            val pick = fresh.firstOrNull { it.provider == q.provider } ?: fresh.firstOrNull()
            requoteFailed = pick == null
            if (pick != null) { run.clearError(); c.flow.convert.value = f.copy(quote = pick, quotes = fresh, orderId = null) }
            requoting = false
        }
    }
    LaunchedEffect(run.done, maybePaid) {
        val id = f.orderId ?: return@LaunchedEffect
        if (!run.done && !maybePaid) return@LaunchedEffect
        delay(450) // the swipe lands on its check before the screen moves on
        nav.navigate(R0.convertOrder(id)) { popUpTo(R0.HOME) }
    }
    val cost = q.cost(rates)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.swap_reviewTitle), ::leave)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().card().padding(vertical = 24.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ConvertMarks(q, active = !run.done)
                Spacer(Modifier.height(18.dp))
                Txt(stringResource(R.string.convert_youReceive), size = 14.sp, color = Lw.Text3)
                AmountDisplay((if (q.fixed) "" else "≈ ") + q.to.text(q.receive).substringBeforeLast(' '), q.to.unit, figureTag = "convert-review-receive")
                MutedText("${stringResource(R.string.convert_youSend)} ${q.from.text(q.send)}", Modifier.testTag("convert-review-send"))
                if (leftMs != null) {
                    Spacer(Modifier.height(10.dp))
                    Countdown(leftMs, R.string.convert_quoteFor, R.string.convert_quoteExpired, "convert-countdown")
                }
            }
            SettingsGroup {
                SettingsRow(stringResource(R.string.convert_from), null, leading = { RailMark(q.from, 32) }, value = onchainWallet?.name ?: usdtWallet?.name ?: railLabel(q.from),
                    subtitle = balance?.let { "${stringResource(R.string.claim_available)}: ${q.from.text(it)}" }, trailing = {})
                SettingsRow(stringResource(R.string.convert_to), null, leading = { RailMark(q.to, 32) }, value = railLabel(q.to), trailing = {})
            }
            // Every offer that answered, the best first. They can be told apart until this one's order is open.
            val compared = f.quotes.size > 1
            if (compared) SettingsGroup(stringResource(R.string.convert_offers)) {
                Offers(f.quotes, q.provider, enabled = f.orderId == null && !run.paying) { run.clearError(); c.flow.convert.value = f.copy(quote = it) }
            }
            if (onchainWallet != null) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FieldCaption(stringResource(R.string.convert_sendFee))
                FeeTiers(fees, tier, { if (!run.paying) tier = it }, custom, { if (!run.paying) custom = it })
            }
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!compared) KeyValueRow(stringResource(R.string.cashOut_via), name) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProviderLogo(q.provider, 20.dp)
                        Spacer(Modifier.width(6.dp))
                        Txt(name, size = 14.sp)
                    }
                }
                Box(Modifier.clickable { trust = true }.testTag("convert-trust")) {
                    KeyValueRow(stringResource(R.string.convert_type), "") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Txt(stringResource(trustLabel(q.trust)), size = 14.sp)
                            LwIcon(L.drawable.lucide_ic_info, Modifier.padding(start = 4.dp), size = 14.dp, tint = Lw.Text3)
                        }
                    }
                }
                // One figure for everything it costs, opening into its parts. Without rates to compare both sides, just the parts.
                if (cost != null) Box(Modifier.clickable { costOpen = !costOpen }.testTag("convert-cost")) {
                    KeyValueRow(stringResource(R.string.convert_cost), "") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Txt(stringResource(R.string.convert_costPct, pct(cost)), size = 14.sp)
                            LwIcon(if (costOpen) L.drawable.lucide_ic_chevron_up else L.drawable.lucide_ic_chevron_down, Modifier.padding(start = 4.dp), size = 14.dp, tint = Lw.Text3)
                        }
                    }
                }
                if (costOpen || cost == null) {
                    // A provider that gives one price, its fees inside it, has no parts to show.
                    if (q.providerFee == 0L && q.networkFee == 0L) MutedText(stringResource(R.string.convert_feesIncluded, name), Modifier.testTag("convert-fees-included"), size = 13.sp)
                    else {
                        KeyValueRow(stringResource(R.string.convert_providerFee, name), q.from.text(q.providerFee))
                        KeyValueRow(stringResource(R.string.convert_payoutFee), q.to.text(q.networkFee))
                    }
                }
                if (gas != null && usdtWallet != null) KeyValueRow(stringResource(R.string.convert_sendFee), "${usdtWallet.network.formatNative(gas)} ${usdtWallet.network.native}")
                KeyValueRow(stringResource(R.string.convert_eta), stringResource(R.string.convert_etaValue, q.etaMinutes))
                if (q.from.kind != Rail.Kind.LIGHTNING) KeyValueRow(stringResource(R.string.convert_refund), onchainWallet?.name ?: usdtWallet?.name ?: railLabel(q.from))
            }
            if (cost != null && cost > COSTLY) Note(L.drawable.lucide_ic_triangle_alert, stringResource(R.string.convert_costHigh, pct(cost)), Lw.Warning, Modifier.testTag("convert-costly"))
            if (!q.fixed) Note(L.drawable.lucide_ic_info, stringResource(R.string.convert_floating, name), Lw.Text2)
            Spacer(Modifier.height(4.dp))
        }
        // What stops the swap stays in sight, by the button it switches off: the offers push the rest of the page off screen.
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onchainWallet != null && feesResult?.isFailure == true) FeesRetry { feesAttempt++ }
            if (gasShort && usdtWallet != null && gas != null && usdtState != null) {
                val n = usdtWallet.network
                Note(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_send_notEnoughFee, n.native, n.formatNative(gas - usdtState.native)), Lw.Warning, Modifier.padding(top = 10.dp).testTag("convert-nofee"))
                LwButton(stringResource(R.string.usdt_topUp, n.native), { topUp = true }, Modifier.fillMaxWidth().testTag("convert-topup"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_plus)
            }
            ErrorText(
                when {
                    short -> stringResource(if (q.from.kind == Rail.Kind.USDT) R.string.usdt_err_noUsdt else R.string.send_preview_notEnoughBalance)
                    requoteFailed -> stringResource(R.string.convert_noProvider)
                    else -> convertError(run.error, q.from)
                },
                Modifier.fillMaxWidth().padding(top = 10.dp).testTag("convert-error"),
            )
        }
        if (expired && !run.paying && !run.done && !maybePaid) LwButton(
            stringResource(R.string.convert_newQuote), ::requote,
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).testTag("convert-requote"), size = BtnSize.Lg, loading = requoting,
        )
        else PayBar(
            stringResource(R.string.convert_slide), stringResource(R.string.convert_confirm, q.from.text(q.send)), ::pay, ::leave,
            enabled = !expired && !short && !gasShort && !maybePaid && !run.done && (onchainWallet == null || rate != null),
            paying = run.paying, done = run.done, modifier = Modifier.navigationBarsPadding(), tag = "convert-pay",
        )
    }
    if (trust) ConfirmDialog(stringResource(trustBody(q.trust), name), stringResource(R.string.common_ok), { trust = false }, { trust = false }, title = stringResource(trustLabel(q.trust)))
    if (topUp && usdtWallet != null) TopUpSheet(usdtWallet, usdtState) { topUp = false }
}

// ---------- order ----------

private fun phaseOf(s: Status, paid: Boolean) = when (s) {
    Status.AWAITING -> if (paid) Phase.Transferring else Phase.Awaiting
    Status.EMERGENCY, Status.REVIEW, Status.REFUNDING -> Phase.Awaiting
    Status.CONFIRMING, Status.EXCHANGING, Status.SENDING -> Phase.Transferring
    Status.DONE -> Phase.Completed
    Status.FAILED -> Phase.Failed
    Status.EXPIRED -> Phase.Expired
    Status.REFUNDED -> Phase.Canceled
}

private fun statusTitle(s: Status, paid: Boolean) = when (s) {
    Status.AWAITING -> if (paid) R.string.convert_status_PAID else R.string.convert_status_AWAITING
    Status.CONFIRMING -> R.string.convert_status_CONFIRMING
    Status.EXCHANGING -> R.string.convert_status_EXCHANGING
    Status.SENDING -> R.string.convert_status_SENDING
    Status.DONE -> R.string.convert_status_DONE
    Status.EXPIRED -> R.string.convert_status_EXPIRED
    Status.EMERGENCY -> R.string.convert_status_EMERGENCY
    Status.REFUNDED -> R.string.convert_status_REFUNDED
    Status.FAILED -> R.string.convert_status_FAILED
    Status.REVIEW -> R.string.convert_status_REVIEW
    Status.REFUNDING -> R.string.convert_status_REFUNDING
}

/** What happened and where the funds are. */
@Composable
private fun statusBody(s: Status, paid: Boolean, provider: String) = when (s) {
    Status.AWAITING -> if (paid) stringResource(R.string.convert_status_PAID_body, provider) else stringResource(R.string.convert_status_AWAITING_body)
    Status.CONFIRMING -> stringResource(R.string.convert_status_CONFIRMING_body, provider)
    Status.EXCHANGING -> stringResource(R.string.convert_status_EXCHANGING_body, provider)
    Status.SENDING -> stringResource(R.string.convert_status_SENDING_body, provider)
    Status.DONE -> stringResource(R.string.convert_status_DONE_body)
    // Paid, and the provider closed the order without seeing it: what was sent is not lost, and the screen doesn't say nothing was.
    Status.EXPIRED -> if (paid) stringResource(R.string.convert_status_EXPIRED_paid_body, provider) else stringResource(R.string.convert_status_EXPIRED_body)
    Status.EMERGENCY -> stringResource(R.string.convert_status_EMERGENCY_body, provider)
    Status.REFUNDED -> stringResource(R.string.convert_status_REFUNDED_body, provider)
    Status.FAILED -> stringResource(R.string.convert_status_FAILED_body, provider)
    Status.REVIEW -> stringResource(R.string.convert_status_REVIEW_body, provider)
    Status.REFUNDING -> stringResource(R.string.convert_status_REFUNDING_body, provider)
}

/** A swap order, live: where the funds are, what it gave, the provider and the order ID to quote to them. */
@Composable
fun ConvertOrderScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val o = c.convert.orders.collectAsState().value.firstOrNull { it.id == id }
    DisposableEffect(id) {
        c.convert.watching.value = id
        onDispose { if (c.convert.watching.value == id) c.convert.watching.value = null }
    }
    LaunchedEffect(id) { nav.awaitSettled(); runCatching { c.convert.refresh(id) } }
    if (o == null) { LeaveWhenGone(); return }
    val q = o.quote
    val name = providerName(q.provider)
    val open = o.status.open
    val now by produceState(System.currentTimeMillis(), open) { while (open) { delay(1000); value = System.currentTimeMillis() } }
    val status = o.statusAt(now)
    val paid = !o.unpaid
    // Sent, and nobody said whether it went out: the screen doesn't claim either.
    val unsure = o.maybePaid && o.payin == null && status == Status.AWAITING
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<Throwable?>(null) }
    fun answer(refund: Boolean) {
        busy = true; failed = null
        scope.launch { runCatching { c.convert.resolve(id, refund) }.onFailure { failed = it }; busy = false }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { if (!nav.popBackStack()) nav.goHome() }, close = true)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                StatusHero(phaseOf(status, paid), q.provider)
                Spacer(Modifier.height(16.dp))
                Txt(stringResource(if (unsure) R.string.convert_status_UNSURE else statusTitle(status, paid)), align = TextAlign.Center, style = LwType.Title, modifier = Modifier.testTag("convert-status"))
                if (!unsure) {
                    Spacer(Modifier.height(6.dp))
                    MutedText(statusBody(status, paid, name), align = TextAlign.Center, size = 13.sp)
                }
                Spacer(Modifier.height(14.dp))
                AmountDisplay((if (o.received != null || q.fixed) "" else "≈ ") + q.to.text(o.received ?: q.receive).substringBeforeLast(' '), q.to.unit, figureTag = "convert-order-receive")
                MutedText("−" + q.from.text(o.depositAmount))
            }
            if (unsure) Note(L.drawable.lucide_ic_triangle_alert, stringResource(R.string.convert_maybePaid), Lw.Warning, Modifier.testTag("convert-maybe"))
            if (status == Status.EMERGENCY) Column(Modifier.fillMaxWidth().testTag("convert-emergency"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LwButton(stringResource(R.string.convert_refundAction), { answer(true) }, Modifier.fillMaxWidth().testTag("convert-refund"), BtnVariant.Primary, enabled = !busy, loading = busy, size = BtnSize.Lg)
                LwButton(stringResource(R.string.convert_continueAction), { answer(false) }, Modifier.fillMaxWidth().testTag("convert-proceed"), BtnVariant.Glass, enabled = !busy)
                ErrorText(convertError(failed, q.from), Modifier.fillMaxWidth())
            }
            StepTimeline(
                listOf(
                    stringResource(R.string.swap_step_created) to null,
                    stringResource(R.string.convert_step_payment) to railLabel(q.from),
                    stringResource(R.string.convert_step_confirm) to null,
                    stringResource(R.string.convert_step_swap, name) to null,
                    stringResource(R.string.convert_step_received) to railLabel(q.to),
                ),
                done = when (status) {
                    Status.AWAITING, Status.EXPIRED -> 1
                    Status.CONFIRMING -> 2
                    Status.EXCHANGING, Status.EMERGENCY, Status.FAILED, Status.REFUNDED, Status.REVIEW, Status.REFUNDING -> 3
                    Status.SENDING -> 4
                    Status.DONE -> 5
                },
                stopped = status == Status.EXPIRED || status == Status.FAILED || status == Status.REFUNDED || status == Status.REFUNDING, failed = status == Status.FAILED,
            )
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt(stringResource(R.string.swap_details), size = 15.sp, weight = FontWeight.SemiBold)
                KeyValueRow(stringResource(R.string.cashOut_via), name)
                KeyValueRow(stringResource(R.string.convert_type), stringResource(trustLabel(q.trust)))
                KeyValueRow(stringResource(R.string.convert_sent), q.from.text(o.depositAmount))
                KeyValueRow(stringResource(if (o.received != null) R.string.convert_received else R.string.convert_youReceive), o.received?.let { q.to.text(it) } ?: q.receiveText())
                KeyValueRow(stringResource(R.string.swap_created), remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }.format(Date(o.createdAt)))
                CopyRow(stringResource(R.string.swap_order), o.id)
                if (q.from.kind != Rail.Kind.LIGHTNING) CopyRow(stringResource(R.string.swap_depositAddress), o.deposit)
                o.payin?.takeIf { it.isNotEmpty() }?.let { CopyRow(stringResource(if (q.from.kind == Rail.Kind.LIGHTNING) R.string.swap_paymentHash else R.string.onchain_tx_id), it) }
            }
            MutedText(stringResource(R.string.convert_help, name), Modifier.fillMaxWidth().padding(horizontal = 6.dp), size = 13.sp)
            // The deposit, with its confirmations, in the wallet that sent it.
            val payin = o.payin
            val wallet = o.fromWallet
            if (payin != null && wallet != null && q.from.kind == Rail.Kind.ONCHAIN && c.onchain.wallets.collectAsState().value.any { it.id == wallet })
                LwButton(stringResource(R.string.swap_viewTx), { nav.navigate(R0.onchainTx(wallet, payin)) }, Modifier.fillMaxWidth().testTag("convert-view-tx"), BtnVariant.Glass)
            else if (payin != null && wallet != null && q.from.kind == Rail.Kind.USDT && c.tokens.wallets.collectAsState().value.any { it.id == wallet })
                LwButton(stringResource(R.string.swap_viewTx), { nav.navigate(R0.usdtTx(wallet, payin)) }, Modifier.fillMaxWidth().testTag("convert-view-tx"), BtnVariant.Glass)
            // Left unpaid (the app closed on its review): pay it from here while its price holds.
            if (status == Status.AWAITING && o.unpaid) LwButton(stringResource(R.string.convert_payNow), {
                c.flow.startConvert(FlowStore.Convert(q.from, o.fromWallet, q.to, o.toWallet, q, orderId = o.id))
                nav.navigate(R0.CONVERT_REVIEW)
            }, Modifier.fillMaxWidth().testTag("convert-pay-now"), BtnVariant.Primary, size = BtnSize.Lg)
            if (status == Status.EXPIRED || status == Status.FAILED || status == Status.REFUNDED)
                LwButton(stringResource(R.string.convert_again), { nav.navigate(R0.convert(q.from.key, o.fromWallet)) { popUpTo(R0.HOME) } }, Modifier.fillMaxWidth().testTag("convert-again"), BtnVariant.Glass)
            Spacer(Modifier.height(8.dp))
        }
        LwButton(stringResource(R.string.cashOut_done), { if (!nav.popBackStack()) nav.goHome() }, Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding().testTag("convert-done"), if (status == Status.DONE) BtnVariant.Primary else BtnVariant.Glass, size = BtnSize.Lg)
    }
}

// ---------- home ----------

/** A swap still moving, pinned above the activity of the pages it touches until it lands. */
@Composable
internal fun PendingConvertCard(o: ConvertOrder, onClick: () -> Unit) {
    val tone = LocalTone.current
    val q = o.quote
    // Waiting on the provider's people, or on its refund: named, and nothing sweeps.
    val stopped = o.status == Status.EMERGENCY || o.status == Status.REVIEW || o.status == Status.REFUNDING
    val sweep = if (stopped) null else rememberInfiniteTransition(label = "pending").animateFloat(-0.3f, 1.3f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "sweep")
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).glass(LwShape.Control, GlassLevel.Regular, tint = tone.base.copy(alpha = 0.06f))
            .clickable(onClick = onClick).testTag("pending-convert"),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            RailMark(q.from, 28)
            LwIcon(L.drawable.lucide_ic_chevron_right, Modifier.padding(horizontal = 2.dp), size = 14.dp, tint = Lw.Text3)
            RailMark(q.to, 28)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // The marks say which networks; the line says how much.
                Txt("${q.from.text(o.depositAmount)} → ${q.receiveText()}", size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
                Txt(
                    if (stopped) stringResource(statusTitle(o.status, true)) else "${stringResource(R.string.convert_pending)} · ${providerName(q.provider)}",
                    size = 12.sp, color = if (stopped) Lw.Warning else Lw.Text3, maxLines = 1,
                )
            }
            LwIcon(L.drawable.lucide_ic_chevron_right, size = 16.dp, tint = Lw.Text3)
        }
        // A light sweeping along the bottom edge: still on its way.
        Box(Modifier.fillMaxWidth().height(2.dp).drawBehind {
            val x = (sweep?.value ?: return@drawBehind) * size.width
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, tone.base, Color.Transparent), startX = x - size.width * 0.25f, endX = x + size.width * 0.25f))
        })
    }
}

/** The swaps still moving that touch [kind]'s wallet [walletId] (null: the Lightning wallet in use). */
@Composable
internal fun pendingConverts(kind: Rail.Kind, walletId: String?): List<ConvertOrder> {
    val orders by LocalContainer.current.convert.orders.collectAsState()
    return remember(orders, kind, walletId) { orders.filter { it.status.open && !it.unpaid && it.involves(kind, walletId) } }
}

/** A new price every so often while the form is open. */
private const val REQUOTE_MS = 20_000L
/** Past this share of what is sent, the review says so. */
private const val COSTLY = 0.03
