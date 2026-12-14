package io.lawallet.wallet.core

import io.lawallet.wallet.core.btc.Faucet
import io.lawallet.wallet.core.nostr.sha256
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaucetTest {
    @Test fun countsLeadingZeroBits() {
        assertEquals(0, Faucet.leadingZeroBits(byteArrayOf(0x80.toByte(), 0)))
        assertEquals(7, Faucet.leadingZeroBits(byteArrayOf(0x01, 0)))
        assertEquals(12, Faucet.leadingZeroBits(byteArrayOf(0, 0x0f)))
        assertEquals(16, Faucet.leadingZeroBits(byteArrayOf(0, 0)))
    }

    @Test fun theNonceMeetsTheChallengesDifficulty() = runBlocking {
        // The faucet's own example: sha256("<challenge>:<nonce>") with at least `bits` leading zero bits.
        val challenge = "5807bfda6b31c917c1339c1deec7b7a7.1797265138.18.dc9e741e6fd4a1dbe122c600e0a4b88d"
        val nonce = Faucet.solve(challenge, 14)
        assertTrue(Faucet.leadingZeroBits(sha256("$challenge:$nonce".toByteArray())) >= 14)
        assertTrue(nonce.length <= 32)
    }
}
