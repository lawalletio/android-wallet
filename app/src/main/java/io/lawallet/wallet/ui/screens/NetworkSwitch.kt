package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Tone
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.LwAlertDialog
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.ModalAction
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.glass
import com.composables.icons.lucide.R as L

/*
 * Paying on the other network: a code or recipient that only the other Home page (Bitcoin onchain ⇄ Lightning) can
 * pay, or an onchain wallet on another chain. Says what it is, and one button switches over and carries on.
 */

/** Home's two payment pages. */
enum class PayNetwork(val page: Int, val tone: Tone, @DrawableRes val icon: Int, @StringRes val label: Int, @StringRes val title: Int) {
    ONCHAIN(0, Tone.Bitcoin, L.drawable.lucide_ic_bitcoin, R.string.network_onchain, R.string.network_onchain_title),
    LIGHTNING(1, Tone.Lightning, L.drawable.lucide_ic_zap, R.string.network_lightning, R.string.network_lightning_title);

    val other get() = if (this == ONCHAIN) LIGHTNING else ONCHAIN

    companion object {
        /** The payment page Home is on (or was last), or null on one that pays neither (USDT). */
        fun current(): PayNetwork? = entries.firstOrNull { it.page == HomePager.page }
    }
}

/** Switches Home to [to]'s page, for when the user comes back from paying there. */
fun switchHome(to: PayNetwork) = HomePager.show(to.page)

/** A chain's tone: test chains get one of their own (violet, teal), so a test wallet never reads as real bitcoin. */
internal fun chainTone(chain: Chain) = when (chain) { Chain.MAINNET -> Tone.Bitcoin; Chain.SIGNET -> Tone.Signet; Chain.SHRINCSNET -> Tone.Shrincs }

internal fun chainNameRes(chain: Chain) = when (chain) { Chain.MAINNET -> R.string.onchain_settings_mainnet; Chain.SIGNET -> R.string.onchain_signet; Chain.SHRINCSNET -> R.string.onchain_shrincsnet }

@Composable
internal fun chainName(chain: Chain) = stringResource(chainNameRes(chain))

/** What's inside names another network, so it takes that network's [tone] (the one place a second tone shows). */
@Composable
private fun Toned(tone: Tone, content: @Composable () -> Unit) = CompositionLocalProvider(LocalTone provides tone, content = content)

/** A scanned code for the other network: where you are → where it pays, and a switch that pays it there. */
@Composable
fun NetworkSwitchDialog(to: PayNetwork, onSwitch: () -> Unit, onDismiss: () -> Unit) = LwAlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = {
        Toned(to.tone) {
            ModalAction(stringResource(R.string.network_switch, stringResource(to.label)), onSwitch, Modifier.testTag("network-switch"))
        }
    },
    modifier = Modifier.testTag("network-dialog"),
    icon = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconDisc(to.other.icon, Modifier.alpha(0.55f), 44.dp, to.other.tone.base)
            LwIcon(L.drawable.lucide_ic_arrow_right, size = 20.dp, tint = Lw.Text2)
            IconDisc(to.icon, size = 64.dp, tint = to.tone.base)
        }
    },
    title = { DialogTitle(stringResource(to.title)) },
    text = {
        Txt(stringResource(if (to == PayNetwork.ONCHAIN) R.string.network_scan_onchain else R.string.network_scan_lightning), Modifier.fillMaxWidth(), color = Lw.Text2, align = TextAlign.Center)
    },
)

/**
 * A scanned address on another [chain] than the selected wallet ([current]): offers [payer], a wallet on that chain
 * (or adding one, when there's none), instead of paying from a wallet the user didn't pick.
 */
@Composable
fun WalletSwitchDialog(chain: Chain, current: OnchainWallet, payer: OnchainWallet?, onSwitch: () -> Unit, onDismiss: () -> Unit) = LwAlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = {
        Toned(chainTone(chain)) {
            ModalAction(if (payer != null) stringResource(R.string.onchain_send_otherChain_use, payer.name) else stringResource(R.string.onchain_add_title), onSwitch, Modifier.testTag("wallet-switch"))
        }
    },
    modifier = Modifier.testTag("wallet-dialog"),
    icon = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconDisc(L.drawable.lucide_ic_wallet, Modifier.alpha(0.55f), 44.dp, chainTone(current.chain).base)
            LwIcon(L.drawable.lucide_ic_arrow_right, size = 20.dp, tint = Lw.Text2)
            IconDisc(L.drawable.lucide_ic_wallet, size = 64.dp, tint = chainTone(chain).base)
        }
    },
    title = { DialogTitle(stringResource(R.string.onchain_send_otherChain_title, chainName(chain))) },
    text = {
        Txt(
            if (payer != null) stringResource(R.string.onchain_send_otherChain_body, current.name, chainName(current.chain), chainName(chain))
            else stringResource(R.string.onchain_send_otherChain_none, chainName(chain)),
            Modifier.fillMaxWidth(), color = Lw.Text2, align = TextAlign.Center,
        )
    },
)

/**
 * Inline, under a recipient field: what's wrong ([title], [body]) and the one [action] that fixes it, in [tone]
 * ([mark] colours the badge, where the thing named has a colour of its own).
 * Shared by the network switch and an onchain wallet on another chain.
 */
@Composable
fun SwitchCard(@DrawableRes icon: Int, tone: Tone, title: String, body: String, action: String, onClick: () -> Unit, modifier: Modifier = Modifier, mark: Color = tone.base) =
    Column(
        modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin, tint = tone.base.copy(alpha = 0.10f)).padding(14.dp).testTag("network-card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconDisc(icon, tint = mark)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(title, size = 15.sp, weight = FontWeight.SemiBold)
                MutedText(body, size = 13.sp)
            }
        }
        Toned(tone) {
            LwButton(action, onClick, Modifier.fillMaxWidth().testTag("network-card-action"), BtnVariant.Primary, size = BtnSize.Md, icon = L.drawable.lucide_ic_arrow_left_right)
        }
    }

/** [SwitchCard] for a recipient only [to] can pay; [body] defaults to the typed-recipient wording. */
@Composable
fun NetworkSwitchCard(to: PayNetwork, onSwitch: () -> Unit, body: String? = null) = SwitchCard(
    to.icon, to.tone, stringResource(to.title),
    body ?: stringResource(if (to == PayNetwork.ONCHAIN) R.string.network_send_onchain else R.string.network_send_lightning),
    stringResource(R.string.network_switch, stringResource(to.label)), onSwitch,
)
