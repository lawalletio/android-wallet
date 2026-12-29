@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.ui.components.ProviderLine
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.card
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import io.lawallet.wallet.ui.components.GlassIconButton
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.core.token.GasLevel
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.token.nativeToSats
import io.lawallet.wallet.core.token.nativeDouble
import io.lawallet.wallet.core.token.feesPaid
import io.lawallet.wallet.core.token.formatGasPrice
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.lawallet.wallet.BuildConfig
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.TokenState
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.addressOf
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.ui.LeaveWhenGone
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.Callout
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.GroupDivider
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.LoadingBox
import io.lawallet.wallet.ui.components.LwAlertDialog
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwField
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.ModalAction
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.Pill
import io.lawallet.wallet.ui.components.QrDisplay
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsHeader
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.TextPrompt
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.copyToClipboard
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import com.composables.icons.lucide.R as L

/*
 * USDT wallets: one network each (Tron, Polygon), kept on this device like onchain wallets. The wallet holds USDT;
 * the network's own coin (TRX, POL) only pays fees, so every place a wallet shows also says how many transfers its
 * fee balance still pays for, with a way to top it up.
 */

internal val TokenNetwork.tone: Color get() = when (this) { TokenNetwork.TRON -> Color(0xFFEB0029); TokenNetwork.POLYGON -> Color(0xFF8247E5) }
internal val TokenNetwork.mark: Int get() = when (this) { TokenNetwork.TRON -> R.drawable.ic_tron; TokenNetwork.POLYGON -> R.drawable.ic_polygon }

@Composable
internal fun networkBody(n: TokenNetwork) = stringResource(when (n) { TokenNetwork.TRON -> R.string.usdt_network_tron; TokenNetwork.POLYGON -> R.string.usdt_network_polygon })

/** The USDT coin with its network's badge in the corner; dimmed by [sel] like the other decks' marks. */
@Composable
internal fun UsdtMark(n: TokenNetwork, size: Int, sel: Float = 1f) = Box(Modifier.size(size.dp)) {
    Image(painterResource(R.drawable.ic_usdt), null, Modifier.size(size.dp).alpha(0.55f + 0.45f * sel))
    Image(
        painterResource(n.mark), null,
        Modifier.size((size * 0.42f).dp).align(Alignment.BottomEnd).border(1.5.dp, Lw.Night, CircleShape).clip(CircleShape),
    )
}

/** Green with room to spare, amber when few are left, red when the next transfer can't go. */
internal fun fuelColor(left: Int?): Color = when {
    left == null -> Lw.Text2
    left == 0 -> Lw.Danger
    left < 5 -> Lw.Warning
    else -> Lw.Success
}

/** "≈ 3 transfers left", "Top up TRX to send", or null before the fee model is known. */
@Composable
internal fun transfersText(n: TokenNetwork, left: Int?): String? = when {
    left == null -> null
    left == 0 -> stringResource(R.string.usdt_transfers_none, n.native)
    left >= FeeModel.MANY -> stringResource(R.string.usdt_transfers_many)
    else -> pluralStringResource(R.plurals.usdt_transfers_left, left, left)
}

/** One line for cards: the fee balance and what it pays for ("⛽ 23.5 TRX · ≈ 3 transfers left"). */
@Composable
internal fun FuelLine(w: TokenWallet, s: TokenState?, modifier: Modifier = Modifier) {
    val left = s?.transfersLeft
    Row(modifier.testTag("usdt-fuel-${w.name}"), verticalAlignment = Alignment.CenterVertically) {
        LwIcon(L.drawable.lucide_ic_fuel, size = 13.dp, tint = fuelColor(left))
        Spacer(Modifier.width(5.dp))
        val native = s?.let { w.network.formatNative(it.native, 2) + " " + w.network.native } ?: "—"
        Txt(listOfNotNull(native, transfersText(w.network, left)).joinToString(" · "), size = 12.sp, weight = FontWeight.Medium, color = fuelColor(left), maxLines = 1)
    }
}

/**
 * The wallet screen's fee tank: what the fee balance is for, how much is in it, a gauge of transfers left (full at 10),
 * and Top up. Tron staking that covers transfers is said too.
 */
