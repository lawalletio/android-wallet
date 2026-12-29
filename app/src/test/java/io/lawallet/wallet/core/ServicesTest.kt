package io.lawallet.wallet.core

import io.lawallet.wallet.core.convert.BitcoinVnProvider
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertProvider
import io.lawallet.wallet.core.convert.CowProvider
import io.lawallet.wallet.core.convert.ExolixProvider
import io.lawallet.wallet.core.convert.NearIntentsProvider
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.SatoraProvider
import io.lawallet.wallet.core.token.EvmChain
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.ui.screens.SERVICES
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** What the app tells about each service, against the service itself. Asks for prices only: `SWAP_LIVE=1`. */
class ServicesTest {
    @Test fun liveServicesAreAsTold() = runBlocking {
        assumeTrue(System.getenv("SWAP_LIVE") == "1")
        val http = OkHttpClient()
        val p = TokenNetwork.POLYGON
        val chain = EvmChain(p, p.rpc, http)
        val cow = CowProvider(http, read = { a, d -> chain.read(a, d) }) { _, _ -> error("signs nothing") }
        val live = listOf<ConvertProvider>(NearIntentsProvider(http), ExolixProvider(http), BitcoinVnProvider(http), SatoraProvider(http, cow) { a, d -> chain.read(a, d) }, cow)
        val refused = live.map { l ->
            async {
                val s = SERVICES.getValue(l.id)
                s.pays.flatMap { from -> (s.gets - from).map { from to it } }.mapNotNull { (from, to) ->
                    val said = runCatching { l.quote(from, to, 1) }.fold({ "any amount" }) { e -> (e as? ConvertException)?.takeIf { it.reason == ConvertException.Reason.TOO_SMALL }?.let { "${it.min}..${it.max}" } }
                    // One it does price says how it works.
                    val some = runCatching { l.quote(from, to, if (from.kind == Rail.Kind.USDT) 150_000_000 else 200_000) }.getOrNull()?.also { q ->
                        assertEquals("${l.id} trust", s.trust, q.trust); assertEquals("${l.id} refunds", s.refunds, q.refunds)
                        assertTrue("${l.id} ${from.key} ${to.key}: ${q.etaMinutes} min", q.etaMinutes in s.minutes)
                    }
                    println("LIVE ${l.id} ${from.key} -> ${to.key}: $said")
                    "${l.id} ${from.key} ${to.key}".takeIf { said == null && some == null }
                }
            }
        }.awaitAll().flatten()
        println("LIVE not swapping now: $refused")
        assertTrue("$refused", live.all { l -> refused.count { it.startsWith(l.id) } < SERVICES.getValue(l.id).let { s -> s.pays.sumOf { f -> (s.gets - f).size } } })
    }
}
