package io.lawallet.wallet.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.lawallet.wallet.MainActivity
import io.lawallet.wallet.R
import io.lawallet.wallet.app.PaymentNotice
import io.lawallet.wallet.app.Tx
import io.lawallet.wallet.app.paymentKey
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.token.formatNative

object Notifications {
    const val CHANNEL_PAYMENTS = "payments"
    const val CHANNEL_LISTENER = "listener"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_PAYMENTS, context.getString(R.string.notif_channel_payments), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_LISTENER, context.getString(R.string.notif_channel_listener), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
    }

    fun openAppIntent(context: Context, route: String? = null): PendingIntent = PendingIntent.getActivity(
        context, route.hashCode(),
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { if (route != null) putExtra("route", route) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Opening the app means the payments were seen: drop them (and the launcher badge they keep). */
    fun clearPayments(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { it.notification.channelId == CHANNEL_PAYMENTS }.forEach { nm.cancel(it.tag, it.id) }
    }

    /** [route]: where tapping it goes; a Lightning payment's activity detail by default. */
    fun showPayment(context: Context, notice: PaymentNotice, route: String = "activity/${notice.tx.paymentHash}", icon: Int = R.drawable.ic_notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val received = notice.type == "payment_received"
        val amount = (if (received) "+" else "−") + Currencies.formatSats(notice.tx.amountSats) + " sats"
        val title = context.getString(if (received) R.string.shared_tx_received else R.string.shared_tx_sent) + " · " + amount
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(notice.tx.description ?: context.getString(R.string.app_name))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context, route))
            .setColor(if (received) 0xFF4ADE80.toInt() else 0xFF4C8DFF.toInt())
            .build()
        NotificationManagerCompat.from(context).notify("payment", notice.id.hashCode(), n)
    }

    /** Several payments found at once after being offline: how many and how much each way. Opens Home, where they are. */
    fun showMissed(context: Context, txs: List<Tx>) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val (received, sent) = txs.partition { it.incoming }
        fun line(label: Int, sign: String, of: List<Tx>) = if (of.isEmpty()) null else "${context.getString(label)} $sign${Currencies.formatSats(of.sumOf { it.amountSats })} sats"
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.resources.getQuantityString(R.plurals.notif_missed, txs.size, txs.size))
            .setContentText(listOfNotNull(line(R.string.shared_tx_received, "+", received), line(R.string.shared_tx_sent, "−", sent)).joinToString(" · "))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .setColor(if (received.isNotEmpty()) 0xFF4ADE80.toInt() else 0xFF4C8DFF.toInt())
            .build()
        // Its own id: a later reconnect adds a summary, it doesn't hide this one.
        NotificationManagerCompat.from(context).notify("payment", paymentKey(txs.last()).hashCode(), n)
    }

    /** An onchain tx got its first confirmation. Opens its detail. */
    fun showConfirmed(context: Context, wallet: io.lawallet.wallet.app.OnchainWallet, tx: io.lawallet.wallet.app.OnchainTx) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val amount = (if (tx.incoming) "+" else "−") + Currencies.formatSats(tx.amount)
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification_bitcoin)
            .setContentTitle(context.getString(R.string.onchain_notif_confirmed, amount))
            .setContentText(context.getString(R.string.onchain_notif_confirmedBody, wallet.name))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, "onchain/tx/${wallet.id}/${tx.txid}"))
            .setColor(0xFFF7931A.toInt())
            .build()
        NotificationManagerCompat.from(context).notify("onchain-confirmed", tx.txid.hashCode(), n)
    }

    /** USDT arrived in a USDT wallet. Opens the transfer. */
    fun showToken(context: Context, wallet: io.lawallet.wallet.app.TokenWallet, tx: io.lawallet.wallet.core.token.TokenTx) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification_usdt)
            .setContentTitle(context.getString(R.string.usdt_notif_received, io.lawallet.wallet.core.token.Usdt.format(tx.amount)))
            .setContentText(context.getString(R.string.usdt_notif_body, wallet.name, wallet.network.label))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context, "usdt/tx/${wallet.id}/${tx.txid}"))
            .setColor(0xFF009393.toInt())
            .build()
        NotificationManagerCompat.from(context).notify("usdt", tx.txid.hashCode(), n)
    }

    /** The fee balance (TRX, POL) of a USDT wallet went up: the top-up landed. Opens the wallet. */
    fun showTopUp(context: Context, wallet: io.lawallet.wallet.app.TokenWallet, amount: java.math.BigInteger) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification_usdt)
            .setContentTitle(context.getString(R.string.usdt_notif_topUp, "+" + wallet.network.formatNative(amount) + " " + wallet.network.native))
            .setContentText(wallet.name)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, "usdt/wallet/${wallet.id}"))
            .setColor(0xFF009393.toInt())
            .build()
        NotificationManagerCompat.from(context).notify("usdt-topup", wallet.id.hashCode(), n)
    }

    /** A cash-out order left PENDING: the pesos landed, or the transfer failed. Opens its status screen. */
    fun showSwap(context: Context, swap: io.lawallet.wallet.core.api.Swap) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val ok = swap.status == "COMPLETED"
        val ars = Currencies.formatSats(Math.round(swap.amountArs))
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (ok) context.getString(R.string.swap_notifCompleted, ars) else context.getString(R.string.cashOut_status_FAILED))
            .setContentText(swap.holderName?.let { context.getString(R.string.swap_notifTo, it) } ?: context.getString(if (ok) R.string.cashOut_completedBody else R.string.cashOut_failedBody))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, "cashout/order/${swap.id}"))
            .setColor(if (ok) 0xFF4ADE80.toInt() else 0xFFEF4444.toInt())
            .build()
        NotificationManagerCompat.from(context).notify("swap", swap.id.hashCode(), n)
    }

    /** A swap between the user's wallets landed, or stopped. Says which, never how much; opens its status screen. */
    fun showConvert(context: Context, order: ConvertOrder) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val ok = order.status == ConvertOrder.Status.DONE
        val n = NotificationCompat.Builder(context, CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(if (ok) R.string.convert_notifDone else R.string.convert_notifStopped))
            .setContentText(context.getString(R.string.convert_notifOpen))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, "convert/order/${order.id}"))
            .setColor(if (ok) 0xFF4ADE80.toInt() else 0xFFF59E0B.toInt())
            .build()
        NotificationManagerCompat.from(context).notify("convert", order.id.hashCode(), n)
    }
}
