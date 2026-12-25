package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.token.TokenNetwork
import org.junit.Assert.assertEquals
import org.junit.Test

/** The amounts of a swap's form, typed in any of the user's currencies. */
class ConvertAmountTest {
    private val rates = mapOf("USD" to 97_123.45, "ARS" to 145_685_175.0)
    private val usdt = Rail.usdt(TokenNetwork.TRON)

    @Test fun eachSideReadsEveryCurrency() {
        assertEquals(20_000L, Rail.Lightning.typed("20000", "SAT", rates))
        assertEquals(20_593L, Rail.Onchain.typed("20.00", "USD", rates)) // up to the sat, like every amount screen
        assertEquals(19_700_000L, usdt.typed("19.70", "USDT", rates))
        assertEquals(20_000_000L, usdt.typed("30000.00", "ARS", rates))
        assertEquals(10_000L, usdt.typed("1", "SAT", rates)) // never under a cent
        assertEquals(0L, usdt.typed("0", "USDT", rates))
        // Without a rate there is no amount, not a wrong one.
        assertEquals(0L, Rail.Lightning.typed("20.00", "USD", null))
        assertEquals(0L, usdt.typed("20000", "SAT", null))
    }

    /** 9.999999 to land never reads as 10, nor 10.000001 to send as 10. */
    @Test fun centsNeverPromiseMoreNorAskForLess() {
        assertEquals(9_990_000L, usdt.cents(9_999_999))
        assertEquals(10_010_000L, usdt.cents(10_000_001, up = true))
        assertEquals(10_000_000L, usdt.cents(10_000_000, up = true))
        assertEquals(20_593L, Rail.Lightning.cents(20_593, up = true))
    }

    /** Going around the switcher doesn't wear a dollar amount down. */
    @Test fun switchingCurrencyKeepsTheAmount() {
        for (micro in listOf(10_000L, 5_000_000L, 19_700_000L, 48_750_000L, 9_999_990_000L)) for (code in listOf("USDT", "SAT", "ARS"))
            assertEquals("$micro in $code", micro, usdt.typed(usdt.input(micro, code, rates), code, rates))
        assertEquals("48.75", usdt.input(48_753_219, "USDT", rates))
        assertEquals("0", usdt.input(0, "SAT", rates))
    }
}
