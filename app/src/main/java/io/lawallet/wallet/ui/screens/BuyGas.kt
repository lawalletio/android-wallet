package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.ui.components.ProviderLogo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.app.UsdtSends
import io.lawallet.wallet.R
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.convert.gasFor
import io.lawallet.wallet.core.convert.gasUnits
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.GasLevel
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.core.token.nativeDouble
import io.lawallet.wallet.core.token.toSats
import io.lawallet.wallet.ui.LeaveWhenGone
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.GroupDivider
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MonoLabel
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.PayBar
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.providerName
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import java.math.BigInteger
import java.text.NumberFormat
import kotlin.math.ceil
import com.composables.icons.lucide.R as L

/*
 * Buying gas: the coin that pays a USDT wallet's network fees, with Lightning or any USDT wallet. One screen: how many
 * transfers it is good for, what pays, swipe. Underneath it is a swap like any other (ConvertRepository), and its
 * order's screen follows it.
 */

/** What there is to buy, in transfers. */
private val PACKS = listOf(5, 10, 25)

/** Gas for [transfers], or with null the least a provider sells. [micro]: about what it costs, in micro-dollars (null without a price yet). */
internal data class GasPack(val transfers: Int?, val micro: Long?)

/** The packs on offer, one transfer costing [each] micro-dollars. Those under [floor] (the least a provider takes) give way to it. */
internal fun gasPacks(each: Double?, floor: Long): List<GasPack> {
    val packs = PACKS.map { GasPack(it, each?.let { e -> ceil(e * it / CENT).toLong() * CENT }) }.filter { floor <= 0 || (it.micro ?: 0) >= floor }
    return if (packs.size == PACKS.size) packs else listOf(GasPack(null, floor)) + packs
}

/** [min] of what [rail] pays with, in micro-dollars rounded up to the cent; with room for the rate to move on Lightning. */
internal fun gasFloor(rail: Rail, min: Long, rates: Rates?): Long? {
    val micro = if (rail.kind == Rail.Kind.USDT) min else rates?.get("USD")?.let { (min / 1e8 * it * 1e6 * 1.02).toLong() } ?: return null
    return Rail.usdt(TokenNetwork.TRON).cents(micro, up = true)
}

/** How many transfers [units] of the fee coin pay for: past a thousand, two figures are plenty ("9,400"). */
internal fun transfersFor(units: BigInteger, fees: FeeModel?): Long? {
    val per = fees?.perTransfer?.takeIf { it.signum() > 0 } ?: return null
    val n = (units.max(BigInteger.ZERO) / per).min(BigInteger.valueOf(1_000_000_000)).toLong()
    var step = 1L
    while (n / step >= 100) step *= 10
    return if (n < 1000) n else n / step * step
}

private const val CENT = 10_000L
/** The provider a wallet pays with a signature alone, no network fee of its own. */
private const val SIGNED = UsdtSends.SIGNED

private fun count(n: Long) = NumberFormat.getIntegerInstance().format(n)

