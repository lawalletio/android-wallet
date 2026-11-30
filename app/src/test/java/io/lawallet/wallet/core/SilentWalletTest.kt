package io.lawallet.wallet.core

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.Taproot
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The receiving and spending side of silent payment wallets, against BIP-352's and BIP-341's own test vectors. */
class SilentWalletTest {
    // BIP-352 send_and_receive_test_vectors.json, "Simple send: two inputs" and its siblings: this recipient.
    private val scan = "0f694e068028a717f8af6b9411f9a133dd3565258714cc226594b34db90c1f2c".hexToBytes()
    private val spend = "9d6ad855ce3417ef84e836892e5a56392bfba05fa5d97ccea30e266f540e08b3".hexToBytes()
    private val keys = SilentPayment.Keys(scan, Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(spend)), spend, Chain.MAINNET)

    private fun found(k: SilentPayment.Keys, tweak: String, vararg outputs: String) =
        SilentPayment.scan(k, tweak.hexToBytes(), outputs.mapIndexed { i, x -> i to x.hexToBytes() }).associate { it.vout to it.tweak.toHex() }

    @Test fun addressFromKeys() {
        assertEquals("sp1qqgste7k9hx0qftg6qmwlkqtwuy6cycyavzmzj85c6qdfhjdpdjtdgqjuexzk6murw56suy3e0rd2cgqvycxttddwsvgxe2usfpxumr70xc9pkqwv", keys.address())
    }

    @Test fun findsAPayment() {
        // "Simple send: two inputs": the one output, and the tweak its private key adds to the spend key.
        assertEquals(mapOf(0 to "f438b40179a3c4262de12986c0e6cce0634007cdc79c1dcd3e20b9ebc2e7eef6"),
            found(keys, "024ac253c216532e961988e2a8ce266a447c894c781e52ef6cee902361db960004", "3e9fce73d4e77a4809908e3c3a2e54ee147b9312dc5044a193d1fc85de46e3c1"))
        // An unrelated output next to it is left alone.
        assertEquals(setOf(1), found(keys, "024ac253c216532e961988e2a8ce266a447c894c781e52ef6cee902361db960004",
            "782eeb913431ca6e9b8c2fd80a5f72ed2024ef72a3c6fb10263c379937323338", "3e9fce73d4e77a4809908e3c3a2e54ee147b9312dc5044a193d1fc85de46e3c1").keys)
    }

    @Test fun findsTwoPaymentsInOneTransaction() {
        // "Multiple outputs: multiple outputs, same recipient": k = 0 and k = 1, whichever order they're in.
        assertEquals(
            mapOf(1 to "d97e442d110c0bdd31161a7bb6e7862e038d02a09b1484dfbb463f2e0f7c9230", 0 to "33ce085c3c11eaad13694aae3c20301a6c83382ec89a7cde96c6799e2f88805a"),
            found(keys, "0314bec14463d6c0181083d607fecfba67bb83f95915f6f247975ec566d5642ee8",
                "f207162b1a7abc51c42017bef055e9ec1efc3d3567cb720357e2b84325db33ac", "e976a58fbd38aeb4e6093d4df02e9c1de0c4513ae0c588cef68cda5b2f8834ca"),
        )
    }

    @Test fun findsOurChange() {
        // "Single recipient: use silent payments for sender change": the change label (m = 0).
        val s = "11b7a82e06ca2648d5fded2366478078ec4fc9dc1d8ff487518226f229d768fd".hexToBytes()
        val d = "b8f87388cbb41934c50daca018901b00070a5ff6cc25a7e9e716a9d5b9e4d664".hexToBytes()
        val k = SilentPayment.Keys(s, Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(d)), d, Chain.MAINNET)
        assertEquals("sp1qqw6vczcfpdh5nf5y2ky99kmqae0tr30hgdfg88parz50cp80wd2wqqauj52ymtc4xdkmx3tgyhrsemg2g3303xk2gtzfy8h8ejet8fz8jcw23zua", k.address())
        assertEquals(mapOf(0 to "80cd767ed20bd0bb7d8ea5e803f8c381293a62e8a073cf46fb0081da46e64e1f"),
            found(k, "0314bec14463d6c0181083d607fecfba67bb83f95915f6f247975ec566d5642ee8",
                "be368e28979d950245d742891ae6064020ba548c1e2e65a639a8bb0675d95cff", "f207162b1a7abc51c42017bef055e9ec1efc3d3567cb720357e2b84325db33ac"))
        // The change address is the vector's label-0 address, and what we'd pay it is found as ours.
        assertEquals("sp1qqw6vczcfpdh5nf5y2ky99kmqae0tr30hgdfg88parz50cp80wd2wqqlv6saelkk5snl4wfutyxrchpzzwm8rjp3z6q7apna59z9huq4x754e5atr",
            SilentPayment.parse("sp1qqw6vczcfpdh5nf5y2ky99kmqae0tr30hgdfg88parz50cp80wd2wqqlv6saelkk5snl4wfutyxrchpzzwm8rjp3z6q7apna59z9huq4x754e5atr")!!
                .let { a -> if (a.spend.contentEquals(k.change.spend)) "sp1qqw6vczcfpdh5nf5y2ky99kmqae0tr30hgdfg88parz50cp80wd2wqqlv6saelkk5snl4wfutyxrchpzzwm8rjp3z6q7apna59z9huq4x754e5atr" else "different" })
    }

    @Test fun aSendOfOursIsFoundFromItsOwnInputs() {
        // What we pay ourselves (change) from our inputs is found with the tweak computed from the same inputs.
        val input = SilentPayment.Input("f4184fc596403b9d638783cf57adfe4c75c605f6356fbc91338530e9831e9e16", 0, spend, taproot = true)
        val out = SilentPayment.outputKey(keys.change, listOf(input))
        val got = SilentPayment.scan(keys, SilentPayment.tweakKey(listOf(input)), listOf(0 to out)).single()
        val priv = SilentPayment.outputPrivate(keys, got.tweak)
        assertEquals(out.toHex(), Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(priv)).copyOfRange(1, 33).toHex())
    }

    @Test fun keysRoundTripAsBip392() {
        val watch = SilentPayment.parseKeys(keys.export())!!
        assertTrue(watch.export().startsWith("spscan1q"))
        assertEquals(keys.address(), watch.address())
        assertNull(watch.spend)
        val full = SilentPayment.parseKeys("sp(" + keys.export(spending = true) + ")")!!
        assertEquals(spend.toHex(), full.spend!!.toHex())
        assertNull(SilentPayment.parseKeys(keys.export().dropLast(1) + "q"))
        assertNull(SilentPayment.parseKeys(keys.address()))
        val signet = SilentPayment.Keys(scan, keys.spendPub, null, Chain.SIGNET)
        assertTrue(signet.export().startsWith("tspscan1q"))
        assertEquals(Chain.SIGNET, SilentPayment.parseKeys(signet.export())!!.chain)
        assertTrue(signet.address().startsWith("tsp1q"))
    }

    @Test fun keysFromASeedFollowBip352Paths() {
        val abandon = ("abandon ".repeat(11) + "about").split(" ")
        val k = Descriptors.secretKey(abandon, null, Chain.MAINNET).use { SilentPayment.keys(it, Chain.MAINNET) }
        // Same phrase, same keys; signet derives on coin type 1, so other keys.
        assertEquals(k.address(), Descriptors.secretKey(abandon, null, Chain.MAINNET).use { SilentPayment.keys(it, Chain.MAINNET) }.address())
        assertTrue(k.address() != Descriptors.secretKey(abandon, null, Chain.SIGNET).use { SilentPayment.keys(it, Chain.SIGNET) }.address().replaceFirst("tsp", "sp"))
        assertEquals(k.spendPub.toHex(), Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(k.spend!!)).toHex())
    }

    // BIP-341 wallet-test-vectors.json, keyPathSpending: the transaction and the coins it spends.
    private val unsigned = "02000000097de20cbff686da83a54981d2b9bab3586f4ca7e48f57f5b55963115f3b334e9c010000000000000000d7b7cab57b1393ace2d064f4d4a2cb8af6def61273e127517d44759b6dafdd990000000000fffffffff8e1f583384333689228c5d28eac13366be082dc57441760d957275419a418420000000000fffffffff0689180aa63b30cb162a73c6d2a38b7eeda2a83ece74310fda0843ad604853b0100000000feffffffaa5202bdf6d8ccd2ee0f0202afbbb7461d9264a25e5bfd3c5a52ee1239e0ba6c0000000000feffffff956149bdc66faa968eb2be2d2faa29718acbfe3941215893a2a3446d32acd050000000000000000000e664b9773b88c09c32cb70a2a3e4da0ced63b7ba3b22f848531bbb1d5d5f4c94010000000000000000e9aa6b8e6c9de67619e6a3924ae25696bb7b694bb677a632a74ef7eadfd4eabf0000000000ffffffffa778eb6a263dc090464cd125c466b5a99667720b1c110468831d058aa1b82af10100000000ffffffff0200ca9a3b000000001976a91406afd46bcdfd22ef94ac122aa11f241244a37ecc88ac807840cb0000000020ac9a87f5594be208f8532db38cff670c450ed2fea8fcdefcc9a663f78bab962b0065cd1d"
    private val spent = listOf(
        "512053a1f6e454df1aa2776a2814a721372d6258050de330b3c6d10ee8f4e0dda343" to 420000000L,
        "5120147c9c57132f6e7ecddba9800bb0c4449251c92a1e60371ee77557b6620f3ea3" to 462000000L,
        "76a914751e76e8199196d454941c45d1b3a323f1433bd688ac" to 294000000L,
        "5120e4d810fd50586274face62b8a807eb9719cef49c04177cc6b76a9a4251d5450e" to 504000000L,
        "512091b64d5324723a985170e4dc5a0f84c041804f2cd12660fa5dec09fc21783605" to 630000000L,
        "00147dd65592d0ab2fe0d0257d571abf032cd9db93dc" to 378000000L,
        "512075169f4001aa68f15bbed28b218df1d0a62cbbcf1188c6665110c293c907b831" to 672000000L,
        "5120712447206d7a5238acc7ff53fbe94a3b64539ad291c7cdbc490b7577e4b17df5" to 546000000L,
        "512077e30a5522dd9f894c3f8b8bd4c4b2cf82ca7da8a3ea6a239655c39c050ab220" to 588000000L,
    ).map { (s, v) -> RawTx.Out(v, s.hexToBytes()) }

    @Test fun parsesAndReserialisesATransaction() {
        val tx = RawTx.parse(unsigned.hexToBytes())
        assertEquals(9, tx.inputs.size)
        assertEquals(unsigned, tx.serialize().toHex())
    }

    @Test fun bip341KeyPathSighash() {
        val tx = RawTx.parse(unsigned.hexToBytes())
        assertEquals("4f900a0bae3f1446fd48490c2958b5a023228f01661cda3496a11da502a7f7ef", Taproot.sighash(tx, 4, spent, 0x00).toHex())
        assertEquals("bf013ea93474aa67815b1b6cc441d23b64fa310911d991e713cd34c7f5d46669", Taproot.sighash(tx, 3, spent, 0x01).toHex())
        assertEquals("2514a6272f85cfa0f45eb907fcb0d121b808ed37c6ea160a5a9046ed5526d555", Taproot.sighash(tx, 0, spent, 0x03).toHex())
        assertEquals("325a644af47e8a5a2591cda0ab0723978537318f10e6a63d4eed783b96a71a4d", Taproot.sighash(tx, 1, spent, 0x83).toHex())
    }
}
