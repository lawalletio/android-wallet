package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.LwField
import io.lawallet.wallet.ui.components.MonoLabel
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Tone
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.core.api.RemoteWallet
import android.content.ClipboardManager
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.lawallet.wallet.R
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.ln.Bolt11
import androidx.activity.compose.BackHandler
import io.lawallet.wallet.app.PayRun
import io.lawallet.wallet.core.ln.InvoiceAmountException
import io.lawallet.wallet.core.wallet.InvoicePayment
import io.lawallet.wallet.core.wallet.PaymentUnconfirmedException
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.ln.Destination
import io.lawallet.wallet.core.ln.DestinationException
import io.lawallet.wallet.core.ln.DestinationParser
import io.lawallet.wallet.core.store.Contact
import io.lawallet.wallet.core.store.PaymentDestination
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.AmountKeypad
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.LwAlertDialog
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.PaymentReceipt
import androidx.compose.foundation.layout.PaddingValues
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.SwipeButton
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.autoFocus
import io.lawallet.wallet.ui.components.keypadDisplay
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.produceState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import io.lawallet.wallet.app.refreshAddressProfile
import io.lawallet.wallet.ui.components.RecipientChip
import io.lawallet.wallet.ui.components.rememberAddressProfile
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import java.text.DateFormat
import java.util.Date
import com.composables.icons.lucide.R as L

/** A complete Lightning address, as typed: name@domain.tld. */
private val FULL_ADDRESS = Regex("^[a-z0-9._-]+@[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,}$", RegexOption.IGNORE_CASE)
private val SUGGESTED_DOMAINS = listOf("lacrypta.ar", "lawallet.io", "walletofsatoshi.com", "blink.sv", "strike.me", "getalby.com", "ln.tips", "stacker.news", "primal.net", "fountain.fm", "coinos.io", "bitrefill.me", "zbd.gg", "npub.cash")

/** Resolves a parsed destination into the send flow; returns the next route. */
suspend fun startSend(c: io.lawallet.wallet.app.AppContainer, dest: Destination, viaNfc: Boolean = false): String {
    c.flow.send = FlowStore.Send(destination = dest, viaNfc = viaNfc)
    return when (dest) {
        is Destination.Invoice -> {
            c.flow.send = c.flow.send.copy(bolt11 = dest.bolt11, amountSats = dest.amountSats, recipientLabel = dest.description)
            if (dest.amountSats != null) R0.SEND_PREVIEW else R0.SEND_AMOUNT
        }
        is Destination.LnurlPay -> {
            val meta = c.lnurl.payMetadata(dest.lnurlpUrl)
            c.flow.send = c.flow.send.copy(meta = meta, recipientLabel = dest.address ?: meta.identifier ?: java.net.URI(dest.lnurlpUrl).host)
            if (meta.minSendableMsat == meta.maxSendableMsat) {
                c.flow.send = c.flow.send.copy(amountSats = meta.minSendableMsat / 1000)
                R0.SEND_PREVIEW
            } else R0.SEND_AMOUNT
        }
        is Destination.Wallet -> {
            c.flow.send = c.flow.send.copy(recipientLabel = dest.name)
            R0.SEND_AMOUNT
        }
        is Destination.Npub -> throw DestinationException("unsupported", "Paying a Nostr profile is not supported yet")
    }
}

/** Withdraw to active wallet: [from]'s sats into [to], the wallet in use. Same amount → preview flow as a transfer. */
fun startWithdraw(c: io.lawallet.wallet.app.AppContainer, from: io.lawallet.wallet.core.api.RemoteWallet, to: io.lawallet.wallet.core.api.RemoteWallet): String {
    c.flow.send = FlowStore.Send(destination = Destination.Wallet(to.id, to.name), recipientLabel = to.name, source = from.id, sourceLabel = from.name, toActive = true)
    return R0.SEND_AMOUNT
}

