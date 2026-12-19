package io.lawallet.wallet.core.btc

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.sha256
import io.lawallet.wallet.core.nostr.toHex
import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * SHRINCSnet's quantum-resistant outputs (P2MR: `OP_2 <merkle root>`, `tb1z…`, no key path), as LaWallet uses them.
 * A wallet is one address committing to two leaves: one holding its SHRINCS key, the only one we ever spend through,
 * and a second one (a one-leaf tree is anyone-can-spend or non-standard), never spent. Which leaf holds the SHRINCS key
 * is the wallet's [Kind]: the two soft-fork proposals SHRINCSnet runs side by side, Waystone and HashCover.
 * Spec: shrincsnet/bitcoin-dev doc/p2mr-pqc.md (branch hashcover) and shrincsnet.com/llms-full.txt; the proposals:
 * Waystone, delvingbitcoin.org/t/3789 (17 Dec 2026), and HashCover's bip-checkshrincs (bitcoin-hashcover/bips).
 * The SHRINCS (and P-521 key) maths is native (native/shrincs-ffi); everything else, sighash included, is here.
 */
object P2mr {
    /** Unbalanced FXMSS depth: depth + 1 = 65 stateful (small) signatures, then stateless (5777-byte) ones. */
    const val DEPTH = 64
    const val SIGHASH_ALL = 0x01
    const val LEAF_PQC = 0xc2
    const val LEAF_TAPSCRIPT = 0xc0
    const val LEAF_ECC = 0xc4
    /** The `key_version` of a SHRINCS key in a 0xc2 leaf's signature message, and its typed-key prefix. */
    const val KEY_SHRINCS = 0x01
    /** The `key_version` of an `OP_CHECKSHRINCS` signature message (bip-checkshrincs). */
    const val KEY_CHECKSHRINCS = 0x03
    private const val OP_CHECKSIG = 0xac.toByte()
    private const val OP_CHECKSHRINCS = 0xd2.toByte()

    /**
     * The proposal a wallet's SHRINCS leaf follows.
     * - [WAYSTONE]: Waystone (formerly "Design for a Bitcoin cryptography upgrade"; active from height 1),
     *   as SHRINCSnet runs it: a PQC leaf (0xc2) with a typed SHRINCS key and `OP_CHECKSIG`, beside an ECC leaf (0xc4)
     *   with a P-521 + secp256k1 key, as wallet.shrincsnet.com makes them. No Tripwire: the proposal dropped it and the
     *   node removed it (18 Dec 2026), so nothing can turn the ECC leaf off. Waystone describes one leaf version whose
     *   keys carry a type prefix but fixes no numbers yet; until SHRINCSnet's node does, we follow its 0xc2/0xc4 (a leaf
     *   of any other version would be anyone-can-spend there).
     * - [HASHCOVER]: HashCover (active from height 1850): BIP-342 tapscript leaves (0xc0), the SHRINCS key with
     *   `OP_CHECKSHRINCS`, beside a secp256k1 `OP_CHECKSIG` leaf. No P-521 at all.
     */
    enum class Kind { WAYSTONE, HASHCOVER }

    /** A spend path a P2MR output commits to. */
    class Leaf(val version: Int, val script: ByteArray) {
        val hash: ByteArray by lazy { tagged("TapLeaf", byteArrayOf(version.toByte()) + RawTx.scriptBytes(script)) }
    }