@Composable
internal fun FeeTankCard(w: TokenWallet, s: TokenState?, onWithdraw: (() -> Unit)? = null, onTopUp: () -> Unit) {
    val n = w.network
    val left = s?.transfersLeft
    val tint = fuelColor(left)
    Column(
        Modifier.fillMaxWidth().card().padding(16.dp).testTag("usdt-fee-tank"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconDisc(L.drawable.lucide_ic_fuel, tint = tint)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(stringResource(R.string.usdt_fees_title), size = 13.sp, weight = FontWeight.Medium, color = Lw.Text3)
                Txt(s?.let { n.formatNative(it.native) + " " + n.native } ?: "—", Modifier.testTag("usdt-fee-balance"), size = 20.sp, weight = FontWeight.SemiBold)
            }
            Image(painterResource(n.mark), null, Modifier.size(28.dp))
        }
        // Ten segments: one per transfer, so "3 left" reads at a glance.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(GAUGE) { i ->
                Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(if (left != null && i < left) tint else Color.White.copy(alpha = 0.08f)))
            }
        }
        transfersText(n, left)?.let { Txt(it, Modifier.testTag("usdt-transfers-left"), size = 14.sp, weight = FontWeight.SemiBold, color = tint) }
        s?.fees?.free?.takeIf { it > 0 }?.let { MutedText(stringResource(R.string.usdt_transfers_free, it), size = 12.sp) }
        MutedText(stringResource(R.string.usdt_fees_body, n.native, n.label), size = 12.sp)
        BuyGasButton(w, Modifier.fillMaxWidth(), BtnSize.Md)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onWithdraw != null && (s?.native?.signum() ?: 0) > 0) LwButton(stringResource(R.string.withdraw_cta), onWithdraw, Modifier.weight(1f).testTag("usdt-withdraw"),
                BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_arrow_up_right)
            LwButton(stringResource(if (convertAvailable()) R.string.gas_receiveCoin else R.string.usdt_topUp, n.native), onTopUp, Modifier.weight(1f).testTag("usdt-topup"),
                if (left == 0 && !convertAvailable()) BtnVariant.Primary else BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_plus)
        }
    }
}

private const val GAUGE = 10

/** A battery with [level]'s bars lit in [tint]: the fee meter. Drawn to whatever size [modifier] gives it (about 2:1). */
@Composable
internal fun GasBattery(level: GasLevel, tint: Color, modifier: Modifier = Modifier) = Canvas(modifier) {
    val stroke = size.height * 0.12f
    val nub = size.width * 0.08f
    val body = Size(size.width - nub - stroke / 2, size.height - stroke)
    val r = CornerRadius(size.height * 0.22f)
    drawRoundRect(tint, Offset(stroke / 2, stroke / 2), body, r, style = Stroke(stroke))
    drawRoundRect(tint, Offset(size.width - nub, size.height * 0.32f), Size(nub, size.height * 0.36f), CornerRadius(nub / 2))
    val pad = stroke * 2
    val gap = stroke * 0.8f
    val w = (body.width - pad * 2 - gap * 2) / 3
    repeat(3) { i ->
        drawRoundRect(
            if (i < level.bars) tint else Color.White.copy(alpha = 0.08f),
            Offset(stroke / 2 + pad + i * (w + gap), stroke / 2 + pad), Size(w, body.height - pad * 2), CornerRadius(r.x / 2),
        )
    }
}

/** USDT's network status: a battery for the fee coin and its ticker. Hidden until the fee model is known. */
@Composable
internal fun GasBadge(w: TokenWallet, s: TokenState?, onClick: () -> Unit, enabled: Boolean = true) {
    val left = s?.transfersLeft ?: return
    val tint = fuelColor(left)
    StatusBadge(w.network.native, tint, transfersText(w.network, left).orEmpty(), "usdt-gas-badge", enabled, onClick) {
        GasBattery(GasLevel.of(left), tint, Modifier.size(28.dp, 14.dp))
    }
}

