package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.LoadingBox
import io.lawallet.wallet.ui.components.MonoLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.core.api.ActivationClaim
import io.lawallet.wallet.core.api.ActivationPreview
import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.api.RecoveryCheck
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.AspectCard
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.theme.Lw
import kotlinx.coroutines.launch
import com.composables.icons.lucide.R as L

/**
 * activate-client.tsx — preview, inline auth (passkey / new key / existing account), claim, success.
 * A RECOVER-purpose token (card-manager recovery QR) runs the recovery claim instead: pre-flight,
 * merge prompt when the account already has data, then the recovered summary.
 */
@Composable
fun ActivateScreen(tokenId: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val activity = androidx.activity.compose.LocalActivity.current!!
    val scope = rememberCoroutineScope()
    val auth by c.session.auth.collectAsState()
    var preview by remember { mutableStateOf<ActivationPreview?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var claim by remember { mutableStateOf<ActivationClaim?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var newKey by remember { mutableStateOf<Keys?>(null) }
    var saved by remember { mutableStateOf(false) }
    var mergeCheck by remember { mutableStateOf<RecoveryCheck?>(null) }
    val invalid = stringResource(R.string.activate_error_invalidLink)
    val failed = stringResource(R.string.activate_failed)
    val cancelled = stringResource(R.string.auth_passkeyErrors_cancelled)
    val prfMsg = stringResource(R.string.auth_passkeyErrors_prf_unsupported)
    val foreignMsg = stringResource(R.string.passkey_foreign)
    val recoverFailed = stringResource(R.string.activate_recover_failed)
    val isRecover = preview?.purpose == "RECOVER"

    LaunchedEffect(tokenId) {
        runCatching { c.session.api.value.activationPreview(tokenId) }
            .onSuccess { preview = it }
            .onFailure { loadError = if (it is ApiException && it.status == 404) invalid else it.message }
    }

    suspend fun doClaim() {
        runCatching { c.session.api.value.claimActivation(tokenId) }
            .onSuccess {
                claim = it
                c.prefs.pendingActivation = null
                it.bonuses?.sats?.amountSats?.takeIf { _ -> it.bonuses.sats.granted }?.let { b -> c.prefs.bonusSats = b }
                c.scope.launch { runCatching { c.session.refreshMe() }; c.wallet.refreshBalance() }
            }
            .onFailure { error = it.message ?: failed }
    }

    // RECOVER: pre-flight first so an account that already has data is asked before anything
    // merges; the card's own owner (`same-account`) just lands in the wallet.
    suspend fun doRecover(confirmMerge: Boolean = false) {
        val api = c.session.api.value
        runCatching {
            if (!confirmMerge) {
                val check = api.recoveryCheck(tokenId)
                if (check.mergeRequired) { mergeCheck = check; return }
            }
            api.claimActivation(tokenId, confirmMerge)
        }.onSuccess { res ->
            c.prefs.pendingActivation = null
            c.scope.launch { runCatching { c.session.refreshMe() }; c.wallet.refreshBalance() }
            if (res.outcome == "same-account" || res.recovery == null) nav.goHome() else { mergeCheck = null; claim = res }
        }.onFailure { e ->
            // A merge became necessary between the pre-flight and the claim.
            if (e is ApiException && e.reason == RECOVERY_MERGE_REQUIRED) {
                runCatching { api.recoveryCheck(tokenId) }.getOrNull()?.let { mergeCheck = it; return }
            }
            error = e.message ?: recoverFailed
        }
    }

    suspend fun doClaimOrRecover() = if (isRecover) doRecover() else doClaim()

    fun withAuth(block: suspend () -> Unit) {
        busy = true; error = null
        scope.launch { runCatching { block() }.onFailure { error = passkeyError(it, cancelled, prfMsg, foreignMsg) }; busy = false }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { if (auth == AuthState.LoggedIn) nav.goHome() else nav.popBackStack() }, close = true)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            val p = preview
            when {
                loadError != null -> StatusBlock(stringResource(R.string.activate_error_title), loadError!!)
                p == null -> LoadingBox(Modifier.padding(48.dp))
                claim?.recovery != null -> RecoveredContent(claim!!.recovery!!)
                claim != null -> {
                    IconDisc(L.drawable.lucide_ic_check, size = 80.dp, tint = Lw.Success)
                    Txt(stringResource(R.string.activate_success_title), style = LwType.Title, modifier = Modifier.testTag("activate-success"))
                    MutedText(claim?.card?.title?.let { it + " " + stringResource(R.string.activate_success_linkedNamed).trim() } ?: stringResource(R.string.activate_success_linked), align = TextAlign.Center)
                    claim?.bonuses?.sats?.amountSats?.let { MutedText(stringResource(R.string.activate_success_bonus, Currencies.formatSats(it)), align = TextAlign.Center) }
                }
                p.status == "CLAIMED" -> StatusBlock(stringResource(R.string.activate_claimed_title), stringResource(R.string.activate_claimed_body))
                p.status == "EXPIRED" -> StatusBlock(stringResource(R.string.activate_expired_title), stringResource(R.string.activate_expired_body))
                p.status == "REVOKED" -> StatusBlock(stringResource(R.string.activate_revoked_title), stringResource(R.string.activate_revoked_body))
                p.qrKind != "ONE_TIME" -> StatusBlock(stringResource(R.string.activate_unsupported_title), stringResource(R.string.activate_unsupported_body))
                else -> {
                    MonoLabel(stringResource(if (isRecover) R.string.activate_recover_eyebrow else R.string.activate_eyebrow))
                    AspectCard(p.card?.design?.imageUrl?.let { absolute(c.session.instanceUrl, it) }, Modifier.fillMaxWidth())
                    p.card?.title?.let { Txt(it, style = LwType.Title) }
                    if (auth != AuthState.LoggedIn) {
                        MutedText(stringResource(if (isRecover) R.string.activate_recover_intro else R.string.activate_inlineAuth_intro), align = TextAlign.Center)
                        newKey?.let { k ->
                            Txt(stringResource(R.string.activate_inlineAuth_newKeyTitle), weight = FontWeight.SemiBold)
                            MutedText(stringResource(R.string.activate_inlineAuth_newKeyBody), align = TextAlign.Center)
                            SecretKeyReveal(k.nsec, saved, { saved = it })
                        }
                    }
                    ErrorText(error, Modifier.fillMaxWidth())
                }
            }
        }
        val p = preview
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                claim?.recovery != null ->
                    if (claim?.needsLightningAddress == true) LwButton(stringResource(R.string.activate_recover_done_claimAddress), { nav.navigate("${R0.CLAIM}?from=activate&bonus=0") { popUpTo(R0.HOME) } }, Modifier.fillMaxWidth().testTag("recover-continue"), BtnVariant.Primary, size = BtnSize.Lg)
                    else LwButton(stringResource(R.string.activate_recover_done_openWallet), { nav.goHome() }, Modifier.fillMaxWidth().testTag("recover-continue"), BtnVariant.Primary, size = BtnSize.Lg)
                claim != null -> {
                    if (claim?.needsLightningAddress == true) LwButton(stringResource(R.string.activate_success_claimAddress), { nav.navigate("${R0.CLAIM}?from=activate&bonus=${if (claim?.bonuses?.freeLightningAddress == true) 1 else 0}") { popUpTo(R0.HOME) } }, Modifier.fillMaxWidth(), BtnVariant.Primary, size = BtnSize.Lg)
                    LwButton(stringResource(R.string.activate_openWallet), { nav.goHome() }, Modifier.fillMaxWidth(), BtnVariant.Glass)
                }
                p == null || p.status != "PENDING" || p.qrKind != "ONE_TIME" -> LwButton(stringResource(R.string.scan_backToWallet), { nav.goHome() }, Modifier.fillMaxWidth(), BtnVariant.Glass)
                auth == AuthState.LoggedIn && isRecover -> LwButton(stringResource(if (busy) R.string.activate_recover_recovering else R.string.activate_recover_action), { busy = true; error = null; scope.launch { doRecover(); busy = false } }, Modifier.fillMaxWidth().testTag("activate-submit"), BtnVariant.Primary, loading = busy, icon = L.drawable.lucide_ic_life_buoy, size = BtnSize.Lg)
                auth == AuthState.LoggedIn -> LwButton(stringResource(if (busy) R.string.activate_activating else R.string.activate_activate), { busy = true; error = null; scope.launch { doClaim(); busy = false } }, Modifier.fillMaxWidth().testTag("activate-submit"), BtnVariant.Primary, loading = busy, size = BtnSize.Lg)
                newKey != null -> LwButton(stringResource(
                    when {
                        busy && isRecover -> R.string.activate_recover_working
                        busy -> R.string.activate_inlineAuth_activating
                        isRecover -> R.string.activate_recover_createAndRecover
                        else -> R.string.activate_inlineAuth_createAndActivate
                    }), {
                    // A recovery claim must be the brand-new key's first contact: /me would mint a courtesy wallet.
                    withAuth { c.session.loginWithSecret(newKey!!.secretHex, "nsec", loadMe = !isRecover); doClaimOrRecover() }
                }, Modifier.fillMaxWidth(), BtnVariant.Primary, enabled = saved, loading = busy, size = BtnSize.Lg)
                else -> {
                    LwButton(stringResource(R.string.activate_inlineAuth_passkey), {
                        withAuth { val id = c.passkeys.register(activity, null, false); c.session.loginWithSecret(id.secretHex, "passkey"); doClaimOrRecover() }
                    }, Modifier.fillMaxWidth(), BtnVariant.Primary, loading = busy, icon = L.drawable.lucide_ic_fingerprint_pattern, size = BtnSize.Lg)
                    LwButton(stringResource(R.string.activate_inlineAuth_nostr), { newKey = Keys.generate() }, Modifier.fillMaxWidth(), BtnVariant.Glass, icon = L.drawable.lucide_ic_key_round)
                    LwButton(stringResource(R.string.activate_inlineAuth_haveAccount), {
                        c.prefs.pendingActivation = tokenId to System.currentTimeMillis()
                        nav.navigate(R0.LOGIN)
                    }, Modifier.fillMaxWidth(), BtnVariant.Text)
                }
            }
        }
    }
    mergeCheck?.let { check ->
        RecoverMergeDialog(check.existing, check.incoming, onConfirm = {
            mergeCheck = null
            busy = true; error = null
            scope.launch { doRecover(confirmMerge = true); busy = false }
        }, onCancel = { mergeCheck = null })
    }
}

@Composable
private fun StatusBlock(title: String, body: String) {
    Column(Modifier.padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Txt(title, style = LwType.Title, align = TextAlign.Center)
        MutedText(body, align = TextAlign.Center)
    }
}

fun absolute(base: String, url: String) = if (url.startsWith("http")) url else base.trimEnd('/') + "/" + url.trimStart('/')
