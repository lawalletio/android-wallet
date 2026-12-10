package io.lawallet.wallet.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as L
import io.lawallet.wallet.R
import io.lawallet.wallet.core.btc.FeeLevel
import io.lawallet.wallet.core.btc.FeeMarket
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.core.nwc.Lncurl
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import java.text.NumberFormat

/**
 * A Home page's header room, with its network status top left just under the header: the fee market (Onchain), LNCurl
 * upkeep (Lightning), the fee coin (USDT); and its [ticker] top right. Offset, so the header keeps its height; both fade
 * as the wallet list opens.
 */
@Composable
internal fun StatusHeader(reveal: HomeReveal, status: (@Composable () -> Unit)? = null, ticker: (@Composable () -> Unit)? = null) = Box(Modifier.fillMaxWidth()) {
    Spacer(Modifier.fillMaxWidth().height(HEADER_H).measureRoot { reveal.headerBottom = it.bottom })
    val fade = Modifier.offset(y = HEADER_H + 16.dp).graphicsLayer { alpha = 1f - (reveal.progress * 2f).coerceIn(0f, 1f) }
    if (status != null) Box(Modifier.align(Alignment.TopStart).then(fade).padding(start = 10.dp)) { status() }
    if (ticker != null) Box(Modifier.align(Alignment.TopEnd).then(fade).padding(end = 10.dp)) { ticker() }
}

/** A Home page's status or ticker, plain: a mark and a short reading in [tint], no pill around them; tap for the details. */
@Composable
internal fun StatusBadge(text: String, tint: Color, description: String, tag: String, enabled: Boolean, onClick: () -> Unit, mark: @Composable () -> Unit) = Row(
    Modifier.height(36.dp).clip(CircleShape)
        .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) { contentDescription = description }
        .padding(horizontal = 6.dp).testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
) {
    mark()
    Spacer(Modifier.width(7.dp))
    Txt(text, size = 14.sp, weight = FontWeight.SemiBold, color = tint, maxLines = 1)
}

/** The details sheet every status opens: a mark, a headline and what it means, rows, a note, maybe an action. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun StatusSheet(title: String, tag: String, onDismiss: () -> Unit, head: @Composable () -> Unit, rows: @Composable () -> Unit, note: String) {
    LwBottomSheet(onDismiss, tag) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DialogTitle(title)
            head()
            Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp), GlassLevel.Thin).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { rows() }
            MutedText(note, align = TextAlign.Center, size = 12.sp)
        }
    }
}

// ---- onchain: the fee market ------------------------------------------------------------------------------------

// The market's temperature: cool, warm, hot, on fire.
private fun FeeLevel.tint() = when (this) { FeeLevel.LOW -> Lw.Green; FeeLevel.MEDIUM -> Lw.Gold; FeeLevel.HIGH -> Lw.Orange; FeeLevel.ULTRA -> Lw.Red }
private fun FeeLevel.icon() = when (this) {
    FeeLevel.LOW -> L.drawable.lucide_ic_thermometer_snowflake
    FeeLevel.MEDIUM -> L.drawable.lucide_ic_thermometer
    FeeLevel.HIGH -> L.drawable.lucide_ic_thermometer_sun
    FeeLevel.ULTRA -> L.drawable.lucide_ic_flame
}

@Composable
private fun FeeLevel.label() = stringResource(when (this) { FeeLevel.LOW -> R.string.onchain_market_low; FeeLevel.MEDIUM -> R.string.onchain_market_mid; FeeLevel.HIGH -> R.string.onchain_market_high; FeeLevel.ULTRA -> R.string.onchain_market_ultra })

/** A fee rate with the decimals that tell it apart: "0.122" under 1 sat/vB, "1.52" under 100, "120.5" above. */
internal fun preciseRate(r: Double): String = "%.${if (r < 1) 3 else if (r < 100) 2 else 1}f".format(r)

/**
 * A typical payment's size: one native SegWit input, two outputs (recipient and change).
 * ponytail: one size for every wallet; taproot, multisig or many inputs differ, and the send screen prices the real one.
 */
internal const val TYPICAL_VB = 141

/** What a typical payment pays at [satVb], in [code] ("0.017 USD"). */
private fun txCost(satVb: Double, code: String, rates: Rates?) = Currencies.formatFine(satVb * TYPICAL_VB, code, rates) + " " + Currencies.unitLabel(code)

/** The next-block rate ("1.52 sat/vB"), or in fiat what a typical payment costs at it ("0.017 USD/tx"); icon and colour by how busy it is. */
@Composable
internal fun FeeMarketBadge(m: FeeMarket, code: String, rates: Rates?, enabled: Boolean, onClick: () -> Unit) {
    val l = m.level
    val text = if (Currencies.isFiat(code)) stringResource(R.string.onchain_market_perTx, txCost(m.fees.fastestFee, code, rates))
        else stringResource(R.string.onchain_fee_rate, preciseRate(m.fees.fastestFee))
    StatusBadge(text, l.tint(), l.label(), "onchain-market-badge", enabled, onClick) {
        LwIcon(l.icon(), size = 18.dp, tint = l.tint())
    }
}