/** What the meter stands for: the fee coin's balance, a transfer's cost, the going rate, what fees took so far, Top up. */
@Composable
internal fun GasSheet(w: TokenWallet, s: TokenState?, code: String, rates: Rates?, onTopUp: () -> Unit, onDismiss: () -> Unit) {
    val n = w.network
    val c = LocalContainer.current
    val prices by c.tokenWallets.nativeUsd.collectAsState()
    LaunchedEffect(Unit) { try { c.tokenWallets.refreshPrices() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {} }
    // A transfer's cost in the page's currency: the fee coin's USD price (then BTC's rates for anything but USD).
    val perTransfer = s?.fees?.perTransfer?.let { units ->
        if (code == "USD") prices[n]?.let { Currencies.formatFineValue(n.nativeDouble(units) * it, "USD") }
        else n.nativeToSats(units, prices[n], rates)?.let { Currencies.formatFine(it, code, rates) }
    }?.let { it + " " + Currencies.unitLabel(code) }
    val left = s?.transfersLeft
    val tint = fuelColor(left)
    LwBottomSheet(onDismiss, "usdt-gas-sheet") {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DialogTitle(stringResource(R.string.usdt_gas_title))
            GasBattery(GasLevel.of(left ?: 0), tint, Modifier.size(64.dp, 32.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(s?.let { n.formatNative(it.native) + " " + n.native } ?: "—", Modifier.testTag("usdt-gas-balance"), size = 26.sp, weight = FontWeight.SemiBold, letterSpacing = (-0.03).em)
                transfersText(n, left)?.let { Txt(it, size = 14.sp, weight = FontWeight.Medium, color = tint) }
                perTransfer?.let { Txt(stringResource(R.string.usdt_gas_perTransferLong, it), Modifier.testTag("usdt-gas-cost"), size = 13.sp, color = Lw.Text3) }
            }
            Column(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val fees = s?.fees
                KeyValueRow(stringResource(R.string.usdt_gas_perTransfer), fees?.let { listOfNotNull("≈ " + n.formatNative(it.perTransfer, 2) + " " + n.native, perTransfer).joinToString(" · ") } ?: "—")
                KeyValueRow(stringResource(R.string.usdt_gas_price), fees?.price?.takeIf { it.signum() > 0 }?.let { n.formatGasPrice(it) } ?: "—")
                val (paid, count) = feesPaid(s?.txs.orEmpty())
                KeyValueRow(
                    stringResource(R.string.usdt_gas_paid),
                    if (count == 0) stringResource(R.string.usdt_gas_paidNone)
                    else pluralStringResource(R.plurals.usdt_gas_paidCount, count, n.formatNative(paid) + " " + n.native, count),
                )
                fees?.free?.takeIf { it > 0 }?.let { MutedText(stringResource(R.string.usdt_transfers_free, it), size = 12.sp) }
            }
            MutedText(stringResource(R.string.usdt_fees_body, n.native, n.label), align = TextAlign.Center, size = 12.sp)
            BuyGasButton(w, Modifier.fillMaxWidth(), before = onDismiss)
            LwButton(stringResource(if (convertAvailable()) R.string.gas_receiveCoin else R.string.usdt_topUp, n.native), onTopUp, Modifier.fillMaxWidth().testTag("usdt-gas-topup"),
                if (left == 0 && !convertAvailable()) BtnVariant.Primary else BtnVariant.Glass, size = BtnSize.Lg, icon = L.drawable.lucide_ic_plus)
        }
    }
}

/** A failure in the user's words. */
@Composable
internal fun usdtError(e: Throwable?, n: TokenNetwork): String? = when {
    e == null -> null
    e is TokenException -> when (e.reason) {
        TokenException.Reason.NO_USDT -> stringResource(R.string.usdt_err_noUsdt)
        TokenException.Reason.NO_FEE -> stringResource(R.string.usdt_transfers_none, n.native)
        TokenException.Reason.BAD_ADDRESS -> stringResource(R.string.usdt_send_invalid, n.label)
        TokenException.Reason.SELF -> stringResource(R.string.usdt_send_self)
        TokenException.Reason.NOT_SENT -> stringResource(R.string.usdt_err_notSent)
        TokenException.Reason.REJECTED -> stringResource(R.string.usdt_err_rejected, e.message ?: "")
        TokenException.Reason.RPC -> stringResource(R.string.usdt_err_offline, n.label)
    }
    else -> stringResource(R.string.usdt_err_offline, n.label)
}

/** Back to Home with the USDT deck open, showing what just changed. */
internal fun NavHostController.backToUsdt(c: AppContainer) {
    c.flow.revealUsdt = true
    if (!popBackStack(R0.HOME, inclusive = false)) goHome()
}

// ---- adding -----------------------------------------------------------------------------------------------------

@Composable
fun AddUsdtWalletScreen() {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.usdt_add_title), { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OptionCard(L.drawable.lucide_ic_sparkles, stringResource(R.string.usdt_add_create_title), stringResource(R.string.usdt_add_create_body), "usdt-add-create") { nav.navigate(R0.USDT_CREATE) }
            OptionCard(L.drawable.lucide_ic_import, stringResource(R.string.usdt_add_import_title), stringResource(R.string.usdt_add_import_body), "usdt-add-import") { nav.navigate(R0.USDT_IMPORT) }
            Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp)) {
                LwIcon(L.drawable.lucide_ic_shield_check, Modifier.padding(top = 2.dp), size = 16.dp, tint = Lw.Text2)
                Spacer(Modifier.width(10.dp))
                MutedText(stringResource(R.string.usdt_add_note), size = 12.sp)
            }
        }
    }
}

