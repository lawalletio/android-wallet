package io.lawallet.wallet.core.nwc

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.core.FakeNwcWallet
import io.lawallet.wallet.core.store.Prefs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The encryption negotiated with a wallet: asked for once, kept between processes, dropped when it stops working. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NwcEncryptionTest {
    private val http = OkHttpClient()
    private val prefs = Prefs(ApplicationProvider.getApplicationContext())
    private val wallet = FakeNwcWallet(nip44 = true).start()
    private val key = wallet.walletKeys.pubkey

    @Before fun setUp() { NwcClient.prefs = prefs }
    @After fun tearDown() { NwcClient.prefs = null; wallet.dropConnections(); runCatching { wallet.server.shutdown() } }

    private fun client() = NwcClient(NwcUri.parse(wallet.connectionString), http)

    @Test fun aNewProcessDoesNotAskAgain() = runBlocking {
        client().getBalanceMsat()
        NwcClient.forgetEncryptions()
        assertEquals(21_000_000L, client().getBalanceMsat())
        assertEquals(1, wallet.infoLookups.get())
    }

    @Test fun clientsAskingAtOnceShareTheLookup() = runBlocking<Unit> {
        List(4) { async { client().getBalanceMsat() } }.awaitAll()
        assertEquals(1, wallet.infoLookups.get())
    }

    /** The wallet moved to another encryption since: its silence forgets the saved one, and the next request works. */
    @Test fun aSavedEncryptionTheWalletIgnoresIsForgotten() = runBlocking {
        prefs.setNwcEncryption(key, "NIP04")
        val c = client()
        assertThrows(NwcException::class.java) { runBlocking { c.requestRaw("get_balance", JsonObject(emptyMap()), timeoutMs = 700) } }
        assertNull(prefs.nwcEncryption(key))
        assertEquals(21_000_000L, c.getBalanceMsat())
        assertEquals("NIP44", prefs.nwcEncryption(key))
    }
}