@Composable
fun SendRecipientScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val settings by c.session.settings.collectAsState()
    val client by c.wallet.client.collectAsState()
    val bank = settings?.swapsEnabled == true && client != null
    val noWallet = stringResource(R.string.onchain_send_noWallet)
    // Pays [b] from Bitcoin instead, Home switched over; false when no onchain wallet here can.
    fun payOnchain(b: io.lawallet.wallet.core.btc.Bip21): Boolean {
        val route = startOnchainSend(c, b) ?: return false
        switchHome(PayNetwork.ONCHAIN)
        val here = nav.currentDestination?.id
        nav.navigate(route) { here?.let { popUpTo(it) { inclusive = true } } }
        return true
    }
    AddressEntry(
        stringResource(R.string.send_title), stringResource(R.string.send_to), stringResource(R.string.common_continue),
        scan = { nav.navigate(R0.SCAN) { launchSingleTop = true } }, bank = bank,
        // A Bitcoin address: Lightning can't pay it, Bitcoin can (one tap over, or Continue).
        notice = { value, showError ->
            remember(value) { onchainOnly(value) }?.let { b -> NetworkSwitchCard(PayNetwork.ONCHAIN, { if (!payOnchain(b)) showError(noWallet) }) }
        },
    ) { value ->
        onchainOnly(value)?.let { b -> if (payOnchain(b)) return@AddressEntry else throw DestinationException("onchain", noWallet) }
        // A CBU typed in full and sent with Continue: the account, resolved when the instance can.
        if (bank && BankDestination.kind(value) == BankDestination.Kind.Cbu) {
            val account = runCatching { c.swaps.lookup(value) }.getOrNull() ?: BankAccount(value)
            nav.navigate(startCashOut(c, account, null))
        } else nav.navigate(startSend(c, DestinationParser.parse(value)))
    }
}

/**
 * Typing a Lightning address (or anything [accepts] takes from the clipboard): domain suggestions, the full address
 * expanded with its Nostr face and name, saved contacts, a one-tap clipboard row. [onSubmit] gets the value; what it
 * throws shows under the field. Send's recipient step, and where an alias forwards to.
 */
@Composable
internal fun AddressEntry(
    title: String,
    prompt: String,
    submitLabel: String,
    initial: String = "",
    accepts: (String) -> Boolean = ::isPayableClip,
    scan: (() -> Unit)? = null,
    /** Also offer bank accounts (ARS cash-out) for a CBU/CVU or alias. */
    bank: Boolean = false,
    /** Shown under the field for what's typed, with a way to show an error there. */
    notice: (@Composable (String, (String) -> Unit) -> Unit)? = null,
    onSubmit: suspend (String) -> Unit,
) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf(initial) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val contacts = remember { c.prefs.contacts }
    // Rows read faces from the cache; observing it repaints them as lookups land.
    c.avatars.profiles.collectAsState().value
    LaunchedEffect(Unit) { nav.awaitSettled(); contacts.forEach { launch { c.refreshAddressProfile(it.address) } } } // each answer repaints the screen
    // A payable clipboard (Lightning address or unexpired invoice) gets its own one-tap row; read again on
    // every focus, since Android only lets the focused app read it and it may have changed meanwhile.
    var clip by remember { mutableStateOf<String?>(null) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (focused) clip = runCatching {
            context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
        }.getOrNull()?.takeIf(accepts)
    }
    val invalid = stringResource(R.string.send_invalidRecipient)
    fun submit(value: String = input) {
        if (loading) return
        loading = true; error = null
        scope.launch {
            runCatching { onSubmit(value.trim()) }.onFailure { error = it.message ?: invalid }
            loading = false
        }
    }
    val user = input.substringBefore('@')
    val typedDomain = input.substringAfter('@', "")
    // A Bitcoin address isn't a user name to complete (Send says to pay it onchain instead).
    val onchain = remember(input) { onchainOnly(input.trim()) != null }
    val suggestions = if (!onchain && user.isNotBlank() && !input.startsWith("ln", true) && user.all { it.isLetterOrDigit() || it in "._-" } && !(bank && user.all { it.isDigit() }))
        SUGGESTED_DOMAINS.filter { it.startsWith(typedDomain, true) && "$user@$it" != input }.take(6) else emptyList()
    // Fully written: the address leads the box, expanded with its Nostr face and name.
    val full = input.trim().takeIf { FULL_ADDRESS.matches(it) }
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(title, { nav.popBackStack() }, close = true)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption(prompt)
                LwField(
                    input, { input = it; error = null }, Modifier.fillMaxWidth().autoFocus().testTag("recipient-input"), enabled = !loading,
                    placeholder = { Txt("satoshi@lawallet.io", size = 16.sp, color = Lw.Text3) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (input.isNotBlank()) submit() }),
                    trailingIcon = {
                        Row {
                            Box(Modifier.size(40.dp).testTag("recipient-paste").clickable(enabled = !loading) {
                                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                                if (!clip.isNullOrBlank()) { input = clip; if (accepts(clip)) submit(clip) }
                            }, contentAlignment = Alignment.Center) { LwIcon(L.drawable.lucide_ic_clipboard, size = 20.dp, tint = Lw.Text2) }
                            if (scan != null) Box(Modifier.size(40.dp).clickable(enabled = !loading, onClick = scan), contentAlignment = Alignment.Center) { LwIcon(L.drawable.lucide_ic_scan_qr_code, size = 20.dp, tint = Lw.Text2) }
                        }
                    },
                    label = prompt,
                )
            }
            ErrorText(error, Modifier.fillMaxWidth())
            notice?.invoke(input.trim()) { error = it }
            if (bank) BankSuggestions(input, enabled = !loading) { account, name -> nav.navigate(startCashOut(c, account, name)) }
            if (full != null || suggestions.isNotEmpty()) AddressGroup(
                stringResource(R.string.shared_addressInput_suggestions),
                listOfNotNull(full).map { it to c.avatars.of(it) } + suggestions.map { "$user@$it" to c.avatars.of("$user@$it") }, expanded = full,
            ) { if (!loading) { input = it; submit(it) } }
            if (contacts.isNotEmpty() && input.isBlank()) AddressGroup(stringResource(R.string.shared_addressInput_saved), contacts.map { it.address to c.avatars.of(it.address, it.picture) }) { if (!loading) { input = it; submit(it) } }
        }
        clip?.takeIf { it != input.trim() }?.let { value ->
            ClipboardRow(value, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) { if (!loading) { input = value; submit(value) } }
        }
        LwButton(submitLabel, { submit() }, Modifier.fillMaxWidth().padding(16.dp).testTag("recipient-continue"), BtnVariant.Primary, enabled = input.isNotBlank(), loading = loading, size = BtnSize.Lg)
    }
}