/** Buys gas for [w] from wherever its fees show; nothing while no swap provider is on. */
@Composable
internal fun BuyGasButton(w: TokenWallet, modifier: Modifier = Modifier, size: BtnSize = BtnSize.Lg, before: () -> Unit = {}) {
    val nav = LocalNav.current
    if (convertAvailable()) LwButton(stringResource(R.string.gas_buy), { before(); nav.navigate(R0.usdtGas(w.id)) }, modifier.testTag("usdt-buy-gas"), BtnVariant.Primary, size = size, icon = L.drawable.lucide_ic_fuel)
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun BuyGasScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val w = c.tokens.wallets.collectAsState().value.firstOrNull { it.id == id }
    if (w == null) { LeaveWhenGone(); return }
    val n = w.network
    val gas = Rail.gas(n)
    val states by c.tokenWallets.states.collectAsState()
    val s = states[id]
    val rates by c.rates.rates.collectAsState()
    val price = c.tokenWallets.nativeUsd.collectAsState().value[n]
    LaunchedEffect(Unit) { try { c.tokenWallets.refreshPrices() } catch (e: CancellationException) { throw e } catch (_: Exception) {} }

    // What can pay: Lightning (the way out of a wallet with no gas at all), then the USDT wallets.
    val payers = convertSides(paying = true).filter { it.rail.kind == Rail.Kind.LIGHTNING || it.rail.kind == Rail.Kind.USDT }
    /** [micro] dollars in what [p] pays with; null on Lightning without a rate. */
    fun cost(p: ConvertSide, micro: Long): Long? = if (p.rail.kind == Rail.Kind.USDT) micro else Usdt.toSats(micro, rates)
    /** What [sent] of it is worth, in micro-dollars. */
    fun worth(rail: Rail, sent: Long): Long? = if (rail.kind == Rail.Kind.USDT) sent else rates?.get("USD")?.let { (sent / 1e8 * it * 1e6).toLong() }
    fun affords(p: ConvertSide, micro: Long?): Boolean = p.balance == null || (micro?.let { cost(p, it) } ?: 0L) <= p.balance
    fun empty(p: ConvertSide) = p.rail.kind == Rail.Kind.USDT && states[p.walletId]?.transfersLeft == 0
    // On Polygon a wallet out of POL can still pay: it signs, and whoever takes the order pays the network.
    val signs = n == TokenNetwork.POLYGON && c.convert.enabled().any { it.id == SIGNED }
    fun dry(p: ConvertSide) = empty(p) && !(signs && p.rail.network == n)
    // The fee as it was when it was first known: a pack stays the same size while it is looked at.
    val fees = remember(s?.fees != null) { s?.fees }
    /** The coins a dollar buys, as the last price had it: every pack shows its cost while only the picked one is asked for. */
    var perDollar by remember { mutableStateOf<Double?>(null) }
    val each = (perDollar ?: price?.let { 1 / it })?.let { rate -> fees?.let { n.nativeDouble(it.perTransfer) / rate * 1e6 } }
    val least = gasPacks(each, 0).first().micro
    var payerKey by rememberSaveable { mutableStateOf<String?>(null) }
    val payer = payers.firstOrNull { it.key == payerKey } ?: payers.firstOrNull { !dry(it) && affords(it, least) } ?: payers.firstOrNull()

    var floor by remember(payer?.rail) { mutableLongStateOf(0L) }
    val packs = gasPacks(each, floor)
    var picked by rememberSaveable { mutableIntStateOf(PACKS.first()) }
    // Never a pack the wallet that pays can't cover, while there is one it can.
    val pack = (packs.firstOrNull { it.transfers == picked } ?: packs.first()).let { p -> if (payer == null || affords(payer, p.micro)) p else packs.lastOrNull { affords(payer, it.micro) } ?: packs.first() }
    /** What providers are asked: to deliver this much of the coin, or for the least they sell, to take this much. */
    val receiving = pack.transfers != null
    val ask = if (pack.transfers != null) fees?.let { gasFor(n, pack.transfers, it) } else payer?.let { p -> pack.micro?.let { cost(p, it) } }

    val buy = c.flow.gasBuy.collectAsState().value?.takeIf { it.walletId == id }
    val paying = buy?.run?.paying == true
    val done = buy?.run?.done == true
    val order = c.convert.orders.collectAsState().value.firstOrNull { it.id == buy?.orderId }
    // A payment nobody could confirm: its order's screen tells the rest, and it is never made twice.
    val sent = done || order?.maybePaid == true && (!paying || order.quote.trust == Trust.ATOMIC)

    val quotes by produceState<List<Result<ConvertQuote>>?>(null, payer?.rail, receiving, ask, buy?.run?.error) {
        value = null
        val rail = payer?.rail ?: return@produceState
        if (ask == null || ask <= 0) return@produceState
        nav.awaitSettled()
        var first = true
        while (true) {
            if (c.flow.gasBuy.value?.run?.paying != true) {
                // A wallet with no gas can only use the signed offer: others alone would read as no way to pay.
                val got = c.convert.quotes(rail, gas, ask, receiving) { l -> if (first && (!empty(payer) || l.any { it.getOrNull()?.provider == SIGNED })) value = l }
                first = false
                val good = got.firstNotNullOfOrNull { it.getOrNull() }
                if (good != null) worth(rail, good.send)?.minus(good.extra)?.takeIf { it > 0 }?.let { perDollar = good.receive.toDouble() / it }
                else got.mapNotNull { (it.exceptionOrNull() as? ConvertException)?.takeIf { e -> e.reason == ConvertException.Reason.TOO_SMALL }?.min }.minOrNull()
                    ?.let { gasFloor(rail, it, rates) }?.let { floor = maxOf(it, (pack.micro ?: 0) + CENT) } // over this pack, or it would be asked for again
                value = got
            }
            delay(REQUOTE_MS)
        }
    }
    // Right after the wallet or the pack changes, the quotes are still the last one's.
    val good = quotes.orEmpty().mapNotNull { it.getOrNull() }.filter { it.from == payer?.rail && (if (receiving) it.receive else it.send) == ask && (it.provider == SIGNED || !empty(payer)) }
    var provider by rememberSaveable(payer?.rail) { mutableStateOf<String?>(null) }
    val best = good.firstOrNull { it.provider == provider } ?: good.firstOrNull()
    var offers by remember { mutableStateOf(false) }
    var receive by remember { mutableStateOf(false) }

    /** The coins in [p]: the picked pack's own quote, else what it was made for, else what its dollars buy. */
    fun units(p: GasPack): BigInteger? = when {
        p == pack && best != null -> best.receive
        p.transfers != null -> fees?.let { gasFor(n, p.transfers, it) }
        else -> (perDollar ?: price?.let { 1 / it })?.let { (p.micro!! * it).toLong() }
    }?.let { n.gasUnits(it) }
    /** What [p] costs, in micro-dollars: quoted, or about. */
    fun micro(p: GasPack): Long? = if (p == pack && best != null && payer != null) worth(payer.rail, best.send)?.minus(best.extra)?.coerceAtLeast(CENT) else p.micro

    val short = payer != null && (!affords(payer, pack.micro) || payer.balance != null && best != null && best.send > payer.balance)
    val problem = when {
        payer == null -> stringResource(R.string.convert_noWallets)
        dry(payer) || empty(payer) && good.isEmpty() && quotes.orEmpty().any { it.isSuccess } -> stringResource(R.string.gas_needs, payer.rail.network!!.native)
        short -> stringResource(if (payer.rail.kind == Rail.Kind.USDT) R.string.usdt_err_noUsdt else R.string.send_preview_notEnoughBalance)
        !receiving && ask == null -> stringResource(R.string.convert_offline) // no rate to price dollars in sats
        buy?.run?.error != null -> convertError(buy.run.error, payer.rail)
        quotes == null || quotes!!.any { it.isSuccess } -> null
        quotes!!.isNotEmpty() && quotes!!.all { it.exceptionOrNull() is IOException } -> stringResource(R.string.convert_offline)
        else -> stringResource(R.string.convert_noProvider)
    }

    val gate = rememberPaymentGate()
    fun pay() {
        val q = best ?: return
        val from = payer ?: return
        if (c.flow.gasBuy.value?.run?.paying == true) return
        // The last try's order, if it never got paid: this one is at today's price.
        buy?.orderId?.let { c.convert.abandon(it) }
        val b = FlowStore.GasBuy(id)
        c.flow.gasBuy.value = b
        // The lock's threshold is in sats: USDT counts at the going rate, and always asks when there's none.
        val sats = if (from.rail.kind == Rail.Kind.USDT) Usdt.toSats(q.send, rates) ?: Long.MAX_VALUE else q.send
        b.run.start(scope, c.scope, { gate(sats) }) {
            val o = c.convert.create(q, from.walletId, id)
            b.orderId = o.id
            c.convert.pay(o.id)
        }
    }
    fun leave() {
        val b = c.flow.gasBuy.value
        if (b?.run?.paying == true) return
        b?.orderId?.let { c.convert.abandon(it) }
        c.flow.gasBuy.value = null
        nav.popBackStack()
    }
    BackHandler { if (!sent) leave() }
    LaunchedEffect(sent) {
        val o = buy?.orderId
        if (!sent || o == null) return@LaunchedEffect
        delay(450) // the swipe lands on its check before the screen moves on
        c.flow.gasBuy.value = null
        nav.navigate(R0.convertOrder(o)) { popUpTo(R0.HOME) }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.gas_buy), ::leave)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Now, and once it lands. Paying from this same wallet spends one transfer of what it has.
            val now = s?.native ?: BigInteger.ZERO
            val after = units(pack)?.let { it + now - (if (payer?.walletId == id && best?.provider != SIGNED) s?.fees?.perTransfer ?: BigInteger.ZERO else BigInteger.ZERO) }
            Row(Modifier.fillMaxWidth().card().padding(vertical = 18.dp, horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Tank(R.string.gas_now, n, now, s?.fees, "gas-now", Modifier.weight(1f))
                LwIcon(L.drawable.lucide_ic_arrow_right, size = 20.dp, tint = Lw.Text3)
                Tank(R.string.gas_after, n, after, s?.fees, "gas-after", Modifier.weight(1f))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption(stringResource(R.string.gas_amount))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    packs.forEachIndexed { i, p ->
                        Pack(micro(p), p.transfers?.toLong(), units(p), n, fees, p == pack, !paying && (payer == null || affords(payer, p.micro)), Modifier.weight(1f).testTag("gas-pack-$i")) { buy?.run?.clearError(); picked = p.transfers ?: 0 }
                    }
                }
                if (packs.first().transfers == null) MutedText(stringResource(R.string.gas_least, Usdt.format(floor)), Modifier.padding(horizontal = 6.dp).testTag("gas-least"), size = 13.sp)
                fees?.perTransfer?.let { MutedText(stringResource(R.string.gas_perTransfer, n.formatNative(it, 3) + " " + n.native), Modifier.padding(horizontal = 6.dp), size = 13.sp) }
            }
            SettingsGroup(stringResource(R.string.gas_payWith)) {
                payers.forEachIndexed { i, p ->
                    if (i > 0) GroupDivider(inset = 14.dp)
                    val dry = dry(p)
                    val poor = !affords(p, least)
                    val select = { buy?.run?.clearError(); payerKey = p.key }
                    SettingsRow(
                        p.name, select.takeIf { !paying && !dry && !poor }, Modifier.alpha(if (dry || poor) 0.5f else 1f).testTag("gas-pay-${p.rail.key}"),
                        subtitle = when {
                            dry -> stringResource(R.string.gas_needs, p.rail.network!!.native)
                            else -> p.balance?.let { p.rail.text(it) }
                        },
                        leading = { RailMark(p.rail, 32) },
                        trailing = { RadioButton(p.key == payer?.key, null, enabled = !dry && !poor, colors = RadioButtonDefaults.colors(selectedColor = LocalTone.current.base, unselectedColor = Lw.Text2)) },
                    )
                }
            }
            if (best != null && payer != null) Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyValueRow(stringResource(R.string.gas_youPay), payer.rail.text(best.send))
                KeyValueRow(stringResource(R.string.convert_youReceive), (if (best.fixed) "" else "≈ ") + gas.text(best.receive))
                // The least a provider takes is more than a few transfers cost: the rest is the user's, as dollars.
                if (best.extra > 0) {
                    KeyValueRow(stringResource(R.string.gas_extra), "≈ " + Rail.usdt(n).text(best.extra))
                    MutedText(stringResource(R.string.gas_extra_note, providerName(best.provider), payer.rail.text(best.send)), Modifier.testTag("gas-extra"), size = 13.sp)
                }
                // Dollars in against dollars out, at the market's price of the coin.
                price?.let { p -> worth(payer.rail, best.send)?.let { 1 - (best.receive * p + best.extra) / it } }?.let { KeyValueRow(stringResource(R.string.convert_cost), "") { Txt(stringResource(R.string.convert_costPct, pct(it)), size = 14.sp, color = if (it > COSTLY) Lw.Warning else Lw.Text) } }
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { offers = true }.testTag("gas-via"), verticalAlignment = Alignment.CenterVertically) {
                    ProviderLogo(best.provider, 18.dp)
                    Spacer(Modifier.width(6.dp))
                    val via = stringResource(R.string.convert_viaEta, providerName(best.provider), best.etaMinutes)
                    MutedText(if (good.size > 1 && best == good.first()) "${stringResource(R.string.convert_bestOf, good.size)} · $via" else via, Modifier.weight(1f), size = 13.sp)
                    LwIcon(L.drawable.lucide_ic_info, Modifier.padding(start = 4.dp), size = 14.dp, tint = Lw.Text3)
                }
            }
            LwButton(stringResource(R.string.gas_receive, n.native), { receive = true }, Modifier.fillMaxWidth().testTag("gas-receive"), BtnVariant.Text, enabled = !paying)
        }
        ErrorText(problem, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("gas-problem"))
        PayBar(
            stringResource(R.string.gas_slide), stringResource(R.string.gas_pay, if (best != null && payer != null) payer.rail.text(best.send) else "…"), ::pay, ::leave,
            enabled = best != null && payer != null && !dry(payer) && !short && !sent, paying = paying, done = done, modifier = Modifier.navigationBarsPadding(), tag = "gas-pay",
        )
    }
    if (offers && best != null) LwBottomSheet({ offers = false }, "gas-offers") {
        MonoLabel(stringResource(R.string.convert_offers), Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp))
        Offers(good, best.provider, receiving = false, enabled = !paying, onInfo = { offers = false; nav.navigate(R0.swapProvider(it)) }) { offers = false; provider = it.provider.takeIf { p -> p != good.first().provider } }
        // Who holds the money meanwhile, and how it comes back if it fails.
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Note(L.drawable.lucide_ic_info, stringResource(trustBody(best.trust), providerName(best.provider)), Lw.Text2)
            if (!best.refunds) Note(L.drawable.lucide_ic_info, "${stringResource(R.string.convert_refunds)}: ${stringResource(R.string.convert_refundSupport, providerName(best.provider))}", Lw.Text2)
        }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
    if (receive) TopUpSheet(w, s, buy = false) { receive = false }
}

