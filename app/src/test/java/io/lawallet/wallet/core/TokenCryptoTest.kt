package io.lawallet.wallet.core

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.sha256
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.Eip1559
import io.lawallet.wallet.core.token.EvmAddress
import io.lawallet.wallet.core.btc.FeeLevel
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.formatGasPrice
import io.lawallet.wallet.core.token.feesPaid
import io.lawallet.wallet.core.token.GasLevel
import io.lawallet.wallet.core.token.Rlp
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TronAddress
import io.lawallet.wallet.core.token.TronTx
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.keccak256
import io.lawallet.wallet.core.token.formatNative
import io.lawallet.wallet.core.token.TokenTarget
import io.lawallet.wallet.core.token.parseTokenTarget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.lawallet.wallet.core.token.parseNative
import java.math.BigInteger

class TokenCryptoTest {
    private val abandon = ("abandon ".repeat(11) + "about").split(" ")

    @Test fun keccak() {
        assertEquals("c5d2460186f7233c927e7db2dcc703c0e500b653ca82273b7bfad8045d85a470", keccak256(ByteArray(0)).toHex())
        // The ERC-20 Transfer event topic.
        assertEquals("ddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef", keccak256("Transfer(address,address,uint256)".toByteArray()).toHex())
        assertEquals("a9059cbb", keccak256("transfer(address,uint256)".toByteArray()).toHex().take(8))
    }

    @Test fun eip55() {
        for (a in listOf("0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed", "0xfB6916095ca1df60bB79Ce92cE3Ea74c37c5d359",
            "0xdbF03B407c01E7cD3CBea99509d93f8DDDC8C6FB", "0xD1220A0cf47c7B9Be7A2E6BA89F429762e7b9aDb")) {
            assertEquals(a, EvmAddress.checksum(a.substring(2)))
            assertTrue(EvmAddress.decode(a) != null)
        }
        assertTrue(EvmAddress.decode("0x5aaeb6053f3e94c9b9a09f33669435e7ef1beaed") != null)
        assertNull(EvmAddress.decode("0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAeD")) // one letter's case flipped
        assertNull(EvmAddress.decode("0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeA"))
    }

    @Test fun rlp() {
        assertEquals("83646f67", Rlp.bytes("dog".toByteArray()).toHex())
        assertEquals("c88363617483646f67", Rlp.list(Rlp.bytes("cat".toByteArray()), Rlp.bytes("dog".toByteArray())).toHex())
        assertEquals("80", Rlp.int(0).toHex())
        assertEquals("0f", Rlp.int(15).toHex())
        assertEquals("820400", Rlp.int(1024).toHex())
        assertEquals("c0", Rlp.list().toHex())
        val lorem = "Lorem ipsum dolor sit amet, consectetur adipisicing elit".toByteArray()
        assertEquals("b838" + lorem.toHex(), Rlp.bytes(lorem).toHex())
    }

    @Test fun derivesKnownAddresses() {
        // The well-known "abandon … about" account 0 on Ethereum (MetaMask, Trust, Ledger agree).
        val evm = TokenKeys.derive(abandon, null, TokenNetwork.POLYGON)
        assertEquals("1ab42cc412b618bdea3a599e3c9bae199ebf030895b039e9db1e30dafb12b727", evm.toHex())
        assertEquals("0x9858EfFD232B4033E47d90003D41EC34EcaEda94", EvmAddress.fromPub(TokenKeys.publicKey(evm)))
        // Tron uses its own coin type, so a different key and address for the same phrase.
        val tron = TokenKeys.derive(abandon, null, TokenNetwork.TRON)
        assertTrue(!tron.contentEquals(evm))
        assertTrue(TronAddress.fromPub(TokenKeys.publicKey(tron)).startsWith("T"))
    }

    @Test fun tronAddressCodec() {
        // TronWeb's documented key/address pair.
        val priv = "da146374a75310b9666e834ee4ad0866d6f4035967bfc76217c5a495fff9f0d0".hexToBytes()
        val addr = TronAddress.fromPub(TokenKeys.publicKey(priv))
        assertEquals("TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY", addr)
        assertEquals("41928c9af0651632157ef27a2cf17ca72c575a4d21", TronAddress.decode(addr)!!.toHex())
        assertNull(TronAddress.decode("TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZZ"))
        assertEquals("41a614f803b6fd780986a42c78ec9c7f77e6ded13c", TronAddress.decode(TokenNetwork.TRON.contract)!!.toHex())
    }