/** The fee market from mempool.space: its five estimates, how much is waiting and the tip. */
@Composable
internal fun FeeMarketSheet(m: FeeMarket, code: String, rates: Rates?, onDismiss: () -> Unit) {
    val fiat = Currencies.isFiat(code)
    val l = m.level
    StatusSheet(
        stringResource(R.string.onchain_market_title), "onchain-market-sheet", onDismiss,
        head = {
            Box(Modifier.size(56.dp).glass(CircleShape, GlassLevel.Thin, tint = l.tint().copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                LwIcon(l.icon(), size = 28.dp, tint = l.tint())
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(stringResource(R.string.onchain_fee_rate, preciseRate(m.fees.fastestFee)), Modifier.testTag("onchain-market-rate"), size = 26.sp, weight = FontWeight.SemiBold)
                Txt(l.label(), size = 14.sp, weight = FontWeight.Medium, color = l.tint())
                if (fiat) Txt(stringResource(R.string.onchain_market_perTxLong, txCost(m.fees.fastestFee, code, rates)), Modifier.testTag("onchain-market-cost"), size = 13.sp, color = Lw.MutedFg)
            }
        },
        rows = {
            listOf(
                R.string.onchain_market_fastest to m.fees.fastestFee,
                R.string.onchain_market_halfHour to m.fees.halfHourFee,
                R.string.onchain_market_hour to m.fees.hourFee,
                R.string.onchain_market_economy to m.fees.economyFee,
                R.string.onchain_market_minimum to m.fees.minimumFee,
            ).forEach { (name, rate) ->
                val r = stringResource(R.string.onchain_fee_rate, preciseRate(rate))
                KeyValueRow(stringResource(name), if (fiat) "$r · ${txCost(rate, code, rates)}" else r)
            }
            if (fiat) KeyValueRow(stringResource(R.string.onchain_market_typical), "$TYPICAL_VB vB")
            m.vsize?.let { v ->
                // A block holds 1 MvB: what's waiting, in blocks to clear it.
                val blocks = ((v + 999_999) / 1_000_000).toInt()
                KeyValueRow(stringResource(R.string.onchain_market_mempool), pluralStringResource(R.plurals.onchain_market_mempoolValue, blocks, "%.2f".format(v / 1e6), blocks))
            }
            m.count?.let { KeyValueRow(stringResource(R.string.onchain_market_count), NumberFormat.getIntegerInstance().format(it)) }
            m.tip?.let { KeyValueRow(stringResource(R.string.onchain_market_tip), NumberFormat.getIntegerInstance().format(it)) }
        },
        note = stringResource(R.string.onchain_market_body),
    )
}

// ---- lightning: LNCurl upkeep -----------------------------------------------------------------------------------

/** "0.25 sat/h", or in the picked currency ("0.00026 USD/h"). */
@Composable
private fun perHour(rate: Double, code: String, rates: Rates?) =
    stringResource(R.string.lncurl_upkeep_rate, Currencies.formatFine(rate, code, rates), if (code == "SAT") "sat" else code)

@Composable
private fun runwayText(hours: Long) =
    if (hours >= 48) (hours / 24).toInt().let { pluralStringResource(R.plurals.lncurl_runway_days, it, it) }
    else hours.toInt().let { pluralStringResource(R.plurals.lncurl_runway_hours, it, it) }

/** What this disposable wallet costs to keep, per hour in the page's currency: a cost, so red with a minus. */
@Composable
internal fun LncurlBadge(w: RemoteWallet, code: String, rates: Rates?, enabled: Boolean, onClick: () -> Unit) {
    StatusBadge(perHour(Lncurl.satsPerHour(w.lncurlServerUrl), code, rates), Lw.Red, stringResource(R.string.lncurl_upkeep_title), "lncurl-badge", enabled, onClick) {
        LwIcon(L.drawable.lucide_ic_circle_minus, size = 16.dp, tint = Lw.Red)
    }
}

/** The upkeep: per hour, day and month in the page's currency, the balance, and how long it lasts. */
@Composable
internal fun LncurlSheet(w: RemoteWallet, balance: Long?, code: String, rates: Rates?, onDismiss: () -> Unit) {
    val rate = Lncurl.satsPerHour(w.lncurlServerUrl)
    val hours = balance?.let { (it / rate).toLong() }
    val provider = Lncurl.host(w.lncurlServerUrl ?: Lncurl.DEFAULT)
    fun cost(h: Int) = Currencies.formatFine(rate * h, code, rates) + " " + Currencies.unitLabel(code)
    StatusSheet(
        stringResource(R.string.lncurl_upkeep_title), "lncurl-sheet", onDismiss,
        head = {
            Box(Modifier.size(56.dp).glass(CircleShape, GlassLevel.Thin, tint = Lw.Red.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                LwIcon(L.drawable.lucide_ic_circle_minus, size = 26.dp, tint = Lw.Red)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(perHour(rate, code, rates), Modifier.testTag("lncurl-rate"), size = 26.sp, weight = FontWeight.SemiBold)
                hours?.let { Txt(runwayText(it), Modifier.testTag("lncurl-runway"), size = 14.sp, weight = FontWeight.Medium, color = Lw.MutedFg) }
            }
        },
        rows = {
            KeyValueRow(stringResource(R.string.lncurl_upkeep_wallet), w.name, maxLines = 1)
            KeyValueRow(stringResource(R.string.lncurl_upkeep_provider), provider, maxLines = 1)
            KeyValueRow(stringResource(R.string.lncurl_upkeep_day), cost(24))
            KeyValueRow(stringResource(R.string.lncurl_upkeep_month), cost(24 * 30))
            balance?.let { KeyValueRow(stringResource(R.string.lncurl_upkeep_balance), Currencies.formatBalance(it, code, rates) + " " + Currencies.unitLabel(code)) }
        },
        note = stringResource(R.string.lncurl_upkeep_body, provider, Currencies.formatFine(rate, "SAT", null)),
    )
}