/** Tron or Polygon, each with what its fees are paid in. */
@Composable
internal fun UsdtNetworkPicker(selected: TokenNetwork, onSelect: (TokenNetwork) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    FieldCaption(stringResource(R.string.usdt_network))
    SettingsGroup {
        TokenNetwork.entries.forEachIndexed { i, n ->
            if (i > 0) GroupDivider(inset = 14.dp)
            SettingsRow(
                n.label, { onSelect(n) }, Modifier.testTag("usdt-network-${n.name}"), subtitle = networkBody(n),
                leading = { Image(painterResource(n.mark), null, Modifier.size(32.dp)) },
                trailing = { RadioButton(n == selected, { onSelect(n) }, colors = RadioButtonDefaults.colors(selectedColor = LocalTone.current.base, unselectedColor = Lw.Text2)) },
            )
        }
    }
}

@Composable
fun CreateUsdtWalletScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(TokenNetwork.TRON) }
    var busy by remember { mutableStateOf(false) }
    val defaultName = stringResource(R.string.usdt_name_default, network.label)
    Column(Modifier.fillMaxSize().imePadding()) {
        SettingsHeader(stringResource(R.string.usdt_new_title), { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            NameField(name, { name = it }, defaultName)
            UsdtNetworkPicker(network) { network = it }
        }
        LwButton(
            stringResource(R.string.usdt_create_cta), {
                busy = true
                scope.launch {
                    val w = withContext(Dispatchers.IO) {
                        val phrase = c.bip39.generate(12)
                        val key = TokenKeys.derive(phrase, null, network)
                        val address = network.addressOf(key).also { key.fill(0) }
                        c.tokens.add(TokenWallet(name = name.trim().ifBlank { defaultName }, network = network, address = address, words = 12, backedUp = false), phrase.joinToString(" "))
                    }
                    // Straight to the phrase: Back from it lands on Home.
                    nav.navigate(R0.usdtBackup(w.id)) { popUpTo(R0.HOME) }
                }
            },
            Modifier.fillMaxWidth().padding(16.dp).testTag("usdt-create"), BtnVariant.Primary, enabled = !busy, loading = busy, icon = L.drawable.lucide_ic_sparkles, size = BtnSize.Lg,
        )
    }
}

/** What the import field holds: a phrase (checked), a private key, or neither yet. */
private sealed interface UsdtInput {
    data class Phrase(val words: List<String>) : UsdtInput
    data class Key(val hex: String) : UsdtInput
}

@Composable
fun ImportUsdtWalletScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(TokenNetwork.TRON) }
    var text by remember { mutableStateOf("") }
    var usePass by rememberSaveable { mutableStateOf(false) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val wallets by c.tokens.wallets.collectAsState()
    val input: UsdtInput? = remember(text) {
        val words = text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            words.size == 1 && TokenKeys.parsePrivate(words[0]) != null -> UsdtInput.Key(words[0].removePrefix("0x"))
            words.size > 1 && c.bip39.problem(words) == null -> UsdtInput.Phrase(words)
            else -> null
        }
    }
    val passphrase = pass.takeIf { usePass && input is UsdtInput.Phrase }
    // The address it opens, so the user can check it's the wallet they mean before importing.
    val address by produceState<String?>(null, input, network, passphrase) {
        value = null
        val i = input ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val key = when (i) { is UsdtInput.Phrase -> TokenKeys.derive(i.words, passphrase, network); is UsdtInput.Key -> TokenKeys.parsePrivate(i.hex)!! }
            network.addressOf(key).also { key.fill(0) }
        }
    }
    val exists = address != null && wallets.any { it.network == network && it.address == address }
    val defaultName = stringResource(R.string.usdt_name_default, network.label)
    Column(Modifier.fillMaxSize().imePadding()) {
        SettingsHeader(stringResource(R.string.usdt_import_title), { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption(stringResource(R.string.usdt_import_field))
                LwField(
                    text, { text = it }, Modifier.fillMaxWidth().testTag("usdt-import-field"), minLines = 3, maxLines = 6,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    textStyle = LwType.Mono.copy(fontSize = 16.sp, lineHeight = 24.sp),
                    label = stringResource(R.string.usdt_import_field),
                )
                when {
                    input is UsdtInput.Phrase -> MutedText(stringResource(R.string.usdt_import_phrase, input.words.size), size = 12.sp)
                    input is UsdtInput.Key -> MutedText(stringResource(R.string.usdt_import_key), size = 12.sp)
                    text.trim().split(Regex("\\s+")).size >= 12 || text.trim().length >= 64 -> ErrorText(stringResource(R.string.usdt_import_invalid))
                }
            }
            UsdtNetworkPicker(network) { network = it }
            address?.let { a ->
                Row(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin, tint = (if (exists) Lw.Warning else Lw.Success).copy(alpha = 0.10f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    LwIcon(if (exists) L.drawable.lucide_ic_circle_alert else L.drawable.lucide_ic_circle_check, size = 18.dp, tint = if (exists) Lw.Warning else Lw.Success)
                    Spacer(Modifier.width(10.dp))
                    Txt(if (exists) stringResource(R.string.usdt_import_exists) else stringResource(R.string.usdt_import_address, short(a)), Modifier.testTag("usdt-import-address"), size = 14.sp, mono = !exists, maxLines = 2)
                }
            }
            NameField(name, { name = it }, defaultName)
            if (input is UsdtInput.Phrase) PassphraseSection(usePass, { usePass = it }, pass, { pass = it })
        }
        LwButton(
            stringResource(R.string.usdt_import_cta), {
                val i = input ?: return@LwButton
                val a = address ?: return@LwButton
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val secret = when (i) { is UsdtInput.Phrase -> i.words.joinToString(" ") + if (passphrase != null) "\n$passphrase" else ""; is UsdtInput.Key -> TokenStore.KEY + i.hex.lowercase() }
                        c.tokens.add(TokenWallet(
                            name = name.trim().ifBlank { defaultName }, network = network, address = a,
                            words = (i as? UsdtInput.Phrase)?.words?.size ?: 0, passphrase = passphrase != null, imported = true,
                        ), secret)
                    }
                    nav.backToUsdt(c)
                }
            },
            Modifier.fillMaxWidth().padding(16.dp).testTag("usdt-import"), BtnVariant.Primary,
            enabled = address != null && !exists && !busy && (!usePass || pass.isNotEmpty() || input !is UsdtInput.Phrase), loading = busy, icon = L.drawable.lucide_ic_import, size = BtnSize.Lg,
        )
    }
}

