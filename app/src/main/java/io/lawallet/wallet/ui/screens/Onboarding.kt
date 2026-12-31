package io.lawallet.wallet.ui.screens

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.LwField
import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.lawallet.wallet.R
import io.lawallet.wallet.core.auth.AmberSigner
import io.lawallet.wallet.core.auth.PasskeyException
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.Nip19
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.afterAuth
import io.lawallet.wallet.ui.components.BrandImage
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.copyToClipboard
import io.lawallet.wallet.ui.theme.LocalBrand
import androidx.compose.runtime.LaunchedEffect
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.launch
import com.composables.icons.lucide.R as L

/** max-w-md column with px-6, like the (auth) layout. */
@Composable
private fun AuthColumn(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), content = content)

@Composable
fun LandingScreen() {
    val nav = LocalNav.current
    val brand = LocalBrand.current
    AuthColumn {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (brand.name == null) {
                // LaWallet's own: the logo, never the name typed beside the isotype. 36dp keeps its clear space (one x-height).
                BrandImage(brand.logotype, R.drawable.ic_logotype, Modifier.width(240.dp).aspectRatio(552.23f / 101.7f).testTag("landing-logo"), stringResource(R.string.app_name))
                Spacer(Modifier.height(36.dp))
            } else {
                // A community: its isotype (or ours) with its name.
                Box(Modifier.size(168.dp).glass(LwShape.Card, GlassLevel.Strong), contentAlignment = Alignment.Center) {
                    BrandImage(brand.isotype, R.drawable.ic_isotype, Modifier.size(88.dp))
                }
                Spacer(Modifier.height(32.dp))
                Txt(brand.name, style = LwType.Display, align = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
            }
            MutedText(stringResource(R.string.onboarding_landing_tagline), align = TextAlign.Center, size = 16.sp)
        }
        Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LwButton(stringResource(R.string.onboarding_landing_createAccount), { nav.navigate(R0.SIGNUP) }, Modifier.fillMaxWidth().testTag("landing-create"), BtnVariant.Primary, size = BtnSize.Lg)
            LwButton(stringResource(R.string.onboarding_landing_login), { nav.navigate(R0.LOGIN) }, Modifier.fillMaxWidth().testTag("landing-login"), BtnVariant.Glass)
        }
    }
}

@Composable
fun SignupChoiceScreen() {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        Column(Modifier.weight(1f).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Txt(stringResource(R.string.onboarding_signup_title), style = LwType.Headline)
                MutedText(stringResource(R.string.onboarding_signup_subtitlePasskey))
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LwButton(stringResource(R.string.onboarding_signup_passkey), { nav.navigate(R0.CREATE_PASSKEY) }, Modifier.fillMaxWidth(), BtnVariant.Primary, icon = L.drawable.lucide_ic_fingerprint_pattern, size = BtnSize.Lg)
                EmailButton()
                LwButton(stringResource(R.string.onboarding_signup_randomKey), { nav.navigate(R0.CREATE_ACCOUNT) }, Modifier.fillMaxWidth().testTag("signup-random"), BtnVariant.Glass)
                LwButton(stringResource(R.string.onboarding_signup_haveKey), { nav.navigate(R0.LOGIN) }, Modifier.fillMaxWidth(), BtnVariant.Glass)
            }
        }
    }
}

