package io.lawallet.wallet.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as L
import io.lawallet.wallet.R
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.convert.anyAddress
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.components.GroupDivider
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MonoLabel
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.Pill
import io.lawallet.wallet.ui.components.ProviderLogo
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.SettingsSwitchRow
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.providerName
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What a service is and does. How much it takes is asked, never written here: it changes. */
class Service(
    @DrawableRes val logo: Int,
    @StringRes val about: Int,
    val site: String,
    val trust: Trust,
    /** What it can be paid with, and what it gives. */
    val pays: List<Rail>,
    val gets: List<Rail>,
    /** How long it usually takes. */
    val minutes: IntRange,
    /** Whether its price holds once agreed. */
    val fixed: Boolean,
    /** Whether a failed swap comes back by itself. */
    val refunds: Boolean = true,
    /** It sends USDT for free instead of swapping; [credits]: only so many for each address. */
    val feeless: Boolean = false,
    val credits: Boolean = false,
)

private val TRON = Rail.usdt(TokenNetwork.TRON)
private val POLYGON = Rail.usdt(TokenNetwork.POLYGON)
private val TRX = Rail.gas(TokenNetwork.TRON)
private val POL = Rail.gas(TokenNetwork.POLYGON)
private val ALL = listOf(Rail.Lightning, Rail.Onchain, POLYGON, TRON)

/** Every service swaps and free sends go through, by its id. */
val SERVICES: Map<String, Service> = mapOf(
    "fixedfloat" to Service(R.drawable.ic_provider_fixedfloat, R.string.swapProviders_fixedfloat, "https://ff.io", Trust.EXCHANGE, ALL, ALL + POL + TRX, 5..30, fixed = true),
    "sideshift" to Service(R.drawable.ic_provider_sideshift, R.string.swapProviders_sideshift, "https://sideshift.ai", Trust.EXCHANGE, ALL - Rail.Lightning, ALL - Rail.Lightning + POL + TRX, 5..20, fixed = true),
    "nearintents" to Service(R.drawable.ic_provider_nearintents, R.string.swapProviders_nearintents, "https://near-intents.org", Trust.BRIDGE, ALL - Rail.Lightning, ALL - Rail.Lightning + POL + TRX, 2..15, fixed = false),
    "exolix" to Service(R.drawable.ic_provider_exolix, R.string.swapProviders_exolix, "https://exolix.com", Trust.EXCHANGE, ALL - POLYGON, ALL - POLYGON + TRX, 10..30, fixed = false),
    "bitcoinvn" to Service(R.drawable.ic_provider_bitcoinvn, R.string.swapProviders_bitcoinvn, "https://bitcoinvn.io", Trust.EXCHANGE, ALL, ALL + POL + TRX, 5..30, fixed = true, refunds = false),
    "satora" to Service(R.drawable.ic_provider_satora, R.string.swapProviders_satora, "https://satora.io", Trust.ATOMIC, listOf(Rail.Lightning), listOf(POLYGON, POL), 1..2, fixed = false),
    "cow" to Service(R.drawable.ic_provider_cow, R.string.swapProviders_cow, "https://cow.fi", Trust.ATOMIC, listOf(POLYGON), listOf(POL), 1..2, fixed = false),
    "payai" to Service(R.drawable.ic_provider_payai, R.string.feeless_payai, "https://www.payai.network", Trust.ATOMIC, listOf(POLYGON), listOf(POLYGON), 1..2, fixed = true, feeless = true, credits = true),
    "dexter" to Service(R.drawable.ic_provider_dexter, R.string.feeless_dexter, "https://dexter.cash", Trust.ATOMIC, listOf(POLYGON), listOf(POLYGON), 1..2, fixed = true, feeless = true),
)

/** A tap tells about the service [id]; anyone else's mark (a cash-out's) stays as it is. */
@Composable
internal fun Modifier.opensService(id: String): Modifier {
    val nav = LocalNav.current
    return if (id !in SERVICES) this else clip(LwShape.Small).clickable(role = Role.Button, onClickLabel = stringResource(R.string.service_about, providerName(id))) { nav.navigate(R0.swapProvider(id)) }
}

/** One service at a time, starting at [id]: swiped sideways, or picked from the marks on top. */
@Composable
fun ServiceScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val settings by c.session.settings.collectAsState()
    // The one asked for shows even when the instance has since dropped it: an old order leads here.
    val ids = remember(settings) { (c.convert.available(settings).map { it.id } + c.usdtSends.services.map { it.id }).let { if (id in it) it else listOf(id) + it }.filter { it in SERVICES } }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.swapProviders_title), { nav.popBackStack() })
        if (ids.isEmpty()) return@Column
        key(ids) {
            val pager = rememberPagerState(ids.indexOf(id).coerceAtLeast(0)) { ids.size }
            val scope = rememberCoroutineScope()
            Strip(ids, pager.currentPage) { scope.launch { pager.animateScrollToPage(it) } }
            HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f).testTag("service-pager"), key = { ids[it] }) { ServicePage(ids[it], front = pager.settledPage == it) }
        }
    }
}

