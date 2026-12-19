package io.lawallet.wallet.core

import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.P2mr
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.shrincs.shrincsKeygen
import org.shrincs.shrincsSign
import org.shrincs.shrincsSignatureSize
import org.shrincs.shrincsVerify

class P2mrTest {
    /** A real SHRINCS spend, confirmed on SHRINCSnet (block 2409): one P2MR input spent through its 0xc2 leaf. */
    private val spend = relaxedJson.parseToJsonElement(javaClass.getResource("/shrincsnet/spend.json")!!.readText()).jsonObject
    private val tx = RawTx.parse(spend["hex"]!!.jsonPrimitive.content.hexToBytes())
    private val prevouts = spend["prevouts"]!!.jsonArray.map { RawTx.Out(it.jsonObject["value"]!!.jsonPrimitive.long, it.jsonObject["script"]!!.jsonPrimitive.content.hexToBytes()) }

    @Test fun anOnChainSpendsLeafAndControlBlockRebuildTheOutputItSpends() {
        val (_, script, control) = tx.inputs[0].witness
        val tree = P2mr.Tree(P2mr.shrincsKey(script)!!, control.copyOfRange(1, 33))
        assertArrayEquals(script, tree.spend.script)
        assertArrayEquals(control, tree.control)
        assertArrayEquals(prevouts[0].script, tree.script)
        assertEquals(spend["prevouts"]!!.jsonArray[0].jsonObject["address"]!!.jsonPrimitive.content, tree.address(Chain.SHRINCSNET))
    }

    @Test fun ourSighashIsTheMessageTheOnChainShrincsSignatureSigned() {
        val (sig, script, control) = tx.inputs[0].witness
        val tree = P2mr.Tree(P2mr.shrincsKey(script)!!, control.copyOfRange(1, 33))
        assertEquals(P2mr.SIGHASH_ALL, sig.last().toInt())
        val message = P2mr.sighash(tx, 0, prevouts, tree)
        assertTrue(shrincsVerify(message, sig.copyOf(sig.size - 1), ByteArray(0), tree.shrincs))
        // Anything else (another key_version, the key-path message) isn't.
        assertFalse(shrincsVerify(io.lawallet.wallet.core.btc.Taproot.sighash(tx, 0, prevouts, P2mr.SIGHASH_ALL, tree.spend.hash, 0), sig.copyOf(sig.size - 1), ByteArray(0), tree.shrincs))
        assertEquals(spend["weight"]!!.jsonPrimitive.int, tx.serialize(false).size * 3 + tx.serialize().size)
    }

    @Test fun signsAndVerifiesStatefullyThenStatelessly() {
        val keys = shrincsKeygen(ByteArray(48) { it.toByte() }, P2mr.DEPTH.toUByte())
        assertEquals(48, keys.publicKey.size)
        val msg = ByteArray(32) { 7 }
        val first = shrincsSign(msg, ByteArray(0), keys.secretKey, 0uL)
        assertEquals(548, first.size)
        assertEquals(548u, shrincsSignatureSize(P2mr.DEPTH.toUByte(), 0uL))
        assertTrue(shrincsVerify(msg, first, ByteArray(0), keys.publicKey))
        // Counter 64 is the last stateful leaf; 65 is past the tree: stateless.
        assertEquals(5777u, shrincsSignatureSize(P2mr.DEPTH.toUByte(), 65uL))
        assertEquals(5777u, shrincsSignatureSize(P2mr.DEPTH.toUByte(), null))
        val stateless = shrincsSign(msg, ByteArray(0), keys.secretKey, null)
        assertEquals(5777, stateless.size)
        assertTrue(shrincsVerify(msg, stateless, ByteArray(0), keys.publicKey))
        assertFalse(shrincsVerify(ByteArray(32), stateless, ByteArray(0), keys.publicKey))
    }

    @Test fun bip39SeedMatchesTheStandardVector() {
        // BIP-39 test vector: "abandon … about" with passphrase TREZOR.
        val words = (List(11) { "abandon" } + "about")
        assertEquals(
            "c55257c360c07c72029aebc1b53c05ed0362ada38ead3e3e9efa3708e53495531f09a6987599d18264c1e1c92f2cf141630c7a3c4ab7c81b2f001698e7463b04",
            P2mr.bip39Seed(words, "TREZOR").toHex(),
        )
    }