/** A Bitcoin address or `bitcoin:` link with no Lightning alternative: only an onchain wallet pays it. */
internal fun onchainOnly(text: String): io.lawallet.wallet.core.btc.Bip21? =
    io.lawallet.wallet.core.btc.Bip21.parse(text)?.takeIf { it.lightning == null && io.lawallet.wallet.core.btc.Descriptors.chainOf(it.address) != null }

/** Pasting [text] would go straight through: a Lightning address, or an invoice that hasn't expired. */
internal fun isPayableClip(text: String, now: Long = System.currentTimeMillis()): Boolean = when (val d = runCatching { DestinationParser.parse(text) }.getOrNull()) {
    is Destination.Invoice -> d.expiresAtMs?.let { it > now } ?: true
    is Destination.LnurlPay -> d.address != null
    else -> false
}

@Composable
private fun ClipboardRow(value: String, modifier: Modifier = Modifier, onPick: () -> Unit) {
    val shown = value.removePrefix("lightning:").removePrefix("LIGHTNING:").let { if (it.length > 28) it.take(14) + "…" + it.takeLast(8) else it }
    Row(
        modifier.fillMaxWidth().glass(LwShape.Control).clickable(onClick = onPick).padding(horizontal = 16.dp, vertical = 12.dp).testTag("recipient-clipboard"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconDisc(L.drawable.lucide_ic_clipboard, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(stringResource(R.string.scan_paste), size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
            Txt(shown, size = 13.sp, color = Lw.Text3, maxLines = 1, mono = true)
        }
        LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.Text3)
    }
}

@Composable
private fun AddressGroup(title: String, items: List<Pair<String, String>>, expanded: String? = null, onPick: (String) -> Unit) {
    Column {
        MonoLabel(title, Modifier.padding(start = 6.dp, bottom = 10.dp))
        Column(Modifier.fillMaxWidth().card().animateContentSize()) {
            items.forEach { (address, avatar) ->
                if (address == expanded) ExpandedAddress(address, avatar) { onPick(address) }
                else Row(Modifier.fillMaxWidth().clickable { onPick(address) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(avatar, null, Modifier.size(32.dp).glass(CircleShape, GlassLevel.Strong), contentScale = ContentScale.Crop)
                    Spacer(Modifier.width(12.dp))
                    Txt(address, size = 14.sp, maxLines = 1)
                }
            }
        }
    }
}

/** A fully typed address: avatar, display name and address, from its NIP-05 profile once that answers. */
@Composable
private fun ExpandedAddress(address: String, fallbackAvatar: String, onClick: () -> Unit) {
    val profile = rememberAddressProfile(address, debounceMs = 350)
    val name = profile?.name
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp).testTag("recipient-match"), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(profile?.picture ?: fallbackAvatar, null, Modifier.size(52.dp).clip(CircleShape).glass(CircleShape, GlassLevel.Strong), contentScale = ContentScale.Crop)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Txt(name ?: address.substringBefore('@'), size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                LwIcon(L.drawable.lucide_ic_zap, size = 12.dp, tint = Tone.Lightning.light)
                Spacer(Modifier.width(4.dp))
                Txt(address, size = 13.sp, color = Lw.Text2, maxLines = 1)
            }
        }
        LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.Text3)
    }
}