/** The phrase (blurred until tapped); a wallet that isn't backed up yet then asks for three of its words back. */
@Composable
fun UsdtBackupScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val wallets by c.tokens.wallets.collectAsState()
    val w = wallets.find { it.id == id }
    var secret by remember { mutableStateOf<Pair<List<String>, String?>?>(null) }
    LaunchedEffect(id) { secret = withContext(Dispatchers.IO) { c.tokens.secret(id) } }
    SecureWindow()
    val fresh = remember { w?.backedUp == false }
    var verifying by rememberSaveable { mutableStateOf(false) }
    BackHandler(verifying) { verifying = false }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(
            stringResource(if (verifying) R.string.onchain_verify_title else R.string.onchain_backup_title),
            { if (verifying) verifying = false else nav.popBackStack() },
        )
        val s = secret
        if (w == null || s == null) { LoadingBox(Modifier.fillMaxSize()); return@Column }
        AnimatedContent(
            verifying,
            transitionSpec = {
                val dir = if (targetState) 1 else -1
                (slideInHorizontally(tween(Motion.Base, easing = Motion.Out)) { dir * it / 4 } + fadeIn(tween(Motion.Fast, 80))).togetherWith(slideOutHorizontally(tween(Motion.Fast, easing = Motion.In)) { -dir * it / 4 } + fadeOut(tween(Motion.Control)))
            },
            label = "usdtBackupStep",
        ) { v ->
            if (!v) PhraseStep(s.first, s.second != null, fresh, onWritten = { verifying = true }, onLater = { nav.backToUsdt(c) }, onDone = { nav.popBackStack() },
                body = stringResource(R.string.usdt_backup_body))
            else VerifyStep(s.first, c.bip39) {
                c.tokens.update(id) { it.copy(backedUp = true) }
                nav.backToUsdt(c)
            }
        }
    }
}

// ---- a wallet ---------------------------------------------------------------------------------------------------