    @Test fun aPhraseAlwaysMakesTheSameTbzAddressOfEachKind() {
        val words = (List(11) { "abandon" } + "about")
        val seeds = P2mr.seeds(words, null)
        assertEquals(48, seeds.shrincs.size)
        val pk = shrincsKeygen(seeds.shrincs, P2mr.DEPTH.toUByte()).publicKey
        val waystone = seeds.tree(pk, P2mr.Kind.WAYSTONE)
        val hashcover = seeds.tree(pk, P2mr.Kind.HASHCOVER)
        for (tree in listOf(waystone, hashcover)) {
            val address = tree.address(Chain.SHRINCSNET)
            assertTrue(address, address.startsWith("tb1z"))
            assertEquals(address, P2mr.seeds(words, null).tree(pk, tree.kind).address(Chain.SHRINCSNET))
            // Its descriptor is what the wallet keeps: it must read back as the same tree.
            assertEquals(address, P2mr.fromDescriptor(seeds.descriptor(pk, tree.kind))!!.address(Chain.SHRINCSNET))
        }
        // One phrase, two kinds: two addresses.
        assertNotEquals(waystone.address(Chain.SHRINCSNET), hashcover.address(Chain.SHRINCSNET))
        // A passphrase is another wallet.
        assertFalse(seeds.shrincs.contentEquals(P2mr.seeds(words, "x").shrincs))
        // Waystone: typed SHRINCS key in a 0xc2 leaf, beside a P-521 + secp256k1 key in a 0xc4 leaf.
        assertEquals(0xc2, waystone.spend.version)
        assertEquals(0xc3, waystone.control[0].toInt() and 0xff)
        val p521 = org.shrincs.p521PublicKey(seeds.p521)
        assertEquals(66, p521.size)
        assertArrayEquals(P2mr.eccLeaf(p521 + io.lawallet.wallet.core.nostr.Keys.xOnly(seeds.secp)).hash, waystone.sibling)
        // HashCover: `<shrincs> OP_CHECKSHRINCS` and `<x-only> OP_CHECKSIG`, both tapscript (0xc0) leaves.
        assertEquals(0xc0, hashcover.spend.version)
        assertEquals("30" + pk.toHex() + "d2", hashcover.spend.script.toHex())
        assertEquals(0xc1, hashcover.control[0].toInt() and 0xff)
        assertArrayEquals(seeds.secpLeaf.hash, hashcover.sibling)
    }

    @Test fun theFirstWalletsDescriptorStillReadsAsTheSameWaystoneTree() {
        val pk = "ab".repeat(48).hexToBytes()
        val x = "ef".repeat(32)
        val tree = P2mr.fromDescriptor("mr({pk_mr(shrincs(${pk.toHex()})),pk($x)})")!!
        assertEquals(P2mr.Kind.WAYSTONE, tree.kind)
        assertArrayEquals(P2mr.secpLeaf(x.hexToBytes()).hash, tree.sibling)
    }

    @Test fun ourHashCoverSighashAndContextAreWhatAnOnChainOpChecksShrincsSignatureSigned() {
        val hc = relaxedJson.parseToJsonElement(javaClass.getResource("/shrincsnet/hashcover-spend.json")!!.readText()).jsonObject
        val tx = RawTx.parse(hc["hex"]!!.jsonPrimitive.content.hexToBytes())
        val prevouts = hc["prevouts"]!!.jsonArray.map { RawTx.Out(it.jsonObject["value"]!!.jsonPrimitive.long, it.jsonObject["script"]!!.jsonPrimitive.content.hexToBytes()) }
        // Witness: SHRINCS signature (stateless, no hash type byte: SIGHASH_DEFAULT), BIP-340 signature, leaf, control.
        val (sig, _, script, control) = tx.inputs[0].witness
        assertEquals(5777, sig.size)
        val shrincs = script.copyOfRange(35, 83)
        // `<shrincs> OP_CHECKSHRINCS` is a leaf of ours: same key, same tree constants.
        val ours = P2mr.Tree(shrincs, control.copyOfRange(1, 33), P2mr.Kind.HASHCOVER)
        assertEquals(control[0], ours.control[0])
        val leaf = P2mr.Leaf(P2mr.LEAF_TAPSCRIPT, script)
        val message = io.lawallet.wallet.core.btc.Taproot.sighash(tx, 0, prevouts, ours.hashType, leaf.hash, ours.keyVersion)
        assertTrue(shrincsVerify(message, sig, ours.context, shrincs))
        assertFalse(shrincsVerify(message, sig, ByteArray(0), shrincs))
        assertEquals(0, ours.hashTypeBytes)
    }

    @Test fun readsTheWebWalletsDescriptorsAndRefusesHybridOnes() {
        val s = "ab".repeat(48)
        val p = "cd".repeat(66)
        val x = "ef".repeat(32)
        val plain = P2mr.fromDescriptor("mr({pk_mr(shrincs($s)),pk_mr(p521($p))})")
        assertNotNull(plain)
        assertArrayEquals(P2mr.eccLeaf(p.hexToBytes()).hash, plain!!.sibling)
        val withSecp = P2mr.fromDescriptor("mr({pk_mr(shrincs($s)),pk_mr(p521($p,$x))})")
        assertArrayEquals(P2mr.eccLeaf((p + x).hexToBytes()).hash, withSecp!!.sibling)
        // 98-byte key: OP_PUSHDATA1.
        assertEquals(0x4c, P2mr.eccLeaf((p + x).hexToBytes()).script[0].toInt())
        assertNull(P2mr.fromDescriptor("mr({pk_mr(hybrid($s,$p)),pk_mr(p521($p))})"))
    }

    @Test fun tbzRoutesToShrincsnetAndAQuantumWalletPaysAnySignetAddress() {
        val tbz = P2mr.Tree(ByteArray(48), ByteArray(32)).address(Chain.SHRINCSNET)
        assertEquals(Chain.SHRINCSNET, Descriptors.chainOf(tbz))
        assertEquals(Chain.SIGNET, Descriptors.chainOf("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"))
        assertEquals(Chain.SHRINCSNET, Descriptors.chainOf("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", from = Chain.SHRINCSNET))
    }
}