private fun kindLabel(d: Destination?) = when (d) {
    is Destination.Invoice -> R.string.send_kind_invoice
    is Destination.Wallet -> R.string.send_kind_wallet
    else -> R.string.send_kind_address
}

/** Recipient card used by amount + preview steps. */
@Composable
private fun RecipientCard(s: FlowStore.Send) {
    val profile = (s.destination as? Destination.LnurlPay)?.address?.let { rememberAddressProfile(it) }
    Row(Modifier.fillMaxWidth().card(LwShape.Panel).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).glass(CircleShape, GlassLevel.Strong), contentAlignment = Alignment.Center) {
            val img = profile?.picture ?: s.meta?.imageDataUri
            if (img != null) AsyncImage(img, null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            else LwIcon(when (s.destination) { is Destination.Invoice -> L.drawable.lucide_ic_zap; is Destination.Wallet -> L.drawable.lucide_ic_wallet; else -> L.drawable.lucide_ic_at_sign }, size = 18.dp, tint = Lw.Text2)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(stringResource(kindLabel(s.destination)), size = 12.sp, color = Lw.Text3)
            val name = profile?.name ?: s.recipientLabel
            Txt(name ?: (s.bolt11?.take(18)?.plus("…") ?: ""), size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1, mono = name == null)
            if (profile?.name != null) s.recipientLabel?.let { Txt(it, size = 13.sp, color = Lw.Text2, maxLines = 1) }
        }
    }
}

@Composable
fun SendAmountScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val s = c.flow.send
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    var code by rememberSaveable { mutableStateOf(currencies.selected.takeIf { it in currencies.active } ?: "SAT") }
    var raw by rememberSaveable { mutableStateOf(Currencies.inputFromSats(s.amountSats, code, rates)) }
    var note by rememberSaveable { mutableStateOf(s.comment ?: "") }
    if (s.destination == null) { LaunchedEffect(Unit) { nav.navigate(R0.SEND) { popUpTo(R0.SEND) { inclusive = true } } }; return }
    val sats = Currencies.parseToSats(raw, code, rates)
    val meta = s.meta
    val outOfRange = meta != null && sats != null && (sats * 1000 < meta.minSendableMsat || sats * 1000 > meta.maxSendableMsat)
    // Unknown balance (loading / offline) neither caps nor offers Max. A withdrawal counts its source wallet's.
    val accountBalance by c.wallet.balance.collectAsState()
    val sourceBalance by produceState<Long?>(null, s.source) { value = s.source?.let { c.remoteWallets.spendable(it) } }
    val balance = if (s.source == null) accountBalance else sourceBalance
    val overBalance = balance != null && sats != null && sats > balance!!
    val maxSats = balance?.let { b -> meta?.let { minOf(b, it.maxSendableMsat / 1000) } ?: b }?.takeIf { it > 0 }
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(stringResource(R.string.send_amountTitle), { nav.popBackStack() })
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RecipientCard(s)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountDisplay(keypadDisplay(raw, code), Currencies.unitLabel(code))
                if (code != "SAT") MutedText(stringResource(R.string.common_sats, Currencies.formatSats(sats ?: 0)))
                CurrencyToggle(currencies.active, code, { next -> raw = Currencies.inputFromSats(sats, next, rates); code = next })
                if (balance != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MutedText("${stringResource(R.string.claim_available)}: ${stringResource(R.string.common_sats, Currencies.formatSats(balance!!))}", size = 13.sp)
                    if (maxSats != null) LwButton(
                        stringResource(R.string.send_amount_max),
                        { code = "SAT"; raw = Currencies.inputFromSats(maxSats, "SAT", rates) }, // sats: a rounded fiat max could land over the balance
                        Modifier.testTag("amount-max"), BtnVariant.Outline, size = BtnSize.Sm,
                    )
                }
                if (overBalance) ErrorText(stringResource(R.string.send_preview_notEnoughBalance))
                else if (outOfRange) ErrorText("${(meta!!.minSendableMsat + 999) / 1000} – ${meta.maxSendableMsat / 1000} sats")
            }
            if ((meta?.commentAllowed ?: 0) > 0) LwField(
                note, { note = it.take(meta!!.commentAllowed) }, Modifier.fillMaxWidth(),
                placeholder = { Txt(stringResource(R.string.send_amount_notePlaceholder), size = 16.sp, color = Lw.Text3) },
                supportingText = { Txt(stringResource(R.string.send_amount_noteLeft, (meta!!.commentAllowed - note.length).toString()), size = 12.sp, color = Lw.Text3) },
                singleLine = true,
            )
            AmountKeypad(raw, { raw = it }, Currencies.keypadMode(code), Modifier.weight(1f).fillMaxWidth())
        }
        LwButton(stringResource(R.string.common_continue), {
            val comment = note.ifBlank { null }
            c.flow.send = s.copy(amountSats = sats, comment = comment, run = if (sats == s.amountSats && comment == s.comment) s.run else PayRun())
            nav.navigate(R0.SEND_PREVIEW)
        }, Modifier.fillMaxWidth().padding(16.dp).testTag("amount-continue"), BtnVariant.Primary, enabled = sats != null && !outOfRange && !overBalance, size = BtnSize.Lg)
    }
}