@Composable
fun UsdtWalletScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val tone = LocalTone.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val w = wallets.find { it.id == id }
    var renaming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var topUp by remember { mutableStateOf(false) }
    var keyShown by remember { mutableStateOf<String?>(null) }
    val sensitiveGate = rememberSensitiveGate()
    val copied = stringResource(R.string.common_copied)
    if (w == null) { LeaveWhenGone(); return }
    LaunchedEffect(id) { c.tokenWallets.refresh(id) }
    val s = states[id]
    val n = w.network
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(w.name, { nav.popBackStack() }, titleAction = {
            GlassIconButton(L.drawable.lucide_ic_pencil, { renaming = true }, Modifier.testTag("usdt-rename"), size = 36.dp, contentDescription = stringResource(R.string.rw_rename))
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(
                Modifier.fillMaxWidth().card().padding(vertical = 22.dp, horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                UsdtMark(n, 52)
                Spacer(Modifier.height(12.dp))
                Txt(stringResource(R.string.remote_wallet_balance), size = 14.sp, weight = FontWeight.Medium, color = Lw.Text3)
                AmountDisplay(s?.let { Usdt.format(it.usdt) } ?: "—", "USDT", size = 36.sp, unitSize = 14.sp, figureTag = "usdt-wallet-balance")
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("${n.label} · ${n.standard}", n.tone)
                    if (w.isPrimary) Pill(stringResource(R.string.remoteWallets_list_primary), tone.light)
                    if (!w.backedUp) Pill(stringResource(R.string.onchain_notBackedUp), Lw.Warning)
                }
                Spacer(Modifier.height(16.dp))
                // Three in a row leave no room for icons: the words matter more.
                val swap = convertAvailable()
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LwButton(stringResource(R.string.home_receive), { nav.navigate(R0.usdtReceive(id)) }, Modifier.weight(1f).testTag("usdt-detail-receive"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_arrow_down_right.takeIf { !swap })
                    LwButton(stringResource(R.string.home_send), { c.flow.usdtSend = null; nav.navigate(R0.usdtSend(id)) }, Modifier.weight(1f).testTag("usdt-detail-send"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_arrow_up_right.takeIf { !swap })
                    if (swap) LwButton(stringResource(R.string.convert_title), { nav.navigate(R0.convert(Rail.usdt(n).key, id)) }, Modifier.weight(1f).testTag("usdt-detail-swap"), BtnVariant.Glass, size = BtnSize.Md)
                }
            }
            if (!w.backedUp) Callout(L.drawable.lucide_ic_shield_alert, stringResource(R.string.usdt_backup_warning), Lw.Warning, { nav.navigate(R0.usdtBackup(id)) }, Modifier.testTag("usdt-detail-backup"))
            FeeTankCard(w, s, onWithdraw = { nav.navigate(R0.usdtWithdraw(id)) }) { topUp = true }
            SettingsGroup(stringResource(R.string.onchain_details)) {
                SettingsRow(stringResource(R.string.usdt_network), null, icon = L.drawable.lucide_ic_layers, value = "${n.label} · ${n.standard}")
                GroupDivider()
                SettingsRow(stringResource(R.string.onchain_address), { context.copyToClipboard(w.address, copied) }, Modifier.testTag("usdt-address-row"), icon = L.drawable.lucide_ic_at_sign, value = short(w.address)) {
                    LwIcon(R.drawable.ic_copy, size = 18.dp, tint = Lw.Text2)
                }
                if (!w.keyOnly) {
                    GroupDivider()
                    SettingsRow(stringResource(R.string.onchain_path), null, icon = L.drawable.lucide_ic_hash, value = n.path)
                    GroupDivider()
                    SettingsRow(stringResource(R.string.onchain_backup_title), { nav.navigate(R0.usdtBackup(id)) }, icon = L.drawable.lucide_ic_key_round,
                        value = pluralStringResource(R.plurals.onchain_word_count, w.words, w.words) + if (w.passphrase) " + passphrase" else "")
                } else {
                    GroupDivider()
                    SettingsRow(stringResource(R.string.onchain_privateKey), {
                        sensitiveGate { scope.launch { keyShown = withContext(Dispatchers.IO) { c.tokens.privateKey(id) } } }
                    }, Modifier.testTag("usdt-private-key"), icon = L.drawable.lucide_ic_key_round, value = "••••••")
                }
                GroupDivider()
                SettingsRow(stringResource(R.string.usdt_details_contract), { context.copyToClipboard(n.contract, copied) }, icon = L.drawable.lucide_ic_file_code, value = short(n.contract))
                GroupDivider()
                SettingsRow(stringResource(R.string.usdt_settings_node), { nav.navigate(R0.USDT_SETTINGS) }, Modifier.testTag("usdt-detail-node"), icon = L.drawable.lucide_ic_server,
                    value = stringResource(when { s?.syncing == true -> R.string.onchain_server_syncing; s?.error != null -> R.string.usdt_settings_unreachable; else -> R.string.onchain_server_online }))
            }
            if (!w.isPrimary) SettingsGroup { SettingsRow(stringResource(R.string.remoteWallets_list_setPrimary), { c.tokens.setPrimary(id) }, icon = L.drawable.lucide_ic_check) }
            SettingsGroup {
                SettingsRow(stringResource(R.string.sweep_start), { nav.navigate(R0.usdtSweep(id)) }, Modifier.testTag("usdt-sweep"), icon = L.drawable.lucide_ic_brush_cleaning, subtitle = stringResource(R.string.usdt_sweep_row, n.native))
                GroupDivider()
                SettingsRow(stringResource(R.string.onchain_remove), { removing = true }, Modifier.testTag("usdt-remove"), labelColor = Lw.Danger, icon = L.drawable.lucide_ic_trash_2)
            }
        }
    }
    if (topUp) TopUpSheet(w, s) { topUp = false }
    keyShown?.let { key ->
        SecureWindow()
        LwBottomSheet({ keyShown = null }, "usdt-key-sheet") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DialogTitle(stringResource(R.string.onchain_privateKey))
                QrDisplay(key, null, sensitive = true)
                Txt(key, Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin).padding(12.dp), size = 12.sp, mono = true, lineHeight = 17.sp)
            }
        }
    }
    if (renaming) TextPrompt(stringResource(R.string.rw_rename), w.name, onDismiss = { renaming = false }) { v ->
        renaming = false
        c.tokens.update(id) { it.copy(name = v) }
    }
    if (removing) RemoveUsdtDialog(w, { removing = false }) { removing = false; c.tokens.remove(id); nav.popBackStack() }
}

