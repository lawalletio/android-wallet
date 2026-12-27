package io.lawallet.wallet.app

import android.app.Application
import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.api.CurrentUser
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.WalletAddress
import io.lawallet.wallet.core.api.WalletCard
import io.lawallet.wallet.core.plugin.PluginRegistry
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Primary rules (pure) and the balance cache (Robolectric: Prefs). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RemoteWalletRepositoryTest {
    private val h = RepoHarness()
    private val repo by lazy { RemoteWalletRepository(h.session, h.prefs, PluginRegistry(h.context, h.http, h.scope, allowHttp = false), h.http, h.wallet) }

    @After fun tearDown() = h.close()

    private fun w(id: String, status: String = "ACTIVE", default: Boolean = false) = RemoteWallet(id, id, status = status, isDefault = default)

    // ---- needsPrimary ----

    @Test fun needsPrimaryUnlessAnActiveWalletIsDefault() {
        assertFalse(needsPrimary(null)) // not known yet: there may be one
        assertTrue(needsPrimary(emptyList()))
        assertTrue(needsPrimary(listOf(w("a"), w("b"))))
        assertTrue(needsPrimary(listOf(w("a", "DISABLED", default = true), w("b")))) // a paused primary doesn't count
        assertFalse(needsPrimary(listOf(w("a"), w("b", default = true))))
    }

    // regression: 3244c0f fix(wallets): don't make a new wallet the primary before the list is known
    @Test fun regression_3244c0f_aWalletAddedBeforeTheListLoadsJoinsTheWholeOne() = onInstance { c ->
        val made = RemoteWallet("made", "Coffee")
        instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true), made)
        c.remoteWallets.upsert(made)
        assertEquals(listOf("w1" to true, "made" to false), c.remoteWallets.cached?.map { it.id to it.isDefault })
    }

    // regression: 3244c0f fix(wallets): don't make a new wallet the primary before the list is known
    @Test fun regression_3244c0f_theFirstWalletEndsUpThePrimaryAnyway() = onInstance { c ->
        val made = RemoteWallet("made", "Coffee")
        instance.remoteWallets = listOf(made)
        c.remoteWallets.upsert(made)
        assertTrue(instance.remoteWallets.single().isDefault)
        assertTrue(c.remoteWallets.cached!!.single().isDefault)
    }

    // regression: d2a5ba0 fix(wallets): make the first wallet the primary even when the list lands while it's being made
    @Test fun regression_d2a5ba0_theFirstWalletOfAnEmptyListIsThePrimary() = onInstance { c ->
        val made = RemoteWallet("made", "Coffee")
        c.remoteWallets.cache(emptyList())
        instance.remoteWallets = listOf(made)
        assertTrue(c.remoteWallets.upsert(made).isDefault)
        assertTrue(instance.remoteWallets.single().isDefault)
    }

    // ---- nextPrimary: when the primary is paused or deleted, the last-selected wallet that's still active takes over ----

    @Test fun latestActivePastPrimaryWins() {
        val list = listOf(w("a"), w("b", "DISABLED"), w("c"), w("d"))
        // "b" was primary most recently but is paused now, so the next one back ("c") takes over.
        assertEquals("c", nextPrimary(list, listOf("b", "c", "a"))?.id)
    }

    @Test fun noUsableHistoryFallsBackToFirstActive() {
        val list = listOf(w("a", "DEAD"), w("b"), w("c"))
        assertEquals("b", nextPrimary(list, listOf("gone", "a"))?.id)
        assertEquals("b", nextPrimary(list, emptyList())?.id)
    }

    @Test fun nothingActiveMeansNoPrimary() {
        assertNull(nextPrimary(listOf(w("a", "DISABLED"), w("b", "DEAD")), listOf("a")))
    }

    // ---- uniqueName ----

    @Test fun freeNameIsKept() = assertEquals("marce", uniqueName("marce", setOf("Alby")))
    @Test fun takenNameGetsTwo() = assertEquals("marce 2", uniqueName("marce", setOf("marce")))
    @Test fun skipsTakenNumbers() = assertEquals("marce 4", uniqueName("marce", setOf("marce", "marce 2", "marce 3")))
    @Test fun fillsTheFirstGap() = assertEquals("marce 2", uniqueName("marce", setOf("marce", "marce 3")))

    // ---- spendable ----

    @Test fun spendableIsLiveThenTheLastKnownThenNull() = runBlocking {
        h.login(CurrentUser("u1"))
        h.instance.on("GET /api/remote-wallets/w1/balance", """{"balanceSats":1234}""")
        assertEquals(1234L, repo.spendable("w1"))
        assertEquals(1234L, repo.balances["w1"])
        h.instance.on("GET /api/remote-wallets/w1/balance", "", code = 503)
        assertEquals(1234L, repo.spendable("w1")) // unreachable: the last figure
        assertNull(repo.spendable("w2")) // never read
        assertNull(repo.spendable("plugin:off")) // a plugin that isn't installed
    }

    // ---- against an instance that keeps its state ----

    private val instance = FakeInstance()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Made up: no such wallet or relay.
    private val minted = "nostr+walletconnect://${"ab".repeat(32)}?relay=ws://127.0.0.1:9&secret=${"cd".repeat(32)}"

    private fun onInstance(block: suspend (AppContainer) -> Unit) {
        instance.start()
        try { runBlocking { val c = TestContainer.create(h.context, instance, scope); c.loginThrowaway(); block(c) } } finally { scope.cancel(); instance.close() }
    }
    /** The provider (the instance's own root) gives out a wallet, or refuses to. */
    private fun mints(works: Boolean = true) {
        instance.answer = { if (it.method == "POST" && it.path == "/") if (works) instance.ok(minted) else instance.error(500, "no") else null }
    }
    /** "old" is a dead disposable wallet with an address and a card; "w2", its own address and card are somebody else's business. */
    private fun withADeadWallet(isDefault: Boolean): RemoteWallet {
        val old = RemoteWallet("old", "Coffee", isDefault = isDefault, provider = "lncurl", lncurlServerUrl = instance.url)
        instance.remoteWallets = listOf(old, RemoteWallet("w2", "Savings", isDefault = !isDefault))
        instance.addresses = listOf(
            WalletAddress("satoshi", mode = "CUSTOM_NWC", remoteWalletId = "old", isPrimary = true),
            WalletAddress("shop", mode = "CUSTOM_NWC", remoteWalletId = "w2"), WalletAddress("tips", mode = "ALIAS", redirect = "till@wallet.example"),
        )
        instance.cards = listOf(WalletCard("card-old", remoteWalletId = "old"), WalletCard("card-2", remoteWalletId = "w2"))
        return old
    }

    @Test fun aRegeneratedWalletTakesOverEverythingTheDeadOneHad() = onInstance { c ->
        mints()
        val old = withADeadWallet(isDefault = true)
        val id = c.remoteWallets.regenerateLncurl(old)
        val now = instance.remoteWallets.single { it.id == id }
        assertEquals("Coffee" to true, now.name to now.isDefault)
        assertTrue(now.isLncurl)
        assertEquals(minted, instance.connections[id])
        assertEquals(listOf(id, "w2", null), instance.addresses.map { it.remoteWalletId })
        assertEquals("ALIAS" to "till@wallet.example", instance.addresses.last().let { it.mode to it.redirect })
        assertEquals(listOf(id, "w2"), instance.cards.map { it.remoteWalletId })
        assertEquals(setOf(id, "w2"), instance.remoteWallets.mapTo(mutableSetOf()) { it.id })
    }

    @Test fun nothingChangesWhenTheProviderGivesNoWallet() = onInstance { c ->
        mints(works = false)
        val old = withADeadWallet(isDefault = true)
        val before = listOf(instance.remoteWallets, instance.addresses, instance.cards)
        assertTrue(runCatching { c.remoteWallets.regenerateLncurl(old) }.isFailure)
        assertEquals(before, listOf(instance.remoteWallets, instance.addresses, instance.cards))
    }

    // Deleting it now would leave the address and card that didn't move without a wallet.
    @Test fun theOldWalletStaysUntilEverythingHasMoved() = onInstance { c ->
        mints()
        val provider = instance.answer
        val old = withADeadWallet(isDefault = false)
        instance.answer = { provider(it) ?: if (it.path == "/api/wallet/cards/card-old") instance.error(500, "Not now") else null }
        assertTrue(runCatching { c.remoteWallets.regenerateLncurl(old) }.isFailure)
        assertTrue(instance.remoteWallets.first { it.id == "old" }.isActive)
        assertTrue(instance.requests.none { it.method == "DELETE" })
        // Asked again, what was left moves too.
        instance.answer = provider
        val id = c.remoteWallets.regenerateLncurl(old)
        assertEquals(listOf(id, "w2"), instance.cards.map { it.remoteWalletId })
        assertTrue(instance.remoteWallets.none { it.id == "old" })
        assertTrue(instance.remoteWallets.first { it.id == "w2" }.isDefault)
    }

    // The server removes a wallet it can't read only when told that is accepted, and one that holds sats only with that amount.
    @Test fun aSilentOldWalletIsRemovedAndOneThatHoldsSatsIsKept() = onInstance { c ->
        mints()
        val provider = instance.answer
        val old = withADeadWallet(isDefault = false)
        var sats: Long? = 1234
        instance.answer = {
            provider(it) ?: if (it.method == "DELETE" && it.confirmedBalance != (sats?.toString() ?: "unknown"))
                okhttp3.mockwebserver.MockResponse().setResponseCode(409).setBody("""{"error":{"message":"Still holds sats","code":"CONFLICT","details":{"reason":"BALANCE_NOT_CONFIRMED","balanceSats":$sats}}}""") else null
        }
        c.remoteWallets.regenerateLncurl(old)
        assertTrue(instance.remoteWallets.first { it.id == "old" }.isActive)
        sats = null
        c.remoteWallets.regenerateLncurl(instance.remoteWallets.first { it.id == "old" })
        assertTrue(instance.remoteWallets.none { it.id == "old" })
    }

    @Test fun aWalletTheServerMustKeepGivesUpItsName() = onInstance { c ->
        mints()
        val provider = instance.answer
        val old = withADeadWallet(isDefault = false)
        instance.answer = { provider(it) ?: if (it.method == "DELETE" && it.query == "permanent=true") instance.error(409, "It has records") else null }
        val id = c.remoteWallets.regenerateLncurl(old)
        assertEquals("REVOKED" to "Coffee (dead)", instance.remoteWallets.first { it.id == "old" }.let { it.status to it.name })
        assertEquals("Coffee", instance.remoteWallets.first { it.id == id }.name)
    }

    @Test fun aWalletFromAnotherProviderIsMintedHereAndTaggedAsDisposable() = onInstance { c ->
        mints()
        val w = c.remoteWallets.createLncurl(instance.url, name = null, isDefault = false)
        assertEquals("localhost" to instance.url, w.name to w.lncurlServerUrl)
        assertTrue(w.isLncurl)
        assertTrue(instance.requests.none { it.path == "/api/remote-wallets/lncurl" })
        assertEquals("localhost 2", c.remoteWallets.createLncurl(instance.url, name = null, isDefault = false).name)
    }

    // Another device took the name between the list and the create.
    @Test fun aNameTakenMeanwhileGetsTheNextNumberAndAnyOtherRefusalIsKept() = onInstance { c ->
        val tried = mutableListOf<String>()
        assertEquals("Main 3", c.remoteWallets.withFreeName("Main") { n -> tried += n; if (n == "Main 2") throw ApiException(409, "taken") else n })
        assertEquals(listOf("Main 2", "Main 3"), tried)
        assertEquals(500, runCatching { c.remoteWallets.withFreeName("Main") { throw ApiException(500, "no") } }.exceptionOrNull().let { (it as ApiException).status })
    }

    @Test fun aListForAnAccountThatLeftIsDropped() = onInstance { c ->
        val asked = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        instance.answer = { if (it.path == "/api/remote-wallets") { asked.countDown(); go.await(5, java.util.concurrent.TimeUnit.SECONDS); null } else null }
        val list = scope.async { c.remoteWallets.fetch() }
        asked.await(5, java.util.concurrent.TimeUnit.SECONDS)
        c.session.logout()
        go.countDown()
        assertNull(list.await())
        assertNull(c.remoteWallets.cached)
    }

    @Test fun aPrimaryThatCouldNotBeHandedOnStaysAsItWas() = onInstance { c ->
        val list = listOf(w("a", "DISABLED", default = true), w("b"))
        instance.remoteWallets = list
        instance.answer = { if (it.method == "PATCH") instance.error(500, "Not now") else null }
        assertEquals(list, c.remoteWallets.fetch())
        assertFalse("b" in c.prefs.primaryHistory)
        instance.answer = { null }
        assertEquals(listOf("a" to false, "b" to true), c.remoteWallets.fetch()!!.map { it.id to it.isDefault })
        assertEquals("b", c.prefs.primaryHistory.first())
    }
}
