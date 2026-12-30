package io.lawallet.wallet.ui.screens

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import io.lawallet.wallet.ui.components.GroupDivider
import io.lawallet.wallet.ui.components.PendingCard
import io.lawallet.wallet.core.convert.txUrl
import androidx.compose.ui.platform.LocalContext
import android.net.Uri
import android.content.Intent
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import io.lawallet.wallet.core.convert.sats
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.Keypad
import io.lawallet.wallet.core.fx.Rates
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
import io.lawallet.wallet.ui.components.CurrencyToggle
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
import io.lawallet.wallet.ui.components.TabSwitch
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
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlin.math.roundToLong
import com.composables.icons.lucide.R as L

/*
 * Swap: moving funds between the user's own wallets on different networks (onchain, Lightning, USDT) through a
 * provider. One form (what leaves, what lands, either typed), a review that says what it costs and who is trusted with it, then the
 * order's progress. `Convert` in code: `Swap` is the ARS cash-out. The engine is ConvertRepository.
 */

/** A wallet a swap starts from or lands in. [walletId]: null on Lightning (the wallet in use). [balance]: base units. */
internal data class ConvertSide(val rail: Rail, val walletId: String?, val name: String, val balance: Long?) {
    val key get() = "${rail.key}|${walletId.orEmpty()}"
}

internal val Rail.unit get() = when (kind) { Rail.Kind.USDT -> "USDT"; Rail.Kind.GAS -> network?.native.orEmpty(); else -> "sats" }
/** "20,000 sats", "19.70 USDT", "29.4 TRX" (the decimals it has past the cents, too), as the phone's language writes numbers. */
internal fun Rail.text(amount: Long): String =
    when (kind) {
        Rail.Kind.USDT -> NumberFormat.getNumberInstance().apply { minimumFractionDigits = 2; maximumFractionDigits = Usdt.DECIMALS }.format(BigDecimal.valueOf(amount, Usdt.DECIMALS))
        Rail.Kind.GAS -> NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2; roundingMode = RoundingMode.DOWN }.format(BigDecimal.valueOf(amount, decimals))
        else -> Currencies.formatSats(amount)
    } + " " + unit
/** [amount] to the cent on USDT, where "10.001" would read as ten thousand: what is sent rounds [up], what lands down. The exact figure is the review's. */
internal fun Rail.cents(amount: Long, up: Boolean = false): Long {
    val cent = Usdt.UNIT / 100
    return if (kind != Rail.Kind.USDT) amount else (if (up) amount + cent - 1 else amount) / cent * cent
}
private fun ConvertQuote.receiveText() = (if (fixed) "" else "≈ ") + to.text(to.cents(receive))

/** What a dollar goes for in this offer, all its fees in: sats per USDT. Null between two networks of the same asset. */
internal fun ConvertQuote.satsPerUsdt(): Long? = when {
    to.kind == Rail.Kind.GAS || (from.kind == Rail.Kind.USDT) == (to.kind == Rail.Kind.USDT) -> null
    from.kind == Rail.Kind.USDT -> (receive * Usdt.UNIT.toDouble() / send).roundToLong()
    else -> (send * Usdt.UNIT.toDouble() / receive).roundToLong()
}

@Composable
private fun rateText(q: ConvertQuote): String? = q.satsPerUsdt()?.let { stringResource(R.string.convert_rate, Currencies.formatSats(it)) }

/** A network by its name, the asset first where it isn't bitcoin: "Lightning", "Bitcoin", "USDT · Tron". */
@Composable
internal fun railLabel(rail: Rail): String = when (rail.kind) {
    Rail.Kind.LIGHTNING -> stringResource(R.string.network_lightning)
    Rail.Kind.ONCHAIN -> stringResource(R.string.network_onchain)
    Rail.Kind.USDT -> "USDT · ${rail.network?.label}"
    Rail.Kind.GAS -> "${rail.network?.native} · ${rail.network?.label}"
}

/** A network's own mark, in its own colour: the one place a swap page shows a second tone. */
@Composable
internal fun RailMark(rail: Rail, size: Int) = when (rail.kind) {
    Rail.Kind.USDT -> UsdtMark(rail.network ?: TokenNetwork.TRON, size)
    Rail.Kind.ONCHAIN -> IconDisc(L.drawable.lucide_ic_bitcoin, size = size.dp, tint = Tone.Bitcoin.base)
    Rail.Kind.LIGHTNING -> IconDisc(L.drawable.lucide_ic_zap, size = size.dp, tint = Tone.Lightning.base)
    Rail.Kind.GAS -> Image(painterResource((rail.network ?: TokenNetwork.TRON).mark), null, Modifier.size(size.dp))
}

internal fun trustLabel(t: Trust) = when (t) { Trust.EXCHANGE -> R.string.convert_trust_EXCHANGE; Trust.BRIDGE -> R.string.convert_trust_BRIDGE; Trust.ATOMIC -> R.string.convert_trust_ATOMIC }
internal fun trustBody(t: Trust) = when (t) { Trust.EXCHANGE -> R.string.convert_trust_EXCHANGE_body; Trust.BRIDGE -> R.string.convert_trust_BRIDGE_body; Trust.ATOMIC -> R.string.convert_trust_ATOMIC_body }

/**
 * The wallets a swap can use: the Lightning wallet in use, mainnet onchain wallets and USDT wallets. Home's decks
 * upside down: the one in use on top, then the rest from the front of the deck to its back.
 * [paying]: only those that can sign alone (an order's price holds for minutes: no time for other signers).
 */
@Composable
internal fun convertSides(paying: Boolean): List<ConvertSide> {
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
        onchain.filter { if (paying) it.paysSwaps else it.chain == Chain.MAINNET && !it.silent }.sortedBy { it.isPrimary }.asReversed()
            .forEach { add(ConvertSide(Rail.Onchain, it.id, it.name, onchainStates[it.id]?.balance?.total)) }
        usdt.sortedBy { it.isPrimary }.asReversed().forEach { add(ConvertSide(Rail.usdt(it.network), it.id, it.name, usdtStates[it.id]?.usdt)) }
    }
}

/** Whether the instance and the user have a swap provider switched on: every way into a swap hides without one. */
@Composable
internal fun convertAvailable(): Boolean {
    val c = LocalContainer.current
    val settings by c.session.settings.collectAsState()
    val off by c.prefs.swapProvidersOff.collectAsState()
    return remember(settings, off) { c.convert.enabled(settings).isNotEmpty() }
}

/**
 * An onchain wallet a swap can be paid from: mainnet and signing alone (a price holds for minutes: no time for other
 * signers). Never a silent payments one: providers don't take its address, for the payout or for a refund.
 */