    @Test fun parsesPrivateKeys() {
        assertTrue(TokenKeys.parsePrivate("0x1ab42cc412b618bdea3a599e3c9bae199ebf030895b039e9db1e30dafb12b727") != null)
        assertNull(TokenKeys.parsePrivate("00".repeat(32)))
        assertNull(TokenKeys.parsePrivate("1ab42c"))
    }

    @Test fun signsRecoverably() {
        val priv = TokenKeys.derive(abandon, null, TokenNetwork.POLYGON)
        val hash = sha256("x".toByteArray())
        val (sig, recid) = TokenKeys.sign(hash, priv)
        assertArrayEquals(TokenKeys.publicKey(priv), Secp256k1.ecdsaRecover(sig, hash, recid))
    }

    @Test fun eip1559RecoversSender() {
        val priv = TokenKeys.derive(abandon, null, TokenNetwork.POLYGON)
        val to = EvmAddress.decode(TokenNetwork.POLYGON.contract)!!
        val tx = Eip1559(137, 5, BigInteger.valueOf(30_000_000_000), BigInteger.valueOf(100_000_000_000), 78_000, to, byteArrayOf(1, 2))
        val raw = tx.sign(priv)
        assertEquals(2, raw[0].toInt())
        // The signature (last three fields) recovers the sender from the signing hash.
        val hash = tx.signingHash()
        val s = raw.copyOfRange(raw.size - 32, raw.size)
        val r = raw.copyOfRange(raw.size - 33 - 32, raw.size - 33)
        val v = raw[raw.size - 33 - 32 - 2].toInt().let { if (it == 0x80.toByte().toInt()) 0 else it }
        val pub = Secp256k1.ecdsaRecover(r + s, hash, v)
        assertEquals("0x9858EfFD232B4033E47d90003D41EC34EcaEda94", EvmAddress.fromPub(pub))
    }

    @Test fun tronTransactionLayout() {
        val owner = TronAddress.decode("TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY")!!
        val contract = TronAddress.decode(TokenNetwork.TRON.contract)!!
        val blockId = "0000000003b5bb3e1f5fd1e9a8d3e7c1f6bfb6c49e0e1a40f5d1b7c0d5d0a9b1".hexToBytes()
        val raw = TronTx.raw(owner, contract, byteArrayOf(9), blockNum = 0x03b5bb3e, blockId = blockId, expiration = 1_700_000_060_000, timestamp = 1_700_000_000_000, feeLimit = 30_000_000)
        // ref_block_bytes = the block number's bytes 6..8, ref_block_hash = the id's bytes 8..16.
        assertEquals("0a02bb3e2208" + blockId.copyOfRange(8, 16).toHex(), raw.copyOfRange(0, 14).toHex())
        assertEquals(sha256(raw).toHex(), TronTx.txid(raw))
        val signed = TronTx.signed(raw, "da146374a75310b9666e834ee4ad0866d6f4035967bfc76217c5a495fff9f0d0".hexToBytes())
        assertTrue(signed.toHex().contains(raw.toHex()))
        assertTrue(signed[signed.size - 1].toInt() in 27..28)
    }

    @Test fun tronTrxTransferLayout() {
        val owner = TronAddress.decode("TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY")!!
        val to = TronAddress.decode(TokenNetwork.TRON.contract)!!
        val raw = TronTx.rawTransfer(owner, to, 1_500_000, blockNum = 1, blockId = ByteArray(32), expiration = 2, timestamp = 1)
        // contract { type: TransferContract (1), parameter: Any { type_url, TransferContract { owner, to, amount } } }
        val hex = raw.toHex()
        assertTrue(hex.contains("type.googleapis.com/protocol.TransferContract".toByteArray().toHex()))
        assertTrue(hex.contains("0a15" + owner.toHex() + "1215" + to.toHex() + "18e0c65b"))
        assertTrue(!hex.contains("9001")) // no fee_limit (field 18)
    }

    @Test fun nativeQuoteNeedsTheValueAndTheFee() {
        val q = io.lawallet.wallet.core.token.Quote("a", "b", 0, BigInteger.TEN, BigInteger.valueOf(100), value = BigInteger.valueOf(90))
        assertTrue(q.enough)
        assertEquals(BigInteger.ONE, q.copy(value = BigInteger.valueOf(91)).missing)
        assertEquals(BigInteger.valueOf(1_500_000_000_000_000_000), TokenNetwork.POLYGON.parseNative("1.5"))
        assertEquals(null, TokenNetwork.TRON.parseNative("0.0000001"))
    }

