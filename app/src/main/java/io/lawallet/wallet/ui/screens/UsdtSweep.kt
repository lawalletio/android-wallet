package io.lawallet.wallet.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.Sweep
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.token.Quote
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.core.token.nativeToSats
import io.lawallet.wallet.core.token.parseTokenTarget
import io.lawallet.wallet.core.token.toSats
import io.lawallet.wallet.ui.LeaveWhenGone
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.GroupDivider
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwField
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.StatusMark
import io.lawallet.wallet.ui.components.SwipeButton
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.clipboardText
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.card
import kotlinx.coroutines.CancellationException
import java.math.BigInteger
import com.composables.icons.lucide.R as L

/**
 * Emptying a USDT wallet into another of the user's or any address on its network: all the USDT, then what is left of
 * the coin that paid for sending it. One screen: where, what goes, swipe; then its steps until both are there.
 */
@Composable
fun UsdtSweepScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val sweeps by c.tokenWallets.sweeps.collectAsState()
    val rates by c.rates.rates.collectAsState()
    val prices by c.tokenWallets.nativeUsd.collectAsState()
    val w = wallets.find { it.id == id }
    if (w == null) { LeaveWhenGone(); return }
    val n = w.network
    val s = states[id]
    val send = rememberAppSend<Unit> {}
    LaunchedEffect(id) {
        try { c.tokenWallets.refreshPrices() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        c.tokenWallets.refresh(id)
    }
    /** What the lock weighs, in sats: everything, and always asked for without a rate. */
    fun go(to: String) {
        val usdt = Usdt.toSats(s?.usdt ?: 0, rates)
        val gas = n.nativeToSats(s?.native ?: BigInteger.ZERO, prices[n], rates)?.toLong()
        send.start(if (usdt == null || gas == null) Long.MAX_VALUE else usdt + gas) { c.tokenWallets.sweep(id, to) }
    }
    sweeps[id]?.let { SweepProgress(w, it, send.busy) { go(it.to) }; return }

    var to by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val target = remember(to) { parseTokenTarget(to)?.takeIf { it.network == n }?.address }
    // Whole: the keyboard goes, or what is sent, its fee and the warning would be under it.
    val focus = LocalFocusManager.current
    LaunchedEffect(target) { if (target != null) focus.clearFocus() }
    val self = target != null && target.equals(w.address, ignoreCase = true)
    val mine = wallets.filter { it.network == n && it.id != id }
    val empty = s != null && s.usdt == 0L && s.native.signum() == 0
    /** The two sends as they are priced now: the USDT's (null without any) and the fee coin's. */
    val priced by produceState<Result<Pair<Quote?, Quote>>?>(null, target, self, s?.usdt, s?.native) {
        value = null
        val t = target?.takeIf { !self && !empty } ?: return@produceState
        value = runCatching { s?.usdt?.takeIf { it > 0 }?.let { c.tokenWallets.quote(id, t, it) } to c.tokenWallets.quoteNative(id, t, null) }
            .onFailure { if (it is CancellationException) throw it }
    }
    val quotes = priced?.getOrNull()
    val dry = quotes?.first?.enough == false
    val left = quotes?.let { (usdt, gas) -> (gas.native - gas.fee - (usdt?.fee ?: BigInteger.ZERO)).max(BigInteger.ZERO) }
    val ready = quotes != null && !dry && (quotes.first != null || left!!.signum() > 0)

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(stringResource(R.string.sweep_start), if (!send.busy) ({ nav.popBackStack() }) else null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            WalletChip(w, false) {}
            if (mine.isNotEmpty()) SettingsGroup(stringResource(R.string.usdt_sweep_mine)) {
                mine.forEachIndexed { i, o ->
                    if (i > 0) GroupDivider(inset = 14.dp)
                    SettingsRow(
                        o.name, { to = o.address; error = null }, Modifier.testTag("usdt-sweep-own-$i"), subtitle = short(o.address), leading = { UsdtMark(o.network, 32) },
                        trailing = { RadioButton(target.equals(o.address, ignoreCase = true), null, colors = RadioButtonDefaults.colors(selectedColor = LocalTone.current.base, unselectedColor = Lw.Text2)) },
                    )
                }
            }
            if (scanning) QrCamera({ error = it; scanning = false }) { raw -> if (scanning) { scanning = false; to = raw.trim() } }
            LwField(
                to, { to = it.trim(); error = null }, Modifier.fillMaxWidth().testTag("usdt-sweep-to"),
                placeholder = { Txt(stringResource(R.string.usdt_sweep_to, n.label), color = Lw.Text3) },
                minLines = 2, maxLines = 4,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                textStyle = LwType.Mono.copy(fontSize = 15.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LwButton(stringResource(R.string.onchain_import_paste), { context.clipboardText()?.let { to = it.trim() } }, Modifier.weight(1f), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_clipboard_paste)
                LwButton(stringResource(if (scanning) R.string.common_cancel else R.string.shared_nav_scan), { scanning = !scanning }, Modifier.weight(1f), BtnVariant.Glass, size = BtnSize.Md, icon = if (scanning) L.drawable.lucide_ic_x else L.drawable.lucide_ic_scan_qr_code)
            }
            if (quotes != null) Column(Modifier.fillMaxWidth().card().padding(16.dp).testTag("usdt-sweep-summary"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt(stringResource(R.string.convert_youSend), size = 15.sp, weight = FontWeight.SemiBold)
                quotes.first?.let { KeyValueRow("USDT", Usdt.format(it.amount)) }
                KeyValueRow(n.native, "≈ " + n.formatNative(left!!))
                KeyValueRow(stringResource(R.string.send_networkFee), "≈ " + nativeText(w, (quotes.first?.fee ?: BigInteger.ZERO) + quotes.second.fee))
            }
            when {
                empty -> ErrorText(stringResource(R.string.usdt_sweep_nothing))
                self -> ErrorText(stringResource(R.string.usdt_send_self))
                to.length > 20 && target == null -> ErrorText(stringResource(R.string.usdt_send_invalid, n.label))
                dry -> {
                    ErrorText(stringResource(R.string.usdt_sweep_needsGas, n.native), Modifier.testTag("usdt-sweep-dry"))
                    BuyGasButton(w, Modifier.fillMaxWidth())
                }
                target != null && mine.none { it.address.equals(target, ignoreCase = true) } -> Note(L.drawable.lucide_ic_triangle_alert, stringResource(R.string.usdt_sweep_exchange, n.native, n.label), Lw.Warning)
            }
            ErrorText(error ?: usdtError(priced?.exceptionOrNull(), n))
        }
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            SwipeButton(stringResource(R.string.usdt_sweep_slide), { target?.let(::go) }, loading = send.busy, done = false, enabled = ready, modifier = Modifier.testTag("usdt-sweep-swipe"))
        }
    }
}