internal val OnchainWallet.paysSwaps get() = chain == Chain.MAINNET && canSend && !watchOnly && !multisig && !silent

/** The rail and wallet in front on Home's [page]; null: it has none. */
private fun homeWallet(c: AppContainer, page: Int): Pair<Rail, String?>? = when (page) {
    ONCHAIN -> c.onchain.wallets.value.firstOrNull { it.isPrimary }?.let { Rail.Onchain to it.id }
    USDT -> c.tokens.wallets.value.firstOrNull { it.isPrimary }?.let { Rail.usdt(it.network) to it.id }
    else -> Rail.Lightning to null
}

/** A swap opened from Home: from the wallet in front, or where that one can't pay, from another on its network. */
internal fun convertFromHome(c: AppContainer): String = homeWallet(c, HomePager.page)?.let { (rail, id) -> R0.convert(rail.key, id) } ?: R0.convert()

/** Home rested on [page]: its wallet is the last one used. */
internal fun usedWallet(c: AppContainer, page: Int) {
    val key = homeWallet(c, page)?.let { (rail, id) -> "${rail.key}|${id.orEmpty()}" } ?: return
    c.prefs.recentWallets = (listOf(key) + (c.prefs.recentWallets - key)).take(8)
}

/**
 * Where a swap from [from] most likely lands: where the last one from it did, else where the last one into it came
 * from, else the wallet used before this one ([recent]), else the other asset (bitcoin ↔ dollars) before the other
 * Bitcoin layer. Always on another network.
 */
internal fun likelyTo(from: ConvertSide, receivers: List<ConvertSide>, orders: List<ConvertOrder>, recent: List<String>): ConvertSide? {
    val others = receivers.filter { it.rail != from.rail }
    val paid = orders.filterNot { it.unpaid } // the newest first
    fun side(rail: Rail, wallet: String?) = others.firstOrNull { it.rail == rail && it.walletId == wallet }
    return paid.firstNotNullOfOrNull { o -> if (o.quote.from == from.rail && o.fromWallet == from.walletId) side(o.quote.to, o.toWallet) else null }
        ?: paid.firstNotNullOfOrNull { o -> if (o.quote.to == from.rail && o.toWallet == from.walletId) side(o.quote.from, o.fromWallet) else null }
        ?: recent.firstNotNullOfOrNull { key -> others.firstOrNull { it.key == key } }
        ?: others.firstOrNull { (it.rail.kind == Rail.Kind.USDT) != (from.rail.kind == Rail.Kind.USDT) } ?: others.firstOrNull()
}

// ---------- form ----------

/** The currency a network's amounts are in, as the currency switcher names it. */
private val Rail.own get() = if (kind == Rail.Kind.USDT) "USDT" else "SAT"

/** What an amount on this network can be typed in: the user's currencies, USDT standing for the dollar on its own side. */
private fun Rail.codes(active: List<String>) =
    if (kind != Rail.Kind.USDT) active else active.map { if (it == "USD") "USDT" else it }.let { if ("USDT" in it) it else listOf("USDT") + it }

/** [raw] typed in [code], in base units; 0 while it isn't an amount or there's no rate for it. Another currency's worth of USDT is to the cent. */
internal fun Rail.typed(raw: String, code: String, rates: Rates?): Long = when {
    code == "USDT" -> Usdt.parse(raw)
    kind != Rail.Kind.USDT -> Currencies.parseToSats(raw, code, rates)
    else -> Keypad.parse(raw)?.let { v ->
        // Straight to dollars: by way of whole sats, a round amount would land a cent off.
        val perBtc = when (code) { "SAT" -> 1e8; "BTC" -> 1.0; else -> rates?.get(code) } ?: return@let null
        rates?.get("USD")?.let { v / perBtc * it }?.takeIf { it.isFinite() }?.let { (it * 100).roundToLong().coerceAtLeast(1) * (Usdt.UNIT / 100) }
    }
} ?: 0L

/** [amount] as the keypad would have it typed in [code]. */
internal fun Rail.input(amount: Long, code: String, rates: Rates?): String = when {
    amount <= 0 -> "0"
    code == "USDT" -> BigDecimal.valueOf(amount, Usdt.DECIMALS).setScale(2, RoundingMode.DOWN).toPlainString()
    else -> Currencies.inputFromSats(sats(amount, rates), code, rates)
}

/** What [amount] is worth in [code]: "≈ 19.98 USD". Null without a rate. */
private fun Rail.worth(amount: Long, code: String, rates: Rates?): String? =
    sats(amount, rates)?.takeIf { it > 0 }?.let { Currencies.format(it, code, rates) }?.takeIf { it != "—" }?.let { "≈ $it ${Currencies.unitLabel(code)}" }