    /** An address: SHRINCS public key [shrincs] (48 bytes) in the [kind]'s leaf, beside the leaf hashed [sibling] (never spent). */
    class Tree(val shrincs: ByteArray, val sibling: ByteArray, val kind: Kind = Kind.WAYSTONE) {
        init { require(shrincs.size == 48 && sibling.size == 32) }
        /** The leaf we sign through. */
        val spend = when (kind) {
            Kind.WAYSTONE -> Leaf(LEAF_PQC, push(byteArrayOf(KEY_SHRINCS.toByte()) + shrincs) + OP_CHECKSIG)
            Kind.HASHCOVER -> Leaf(LEAF_TAPSCRIPT, push(shrincs) + OP_CHECKSHRINCS)
        }
        val root: ByteArray = branch(spend.hash, sibling)
        /** The output script: OP_2 <root>. */
        val script: ByteArray = byteArrayOf(0x52, 0x20) + root
        /** Spending through [spend]: its leaf version (odd: no parity bit here) and the one sibling hash. */
        val control: ByteArray = byteArrayOf((spend.version or 1).toByte()) + sibling
        /** The signature message's `key_version`. */
        val keyVersion get() = if (kind == Kind.HASHCOVER) KEY_CHECKSHRINCS else KEY_SHRINCS
        /**
         * The hash type signed: SIGHASH_ALL, written after the signature, in a 0xc2 leaf (where it's mandatory);
         * SIGHASH_DEFAULT (nothing written, all signed) under HashCover, as its own spends on SHRINCSnet do.
         */
        val hashType get() = if (kind == Kind.HASHCOVER) Taproot.DEFAULT else SIGHASH_ALL
        /** Bytes the witness adds after the signature: its hash type, if written. */
        val hashTypeBytes get() = if (hashType == Taproot.DEFAULT) 0 else 1
        /** The SHRINCS context string: empty in a 0xc2 leaf, `bitcoin/tapscript` for `OP_CHECKSHRINCS`. */
        val context: ByteArray get() = if (kind == Kind.HASHCOVER) "bitcoin/tapscript".toByteArray() else ByteArray(0)
        fun address(chain: Chain): String = org.bitcoindevkit.Address.fromScript(org.bitcoindevkit.Script(script), chain.bdk).toString()
    }

    /** `<x-only key> OP_CHECKSIG` in a tapscript (0xc0) leaf. */
    fun secpLeaf(xOnly: ByteArray) = Leaf(LEAF_TAPSCRIPT, push(xOnly) + OP_CHECKSIG)

    /** `<P-521 key [‖ x-only secp256k1 key]> OP_CHECKSIG` in an ECC (0xc4) leaf: a Waystone wallet's second leaf. */
    fun eccLeaf(key: ByteArray) = Leaf(LEAF_ECC, push(key) + OP_CHECKSIG)

    /**
     * What a phrase wallet's keys come from: the SHRINCS seed (48 bytes), the secp256k1 secret key, and the seed of the
     * P-521 key (64 bytes, which bdk_p521 widens to 1024 bits before reducing mod n: see native/shrincs-ffi).
     */
    class Seeds(val shrincs: ByteArray, val secp: ByteArray, val p521: ByteArray) {
        val secpLeaf get() = secpLeaf(Keys.xOnly(secp))
        /** Blocking for [Kind.WAYSTONE] (the P-521 key is computed natively). */
        fun descriptor(shrincsPublic: ByteArray, kind: Kind): String = when (kind) {
            Kind.HASHCOVER -> "mr({checkshrincs(${shrincsPublic.toHex()}),pk(${Keys.xOnly(secp).toHex()})})"
            Kind.WAYSTONE -> "mr({pk_mr(shrincs(${shrincsPublic.toHex()})),pk_mr(p521(${org.shrincs.p521PublicKey(p521).toHex()},${Keys.xOnly(secp).toHex()}))})"
        }
        fun tree(shrincsPublic: ByteArray, kind: Kind) = fromDescriptor(descriptor(shrincsPublic, kind))!!
    }

    /**
     * LaWallet's own derivation (no standard exists: SHRINCS and P-521 keys aren't BIP-32): the BIP-39 seed, then
     * HMAC-SHA512 under domain-separated keys. A phrase restores only in LaWallet, and only as the kind it was made as.
     */
    fun seeds(words: List<String>, passphrase: String?): Seeds {
        val seed = bip39Seed(words, passphrase)
        val shrincs = hmacSha512("LaWallet/SHRINCSnet/shrincs".toByteArray(), seed).copyOf(48)
        val secp = generateSequence(0) { it + 1 }.map { hmacSha512("LaWallet/SHRINCSnet/secp256k1/$it".toByteArray(), seed).copyOf(32) }
            .first { Secp256k1.secKeyVerify(it) }
        return Seeds(shrincs, secp, hmacSha512("LaWallet/SHRINCSnet/p521".toByteArray(), seed))
    }

    /** BIP-39: PBKDF2-HMAC-SHA512(NFKD phrase, "mnemonic" + NFKD passphrase, 2048). */
    fun bip39Seed(words: List<String>, passphrase: String?): ByteArray {
        fun nfkd(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKD).toByteArray()
        return pbkdf2("HmacSHA512", nfkd(words.joinToString(" ")), nfkd("mnemonic" + passphrase.orEmpty()), 2048)
    }