/** Why a Lightning payment didn't go through, or that nobody could say. */
@Composable
internal fun payError(e: Throwable?, fallback: String): String? = when (e) {
    null -> null
    is PaymentUnconfirmedException -> stringResource(R.string.pay_unconfirmed)
    is InvoiceAmountException -> stringResource(R.string.pay_wrongAmount)
    else -> e.message ?: fallback
}

@Composable
fun SendPreviewScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val s = c.flow.send
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    var code by rememberSaveable { mutableStateOf(currencies.selected.takeIf { it in currencies.active } ?: "SAT") }
    val slideToPay by c.prefs.slideToPay.collectAsState()
    val run = s.run
    val paying = run.paying
    val done = run.done
    val noWallet = stringResource(R.string.send_preview_noWallet)
    val failed = stringResource(R.string.send_preview_paymentFailed)
    // The invoice description is what both wallets' activity shows.
    val transferTo = stringResource(R.string.transfer_to, s.recipientLabel ?: "")
    val amount = s.amountSats
    if (s.destination == null || amount == null) { LaunchedEffect(Unit) { nav.navigate(R0.SEND) { popUpTo(R0.SEND) { inclusive = true } } }; return }
    val invoice = s.destination as? Destination.Invoice
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(Unit) { if (s.viaNfc) haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    // Ticks once a second so the countdown (and the expired lock) stay live.
    val now by produceState(System.currentTimeMillis(), invoice?.expiresAtMs) { while (invoice?.expiresAtMs != null) { delay(1000); value = System.currentTimeMillis() } }
    val leftMs = invoice?.expiresAtMs?.minus(now)
    val expired = leftMs != null && leftMs <= 0
    // Where the sats come from: the account's wallet, or a signed-in wallet plugin picked here. A plugin
    // wallet is local, never the app's wallet, so paying from it is chosen per payment.
    val pluginsInstalled by c.plugins.installed.collectAsState()
    val pluginAccounts by c.plugins.accounts.collectAsState()
    // (deck wallet id, label): a withdrawal's own source first, then the signed-in plugins that can pay. Never the
    // wallet the sats are going to.
    val sources = (listOfNotNull(s.source?.takeIf { RemoteWallet.pluginIdOf(it) == null }?.let { it to (s.sourceLabel ?: it) }) +
        pluginsInstalled.filter { it.enabled && it.manifest.isWallet && "pay_invoice" in it.manifest.wallet?.methods.orEmpty() && pluginAccounts[it.id]?.signedIn != false }
            .map { "plugin:${it.id}" to it.manifest.name })
        .filter { it.first != (s.destination as? Destination.Wallet)?.id }
    // A deck wallet id (`plugin:<id>` for a plugin), or null for the wallet in use. A withdrawal starts on its source.
    var from by rememberSaveable { mutableStateOf(s.source) }
    var picking by remember { mutableStateOf(false) }
    // The plugin's session ran out: offer its sign-in right here, then the user swipes again.
    val signInFor = from?.let(RemoteWallet::pluginIdOf)?.takeIf { (run.error as? io.lawallet.wallet.core.nwc.NwcException)?.code == "UNAUTHORIZED" }
    val context = androidx.compose.ui.platform.LocalContext.current
    val fromBalance by produceState<Long?>(null, from) { value = from?.let { c.remoteWallets.spendable(it) } }
    // Unknown balance (still loading / offline) doesn't block; fees aren't quoted, so this only catches the obvious case.
    val accountBalance by c.wallet.balance.collectAsState()
    val balance = if (from == null) accountBalance else fromBalance
    val short = balance?.let { amount > it } == true && !paying && !done
    val paymentGate = rememberPaymentGate()
    val locked by c.lock.locked.collectAsState()
    val nfcPaying by c.lock.nfcPaying.collectAsState()
    val autoPay by c.prefs.nfcAutoPay.collectAsState()
    var autoTried by rememberSaveable { mutableStateOf(false) }

    suspend fun send() {
        val nwc = from?.let { c.remoteWallets.walletById(it) } ?: c.wallet.freshClient() ?: throw IllegalStateException(noWallet)
        // A try that may have gone through is settled first, and its invoice kept: a new one could pay twice.
        val before = run.invoice
        val payment = before?.takeIf { it.reusable || it.check() != null } ?: when (val d = s.destination) {
            is Destination.Invoice -> InvoicePayment(d.bolt11, if (d.amountSats == null) amount * 1000 else null, s.comment)
            is Destination.LnurlPay -> c.lnurl.requestInvoice(d.lnurlpUrl, amount, s.comment).let { InvoicePayment(it.paymentRequest, comment = it.comment) }
            is Destination.Wallet -> {
                val to = if (s.toActive) c.wallet.client.value ?: c.wallet.freshClient() else c.remoteWallets.walletById(d.id)
                val invoice = (to ?: throw IllegalStateException(noWallet)).makeInvoice(amount * 1000, transferTo).invoice ?: throw IllegalStateException(failed)
                Bolt11.requireAmount(invoice, amount * 1000)
                InvoicePayment(invoice, comment = s.comment)
            }
            else -> throw IllegalStateException(failed)
        }.also { run.invoice = it }
        val res = payment.pay(nwc)
        val hash = payment.paymentHash
        // Still this send's: the user may have left and started another one meanwhile.
        if (c.flow.send.run === run) c.flow.send = s.copy(result = FlowStore.SendResult(amount, (res.feesPaid ?: 0) / 1000, res.preimage.ifEmpty { null }, hash, s.recipientLabel ?: "", payment.comment, System.currentTimeMillis()))
        (s.destination as? Destination.LnurlPay)?.address?.let { addr ->
            val now = System.currentTimeMillis()
            if (hash != null) c.prefs.rememberDestination(hash, PaymentDestination(addr, s.meta?.identifier?.takeIf { it != addr }, payment.comment, now))
            c.prefs.contacts = listOf(Contact(addr, null, null, now)) + c.prefs.contacts.filter { it.address != addr }
            runCatching { c.avatars.save(addr, s.meta?.imageDataUri) }
        }
        c.scope.launch { c.wallet.refreshBalance(); c.wallet.refreshActivity() }
    }
    fun pay() = run.start(scope, c.scope, { paymentGate(amount) }, ::send)
    BackHandler(run.paying) {} // the outcome is seconds away
    LaunchedEffect(run.done) {
        if (!run.done) return@LaunchedEffect
        val to = s.destination as? Destination.Wallet
        if (to != null) {
            // Between the account's own wallets: straight back to the wallet list, which plays the move.
            c.flow.transfer = FlowStore.Transfer(to.id, amount, c.flow.send.result?.feesSats ?: 0L, from = from)
            c.flow.revealWallets = true
            if (!nav.popBackStack(R0.HOME, inclusive = false)) nav.goHome()
        } else nav.navigate(R0.SEND_SUMMARY) { popUpTo(R0.HOME) }
    }

    // An NFC-tapped invoice under the auto-pay limit pays on its own: once, and not under the lock screen
    // (unless this payment stands in for it). The payment lock still asks.
    LaunchedEffect(locked, nfcPaying) {
        if (!autoTried && s.viaNfc && invoice?.amountSats != null && autoPay.enabled && amount < autoPay.maxSats && !expired && !short && (!locked || nfcPaying) && c.prefs.reserveNfcAutoPay(amount)) { autoTried = true; pay() }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.send_previewTitle), { if (!paying) nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth().card().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (s.viaNfc) { NfcTappedBadge(); Spacer(Modifier.height(14.dp)) }
                (s.destination as? Destination.LnurlPay)?.address?.let { RecipientHeader(it, s.meta?.imageDataUri) }
                MonoLabel(stringResource(R.string.send_preview_sending))
                // Same toggle as Receive; without a rate the fiat view falls back to sats rather than "—".
                val shown = code.takeIf { Currencies.format(amount, it, rates) != "—" } ?: "SAT"
                val text = Currencies.format(amount, shown, rates)
                AmountDisplay(text, Currencies.unitLabel(shown), size = if (text.length > 8) 44.sp else 60.sp, figureTag = "preview-amount")
                if (shown != "SAT") MutedText(stringResource(R.string.common_sats, Currencies.formatSats(amount)))
                if (currencies.active.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    CurrencyToggle(currencies.active, code, { code = it })
                }
                // Only worth a line once it's close: POS invoices often live a few minutes.
                if (leftMs != null && leftMs < 10 * 60_000) {
                    Spacer(Modifier.height(8.dp))
                    if (expired) Txt(stringResource(R.string.send_preview_expired), size = 13.sp, color = Lw.Danger)
                    else Txt(stringResource(R.string.send_preview_expiresIn, "%d:%02d".format(leftMs / 60_000, leftMs / 1000 % 60)), size = 13.sp, color = if (leftMs < 60_000) Lw.Warning else Lw.Text3, modifier = Modifier.testTag("preview-expiry"))
                }
            }
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (invoice?.description.isNullOrBlank()) KeyValueRow(stringResource(R.string.send_to), s.recipientLabel ?: "—")
                else KeyValueRow(stringResource(R.string.send_preview_description), invoice!!.description!!)
                KeyValueRow(stringResource(R.string.send_preview_type), stringResource(kindLabel(s.destination)))
                s.comment?.let { KeyValueRow(stringResource(R.string.send_note), it) }
                if (sources.isNotEmpty()) {
                    val fromName = sources.find { it.first == from }?.second ?: stringResource(R.string.send_pay_from_account)
                    Row(Modifier.fillMaxWidth().clickable(enabled = !paying && !done) { picking = true }.testTag("pay-from"), verticalAlignment = Alignment.CenterVertically) {
                        Txt(stringResource(R.string.send_pay_from), size = 14.sp, color = Lw.Text2)
                        Spacer(Modifier.weight(1f))
                        from?.let(RemoteWallet::pluginIdOf)?.let { PluginIcon(it, size = 18.dp); Spacer(Modifier.width(6.dp)) }
                        Txt(fromName, size = 14.sp)
                        LwIcon(L.drawable.lucide_ic_chevron_down, size = 16.dp, tint = Lw.Text3)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().card().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MonoLabel(stringResource(R.string.send_preview_quote))
                KeyValueRow(stringResource(R.string.send_preview_amount), stringResource(R.string.common_sats, Currencies.formatSats(amount)))
                KeyValueRow(stringResource(R.string.send_networkFee), stringResource(R.string.send_preview_feeNotQuoted))
                KeyValueRow(stringResource(R.string.send_preview_total), stringResource(R.string.send_preview_plusFee, Currencies.formatSats(amount)))
            }
            ErrorText(payError(run.error, failed), Modifier.fillMaxWidth())
            signInFor?.let { id -> c.plugins.get(id) }?.let { p ->
                LwButton(stringResource(R.string.plugins_sign_in_to, p.manifest.name), {
                    run.clearError()
                    signIn(c, context, p.manifest)
                }, Modifier.fillMaxWidth().testTag("pay-from-sign-in"), BtnVariant.Glass, leading = { PluginIcon(p.id, size = 20.dp) })
            }
        }
        if (picking) LwAlertDialog(
            onDismissRequest = { picking = false },
            title = { DialogTitle(stringResource(R.string.send_pay_from)) },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LwButton(stringResource(R.string.send_pay_from_account), { from = null; run.clearError(); picking = false }, Modifier.fillMaxWidth().testTag("pay-from-account"),
                        if (from == null) BtnVariant.Primary else BtnVariant.Glass)
                    sources.forEach { (id, label) ->
                        LwButton(label, { from = id; run.clearError(); picking = false }, Modifier.fillMaxWidth().testTag("pay-from-$id"),
                            if (from == id) BtnVariant.Primary else BtnVariant.Glass, leading = RemoteWallet.pluginIdOf(id)?.let { pid -> { PluginIcon(pid, size = 20.dp) } })
                    }
                }
            },
        )
        if (slideToPay) SwipeButton(stringResource(if (short) R.string.send_preview_notEnoughBalance else R.string.send_preview_swipeToPay), ::pay, loading = paying, done = done, modifier = Modifier.padding(16.dp), enabled = !expired && !short)
        else Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LwButton(stringResource(R.string.common_cancel), { nav.goHome() }, Modifier.testTag("pay-cancel"), BtnVariant.Glass, enabled = !paying && !done, size = BtnSize.Lg)
            LwButton(stringResource(if (short) R.string.send_preview_notEnoughBalance else R.string.send_preview_confirm), ::pay, Modifier.weight(1f).testTag("pay-confirm"), BtnVariant.Primary, enabled = !expired && !done && !short, loading = paying, size = BtnSize.Lg)
        }
    }
}