/** shared/secret-key-reveal.tsx — blurred nsec, eye toggle, copy, "I've saved it" checkbox. */
@Composable
fun SecretKeyReveal(nsec: String, confirmed: Boolean?, onConfirmed: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    SecureWindow()
    val context = LocalContext.current
    var revealed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().glass(LwShape.Control).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(
                nsec,
                Modifier.weight(1f)
                    // blur() only exists from Android 12; before that the key is simply not drawn until it's revealed.
                    .then(if (revealed) Modifier else if (Build.VERSION.SDK_INT >= 31) Modifier.blur(4.dp) else Modifier.alpha(0f)).testTag("nsec"),
                size = 12.sp, mono = true,
            )
            Box(Modifier.size(48.dp).clickable { revealed = !revealed }, contentAlignment = Alignment.Center) {
                LwIcon(if (revealed) L.drawable.lucide_ic_eye_off else L.drawable.lucide_ic_eye, size = 16.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.auth_toggleKeyVisibility))
            }
        }
        LwButton(
            stringResource(if (copied) R.string.common_copied else R.string.auth_copyKey),
            { context.copyToClipboard(nsec, sensitive = true); copied = true }, Modifier.fillMaxWidth(), BtnVariant.Glass, enabled = enabled, size = BtnSize.Md,
            icon = if (copied) L.drawable.lucide_ic_check else R.drawable.ic_copy,
        )
        if (onConfirmed != null) Row(
            Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin)
                .clickable(enabled = enabled) { onConfirmed(confirmed != true) }.padding(16.dp).testTag("confirm-saved"),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(confirmed == true, { onConfirmed(it) }, Modifier.size(20.dp), enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = LocalTone.current.base, checkmarkColor = Lw.Text, uncheckedColor = Lw.Text2))
            Spacer(Modifier.width(12.dp))
            Txt(stringResource(R.string.auth_savedKeyConfirm), size = 14.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
fun CreateAccountScreen() {
    val nav = LocalNav.current
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val keys = remember { Keys.generate() }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val failed = stringResource(R.string.onboarding_createAccount_failed)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Txt(stringResource(R.string.onboarding_createAccount_title), style = LwType.Headline)
                MutedText(stringResource(R.string.onboarding_createAccount_subtitle))
            }
            SecretKeyReveal(keys.nsec, confirmed, { confirmed = it }, enabled = !loading)
            ErrorText(error, Modifier.fillMaxWidth())
        }
        LwButton(
            stringResource(if (loading) R.string.onboarding_createAccount_creating else R.string.common_continue),
            {
                loading = true; error = null
                scope.launch {
                    runCatching { c.session.loginWithSecret(keys.secretHex, "nsec") }
                        .onSuccess { nav.afterAuth(c, R0.WELCOME) }
                        .onFailure { error = it.message ?: failed; loading = false }
                }
            },
            Modifier.fillMaxWidth().padding(24.dp).testTag("create-continue"), BtnVariant.Primary, enabled = confirmed, loading = loading, size = BtnSize.Lg,
        )
    }
}

@Composable
fun CreatePasskeyScreen() {
    val nav = LocalNav.current
    val c = LocalContainer.current
    val activity = androidx.activity.compose.LocalActivity.current!!
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val cancelled = stringResource(R.string.onboarding_passkey_cancelled)
    val prfMsg = stringResource(R.string.auth_passkeyErrors_prf_unsupported)
    val foreignMsg = stringResource(R.string.passkey_foreign)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        Column(Modifier.weight(1f).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Txt(stringResource(R.string.onboarding_passkey_title), style = LwType.Headline)
                MutedText(stringResource(R.string.onboarding_passkey_subtitle, c.session.instanceHost))
            }
            listOf(
                L.drawable.lucide_ic_fingerprint_pattern to R.string.onboarding_passkey_benefitBiometric,
                L.drawable.lucide_ic_smartphone to R.string.onboarding_passkey_benefitSync,
                L.drawable.lucide_ic_key_round to R.string.onboarding_passkey_benefitKey,
            ).forEach { (icon, text) ->
                Row(verticalAlignment = Alignment.Top) {
                    IconDisc(icon, tint = LocalTone.current.light, shape = LwShape.Tile)
                    Spacer(Modifier.width(12.dp))
                    MutedText(stringResource(text), Modifier.weight(1f))
                }
            }
            ErrorText(error, Modifier.fillMaxWidth())
        }
        LwButton(
            stringResource(if (loading) R.string.onboarding_passkey_waiting else R.string.onboarding_passkey_submit),
            {
                loading = true; error = null
                scope.launch {
                    runCatching {
                        val id = c.passkeys.register(activity, null, authenticated = false)
                        c.session.loginWithSecret(id.secretHex, "passkey")
                    }.onSuccess { nav.afterAuth(c, R0.WELCOME) }
                        .onFailure { error = passkeyError(it, cancelled, prfMsg, foreignMsg); loading = false }
                }
            },
            Modifier.fillMaxWidth().padding(24.dp), BtnVariant.Primary, loading = loading, icon = L.drawable.lucide_ic_fingerprint_pattern, size = BtnSize.Lg,
        )
    }
}