    @Test fun transfersLeft() {
        val tron = FeeModel(BigInteger.valueOf(6_850_000)) // 6.85 TRX a transfer
        assertEquals(0, tron.transfersLeft(BigInteger.ZERO))
        assertEquals(0, tron.transfersLeft(BigInteger.valueOf(6_849_999)))
        assertEquals(3, tron.transfersLeft(BigInteger.valueOf(23_500_000)))
        assertEquals(5, tron.copy(free = 2).transfersLeft(BigInteger.valueOf(23_500_000)))
        assertEquals(FeeModel.MANY, FeeModel(BigInteger.ONE).transfersLeft(BigInteger.TEN.pow(30)))
    }

    @Test fun gasMeterLevels() {
        assertEquals(listOf(GasLevel.EMPTY, GasLevel.LOW, GasLevel.LOW, GasLevel.MEDIUM, GasLevel.MEDIUM, GasLevel.HIGH, GasLevel.HIGH),
            listOf(0, 1, 4, 5, 16, 17, FeeModel.MANY).map { GasLevel.of(it) })
        assertEquals("62.4 gwei", TokenNetwork.POLYGON.formatGasPrice(BigInteger.valueOf(62_400_000_000)))
        assertEquals("1.25 gwei", TokenNetwork.POLYGON.formatGasPrice(BigInteger.valueOf(1_250_000_000)))
    }

    @Test fun feeMarketLevels() {
        assertEquals(
            listOf(FeeLevel.LOW, FeeLevel.LOW, FeeLevel.MEDIUM, FeeLevel.MEDIUM, FeeLevel.HIGH, FeeLevel.HIGH, FeeLevel.ULTRA),
            listOf(1.0, 5.9, 6.0, 14.9, 15.0, 40.0, 40.1).map { FeeLevel.of(it) },
        )
    }

    @Test fun feesPaidCountsSettledSendsWithAKnownFee() {
        val txs = listOf(
            TokenTx("in", 5, "x", 0, fee = "999"),
            TokenTx("sent", -5, "x", 0, fee = "6850000"),
            TokenTx("failed", -5, "x", 0, TxState.FAILED, fee = "3000000"),
            TokenTx("pending", -5, "x", 0, TxState.PENDING, fee = "7000000"),
            TokenTx("imported", -5, "x", 0),
        )
        assertEquals(BigInteger.valueOf(9_850_000) to 2, feesPaid(txs))
    }

    @Test fun amounts() {
        assertEquals("12.50", Usdt.format(12_500_000))
        assertEquals("0.000001", Usdt.format(1))
        assertEquals(12_500_000L, Usdt.parse("12.5"))
        assertEquals(12_500_000L, Usdt.parse("12,50"))
        assertNull(Usdt.parse("1.0000001"))
        assertNull(Usdt.parse("-1"))
        assertEquals("0.0123", TokenNetwork.POLYGON.formatNative(BigInteger("12345678900000000")))
        assertEquals("23.5", TokenNetwork.TRON.formatNative(BigInteger.valueOf(23_500_000)))
        assertEquals("0", TokenNetwork.TRON.formatNative(BigInteger.ZERO))
    }

    @Test fun parsesPaymentTargets() {
        val tron = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY"
        val evm = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"
        assertEquals(TokenTarget(TokenNetwork.TRON, tron), parseTokenTarget(" $tron "))
        assertEquals(TokenTarget(TokenNetwork.TRON, tron), parseTokenTarget("tron:$tron?amount=5"))
        assertEquals(TokenTarget(TokenNetwork.POLYGON, evm), parseTokenTarget(evm))
        assertEquals(TokenTarget(TokenNetwork.POLYGON, evm), parseTokenTarget("ethereum:$evm@137"))
        // An exchange's ERC-20 deposit link: the token contract, then the recipient and amount in base units.
        val usdt = TokenNetwork.POLYGON.contract
        assertEquals(TokenTarget(TokenNetwork.POLYGON, evm, 12_500_000), parseTokenTarget("ethereum:$usdt@137/transfer?address=$evm&uint256=1.25e7"))
        // Another token, another chain, a broken checksum: not ours to pay.
        assertNull(parseTokenTarget("ethereum:0x0000000000000000000000000000000000000001@137/transfer?address=$evm&uint256=1"))
        assertNull(parseTokenTarget("ethereum:$evm@1"))
        assertNull(parseTokenTarget(evm.replace("Ef", "eF")))
        assertNull(parseTokenTarget("TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZz"))
    }
}