/** Every service's mark; the one shown is lit and kept in the middle. */
@Composable
private fun Strip(ids: List<String>, at: Int, onPick: (Int) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val list = rememberLazyListState(at)
    val middle = with(LocalDensity.current) { ((maxWidth - ITEM) / 2 - EDGE).roundToPx() }
    LaunchedEffect(at, middle) { list.animateScrollToItem(at, -middle) }
    val light = LocalTone.current.light
    LazyRow(Modifier.fillMaxWidth().testTag("service-strip"), list, PaddingValues(horizontal = EDGE), horizontalArrangement = Arrangement.Center) {
        itemsIndexed(ids, key = { _, it -> it }) { i, id ->
            val on = animateFloatAsState(if (i == at) 1f else 0f, tween(Motion.Control, easing = Motion.Ui), label = "service") // read in the layer
            Column(
                Modifier.width(ITEM).clip(LwShape.Control).clickable(role = Role.Tab) { onPick(i) }.semantics { selected = i == at }.testTag("service-tab-$id").padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProviderLogo(id, 44.dp, Modifier.graphicsLayer { alpha = 0.55f + 0.45f * on.value; scaleX = 0.88f + 0.12f * on.value; scaleY = scaleX }.border(2.dp, if (i == at) light else Color.Transparent, CircleShape).padding(4.dp))
                Txt(providerName(id), size = 11.sp, weight = if (i == at) FontWeight.SemiBold else FontWeight.Medium, color = if (i == at) Lw.Text else Lw.Text3, maxLines = 1)
            }
        }
    }
}

private val ITEM = 78.dp
private val EDGE = 10.dp

/** [front]: it is the page at rest on screen, the only one that asks its service anything. */
@Composable
private fun ServicePage(id: String, front: Boolean) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val s = SERVICES.getValue(id)
    val name = providerName(id)
    val off by c.prefs.swapProvidersOff.collectAsState()
    val on = id !in off
    val trustless = s.trust == Trust.ATOMIC
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding().testTag("service-$id"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProviderLogo(id, 84.dp)
            Txt(name, style = LwType.Title)
            MutedText(stringResource(s.about), align = TextAlign.Center)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (trustless) Pill(stringResource(R.string.service_trustless), Lw.Success, Modifier.testTag("service-trustless-$id"), L.drawable.lucide_ic_shield_check)
                else Pill(stringResource(R.string.service_trusted), Lw.Warning, Modifier.testTag("service-trusted-$id"), L.drawable.lucide_ic_shield_alert)
                if (s.minutes.last <= 2) Pill(stringResource(R.string.service_instant), LocalTone.current.light, icon = L.drawable.lucide_ic_zap)
                if (s.feeless) Pill(stringResource(R.string.service_free), Lw.Text2, icon = L.drawable.lucide_ic_send)
                else {
                    if (s.gets.any { it.kind != Rail.Kind.GAS }) Pill(stringResource(R.string.convert_title), Lw.Text2, icon = L.drawable.lucide_ic_repeat)
                    if (s.gets.any { it.kind == Rail.Kind.GAS }) Pill(stringResource(R.string.gas_buy), Lw.Text2, icon = L.drawable.lucide_ic_fuel)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Fact(L.drawable.lucide_ic_timer, stringResource(R.string.service_speed), if (s.minutes.last <= 2) stringResource(R.string.service_upTo, s.minutes.last) else stringResource(R.string.service_minutes, s.minutes.first, s.minutes.last), Modifier.weight(1f))
            Fact(L.drawable.lucide_ic_tag, stringResource(R.string.service_price), stringResource(if (s.feeless) R.string.usdt_free else if (s.fixed) R.string.service_price_locked else R.string.service_price_market), Modifier.weight(1f))
            Fact(L.drawable.lucide_ic_undo_2, stringResource(R.string.service_fails), stringResource(if (trustless) R.string.service_fails_stays else if (s.refunds) R.string.service_fails_refund else R.string.service_fails_support), Modifier.weight(1f))
        }
        SettingsGroup { SettingsSwitchRow(stringResource(R.string.service_use, name), on, { c.prefs.setSwapProvider(id, it) }, Modifier.testTag("service-switch-$id"), icon = L.drawable.lucide_ic_power) }
        if (s.feeless) Free(id, s, on, front) else Limits(id, s, on, front)
        Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LwIcon(if (trustless) L.drawable.lucide_ic_shield_check else L.drawable.lucide_ic_shield_alert, size = 18.dp, tint = if (trustless) Lw.Success else Lw.Warning)
                Spacer(Modifier.width(8.dp))
                Txt(stringResource(if (s.feeless) R.string.service_free else trustLabel(s.trust)), size = 15.sp, weight = FontWeight.SemiBold)
            }
            MutedText(stringResource(if (s.feeless) R.string.service_free_body else trustBody(s.trust), name))
        }
        SettingsGroup {
            SettingsRow(
                stringResource(R.string.service_site), { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.site))) } }, Modifier.testTag("service-site-$id"),
                icon = L.drawable.lucide_ic_globe, value = s.site.substringAfter("//").removePrefix("www."), trailing = { LwIcon(L.drawable.lucide_ic_external_link, Modifier.padding(start = 8.dp), size = 16.dp, tint = Lw.Text3) },
            )
        }
    }
}

