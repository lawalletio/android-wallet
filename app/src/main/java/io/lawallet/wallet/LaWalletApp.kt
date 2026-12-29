package io.lawallet.wallet

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.StrictMode
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import io.lawallet.wallet.core.convert.ConvertOrder
import okio.Path.Companion.toOkioPath
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.app.Diagnostics
import io.lawallet.wallet.service.Notifications
import io.lawallet.wallet.service.PaymentListenerService
import io.lawallet.wallet.service.PaymentSound
import io.lawallet.wallet.app.PaymentNotice
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class LaWalletApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        @androidx.annotation.VisibleForTesting internal set

    /** One image pipeline: the app's OkHttp pool, memory + disk caches, SVG for community logos. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { container.http }))
            add(SvgDecoder.Factory())
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
        .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("images").toOkioPath()).maxSizeBytes(32L * 1024 * 1024).build() }
        .crossfade(180)
        .build()

    val inForeground: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** Logged in, listener enabled and a wallet to listen to: a Lightning connection, or onchain wallets on this phone. */
    private fun shouldListen() = container.let {
        it.session.auth.value == AuthState.LoggedIn && it.prefs.backgroundListener.value && (it.wallet.client.value != null || it.onchain.wallets.value.isNotEmpty() || it.tokens.wallets.value.isNotEmpty())
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build())
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedRegistrationObjects().penaltyLog().build())
        }
        container = AppContainer(this)
        Notifications.createChannels(this)
        val c = container
        Diagnostics.start(this, c)
        c.lock.install()
        // Otherwise a dropped relay or Electrum server waits out its backoff (up to ~37 s) after the network is back.
        runCatching {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    io.lawallet.wallet.core.nwc.RelayPool.foreground()
                    c.onchainWallets.reconnectNow()
                }
            })
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                c.wallet.active.value = true
                c.rates.active.value = true
                io.lawallet.wallet.core.nwc.RelayPool.foreground()
                c.onchainWallets.start()
                c.tokenWallets.start()
                runCatching { Notifications.clearPayments(this@LaWalletApp) }
                c.scope.launch { c.updater.checkIfDue() }
                c.session.retryIfOffline()
                // The listener may have stopped while the process lived on (task-manager stop, a
                // denied restart); the combine below only reacts to changes, so re-assert it here.
                if (shouldListen()) PaymentListenerService.start(this@LaWalletApp)
            }

            override fun onStop(owner: LifecycleOwner) {
                c.rates.active.value = false
                // Balance polling stops in the background; the relay notification stream keeps
                // running (kept alive by the listener service when enabled).
                c.wallet.active.value = false
                io.lawallet.wallet.core.nwc.RelayPool.background()
                // Electrum subscriptions stay open only for the listener (the service keeps the process alive).
                if (!shouldListen()) { c.onchainWallets.stop(); c.tokenWallets.stop() } else c.tokenWallets.background = true
            }
        })

        // In the foreground too: "it's in a block" is news even with the app open (Android shows it as a heads-up).
        c.scope.launch {
            c.onchainWallets.confirmed.collect { (w, tx) -> runCatching { Notifications.showConfirmed(this@LaWalletApp, w, tx) }.onFailure { Diagnostics.nonFatal(it) } }
        }

        c.scope.launch {
            c.onchainWallets.received.collect { (w, tx) ->
                val notice = PaymentNotice("onchain:${tx.txid}", "payment_received", tx.toTx().copy(description = w.name))
                runCatching { PaymentSound.play(this@LaWalletApp, c.prefs.paymentSound.value, notice.id) }.onFailure { Diagnostics.nonFatal(it) }
                if (!inForeground) runCatching { Notifications.showPayment(this@LaWalletApp, notice, "onchain/tx/${w.id}/${tx.txid}", R.drawable.ic_notification_bitcoin) }.onFailure { Diagnostics.nonFatal(it) }
            }
        }

        c.scope.launch {
            c.tokenWallets.received.collect { (w, tx) ->
                runCatching { PaymentSound.play(this@LaWalletApp, c.prefs.paymentSound.value, "usdt:${tx.txid}") }.onFailure { Diagnostics.nonFatal(it) }
                if (!inForeground) runCatching { Notifications.showToken(this@LaWalletApp, w, tx) }.onFailure { Diagnostics.nonFatal(it) }
            }
        }

        c.scope.launch {
            c.tokenWallets.toppedUp.collect { (w, amount) ->
                if (!inForeground) runCatching { Notifications.showTopUp(this@LaWalletApp, w, amount) }.onFailure { Diagnostics.nonFatal(it) }
            }
        }

        c.scope.launch {
            c.wallet.notices.collect { notice ->
                // An escaped exception would end this collector — and every later payment notice.
                runCatching { PaymentSound.play(this@LaWalletApp, c.prefs.paymentSound.value, notice.id) }.onFailure { Diagnostics.nonFatal(it) }
                if (!inForeground) runCatching { Notifications.showPayment(this@LaWalletApp, notice) }.onFailure { Diagnostics.nonFatal(it) }
            }
        }

        c.scope.launch {
            c.wallet.missed.collect { txs ->
                runCatching { PaymentSound.play(this@LaWalletApp, c.prefs.paymentSound.value) }.onFailure { Diagnostics.nonFatal(it) }
                if (!inForeground) runCatching { Notifications.showMissed(this@LaWalletApp, txs) }.onFailure { Diagnostics.nonFatal(it) }
            }
        }

        c.scope.launch {
            c.swaps.notices.collect { swap ->
                runCatching { PaymentSound.play(this@LaWalletApp, c.prefs.paymentSound.value, "swap:${swap.id}") }.onFailure { Diagnostics.nonFatal(it) }
                if (!inForeground) runCatching { Notifications.showSwap(this@LaWalletApp, swap) }.onFailure { Diagnostics.nonFatal(it) }
                else if (c.swaps.watching.value != swap.id) android.widget.Toast.makeText(this@LaWalletApp,
                    if (swap.status == "COMPLETED") getString(R.string.swap_notifCompleted, io.lawallet.wallet.core.fx.Currencies.formatSats(Math.round(swap.amountArs))) else getString(R.string.cashOut_status_FAILED),
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }

        c.scope.launch {
            c.convert.notices.collect { order ->
                val text = getString(if (order.status == ConvertOrder.Status.DONE) R.string.convert_notifDone else R.string.convert_notifStopped)
                if (!inForeground) runCatching { Notifications.showConvert(this@LaWalletApp, order) }.onFailure { Diagnostics.nonFatal(it) }
                else if (c.convert.watching.value != order.id) android.widget.Toast.makeText(this@LaWalletApp, text, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        c.scope.launch {
            combine(c.session.auth, c.prefs.backgroundListener, c.wallet.client, c.onchain.wallets, c.tokens.wallets) { _, _, _, _, _ -> shouldListen() }.collect { listen ->
                if (listen) { if (inForeground) PaymentListenerService.start(this@LaWalletApp) } else PaymentListenerService.stop(this@LaWalletApp)
            }
        }
    }
}