/**
 * What leaves and what lands, each in its own unit: either one can be typed (in any of the user's currencies) and the
 * other comes from the best offer. [fromKey] and [fromWallet]: the side the user came from.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConvertScreen(fromKey: String?, fromWallet: String?) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val payers = convertSides(paying = true)
    val receivers = convertSides(paying = false)
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    var fromSel by rememberSaveable { mutableStateOf(fromKey?.let { "$it|${fromWallet.orEmpty()}" }) }
    var toSel by rememberSaveable { mutableStateOf<String?>(null) }
    val from = payers.firstOrNull { it.key == fromSel } ?: payers.firstOrNull { it.rail.key == fromKey } ?: payers.firstOrNull()
    // Lands on another network: the one picked, else the one it most likely goes to.
    val orders by c.convert.orders.collectAsState()
    val recent = remember { c.prefs.recentWallets }
    val to = from?.let { f -> receivers.firstOrNull { it.key == toSel && it.rail != f.rail } ?: likelyTo(f, receivers, orders, recent) }
    var picking by remember { mutableStateOf<Boolean?>(null) } // true: the From side
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 780.dp // the two sides give up height, not the keys
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.convert_title), { nav.popBackStack() })
        if (from == null || to == null) {
            EmptyState(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_empty_title), stringResource(R.string.convert_empty_body), Modifier.padding(horizontal = 32.dp, vertical = 48.dp).testTag("convert-empty"))
            return@Column
        }
        // The amount being typed: on which side, its digits, and in which currency. Digits typed for the other asset are never read as this one's.
        var receiving by rememberSaveable { mutableStateOf(false) }
        val side = (if (receiving) to else from).rail
        var typedFor by rememberSaveable { mutableStateOf("") }
        var typedRaw by rememberSaveable { mutableStateOf("0") }
        var typedCode by rememberSaveable { mutableStateOf("") }
        val codes = side.codes(currencies.active)
        val code = typedCode.takeIf { typedFor == side.own && it in codes } ?: side.own
        val raw = if (typedFor == side.own && code == typedCode) typedRaw else "0"
        val amount = side.typed(raw, code, rates)
        fun type(on: Rail, digits: String, cur: String) { typedFor = on.own; typedRaw = digits; typedCode = cur }
        // The pair's limits, from the providers that turned an amount down: they stay while the next amount is asked.
        var limits by remember(from.rail, to.rail) { mutableStateOf<Pair<Long, Long>?>(null) }
        val quotes by produceState<List<Result<ConvertQuote>>?>(null, from.rail, to.rail, amount, receiving) {
            value = null
            nav.awaitSettled()
            delay(300) // still typing
            var first = true // then the last round's stay until the new one is whole: an offer picked never blinks away
            while (true) {
                val got = c.convert.quotes(from.rail, to.rail, amount, receiving && amount > 0) { if (first) value = it }
                first = false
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
        // The offer in use: the one picked while it still answers, else the best.
        var pick by rememberSaveable(from.rail, to.rail) { mutableStateOf<String?>(null) }
        var offers by remember { mutableStateOf(false) }
        val best = good.firstOrNull { it.provider == pick } ?: good.firstOrNull()
        val sending = if (receiving) best?.send else amount
        // Dollars on Tron and on Polygon are the same dollars: with a wallet on each, whichever does better here is one tap away.
        val twin = remember(from.key, to.key, payers, receivers) { usdtTwin(from, to, payers, receivers) }
        val twinQuote by produceState<ConvertQuote?>(null, twin?.first?.rail, twin?.second?.rail, amount, receiving) {
            value = null
            if (twin == null || amount == 0L) return@produceState
            nav.awaitSettled()
            delay(300) // still typing
            var first = true
            while (true) {
                value = c.convert.quotes(twin.first.rail, twin.second.rail, amount, receiving) { if (first) value = it.first().getOrNull() }.firstNotNullOfOrNull { it.getOrNull() }
                first = false
                delay(REQUOTE_MS)
            }
        }
        // Right after a side changes the quote is still the last pair's.
        val better = twinQuote?.takeIf { t ->
            twin != null && t.from == twin.first.rail && t.to == twin.second.rail && got != null &&
                (twin.first.balance ?: Long.MAX_VALUE) >= t.send && (best == null || betterBy(best, t, receiving) > 0)
        }
        val lim = limits
        val over = from.balance != null && sending != null && sending > from.balance
        val outside = lim != null && amount > 0 && if (sending != null) sending < lim.first || sending > lim.second
        else got.orEmpty().any { (it.exceptionOrNull() as? ConvertException)?.min != null }
        val problem = when {
            over -> stringResource(if (from.rail.kind == Rail.Kind.USDT) R.string.usdt_err_noUsdt else R.string.send_preview_notEnoughBalance)
            got == null || best != null || outside -> null
            got.isEmpty() -> stringResource(R.string.convert_noProvider)
            amount == 0L -> null
            got.all { it.exceptionOrNull() is IOException } -> stringResource(R.string.convert_offline)
            else -> stringResource(R.string.convert_noProvider)
        }
        /** The two sides trade places. What was typed stays with its wallet, and nothing typed starts over on what leaves. */
        fun trade(newFrom: String, newTo: String) { fromSel = newFrom; toSel = newTo; receiving = !receiving && amount > 0 }
        /** The side being typed moves to [on]: the same amount there, in the currency it was typed in where both have it. */
        fun carry(on: Rail) {
            if (on.own == side.own) return
            val cur = code.takeIf { Currencies.isFiat(it) && it in on.codes(currencies.active) } ?: on.own
            type(on, if (cur == code) raw else side.input(amount, if (cur == "USDT") "USD" else cur, rates), cur)
        }
        @Composable
        fun Side(s: ConvertSide, receive: Boolean) {
            val active = receiving == receive
            val computed = best?.let { if (receive) s.rail.cents(it.receive) else s.rail.cents(it.send, up = true) }
            val shown = if (active) amount else computed ?: 0L
            // Under its own unit, what it's worth: in the currency typed, else in the other asset's, so the two sides compare.
            val other = code.takeIf { Currencies.isFiat(it) && it in s.rail.codes(currencies.active) && it != s.rail.own } ?: if (s.rail.kind == Rail.Kind.USDT) "SAT" else "USD"
            SidePanel(
                if (receive) R.string.convert_youReceive else R.string.convert_youSend, s,
                figure = when {
                    active -> keypadDisplay(raw, code)
                    computed != null -> (if (receive && !best.fixed) "≈ " else "") + s.rail.text(computed).substringBeforeLast(' ')
                    amount > 0 -> if (got == null) "…" else "—"
                    else -> "0"
                },
                unit = if (active) Currencies.unitLabel(code) else s.rail.unit,
                worth = if (active && code != s.rail.own) s.rail.text(amount) else s.rail.worth(shown, other, rates),
                active = active, short = short, tag = if (receive) "convert-receive" else "convert-send", pickTag = if (receive) "convert-to" else "convert-from",
                onPick = { picking = !receive },
                // What it showed is what gets edited, in the same currency where this side has it too.
                onType = { val cur = code.takeIf { Currencies.isFiat(it) && it in s.rail.codes(currencies.active) } ?: s.rail.own; type(s.rail, s.rail.input(shown, cur, rates), cur); receiving = receive },
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 6.dp else 10.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Side(from, receive = false); Side(to, receive = true) }
                // Only when what's on the To side can pay too.
                if (payers.any { it.key == to.key }) GlassIconButton(L.drawable.lucide_ic_arrow_up_down, { trade(to.key, from.key) }, Modifier.testTag("convert-flip"), size = if (short) 28.dp else 36.dp)
            }
            when {
                problem != null -> ErrorText(problem, Modifier.testTag("convert-problem"))
                // Several answered: the line says this is the best of them, and opens them all.
                best != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // What the change comes to: the price it is made at, and how far that is from the going rate.
                    val cost = best.cost(rates)
                    listOfNotNull(rateText(best), cost?.let { stringResource(R.string.convert_costs, pct(it)) }).takeIf { it.isNotEmpty() }?.let {
                        Txt(it.joinToString(" · "), Modifier.testTag("convert-rate"), size = 13.sp, color = if (cost != null && cost > COSTLY) Lw.Warning else Lw.Text2, maxLines = 1)
                    }
                    Row(Modifier.clickable(enabled = good.size > 1) { offers = true }.testTag("convert-via"), verticalAlignment = Alignment.CenterVertically) {
                        ProviderLogo(best.provider, 16.dp)
                        Spacer(Modifier.width(6.dp))
                        val via = stringResource(R.string.convert_viaEta, providerName(best.provider), best.etaMinutes)
                        MutedText(if (good.size > 1 && best == good.first()) "${stringResource(R.string.convert_bestOf, good.size)} · $via" else via, size = 13.sp)
                        if (good.size > 1) LwIcon(L.drawable.lucide_ic_chevron_down, Modifier.padding(start = 4.dp), size = 14.dp, tint = Lw.Text3)
                    }
                }
                lim != null -> Txt(stringResource(R.string.convert_limits, from.rail.text(lim.first), from.rail.text(lim.second)), Modifier.testTag("convert-limits"), size = 13.sp, color = if (outside) Lw.Warning else Lw.Text3, maxLines = 1)
                else -> MutedText(" ", size = 13.sp)
            }
            if (better != null && twin != null) {
                val label = (if (twin.first.rail != from.rail) twin.first else twin.second).rail.network!!.label
                val gain = best?.let { betterBy(it, better, receiving) }
                Row(
                    Modifier.glass(LwShape.Pill, GlassLevel.Thin).clickable(role = Role.Button) { fromSel = twin.first.key; toSel = twin.second.key }
                        .padding(horizontal = 12.dp, vertical = 6.dp).testTag("convert-better"), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt(
                        if (gain == null) stringResource(R.string.convert_worksOn, label)
                        else if (receiving) stringResource(R.string.convert_betterSend, label, from.rail.text(from.rail.cents(gain)))
                        else stringResource(R.string.convert_betterReceive, label, to.rail.text(to.rail.cents(gain))),
                        size = 13.sp, color = Lw.Success, maxLines = 1,
                    )
                    Txt(stringResource(R.string.convert_switch), Modifier.padding(start = 8.dp), size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1)
                    LwIcon(L.drawable.lucide_ic_chevron_right, size = 14.dp, tint = Lw.Text3)
                }
            }
            CurrencyToggle(codes, code, { next -> type(side, side.input(amount, next, rates), next) })
            AmountKeypad(raw, { type(side, it, code) }, Currencies.keypadMode(code), Modifier.weight(1f).fillMaxWidth())
        }
        LwButton(
            stringResource(R.string.common_continue), {
                best?.let { c.flow.startConvert(FlowStore.Convert(from.rail, from.walletId, to.rail, to.walletId, it, good, receiving)); nav.navigate(R0.CONVERT_REVIEW) }
            }, Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding().testTag("convert-continue"), BtnVariant.Primary, enabled = best != null && !over, size = BtnSize.Lg,
        )
        if (offers) LwBottomSheet({ offers = false }, "convert-offers") {
            MonoLabel(stringResource(R.string.convert_offers), Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp))
            Offers(good, best?.provider, receiving, onInfo = { offers = false; nav.navigate(R0.swapProvider(it)) }) { offers = false; pick = it.provider.takeIf { p -> p != good.first().provider } } // the best one is followed, not held
            Spacer(Modifier.height(16.dp).navigationBarsPadding())
        }
        picking?.let { isFrom ->
            SideSheet(if (isFrom) payers else receivers, if (isFrom) from else to, if (isFrom) "convert-from-sheet" else "convert-to-sheet", { picking = null }) { s ->
                // The other side's network: the two trade places (or From moves on, when what was there can't pay).
                if (isFrom) { if (s.rail == to.rail) trade(s.key, from.key) else { if (!receiving) carry(s.rail); fromSel = s.key; toSel = to.key } } // the other side stays put
                else if (s.rail == from.rail) trade((payers.firstOrNull { it.key == to.key } ?: payers.firstOrNull { it.rail != s.rail })?.key ?: return@SideSheet, s.key)
                else { if (receiving) carry(s.rail); toSel = s.key }
            }
        }
    }
}