@Composable
private fun Fact(@DrawableRes icon: Int, label: String, value: String, modifier: Modifier) = Column(modifier.card().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    LwIcon(icon, size = 16.dp, tint = LocalTone.current.light)
    Txt(value, size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1)
    Txt(label, size = 12.sp, color = Lw.Text3, maxLines = 1)
}

/** The networks it swaps: pick the one to send from, and see each it can land on with the least and the most it takes. */
@Composable
private fun Limits(id: String, s: Service, on: Boolean, front: Boolean) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val tone = LocalTone.current
    var picked by rememberSaveable { mutableStateOf(s.pays.first().key) }
    val from = s.pays.first { it.key == picked }
    val gets = s.gets - from
    val found = remember(from) { mutableStateMapOf<Rail, Result<LongRange?>>() }
    LaunchedEffect(from, on, front) {
        if (!on || !front) return@LaunchedEffect
        nav.awaitSettled()
        gets.forEach { to -> launch { found[to] = runCatching { c.convert.limits(id, from, to) }.onFailure { if (it is CancellationException) throw it } } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MonoLabel(stringResource(R.string.service_send), Modifier.padding(start = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            s.pays.forEach { r ->
                val mine = r == from
                Row(
                    Modifier.glass(LwShape.Pill, if (mine) GlassLevel.Strong else GlassLevel.Thin, tint = if (mine) tone.base.copy(alpha = 0.28f) else Color.Transparent)
                        .clickable(role = Role.RadioButton) { picked = r.key }.semantics { selected = mine }.heightIn(min = 44.dp).padding(start = 8.dp, end = 14.dp).testTag("service-from-$id-${r.key}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RailMark(r, 26)
                    Spacer(Modifier.width(8.dp))
                    Txt(railLabel(r), size = 14.sp, weight = FontWeight.Medium, color = if (mine) Lw.Text else Lw.Text2, maxLines = 1)
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(stringResource(R.string.service_limits)) {
            gets.forEachIndexed { i, to ->
                if (i > 0) GroupDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 8.dp).testTag("service-to-$id-${to.key}"), verticalAlignment = Alignment.CenterVertically) {
                    RailMark(to, 32)
                    Spacer(Modifier.width(14.dp))
                    Txt(railLabel(to), Modifier.weight(1f), size = 15.sp, weight = FontWeight.Medium, maxLines = 1)
                    val r = found[to]
                    val range = r?.getOrNull()
                    if (range == null) Txt(if (!on) "—" else stringResource(if (r == null) R.string.service_checking else if (r.isFailure) R.string.service_offline else R.string.service_unavailable), size = 13.sp, color = Lw.Text3)
                    else Column(horizontalAlignment = Alignment.End) {
                        Txt(if (range.first <= 1) stringResource(R.string.service_noMin) else stringResource(R.string.service_min, from.text(range.first)), size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
                        Txt(if (range.last == Long.MAX_VALUE) stringResource(R.string.service_noMax) else stringResource(R.string.service_max, from.text(range.last)), size = 12.sp, color = Lw.Text3, maxLines = 1)
                    }
                }
            }
        }
        MutedText(stringResource(if (on) R.string.service_limits_live else R.string.service_limits_off, providerName(id)), Modifier.padding(horizontal = 6.dp), size = 12.sp)
    }
}

/** A free sender's one network, and whether it is answering. */
@Composable
private fun Free(id: String, s: Service, on: Boolean, front: Boolean) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    var works by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(on, front) {
        if (!on || !front) return@LaunchedEffect
        nav.awaitSettled()
        works = c.usdtSends.services.firstOrNull { it.id == id }?.takes(POLYGON.anyAddress, System.currentTimeMillis() / 1000)
    }
    SettingsGroup(stringResource(R.string.service_works)) {
        SettingsRow(railLabel(POLYGON), null, Modifier.testTag("service-works-$id"), subtitle = stringResource(if (s.credits) R.string.service_free_credits else R.string.service_free_noLimit), leading = { RailMark(POLYGON, 32) }) {
            if (on) when (works) {
                null -> Txt(stringResource(R.string.service_checking), size = 13.sp, color = Lw.Text3)
                true -> Pill(stringResource(R.string.service_working), Lw.Success, icon = L.drawable.lucide_ic_check)
                false -> Pill(stringResource(R.string.service_down), Lw.Warning, icon = L.drawable.lucide_ic_triangle_alert)
            }
        }
    }
}