/** A sweep's steps as they happen, how it ended, and another go at one that stopped. */
@Composable
private fun SweepProgress(w: TokenWallet, sweep: Sweep, busy: Boolean, again: () -> Unit) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val n = w.network
    val wallets by c.tokens.wallets.collectAsState()
    val finished = sweep.step == Sweep.Step.DONE
    fun leave() { c.tokenWallets.endSweep(w.id); nav.popBackStack() }
    BackHandler(onBack = ::leave)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.sweep_start), ::leave)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (finished || sweep.error != null) {
                StatusMark(if (finished) "done" else "failed", 64.dp)
                Txt(stringResource(if (finished) R.string.sweep_done else R.string.sweep_stopped), Modifier.testTag("usdt-sweep-end"), style = LwType.Title, align = TextAlign.Center)
            }
            val gas = stringResource(R.string.usdt_sweep_step_gas, n.native) to when {
                sweep.native.signum() > 0 -> nativeText(w, sweep.native)
                finished -> stringResource(R.string.usdt_sweep_dust)
                else -> null
            }
            // Without USDT there is only the one step.
            val steps = if (sweep.usdt == 0L) listOf(gas) else listOf(
                stringResource(R.string.usdt_sweep_step_usdt, Usdt.format(sweep.usdt)) to null,
                stringResource(R.string.usdt_sweep_step_confirm, n.label) to stringResource(R.string.usdt_sweep_step_confirm_live, n.native).takeIf { sweep.step == Sweep.Step.CONFIRMING },
                gas,
            )
            StepTimeline(steps, if (finished) steps.size else (steps.size - (Sweep.Step.GAS.ordinal - sweep.step.ordinal) - 1).coerceAtLeast(0), stopped = sweep.error != null, failed = sweep.error != null)
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MutedText(stringResource(R.string.send_to), size = 13.sp)
                wallets.firstOrNull { it.network == n && it.address.equals(sweep.to, ignoreCase = true) }?.let { Txt(it.name, size = 15.sp, weight = FontWeight.SemiBold) }
                Txt(grouped(sweep.to), size = 14.sp, mono = true, lineHeight = 20.sp)
            }
            if (sweep.running) Note(L.drawable.lucide_ic_info, stringResource(R.string.usdt_sweep_stay), Lw.Text2)
            sweep.error?.let { e ->
                val dry = (e as? TokenException)?.reason == TokenException.Reason.NO_FEE
                ErrorText(if (dry) stringResource(R.string.usdt_sweep_needsGas, n.native) else usdtError(e, n))
                MutedText(stringResource(R.string.usdt_sweep_stopped), size = 13.sp, align = TextAlign.Center)
                if (dry) BuyGasButton(w, Modifier.fillMaxWidth())
            }
        }
        if (!sweep.running) Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            if (finished) LwButton(stringResource(R.string.common_done), ::leave, Modifier.fillMaxWidth().testTag("usdt-sweep-done"), BtnVariant.Primary, size = BtnSize.Lg)
            else LwButton(stringResource(R.string.claim_tryAgain), again, Modifier.fillMaxWidth().testTag("usdt-sweep-again"), BtnVariant.Primary, loading = busy, size = BtnSize.Lg)
        }
    }
}