    /** The signature message of input [index] spending [tree]'s SHRINCS leaf: BIP-342's, with the kind's `key_version`. */
    fun sighash(tx: RawTx, index: Int, prevouts: List<RawTx.Out>, tree: Tree): ByteArray =
        Taproot.sighash(tx, index, prevouts, tree.hashType, leaf = tree.spend.hash, keyVersion = tree.keyVersion)

    /** The witness of a spend through the SHRINCS leaf: the signature (and hash type, if written), the leaf, the control block. */
    fun witness(signature: ByteArray, tree: Tree) =
        listOf(if (tree.hashTypeBytes == 0) signature else signature + tree.hashType.toByte(), tree.spend.script, tree.control)

    /** The 0xc2 leaf's SHRINCS key, when [script] is one. */
    fun shrincsKey(script: ByteArray) = script.takeIf { it.size == 51 && it[0] == 0x31.toByte() && it[1] == KEY_SHRINCS.toByte() && it[50] == OP_CHECKSIG }?.copyOfRange(2, 50)

    fun isAddress(s: String) = s.lowercase().startsWith("tb1z")

    /**
     * The tree of a wallet's descriptor; null for anything else (hybrid PQC keys need P-521 signatures, which we don't
     * make). Read:
     * - Waystone: wallet.shrincsnet.com's `mr({pk_mr(shrincs(S)),pk_mr(p521(P[,X]))})` (its "pqc" and "pqc_secp256k1"
     *   kinds, and ours), and the first LaWallet wallets' `mr({pk_mr(shrincs(S)),pk(X)})` (X in a 0xc0 leaf).
     * - HashCover: LaWallet's `mr({checkshrincs(S),pk(X)})`, both in 0xc0 leaves (no standard form exists yet).
     */
    fun fromDescriptor(descriptor: String): Tree? {
        val d = descriptor.trim().substringBefore('#').lowercase()
        HASHCOVER_FORM.matchEntire(d)?.destructured?.let { (s, x) -> return Tree(s.hexToBytes(), secpLeaf(x.hexToBytes()).hash, Kind.HASHCOVER) }
        val (s, p, x, secp) = WAYSTONE_FORM.matchEntire(d)?.destructured ?: return null
        val sibling = if (secp.isNotEmpty()) secpLeaf(secp.hexToBytes()) else eccLeaf(p.hexToBytes() + x.hexToBytes())
        return Tree(s.hexToBytes(), sibling.hash, Kind.WAYSTONE)
    }

    private val WAYSTONE_FORM = Regex("""mr\(\{pk_mr\(shrincs\(([0-9a-f]{96})\)\),(?:pk_mr\(p521\(([0-9a-f]{132})(?:,([0-9a-f]{64}))?\)\)|pk\(([0-9a-f]{64})\))\}\)""")
    private val HASHCOVER_FORM = Regex("""mr\(\{checkshrincs\(([0-9a-f]{96})\),pk\(([0-9a-f]{64})\)\}\)""")

    internal fun push(data: ByteArray): ByteArray = when {
        data.size < 0x4c -> byteArrayOf(data.size.toByte()) + data
        data.size <= 0xff -> byteArrayOf(0x4c, data.size.toByte()) + data
        else -> byteArrayOf(0x4d, (data.size and 0xff).toByte(), (data.size shr 8).toByte()) + data
    }

    /** BIP-341 TapBranch: the two child hashes in lexicographic order. */
    private fun branch(a: ByteArray, b: ByteArray): ByteArray =
        if (compare(a, b) <= 0) tagged("TapBranch", a + b) else tagged("TapBranch", b + a)

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) { val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff); if (c != 0) return c }
        return 0
    }

    fun tagged(tag: String, data: ByteArray): ByteArray = sha256(tag.toByteArray()).let { t -> sha256(t + t + data) }

    private fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA512").apply { init(SecretKeySpec(key, "HmacSHA512")) }.doFinal(data)

    /** PBKDF2 over raw bytes (the JCE's PBEKeySpec takes chars, and Android's providers differ on how they're encoded). */
    fun pbkdf2(alg: String, password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance(alg).apply { init(SecretKeySpec(password, alg)) }
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val t = u.copyOf()
        repeat(iterations - 1) { u = mac.doFinal(u); for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte() }
        return t
    }
}