/** A fee balance and how far it goes, under its battery. */
@Composable
private fun Tank(caption: Int, n: TokenNetwork, units: BigInteger?, fees: FeeModel?, tag: String, modifier: Modifier) {
    val left = units?.let { u -> transfersFor(u, fees)?.let { it + (fees?.free ?: 0) } }
    val tint = fuelColor(left?.coerceAtMost(FeeModel.MANY.toLong())?.toInt())
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt(stringResource(caption), size = 13.sp, weight = FontWeight.Medium, color = Lw.Text3)
        GasBattery(GasLevel.of(left?.coerceAtMost(100)?.toInt() ?: 0), tint, Modifier.padding(vertical = 4.dp).size(48.dp, 24.dp))
        Txt(left?.let { "${count(it)} ${transfers(it)}" } ?: "…", Modifier.testTag(tag), size = 15.sp, weight = FontWeight.SemiBold, color = tint, maxLines = 1)
        Txt(units?.let { n.formatNative(it, 2) + " " + n.native } ?: " ", size = 13.sp, color = Lw.Text3, maxLines = 1)
    }
}

/** One amount to buy: the transfers it is good for, big, over what it costs. */
@Composable
private fun Pack(micro: Long?, transfers: Long?, units: BigInteger?, n: TokenNetwork, fees: FeeModel?, selected: Boolean, enabled: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val tone = LocalTone.current
    val good = transfers ?: units?.let { transfersFor(it, fees) }
    Column(
        modifier.glass(LwShape.Control, if (selected) GlassLevel.Strong else GlassLevel.Thin, tint = if (selected) tone.base.copy(alpha = 0.14f) else null)
            .then(if (selected) Modifier.border(1.5.dp, tone.base, LwShape.Control) else Modifier)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onPick).alpha(if (enabled) 1f else 0.4f).padding(horizontal = 4.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Without the network's fee yet: the coins themselves.
        Txt(good?.let(::count) ?: units?.let { n.formatNative(it, 0) } ?: "…", size = 24.sp, weight = FontWeight.SemiBold, maxLines = 1)
        Txt(if (good != null || units == null) transfers(good ?: 2) else n.native, size = 12.sp, color = Lw.Text2, maxLines = 1, align = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Txt(micro?.let { "$" + Usdt.format(ceil(it / CENT.toDouble()).toLong() * CENT) } ?: "…", size = 15.sp, weight = FontWeight.Medium, color = if (selected) tone.light else Lw.Text2, maxLines = 1)
    }
}

@Composable
private fun transfers(n: Long) = pluralStringResource(R.plurals.gas_transfers, n.coerceAtMost(1000).toInt())