/**
 * The same swap with its USDT on the user's other network: another wallet to land in, else another to pay from. Null when
 * there is none. Never one on Tron to pay from: sending there costs dollars in TRX, more than the better price makes.
 */
internal fun usdtTwin(from: ConvertSide, to: ConvertSide, payers: List<ConvertSide>, receivers: List<ConvertSide>): Pair<ConvertSide, ConvertSide>? {
    fun List<ConvertSide>.other(of: ConvertSide, not: ConvertSide) = if (of.rail.kind != Rail.Kind.USDT) null else firstOrNull { it.rail.kind == Rail.Kind.USDT && it.rail != of.rail && it.rail != not.rail }
    return receivers.other(to, from)?.let { from to it } ?: payers.other(from, to)?.takeIf { it.rail.network != TokenNetwork.TRON }?.let { it to to }
}

/** How much more [b] lands than [a], or with [receiving] how much less it takes; 0 under half a percent, which isn't worth the move. */
internal fun betterBy(a: ConvertQuote, b: ConvertQuote, receiving: Boolean): Long =
    (if (receiving) a.send - b.send else b.receive - a.receive).takeIf { it > (if (receiving) a.send else a.receive) / 200 } ?: 0

/** One side of the swap: how much leaves or lands, and the wallet it does. [active]: this is the amount being typed; tapping the other one types there. */
@Composable
private fun SidePanel(
    @StringRes caption: Int, s: ConvertSide, figure: String, unit: String, worth: String?, active: Boolean, short: Boolean, tag: String, pickTag: String, onPick: () -> Unit, onType: () -> Unit,
) {
    val tone = LocalTone.current
    Column(
        Modifier.fillMaxWidth().card().then(if (active) Modifier.border(1.5.dp, tone.base, LwShape.Card) else Modifier)
            .selectable(active, onClick = { if (!active) onType() }).padding(start = 16.dp, end = 12.dp).padding(vertical = if (short) 7.dp else 12.dp).testTag(tag),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(caption), Modifier.weight(1f), size = 13.sp, weight = FontWeight.Medium, color = if (active) tone.light else Lw.Text3)
            Row(Modifier.glass(LwShape.Pill, GlassLevel.Thin).clickable(role = Role.Button, onClick = onPick).padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp).testTag(pickTag), verticalAlignment = Alignment.CenterVertically) {
                RailMark(s.rail, 24)
                Txt(railLabel(s.rail), Modifier.padding(start = 8.dp, end = 4.dp), size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
                LwIcon(L.drawable.lucide_ic_chevron_down, size = 14.dp, tint = Lw.Text3)
            }
        }
        AmountDisplay(figure, unit, size = if (short) 25.sp else 32.sp, unitSize = 16.sp, figureTag = "$tag-amount")
        Row(Modifier.padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(worth ?: " ", Modifier.testTag("$tag-worth"), size = 13.sp, color = Lw.Text2, maxLines = 1)
            Txt(listOfNotNull(s.name.takeIf { s.walletId != null }, s.balance?.let { s.rail.text(it) }).joinToString(" · "), Modifier.weight(1f), size = 13.sp, color = Lw.Text3, maxLines = 1, align = TextAlign.End)
        }
    }
}