fun passkeyError(e: Throwable, cancelled: String, prf: String, foreign: String): String = when ((e as? PasskeyException)?.kind) {
    "cancelled" -> cancelled
    "prf-unsupported" -> prf
    "foreign" -> foreign
    else -> e.message ?: "Passkey error"
}

@Composable
fun LoginScreen() {
    val nav = LocalNav.current
    val c = LocalContainer.current
    val brand = LocalBrand.current
    val activity = androidx.activity.compose.LocalActivity.current!!
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val cancelled = stringResource(R.string.auth_passkeyErrors_cancelled)
    val prfMsg = stringResource(R.string.auth_passkeyErrors_prf_unsupported)
    val foreignMsg = stringResource(R.string.passkey_foreign)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        Column(Modifier.weight(1f).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(32.dp)) {
                BrandImage(brand.logotype, R.drawable.ic_logotype, Modifier.height(28.dp).width(120.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Txt(stringResource(R.string.onboarding_login_title), style = LwType.Headline)
                    MutedText(stringResource(R.string.onboarding_login_subtitle), align = TextAlign.Center)
                }
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    LwButton(
                        stringResource(if (loading) R.string.auth_waitingForDevice else R.string.onboarding_login_passkey),
                        {
                            loading = true; error = null
                            scope.launch {
                                runCatching {
                                    val id = c.passkeys.authenticate(activity)
                                    c.session.loginWithSecret(id.secretHex, "passkey")
                                }.onSuccess { nav.afterAuth(c) }.onFailure { error = passkeyError(it, cancelled, prfMsg, foreignMsg); loading = false }
                            }
                        },
                        Modifier.fillMaxWidth(), BtnVariant.Primary, loading = loading, icon = L.drawable.lucide_ic_fingerprint_pattern, size = BtnSize.Lg,
                    )
                    ErrorText(error, Modifier.fillMaxWidth())
                    OrDivider(stringResource(R.string.onboarding_login_or))
                    EmailButton()
                    LwButton(stringResource(R.string.onboarding_login_continueWithNostr), { nav.navigate(R0.LOGIN_NOSTR) }, Modifier.fillMaxWidth().testTag("login-nostr"), BtnVariant.Glass, icon = L.drawable.lucide_ic_key_round)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MutedText(stringResource(R.string.onboarding_login_newHere))
                LwButton(stringResource(R.string.onboarding_login_createAccount), { nav.navigate(R0.SIGNUP) }, Modifier.fillMaxWidth(), BtnVariant.Glass, size = BtnSize.Md)
            }
        }
    }
}