/**
 * Who you're paying: Nostr avatar + display name (via the address's NIP-05), falling back to the
 * LUD-06 image. Renders nothing until there's a face or a name, then fades in so the amount doesn't jump.
 */
@Composable
private fun RecipientHeader(address: String, lnurlImage: String?) {
    val profile = rememberAddressProfile(address)
    val name = profile?.name
    val picture = profile?.picture ?: lnurlImage
    AnimatedVisibility(picture != null || name != null, enter = fadeIn() + expandVertically()) {
        Column(Modifier.padding(bottom = 20.dp).testTag("preview-recipient"), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(72.dp).glass(CircleShape, GlassLevel.Strong), contentAlignment = Alignment.Center) {
                if (picture != null) AsyncImage(picture, null, Modifier.size(72.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                else Txt((name ?: address).take(1).uppercase(), size = 28.sp, weight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(10.dp))
            if (name != null) Txt(name, size = 18.sp, weight = FontWeight.SemiBold, maxLines = 1)
            Txt(address, size = 13.sp, color = Lw.Text2, maxLines = 1)
        }
    }
}

/** "Tapped via NFC" pill with a ring that ripples out from the icon, echoing the tap. */
@Composable
private fun NfcTappedBadge() {
    val tone = LocalTone.current
    val pulse = rememberInfiniteTransition(label = "nfc")
    val t by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "ring")
    Row(Modifier.clip(CircleShape).background(tone.base.copy(alpha = 0.16f)).padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp).testTag("nfc-tapped"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).graphicsLayer { scaleX = 0.6f + t * 0.6f; scaleY = scaleX; alpha = 1f - t }.border(1.5.dp, tone.light, CircleShape))
            LwIcon(L.drawable.lucide_ic_nfc, size = 14.dp, tint = tone.light)
        }
        Spacer(Modifier.width(6.dp))
        Txt(stringResource(R.string.nfc_tapped), size = 12.sp, weight = FontWeight.Medium, color = tone.light)
    }
}

@Composable
fun SendSummaryScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val r = c.flow.send.result
    if (r == null) { LaunchedEffect(Unit) { nav.goHome() }; return }
    val rows = buildList {
        add(stringResource(R.string.send_to) to r.to)
        add(stringResource(R.string.send_networkFee) to stringResource(R.string.common_sats, Currencies.formatSats(r.feesSats)))
        r.note?.let { add(stringResource(R.string.send_note) to it) }
        add(stringResource(R.string.send_summary_time) to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.at)))
    }
    val title = stringResource(R.string.send_summary_title)
    Column(Modifier.fillMaxSize()) {
        PaymentReceipt(title, "settled", r.amountSats, rows,
            listOf(stringResource(R.string.send_summary_paymentHash) to r.paymentHash, stringResource(R.string.send_summary_preimage) to r.preimage),
            PaddingValues(horizontal = 16.dp, vertical = 32.dp), onDone = { c.flow.resetSend(); nav.goHome() },
            valueNodes = if (DestinationParser.isLightningAddress(r.to)) mapOf(stringResource(R.string.send_to) to { RecipientChip(r.to) }) else emptyMap())
    }
}