/** The wallets to pick a side from: a tab per network in Home's order, swiped like its pages. The one in use on each comes first. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SideSheet(sides: List<ConvertSide>, selected: ConvertSide, tag: String, onDismiss: () -> Unit, onPick: (ConvertSide) -> Unit) = LwBottomSheet(onDismiss, tag) {
    val scope = rememberCoroutineScope()
    val kinds = Rail.Kind.entries - Rail.Kind.GAS // onchain, Lightning, USDT: Home's pages
    val pager = rememberPagerState(selected.rail.kind.ordinal) { kinds.size }
    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        TabSwitch(listOf(stringResource(R.string.receive_tab_onchain), stringResource(R.string.network_lightning), "USDT"), pager.currentPage, "convert-tab") { scope.launch { pager.animateScrollToPage(it) } }
    }
    // Every page is laid out, so the sheet keeps the tallest one's height from tab to tab.
    HorizontalPager(pager, Modifier.fillMaxWidth().testTag("convert-wallets"), beyondViewportPageCount = kinds.size - 1, verticalAlignment = Alignment.Top) { page ->
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            val list = sides.filter { it.rail.kind == kinds[page] }
            if (list.isEmpty()) MutedText(stringResource(R.string.convert_noWallets), Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp), align = TextAlign.Center)
            list.forEach { s ->
                SettingsRow(
                    s.name, { onDismiss(); onPick(s) }, Modifier.testTag("convert-side-${s.rail.key}"), leading = { RailMark(s.rail, 36) }, value = s.balance?.let { s.rail.text(it) },
                    subtitle = s.rail.network?.label, trailing = { if (s.key == selected.key) LwIcon(L.drawable.lucide_ic_check, size = 18.dp, tint = LocalTone.current.light) },
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp).navigationBarsPadding())
}

/** Every provider's offer for this swap, the best first; the check is the one in use. [receiving]: they all land the same, so each shows what it takes. The mark and the (i) tell who it is ([onInfo]). */
@Composable
internal fun Offers(quotes: List<ConvertQuote>, selected: String?, receiving: Boolean, enabled: Boolean = true, onInfo: (String) -> Unit, onPick: (ConvertQuote) -> Unit) = quotes.forEachIndexed { i, o ->
    val mine = o.provider == selected
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = enabled) { onPick(o) }.alpha(if (enabled || mine) 1f else 0.4f)
            .padding(horizontal = 14.dp, vertical = 8.dp).testTag("convert-offer-${o.provider}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val about = stringResource(R.string.service_about, providerName(o.provider))
        val known = o.provider in SERVICES
        Box(Modifier.size(44.dp).clip(LwShape.Small).clickable(known, about, Role.Button) { onInfo(o.provider) }.testTag("convert-offer-info-${o.provider}"), contentAlignment = Alignment.Center) {
            ProviderLogo(o.provider, 36.dp)
            if (known) Box(Modifier.align(Alignment.BottomEnd).size(17.dp).clip(CircleShape).background(Lw.Night), contentAlignment = Alignment.Center) { LwIcon(L.drawable.lucide_ic_info, size = 13.dp, tint = Lw.Text2) }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(providerName(o.provider), Modifier.weight(1f), size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                Txt(if (receiving) "−" + o.from.text(o.from.cents(o.send, up = true)) else o.receiveText(), Modifier.padding(start = 8.dp), size = 15.sp, weight = FontWeight.Medium, maxLines = 1)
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

/** "Via", the service's mark and name; a tap tells about it. */
@Composable
internal fun ViaRow(provider: String, label: Int = R.string.cashOut_via, enabled: Boolean = true) = Box(Modifier.fillMaxWidth().then(if (enabled) Modifier.opensService(provider) else Modifier).testTag("service-via")) {
    KeyValueRow(stringResource(label), "") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProviderInline(provider)
            LwIcon(L.drawable.lucide_ic_info, Modifier.padding(start = 6.dp), size = 14.dp, tint = Lw.Text3)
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
        ProviderLogo(q.provider, 44.dp, Modifier.opensService(q.provider))
        Chevrons(t)
        RailMark(q.to, 44)
    }
}

@Composable
internal fun Note(icon: Int, text: String, color: Color, modifier: Modifier = Modifier) = Row(modifier.padding(horizontal = 6.dp)) {
    LwIcon(icon, Modifier.padding(top = 2.dp), size = 15.dp, tint = color)
    Spacer(Modifier.width(8.dp))
    Txt(text, size = 13.sp, color = color, lineHeight = 18.sp)
}

/** A swap's failure in the user's words: each wallet's own for its payment, the order's for the rest. */
@Composable
internal fun convertError(e: Throwable?, from: Rail): String? = when (e) {
    null -> null
    is ConvertException -> stringResource(when (e.reason) { ConvertException.Reason.EXPIRED -> R.string.convert_quoteExpired; ConvertException.Reason.MISMATCH -> R.string.convert_err_mismatch; else -> R.string.convert_noProvider })
    is OnchainException -> onchainError(e)
    is TokenException -> usdtError(e, from.network ?: TokenNetwork.TRON)
    is IOException -> stringResource(R.string.convert_offline)
    else -> payError(e, stringResource(R.string.convert_err_failed))
}

internal fun pct(share: Double) = BankDestination.formatPct(share.coerceAtLeast(0.0) * 100)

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
    val balance = when (q.from.kind) { Rail.Kind.LIGHTNING -> lnBalance; Rail.Kind.ONCHAIN -> onchainState?.balance?.total; Rail.Kind.USDT -> usdtState?.usdt; Rail.Kind.GAS -> null }
    val short = balance != null && balance < q.send
    var feesAttempt by remember { mutableStateOf(0) }
    val feesResult = if (onchainWallet != null) fees(Chain.MAINNET, feesAttempt) else null
    val fees = feesResult?.getOrNull()
    var tier by rememberSaveable { mutableStateOf(1) }
    var custom by rememberSaveable { mutableStateOf<Double?>(null) }
    val rate = when (tier) { 0 -> fees?.fast; 1 -> fees?.medium; 2 -> fees?.slow; else -> custom }
    // What a USDT transfer takes from the fee coin, as the wallet last saw it; the real quote is made when it pays.
    val gas = usdtState?.fees?.perTransfer?.takeIf { usdtWallet != null }
    val gasShort = order?.deposit != "" && usdtState != null && gas != null && usdtState.native < gas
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
            val fresh = c.convert.quotes(q.from, q.to, if (f.receiving) q.receive else q.send, f.receiving).mapNotNull { it.getOrNull() }
            // Whoever is best by now, unless the user had gone for another.
            val pick = fresh.firstOrNull { it.provider == q.provider && q.provider != f.quotes.first().provider } ?: fresh.firstOrNull()
            requoteFailed = pick == null
            if (pick != null) { run.clearError(); c.flow.convert.value = f.copy(quote = pick, quotes = fresh, orderId = null) }
            requoting = false
        }
    }
    // An atomic swap's payment only ends with the swap: its steps show from the moment it goes out.
    val steps = q.trust == Trust.ATOMIC && order?.maybePaid == true
    LaunchedEffect(run.done, maybePaid, steps) {
        val id = f.orderId ?: return@LaunchedEffect
        if (!run.done && !maybePaid && !steps) return@LaunchedEffect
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
                AmountDisplay((if (q.fixed) "" else "≈ ") + q.to.text(q.to.cents(q.receive)).substringBeforeLast(' '), q.to.unit, figureTag = "convert-review-receive")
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
                Offers(f.quotes, q.provider, f.receiving, enabled = f.orderId == null && !run.paying, onInfo = { if (!run.paying) nav.navigate(R0.swapProvider(it)) }) { run.clearError(); c.flow.convert.value = f.copy(quote = it) }
            }
            if (onchainWallet != null) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FieldCaption(stringResource(R.string.convert_sendFee))
                FeeTiers(fees, tier, { if (!run.paying) tier = it }, custom, { if (!run.paying) custom = it })
            }
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!compared) ViaRow(q.provider, enabled = !run.paying)
                Box(Modifier.clickable { trust = true }.testTag("convert-trust")) {
                    KeyValueRow(stringResource(R.string.convert_type), "") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Txt(stringResource(trustLabel(q.trust)), size = 14.sp)
                            LwIcon(L.drawable.lucide_ic_info, Modifier.padding(start = 4.dp), size = 14.dp, tint = Lw.Text3)
                        }
                    }
                }
                rateText(q)?.let { KeyValueRow(stringResource(R.string.swap_rateLabel), it) }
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
                if (!q.refunds) KeyValueRow(stringResource(R.string.convert_refunds), stringResource(R.string.convert_refundSupport, name))
                else if (q.from.kind != Rail.Kind.LIGHTNING) KeyValueRow(stringResource(R.string.convert_refund), onchainWallet?.name ?: usdtWallet?.name ?: railLabel(q.from))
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