@Composable
fun NostrLoginScreen() {
    val nav = LocalNav.current
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by rememberSaveable { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val failed = stringResource(R.string.auth_loginFailed)
    val amberMissing = stringResource(R.string.login_amber_missing)
    val amberLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        val raw = data?.getStringExtra("result")
        val pkg = data?.getStringExtra("package")
        if (res.resultCode != Activity.RESULT_OK || raw == null || pkg == null) { loading = false; return@rememberLauncherForActivityResult }
        scope.launch {
            runCatching {
                val pubkey = if (raw.startsWith("npub")) Nip19.decodeNpub(raw) else raw
                c.session.loginWithAmber(pubkey, pkg)
            }.onSuccess { nav.afterAuth(c) }.onFailure { error = it.message ?: failed; loading = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt(stringResource(R.string.onboarding_nostr_title), style = LwType.Headline)
                MutedText(stringResource(R.string.onboarding_nostr_subtitle))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption(stringResource(R.string.auth_privateKeyTab))
                LwField(
                    key, { key = it.trim(); error = null }, Modifier.fillMaxWidth().testTag("nsec-input"), enabled = !loading,
                    placeholder = { Txt(stringResource(R.string.auth_nsecPlaceholder), size = 16.sp, color = Lw.Text3) },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = { Box(Modifier.size(48.dp).clickable { visible = !visible }, contentAlignment = Alignment.Center) { LwIcon(if (visible) L.drawable.lucide_ic_eye_off else L.drawable.lucide_ic_eye, size = 18.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.auth_toggleKeyVisibility)) } },
                    label = stringResource(R.string.auth_privateKeyTab),
                )
            }
            ErrorText(error, Modifier.fillMaxWidth())
            LwButton(
                stringResource(if (loading) R.string.auth_signingIn else R.string.onboarding_nostr_submit),
                {
                    val hex = runCatching { Nip19.parseSecret(key) }.getOrNull()
                    if (hex == null) { error = failed; return@LwButton }
                    loading = true; error = null
                    scope.launch {
                        runCatching { c.session.loginWithSecret(hex, "nsec") }
                            .onSuccess { nav.afterAuth(c) }.onFailure { error = it.message ?: failed; loading = false }
                    }
                },
                Modifier.fillMaxWidth().testTag("nsec-submit"), BtnVariant.Primary, enabled = key.isNotBlank(), loading = loading, size = BtnSize.Lg,
            )
            OrDivider(stringResource(R.string.auth_orContinueWith))
            LwButton(stringResource(R.string.login_amber), {
                if (!AmberSigner.isInstalled(context)) { error = amberMissing; return@LwButton }
                loading = true
                amberLauncher.launch(AmberSigner.loginIntent())
            }, Modifier.fillMaxWidth(), BtnVariant.Glass, enabled = !loading, icon = L.drawable.lucide_ic_smartphone)
            LwButton(stringResource(R.string.login_bunker), { nav.navigate(R0.LOGIN_BUNKER) }, Modifier.fillMaxWidth().testTag("login-bunker"), BtnVariant.Glass, enabled = !loading, icon = L.drawable.lucide_ic_radio_tower)
        }
    }
}

@Composable
fun WelcomeScreen() {
    val nav = LocalNav.current
    val brand = LocalBrand.current
    AuthColumn {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            // lawallet.io hero: a plain lead-in over the full logo (the community's, when set), rising in once.
            // One logo per layout, so no isotype above it; 36dp keeps the logo's clear space (one x-height).
            Txt(stringResource(R.string.welcome_headline), Modifier.riseIn(0, true), style = LwType.Headline, align = TextAlign.Center)
            Spacer(Modifier.height(36.dp))
            BrandImage(brand.logotype, R.drawable.ic_logotype, Modifier.riseIn(1, true).width(240.dp).aspectRatio(552.23f / 101.7f).testTag("welcome-logotype"), contentDescription = brand.name ?: "lawallet")
            Spacer(Modifier.height(36.dp))
            MutedText(stringResource(R.string.welcome_tagline), Modifier.riseIn(2, true), align = TextAlign.Center, size = 16.sp)
            Spacer(Modifier.height(28.dp))
            Row(Modifier.riseIn(3, true), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.welcome_chip_custody, R.string.welcome_chip_lightning, R.string.welcome_chip_nostr).forEach {
                    Txt(stringResource(it), Modifier.glass(LwShape.Pill, GlassLevel.Thin).padding(horizontal = 12.dp, vertical = 6.dp), size = 12.sp, color = LocalTone.current.light, mono = true)
                }
            }
        }
        LwButton(stringResource(R.string.onboarding_welcome_enter), { nav.navigate(R0.HOME) { popUpTo(0) { inclusive = true } } }, Modifier.fillMaxWidth().padding(bottom = 24.dp).testTag("welcome-enter"), BtnVariant.Primary, size = BtnSize.Lg)
    }
}

/** Shown when the instance has email login on: one magic-link flow signs in and signs up. */
@Composable
private fun EmailButton() {
    val nav = LocalNav.current
    val settings by LocalContainer.current.session.settings.collectAsState()
    if (settings?.emailLoginEnabled == true) LwButton(stringResource(R.string.email_continue), { nav.navigate(R0.LOGIN_EMAIL) }, Modifier.fillMaxWidth().testTag("login-email"), BtnVariant.Glass, icon = L.drawable.lucide_ic_mail)
}

/** "or" between two hairlines — no opaque patch over the glass background. */
@Composable
private fun OrDivider(text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = Lw.RimSoft)
        Txt(text, Modifier.padding(horizontal = 12.dp), size = 12.sp, color = Lw.Text3)
        HorizontalDivider(Modifier.weight(1f), color = Lw.RimSoft)
    }
}