/** Removing a wallet says what's at stake: its phrase (or key) is the only way back to its USDT. */
@Composable
internal fun RemoveUsdtDialog(w: TokenWallet, onDismiss: () -> Unit, onConfirm: () -> Unit) = LwAlertDialog(
    onDismissRequest = onDismiss,
    title = { DialogTitle(w.name) },
    text = {
        Txt(
            stringResource(when { w.keyOnly -> R.string.usdt_remove_key; !w.backedUp -> R.string.usdt_remove_notBackedUp; else -> R.string.usdt_remove_seed }),
            color = if (!w.backedUp) Lw.Warning else Lw.Text2,
        )
    },
    confirmButton = { ModalAction(stringResource(R.string.onchain_remove), onConfirm, Modifier.testTag("usdt-remove-confirm"), destructive = true) },
)

/** A transfer in a list: direction, who, when (or that it's pending / failed), ±amount. A fee top-up gets a battery-plus. */
@Composable
internal fun TokenTxRow(tx: TokenTx, n: TokenNetwork, onClick: () -> Unit) {
    val color = when { tx.state == TxState.FAILED -> Lw.Danger; tx.incoming -> Lw.Success; else -> Lw.Text }
    val c = LocalContainer.current
    val converts by c.convert.orders.collectAsState()
    val convert = remember(converts, tx.txid) { c.convert.byTx(tx.txid) }
    val into = tx.incoming || tx.topUp
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp).testTag(if (tx.topUp) "usdt-topup-row" else "usdt-tx-row"), verticalAlignment = Alignment.CenterVertically) {
        if (convert != null && tx.state == TxState.CONFIRMED) RailMark(convert.across(into), 36)
        else IconDisc(
            when {
                tx.state == TxState.PENDING -> L.drawable.lucide_ic_clock; tx.state == TxState.FAILED -> L.drawable.lucide_ic_x
                tx.topUp -> L.drawable.lucide_ic_battery_plus; tx.incoming -> L.drawable.lucide_ic_arrow_down_right; else -> L.drawable.lucide_ic_arrow_up_right
            },
            size = 36.dp, tint = color,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(convert?.let { convertTitle(it, into) } ?: txTitle(tx, n), size = 15.sp, weight = FontWeight.Medium, maxLines = 1)
            val `when` = when (tx.state) {
                TxState.PENDING -> stringResource(R.string.usdt_tx_pending)
                TxState.FAILED -> stringResource(R.string.usdt_tx_failed)
                TxState.CONFIRMED -> DateUtils.getRelativeTimeSpanString(tx.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            }
            if (convert != null) ProviderLine(convert.quote.provider, convertLine(convert, into) + " · " + `when`, 12.sp, Lw.Text3)
            else Txt(listOfNotNull(tx.counterpart.takeIf { it.isNotEmpty() }?.let(::short), `when`).joinToString(" · "), size = 12.sp, color = Lw.Text3, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        val figure = tx.native?.toBigIntegerOrNull()?.let { (if (tx.topUp) "+" else "−") + n.formatNative(it.abs()) + " " + n.native } ?: ((if (tx.incoming) "+" else "−") + Usdt.format(kotlin.math.abs(tx.amount)))
        Txt(figure, size = 15.sp, weight = FontWeight.SemiBold, color = if (tx.state == TxState.FAILED) Lw.Text2 else color, maxLines = 1)
    }
}

/** "Received", "Sent", "TRX top-up" or "Withdraw TRX". */
@Composable
internal fun txTitle(tx: TokenTx, n: TokenNetwork) = when {
    tx.topUp -> stringResource(R.string.usdt_tx_topUp, n.native)
    tx.native != null -> stringResource(R.string.usdt_withdraw, n.native)
    tx.incoming -> stringResource(R.string.shared_tx_received)
    else -> stringResource(R.string.shared_tx_sent)
}

// ---- network settings -------------------------------------------------------------------------------------------

@Composable
fun UsdtSettingsScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    var editing by remember { mutableStateOf<TokenNetwork?>(null) }
    var editingKey by remember { mutableStateOf<TokenNetwork?>(null) }
    var invalid by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.usdt_settings_title), { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            MutedText(stringResource(R.string.usdt_settings_body), Modifier.padding(horizontal = 6.dp), size = 13.sp)
            TokenNetwork.entries.forEach { n ->
                val rpc by c.tokens.rpc(n).collectAsState()
                val key by c.tokens.apiKey(n).collectAsState()
                // Asks the node for the token contract's own balance: answers on any healthy node, needs no wallet.
                val online by produceState<Boolean?>(null, rpc, key) {
                    value = null
                    value = runCatching { c.tokenWallets.chain(n).balances(n.contract) }.onFailure { if (it !is IOException && it !is TokenException && it !is kotlinx.coroutines.CancellationException) io.lawallet.wallet.app.Diagnostics.nonFatal(it) }.isSuccess
                }
                SettingsGroup(n.label) {
                    SettingsRow(
                        stringResource(R.string.usdt_settings_node), { invalid = false; editing = n }, Modifier.testTag("usdt-node-${n.name}"),
                        leading = { Image(painterResource(n.mark), null, Modifier.size(32.dp)) },
                        subtitle = rpc.removePrefix("https://").removePrefix("http://").trimEnd('/'),
                        value = when (online) { null -> "…"; true -> stringResource(R.string.onchain_server_online); false -> stringResource(R.string.usdt_settings_unreachable) },
                    )
                    if (rpc != n.rpc) {
                        GroupDivider()
                        SettingsRow(stringResource(R.string.onchain_settings_reset, n.rpc.removePrefix("https://")), { c.tokens.setRpc(n, null) }, Modifier.testTag("usdt-node-reset-${n.name}"), icon = L.drawable.lucide_ic_rotate_ccw)
                    }
                    if (n == TokenNetwork.TRON) {
                        GroupDivider()
                        SettingsRow(stringResource(R.string.usdt_settings_apiKey), { editingKey = n }, Modifier.testTag("usdt-apikey-${n.name}"), icon = L.drawable.lucide_ic_key_round,
                            subtitle = stringResource(R.string.usdt_settings_apiKey_body), value = key?.let { "••••" + it.takeLast(4) } ?: stringResource(R.string.usdt_settings_none),
                            trailing = key?.let { { Box(Modifier.clip(CircleShape).clickable { c.tokens.setApiKey(n, null) }.padding(6.dp).testTag("usdt-apikey-clear")) { LwIcon(L.drawable.lucide_ic_x, size = 16.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.usdt_settings_apiKey_clear)) } } })
                    }
                }
            }
        }
    }
    editing?.let { n ->
        val rpc by c.tokens.rpc(n).collectAsState()
        TextPrompt(stringResource(R.string.usdt_settings_node), rpc, onDismiss = { editing = null }, saveLabel = stringResource(R.string.onchain_settings_save), placeholder = n.rpc, maxLength = 200) { v ->
            val ok = v.startsWith("https://") || (BuildConfig.DEBUG && v.startsWith("http://"))
            if (ok && v.toHttpUrlOrNull() != null) { c.tokens.setRpc(n, v.trimEnd('/').takeIf { it != n.rpc }); editing = null } else invalid = true
        }
        if (invalid) LwAlertDialog(onDismissRequest = { invalid = false }, text = { Txt(stringResource(R.string.usdt_settings_invalid)) }, confirmButton = { ModalAction(stringResource(R.string.common_ok), { invalid = false }) })
    }
    editingKey?.let { n ->
        val key by c.tokens.apiKey(n).collectAsState()
        TextPrompt(stringResource(R.string.usdt_settings_apiKey), key.orEmpty(), onDismiss = { editingKey = null }, saveLabel = stringResource(R.string.onchain_settings_save), maxLength = 100) { v ->
            c.tokens.setApiKey(n, v)
            editingKey = null
        }
    }
}