/** An atomic swap of Lightning's: the payment is held, and this phone claims the other side. */
private val ConvertOrder.claimed get() = quote.trust == Trust.ATOMIC && quote.from.kind == Rail.Kind.LIGHTNING
/** Nothing to send: the wallet signs and the provider takes it. */
private val ConvertOrder.signed get() = deposit.isEmpty()

/** An order while it moves, in the words of what is really going on. */
@Composable
private fun movingTitle(o: ConvertOrder, s: Status, sending: Boolean) = when {
    sending && s == Status.AWAITING -> stringResource(if (o.signed) R.string.convert_status_SIGNING else R.string.convert_status_PAYING)
    o.claimed && (s == Status.CONFIRMING || s == Status.EXCHANGING) -> stringResource(R.string.convert_status_HELD)
    o.claimed && s == Status.SENDING || o.signed && s == Status.EXCHANGING -> stringResource(R.string.convert_status_GETTING, o.quote.to.unit)
    else -> stringResource(statusTitle(s, !o.unpaid || sending))
}

/** The swap's steps, each with what it says while live, once done, or where it stopped; and how many are done. */
@Composable
private fun orderSteps(o: ConvertOrder, s: Status, sending: Boolean, name: String, wallet: String): Pair<List<Pair<String, String?>>, Int> {
    val q = o.quote
    val paid = !o.unpaid && !sending
    val pays = stringResource(if (o.signed) R.string.convert_step_sign else R.string.convert_step_pay, q.from.text(o.depositAmount))
    val lands = stringResource(R.string.convert_step_lands, q.to.unit).replaceFirstChar { it.uppercase() }
    val gas = q.to.kind == Rail.Kind.GAS
    val done = when {
        s == Status.DONE -> 4
        s == Status.AWAITING || s == Status.EXPIRED -> if (paid && !(o.maybePaid && o.payin == null)) 1 else 0
        s == Status.CONFIRMING -> 1
        s == Status.SENDING -> if (o.claimed) 2 else 3
        s == Status.FAILED && o.claimed -> 2
        else -> if (o.claimed || o.signed) 1 else 2
    }
    /** [live] while it is this step's turn, [after] once it isn't. */
    fun note(i: Int, live: String?, after: String?) = if (i == done && s.open) live else after
    val steps = when {
        o.claimed -> listOf(
            pays to note(0, if (sending) stringResource(R.string.convert_step_pay_held) else null, railLabel(q.from)),
            stringResource(R.string.convert_step_lock, name) to note(1, stringResource(R.string.convert_step_lock_live), null),
            lands to note(2, stringResource(if (gas) R.string.convert_step_claim_gas else R.string.convert_step_claim, q.to.unit), wallet.takeIf { done > 2 }),
        )
        o.signed -> listOf(
            pays to note(0, null, stringResource(R.string.convert_step_sign_done)),
            lands to note(1, stringResource(R.string.convert_step_fill, name), wallet.takeIf { done > 1 }),
        )
        else -> listOf(
            pays to note(0, null, railLabel(q.from)),
            stringResource(R.string.convert_step_seen, name) to note(1, if (s == Status.CONFIRMING) stringResource(if (q.from.kind == Rail.Kind.ONCHAIN) R.string.convert_step_blocks else R.string.convert_step_confirming) else stringResource(R.string.convert_status_PAID_body, name), null),
            stringResource(R.string.convert_step_swap, name) to note(2, stringResource(R.string.convert_step_swap_live, q.from.unit, q.to.unit).takeIf { s == Status.EXCHANGING }, null),
            lands to note(3, stringResource(R.string.convert_status_SENDING_body, name), wallet.takeIf { done > 3 }),
        )
    }
    return steps to done.coerceAtMost(steps.size)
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

/** Where else the order can be followed: its page at the provider, and each of its transactions on its network's explorer. */
@Composable
private fun OrderLinks(o: ConvertOrder, name: String) {
    val q = o.quote
    val links = listOfNotNull(
        o.page?.let { Triple(stringResource(R.string.convert_page, name), it, o.id) },
        o.payin?.takeIf { it.isNotEmpty() && !o.signed }?.let { tx -> q.from.txUrl(tx)?.let { Triple(stringResource(R.string.convert_sent), it, tx) } },
        o.payoutTx?.let { tx -> q.to.txUrl(tx)?.let { Triple(stringResource(if (o.status == Status.DONE) R.string.convert_received else R.string.convert_youReceive), it, tx) } },
    )
    if (links.isEmpty()) return
    val context = LocalContext.current
    SettingsGroup(stringResource(R.string.convert_links)) {
        links.forEachIndexed { i, (label, url, ref) ->
            if (i > 0) GroupDivider()
            SettingsRow(
                label, { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }, Modifier.testTag("convert-link-$i"),
                subtitle = Uri.parse(url).host + " · " + short(ref),
                leading = { if (url == o.page) ProviderLogo(q.provider, 32.dp) else RailMark(if (ref == o.payin) q.from else q.to, 32) },
                trailing = { LwIcon(L.drawable.lucide_ic_external_link, size = 16.dp, tint = Lw.Text3) },
            )
        }
    }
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
    val sending = c.convert.sending.collectAsState().value == id
    // Sent, and nobody said whether it went out: the screen doesn't claim either.
    val unsure = o.maybePaid && o.payin == null && status == Status.AWAITING && !sending
    val moving = !unsure && (sending || paid) && status in MOVING
    val held = unsure || status == Status.EMERGENCY || status == Status.REVIEW
    // The payment surely didn't go out: why, under the button that tries again.
    val refused = c.convert.refused.collectAsState().value?.takeIf { it.first == id && o.unpaid }?.second
    val wallet = when (q.to.kind) {
        Rail.Kind.ONCHAIN -> c.onchain.wallets.collectAsState().value.firstOrNull { it.id == o.toWallet }?.name
        Rail.Kind.LIGHTNING -> stringResource(R.string.convert_lightningWallet)
        else -> c.tokens.wallets.collectAsState().value.firstOrNull { it.id == o.toWallet }?.name
    }?.takeIf { it.isNotBlank() } ?: railLabel(q.to)
    val gas = q.to.kind == Rail.Kind.GAS
    // Its USDT landed and couldn't be turned into the fee coin.
    val kept = gas && o.claimed && status == Status.FAILED
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<Throwable?>(null) }
    fun answer(refund: Boolean) {
        busy = true; failed = null
        scope.launch { runCatching { c.convert.resolve(id, refund) }.onFailure { failed = it }; busy = false }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(if (gas) R.string.gas_buy else R.string.convert_title), { if (!nav.popBackStack()) nav.goHome() }, close = true)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                StatusHero(phaseOf(status, paid), q.provider) { ConvertMarks(q, active = moving) }
                Spacer(Modifier.height(16.dp))
                Txt(
                    when {
                        unsure -> stringResource(R.string.convert_status_UNSURE)
                        gas && status == Status.DONE -> stringResource(R.string.gas_done)
                        kept -> stringResource(R.string.convert_status_KEPT, q.to.unit)
                        moving -> movingTitle(o, status, sending)
                        else -> stringResource(statusTitle(status, paid))
                    },
                    align = TextAlign.Center, style = LwType.Title, modifier = Modifier.testTag("convert-status").semantics { liveRegion = LiveRegionMode.Polite },
                )
                // While it moves, the step it is on says it.
                if (!unsure && !moving) {
                    Spacer(Modifier.height(6.dp))
                    // Gas is for sending: what matters once it lands is how far it goes.
                    val goes = if (gas && status == Status.DONE) c.tokenWallets.states.collectAsState().value[o.toWallet]?.transfersLeft?.let { transfersText(q.to.network!!, it) } else null
                    MutedText(goes ?: when {
                        kept -> stringResource(R.string.convert_status_KEPT_body)
                        status == Status.EXPIRED && paid && q.trust == Trust.ATOMIC -> stringResource(R.string.convert_status_EXPIRED_atomic_body)
                        else -> statusBody(status, paid, name)
                    }, align = TextAlign.Center, size = 13.sp)
                }
                Spacer(Modifier.height(14.dp))
                AmountDisplay((if (o.received != null || q.fixed) "" else "≈ ") + q.to.text(q.to.cents(o.received ?: q.receive)).substringBeforeLast(' '), q.to.unit, figureTag = "convert-order-receive")
                MutedText("−" + q.from.text(o.depositAmount))
            }
            if (unsure) Note(L.drawable.lucide_ic_triangle_alert, stringResource(R.string.convert_maybePaid), Lw.Warning, Modifier.testTag("convert-maybe"))
            if (status == Status.EMERGENCY) Column(Modifier.fillMaxWidth().testTag("convert-emergency"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LwButton(stringResource(R.string.convert_refundAction), { answer(true) }, Modifier.fillMaxWidth().testTag("convert-refund"), BtnVariant.Primary, enabled = !busy, loading = busy, size = BtnSize.Lg)
                LwButton(stringResource(R.string.convert_continueAction), { answer(false) }, Modifier.fillMaxWidth().testTag("convert-proceed"), BtnVariant.Glass, enabled = !busy)
                ErrorText(convertError(failed, q.from), Modifier.fillMaxWidth())
            }
            val (steps, done) = orderSteps(o, status, sending, name, wallet)
            StepTimeline(steps, done, stopped = status == Status.EXPIRED || status == Status.FAILED || status == Status.REFUNDED || status == Status.REFUNDING, failed = status == Status.FAILED && !kept, held = held, header = if (!moving) null else {
                {
                    Txt(stringResource(R.string.convert_stepOf, done + 1, steps.size), Modifier.weight(1f), size = 13.sp, weight = FontWeight.SemiBold, color = LocalTone.current.light)
                    val late = now - o.createdAt > maxOf(2, q.etaMinutes * 2) * 60_000L
                    MutedText(stringResource(if (late) R.string.convert_late else R.string.convert_usually, q.etaMinutes), size = 13.sp)
                }
            })
            if (moving) Note(L.drawable.lucide_ic_info, stringResource(if (o.claimed) R.string.convert_stay else R.string.convert_leave), Lw.Text2, Modifier.testTag("convert-hint"))
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt(stringResource(R.string.swap_details), size = 15.sp, weight = FontWeight.SemiBold)
                ViaRow(q.provider)
                KeyValueRow(stringResource(R.string.convert_type), stringResource(trustLabel(q.trust)))
                KeyValueRow(stringResource(R.string.convert_sent), q.from.text(o.depositAmount))
                KeyValueRow(stringResource(if (o.received != null) R.string.convert_received else R.string.convert_youReceive), o.received?.let { q.to.text(it) } ?: q.receiveText())
                if (q.extra > 0 && !kept) KeyValueRow(stringResource(R.string.gas_extra), "≈ " + Rail.usdt(q.to.network!!).text(q.extra))
                CopyRow(stringResource(R.string.swap_order), o.id)
                if (q.from.kind != Rail.Kind.LIGHTNING && !o.signed) CopyRow(stringResource(R.string.swap_depositAddress), o.deposit)
                o.payin?.takeIf { it.isNotEmpty() && !o.signed }?.let { CopyRow(stringResource(if (q.from.kind == Rail.Kind.LIGHTNING) R.string.swap_paymentHash else R.string.onchain_tx_id), it) }
                o.payoutTx?.let { CopyRow(stringResource(if (q.to.kind == Rail.Kind.LIGHTNING) R.string.convert_payoutHash else R.string.convert_payoutTx), it) }
                KeyValueRow(stringResource(R.string.swap_created), remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }.format(Date(o.createdAt)))
            }
            OrderLinks(o, name)
            MutedText(stringResource(R.string.convert_help, name), Modifier.fillMaxWidth().padding(horizontal = 6.dp), size = 13.sp)
            // The deposit, with its confirmations, in the wallet that sent it.
            val payin = o.payin?.takeIf { !o.signed }
            val source = o.fromWallet
            if (payin != null && source != null && q.from.kind == Rail.Kind.ONCHAIN && c.onchain.wallets.collectAsState().value.any { it.id == source })
                LwButton(stringResource(R.string.swap_viewTx), { nav.navigate(R0.onchainTx(source, payin)) }, Modifier.fillMaxWidth().testTag("convert-view-tx"), BtnVariant.Glass)
            else if (payin != null && source != null && q.from.kind == Rail.Kind.USDT && c.tokens.wallets.collectAsState().value.any { it.id == source })
                LwButton(stringResource(R.string.swap_viewTx), { nav.navigate(R0.usdtTx(source, payin)) }, Modifier.fillMaxWidth().testTag("convert-view-tx"), BtnVariant.Glass)
            // Left unpaid (the app closed on its review): pay it from here while its price holds.
            if (refused != null) ErrorText(convertError(refused, q.from), Modifier.fillMaxWidth().testTag("convert-refused"))
            if (status == Status.AWAITING && o.unpaid && !sending) LwButton(stringResource(R.string.convert_payNow), {
                c.flow.startConvert(FlowStore.Convert(q.from, o.fromWallet, q.to, o.toWallet, q, orderId = o.id))
                nav.navigate(R0.CONVERT_REVIEW)
            }, Modifier.fillMaxWidth().testTag("convert-pay-now"), BtnVariant.Primary, size = BtnSize.Lg)
            if (status == Status.EXPIRED || status == Status.FAILED || status == Status.REFUNDED)
                LwButton(stringResource(R.string.convert_again), { nav.navigate(if (gas) R0.usdtGas(o.toWallet.orEmpty()) else R0.convert(q.from.key, o.fromWallet)) { popUpTo(R0.HOME) } }, Modifier.fillMaxWidth().testTag("convert-again"), BtnVariant.Glass)
            Spacer(Modifier.height(8.dp))
        }
        LwButton(stringResource(R.string.cashOut_done), { if (!nav.popBackStack()) nav.goHome() }, Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding().testTag("convert-done"), if (status == Status.DONE) BtnVariant.Primary else BtnVariant.Glass, size = BtnSize.Lg)
    }
}

