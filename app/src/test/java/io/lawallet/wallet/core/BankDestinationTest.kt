package io.lawallet.wallet.core

import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.core.ln.BankDestination.Kind
import io.lawallet.wallet.core.ln.BankDestination.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class BankDestinationTest {
    @Test fun tellsCbuFromAliasFromEverythingElse() {
        assertEquals(Kind.Cbu, BankDestination.kind("0000003100010000000001"))
        assertEquals(Kind.Cbu, BankDestination.kind(" 0000003100010000000001 "))
        assertEquals(Kind.Alias, BankDestination.kind("mi.alias.mp"))
        assertEquals(Kind.Alias, BankDestination.kind("casa-perro-2"))
        assertNull(BankDestination.kind("00000031000100")) // a CBU being typed: no alias lookups on digits
        assertNull(BankDestination.kind("satoshi@lawallet.io"))
        assertNull(BankDestination.kind("ana")) // too short
        assertNull(BankDestination.kind("my_name")) // underscores: a Lightning user, never an alias
        assertNull(BankDestination.kind("a".repeat(21)))
    }

    @Test fun findsAPrintedCbuInCameraText() {
        assertTrue(BankDestination.validCbu("2850590940090418135201"))
        assertFalse(BankDestination.validCbu("2850590940090418135202")) // a misread digit
        assertEquals("2850590940090418135201", BankDestination.findCbu("Banco Macro\nCBU: 2850590940090418135201\nAlias: casa.perro"))
        assertEquals("2850590940090418135201", BankDestination.findCbu("CBU 28505909\n40090418135201")) // wrapped after the first block
        assertEquals("2850590940090418135201", BankDestination.findCbu("CBU 2850-5909 4009-0418-1352-01"))
        assertNull(BankDestination.findCbu("CBU 2850590940090418135202")) // bad check digit
        assertNull(BankDestination.findCbu("12850590940090418135201")) // part of a longer number
        assertNull(BankDestination.findCbu("Total $ 1.234,56"))
    }

    @Test fun personShowsDniCompanyShowsCuit() {
        assertEquals("DNI 12345678", BankDestination.ownerId(BankOwner("F", "27123456784", "Ana")))
        assertEquals("CUIT 30712345671", BankDestination.ownerId(BankOwner("J", "30712345671", "Acme SA")))
        assertNull(BankDestination.ownerId(BankOwner("F", null, "Ana")))
    }

    @Test fun pendingSplitsByPaidAndDeadline() {
        val now = java.time.Instant.parse("2026-11-23T12:00:00Z").toEpochMilli()
        val s = Swap("s", "wapu", status = "PENDING", expiresAt = "2026-11-23T12:05:00Z")
        assertEquals(Phase.Awaiting, BankDestination.phase(s, now))
        assertEquals(Phase.Transferring, BankDestination.phase(s.copy(paidAt = "2026-11-23T12:01:00Z"), now))
        assertEquals(Phase.Expired, BankDestination.phase(s.copy(expiresAt = "2026-11-23T11:59:00Z"), now))
        assertEquals(Phase.Completed, BankDestination.phase(s.copy(status = "COMPLETED"), now))
        assertEquals(Phase.Failed, BankDestination.phase(s.copy(status = "FAILED"), now))
    }

    @Test fun anOnchainTxSentHereIsOnItsWayEvenPastTheDeadline() {
        val now = java.time.Instant.parse("2026-11-23T12:00:00Z").toEpochMilli()
        val s = Swap("s", "bullbitcoin", status = "PENDING", network = "bitcoin", expiresAt = "2026-11-23T11:59:00Z")
        assertEquals(Phase.Expired, BankDestination.phase(s, now))
        assertEquals(Phase.Transferring, BankDestination.phase(s, now, sent = true))
        assertEquals(Phase.Completed, BankDestination.phase(s.copy(status = "COMPLETED"), now, sent = true))
    }

    @Test fun anOnchainOrderIsPaidOnlyWithItsExactAmount() {
        // Made up: BIP-173's test vector address, not anyone's.
        val addr = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val s = Swap("s", "bullbitcoin", amountSats = 12_345, network = "bitcoin", payinAddress = addr, bip21 = "bitcoin:$addr?amount=0.00012345&pj=x")
        assertTrue(BankDestination.exactPayin(s, addr, 12_345))
        assertFalse(BankDestination.exactPayin(s, addr, 12_346)) // a sat more
        assertFalse(BankDestination.exactPayin(s, addr, 12_344)) // a sat less
        assertFalse(BankDestination.exactPayin(s.copy(bip21 = "bitcoin:$addr?amount=0.00012346"), addr, 12_345)) // the order and its URI disagree
        assertFalse(BankDestination.exactPayin(s, "bc1qother", 12_345))
        assertTrue(BankDestination.exactPayin(s.copy(bip21 = null), addr, 12_345))
        assertFalse(BankDestination.exactPayin(s.copy(amountSats = 0), addr, 0))
    }

    @Test fun markupIsHowMuchMoreThanYadio() {
        assertEquals(1.0, BankDestination.markupPct(100_000_000.0, 101_000_000.0)!!, 1e-9) // fewer pesos per BTC: you pay more
        assertEquals(-1.0, BankDestination.markupPct(100_000_000.0, 99_000_000.0)!!, 1e-9)
        assertNull(BankDestination.markupPct(null, 100.0))
        assertNull(BankDestination.markupPct(100.0, null))
        assertNull(BankDestination.markupPct(0.0, 100.0))
        java.util.Locale.setDefault(java.util.Locale.US)
        assertEquals("1%", BankDestination.formatPct(1.0))
        assertEquals("-1%", BankDestination.formatPct(-0.96))
        assertEquals("2%", BankDestination.formatPct(2.04))
        assertEquals("1.5%", BankDestination.formatPct(1.46))
        assertEquals("0%", BankDestination.formatPct(-0.02)) // never "-0%"
    }

    @Test fun rateIsWhatTheInvoiceBought() {
        assertEquals(100_000_000.0, BankDestination.arsPerBtc(Swap("s", "wapu", amountArs = 50_000.0, amountSats = 50_000))!!, 0.001)
        assertNull(BankDestination.arsPerBtc(Swap("s", "wapu", amountSats = 0)))
    }

    // regression: f99004c fix(activity): a delivered cash-out sits at the time the pesos landed
    @Test fun regression_f99004c_deliveredIsTheCompletedOrderLastUpdate() {
        val s = Swap("s", "wapu", status = "COMPLETED", createdAt = "2026-11-23T12:00:00Z", paidAt = "2026-11-23T12:01:00Z", updatedAt = "2026-11-23T12:20:00Z")
        assertEquals(java.time.Instant.parse("2026-11-23T12:20:00Z").toEpochMilli(), BankDestination.deliveredMs(s))
        assertNull(BankDestination.deliveredMs(s.copy(status = "PENDING"))) // paid, pesos not there yet
        assertNull(BankDestination.deliveredMs(s.copy(status = "FAILED")))
        assertNull(BankDestination.deliveredMs(s.copy(updatedAt = null)))
        assertNull(BankDestination.deliveredMs(s.copy(updatedAt = "yesterday")))
    }

    @Test fun aUsdtOrderIsPaidWithItsAmountRoundedUpToTheToken() {
        // Made up: a well-known burn-style address, not anyone's.
        val addr = "0x000000000000000000000000000000000000dEaD"
        val s = Swap("s", "wapu", amountArs = 15_000.0, network = "polygon", payinAddress = addr, amountUsdt = 11.2345675)
        assertEquals(11_234_568L, BankDestination.usdtMicro(s)) // never a fraction of a cent short
        assertEquals(7_130_000L, BankDestination.usdtMicro(s.copy(amountUsdt = 7.13)))
        assertNull(BankDestination.usdtMicro(s.copy(amountUsdt = null)))
        assertTrue(BankDestination.exactUsdtPayin(s, addr.lowercase(), 11_234_568))
        assertFalse(BankDestination.exactUsdtPayin(s, addr, 11_234_567))
        assertFalse(BankDestination.exactUsdtPayin(s, "0x0000000000000000000000000000000000000001", 11_234_568))
        assertEquals(io.lawallet.wallet.core.token.TokenNetwork.POLYGON, s.usdtNetwork)
        assertTrue(s.usdt && !s.onchain)
        assertEquals(15_000 / 11.2345675, BankDestination.arsPerUsdt(s)!!, 1e-9)
    }

    @Test fun aUsdtDepositSeenOnChainIsOnItsWay() {
        val now = java.time.Instant.parse("2026-11-23T12:00:00Z").toEpochMilli()
        val s = Swap("s", "wapu", status = "PENDING", network = "polygon", expiresAt = "2026-11-23T11:59:00Z")
        assertEquals(Phase.Expired, BankDestination.phase(s, now))
        assertEquals(Phase.Transferring, BankDestination.phase(s.copy(payinTx = io.lawallet.wallet.core.api.UsdtPayinTx("0xabc", 7.13, 2)), now))
    }
}
