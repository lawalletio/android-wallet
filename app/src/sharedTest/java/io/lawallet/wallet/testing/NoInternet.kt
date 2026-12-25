package io.lawallet.wallet.testing

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/**
 * For tests on the real LaWalletApp, which builds its own HTTP client: any host but this machine is sent to a proxy that
 * isn't there, so it fails at once and nothing leaves. Install it in `@BeforeClass`, before the app is created.
 */
object NoInternet : ProxySelector() {
    private var system: ProxySelector? = null
    /** The outside hosts something tried to reach. */
    val asked = CopyOnWriteArrayList<String>()

    fun install() { if (getDefault() !== this) { system = getDefault(); setDefault(this) }; FakeAndroidKeyStore.install() }
    fun restore() = setDefault(system)

    override fun select(uri: URI): List<Proxy> {
        if (uri.host == "localhost" || uri.host == "127.0.0.1") return listOf(Proxy.NO_PROXY)
        asked += uri.host
        return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 9)))
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
}