// ---------- home ----------

/** A swap still moving, pinned above the activity of the pages it touches until it lands. */
@Composable
internal fun PendingConvertCard(o: ConvertOrder, onClick: () -> Unit) {
    val q = o.quote
    // Waiting on the provider's people, or on its refund: named, and nothing sweeps.
    val stopped = o.status == Status.EMERGENCY || o.status == Status.REVIEW || o.status == Status.REFUNDING
    PendingCard(
        stringResource(R.string.convert_pending), if (stopped) stringResource(statusTitle(o.status, true)) else providerName(q.provider),
        q.receiveText(), q.from.text(o.depositAmount), onClick, Modifier.testTag("pending-convert"), stopped, q.provider,
    ) {
        // The marks say which networks.
        Row(verticalAlignment = Alignment.CenterVertically) {
            RailMark(q.from, 28)
            LwIcon(L.drawable.lucide_ic_chevron_right, Modifier.padding(horizontal = 2.dp), size = 14.dp, tint = Lw.Text3)
            RailMark(q.to, 28)
        }
    }
}

/** For a payment of the swap's: the side the payment isn't on. */
internal fun ConvertOrder.across(incoming: Boolean) = if (incoming) quote.from else quote.to

/** "Swap to USDT", "Swap from Lightning". */
@Composable
internal fun convertTitle(o: ConvertOrder, incoming: Boolean) =
    stringResource(if (incoming) R.string.convert_rowFrom else R.string.convert_rowTo, railLabel(o.across(incoming)).substringBefore(" · "))

/** What the other side gave or took and through whom; a swap that didn't end well says that instead. */
@Composable
internal fun convertLine(o: ConvertOrder, incoming: Boolean) = when {
    incoming -> o.quote.from.text(o.depositAmount)
    o.status.open || o.status == Status.DONE -> o.received?.let { o.quote.to.text(it) } ?: o.quote.receiveText()
    else -> stringResource(statusTitle(o.status, true))
} + " · " + providerName(o.quote.provider)

/** The swaps still moving that touch [kind]'s wallet [walletId] (null: the Lightning wallet in use). */
@Composable
internal fun pendingConverts(kind: Rail.Kind, walletId: String?): List<ConvertOrder> {
    val orders by LocalContainer.current.convert.orders.collectAsState()
    return remember(orders, kind, walletId) { orders.filter { it.status.open && !it.unpaid && it.involves(kind, walletId) } }
}

/** Paid and on its way, with nothing to answer. */
private val MOVING = setOf(Status.AWAITING, Status.CONFIRMING, Status.EXCHANGING, Status.SENDING)
/** A new price every so often while the form is open. */
internal const val REQUOTE_MS = 20_000L
/** Past this share of what is sent, the review says so. */
internal const val COSTLY = 0.03
