package io.lawallet.wallet.app

import android.content.SharedPreferences
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.Electrum
import io.lawallet.wallet.core.btc.P2mr
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.ShrincsBackup
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.bitcoindevkit.Address
import org.shrincs.shrincsKeygen
import org.shrincs.shrincsSign
import org.shrincs.shrincsSignatureSize
import org.shrincs.shrincsVerify

/**
 * Sends from SHRINCSnet's quantum-resistant wallets ([P2mr]): one `tb1z…` address each, followed like a watched address
 * (OnchainRepository.syncAddress); this builds, signs (SHRINCS, through the PQC leaf) and broadcasts their payments.
 *
 * SHRINCS is stateful: each small signature uses a one-time leaf that must never sign twice. [counters] records the next
 * one per key, written before the signature is made. A key with no record here (restored from its phrase or a web
 * backup: it may have signed elsewhere) only ever signs statelessly, which is safe but 5777 bytes instead of ~550.
 */
internal class ShrincsRepository(
    private val counters: Counters,
    private val store: OnchainStore,
    private val electrum: (Chain) -> Electrum,
    /** Tests: a wallet's signer without the Keystore (Robolectric has none). Null reads it from [store]. */
    private val signerOf: ((OnchainWallet) -> Signer?)? = null,
) {
    /** A wallet's tree (public: from its descriptor) and SHRINCS secret key (82 bytes). */
    class Signer(val tree: P2mr.Tree, val secret: ByteArray)

    private class Coin(val txid: String, val vout: Int, val value: Long, val height: Int)

    private val lock = Mutex()

    /**
     * Blocking (keygen). A P2MR wallet from a phrase ([P2mr.seeds]). [fresh]: its phrase was just made here, so no one
     * else has signed with it: its signing state starts here, at 0. Otherwise it signs statelessly unless this phone
     * already tracks the key (it was here before).
     */
    fun fromPhrase(name: String, words: List<String>, passphrase: String?, fresh: Boolean, kind: P2mr.Kind): OnchainWallet {
        val seeds = P2mr.seeds(words, passphrase)
        val pk = shrincsKeygen(seeds.shrincs, P2mr.DEPTH.toUByte()).publicKey
        if (fresh) counters.register(pk)
        return OnchainWallet(
            name = name, script = ScriptType.P2MR, words = words.size, passphrase = passphrase != null, backedUp = !fresh,
            chain = Chain.SHRINCSNET, source = seeds.descriptor(pk, kind), address = seeds.tree(pk, kind).address(Chain.SHRINCSNET),
        )
    }

    /** Blocking (keygen). The wallet a wallet.shrincsnet.com backup holds, and the secret to keep; null if it doesn't add up. */
    fun fromWeb(name: String, backup: ShrincsBackup, secrets: ShrincsBackup.Secrets): Pair<OnchainWallet, String>? {
        val tree = P2mr.fromDescriptor(backup.descriptor)?.takeIf { it.address(Chain.SHRINCSNET) == backup.address } ?: return null
        val pk = shrincsKeygen(secrets.seed, secrets.depth.toUByte()).publicKey
        if (!pk.contentEquals(tree.shrincs) || pk.toHex() != backup.shrincsPubkey) return null
        val w = OnchainWallet(name = name, script = ScriptType.P2MR, chain = Chain.SHRINCSNET, source = backup.descriptor, address = backup.address)
        return w to OnchainStore.KEY + webSecret(secrets.seed, secrets.depth)
    }

    /** Stateful signatures [w] can still make, or null when it signs statelessly only. */
    fun signaturesLeft(w: OnchainWallet): Int? = tree(w)?.let { counters.next(it.shrincs) }?.let { (CAPACITY - it).coerceAtLeast(0).toInt() }

    private fun tree(w: OnchainWallet) = w.source?.let(P2mr::fromDescriptor)

    /** Blocking (Keystore, keygen). The keys this phone holds for [w], checked against its tree. */
    private fun signer(w: OnchainWallet): Signer? {
        signerOf?.let { return it(w) }
        val tree = tree(w) ?: return null
        val seed = when {
            w.keyOnly -> store.privateKey(w.id)?.let(::webSeed)
            else -> store.secret(w.id)?.let { (words, pass) -> P2mr.seeds(words, pass).shrincs to P2mr.DEPTH }
        } ?: return null
        val keys = shrincsKeygen(seed.first, seed.second.toUByte())
        return Signer(tree, keys.secretKey).takeIf { keys.publicKey.contentEquals(tree.shrincs) }
    }

    /**
     * Builds (doesn't sign) a payment of [sats] to [address] (null: everything, no change). Coins are taken confirmed
     * first, largest first; change goes back to the wallet's one address. Fees count each input's signature at the size
     * the next counters give it.
     */
    suspend fun draft(w: OnchainWallet, address: String, sats: Long?, satVb: Double): OnchainDraft = withContext(Dispatchers.IO) {
        val tree = tree(w) ?: throw OnchainException(OnchainException.Reason.NO_KEY)
        val e = electrum(w.chain)
        val pay = Address(address, w.chain.bdk).scriptPubkey().toBytes()
        lock.withLock {
            val coins = coins(e, tree).sortedWith(compareBy<Coin> { it.height <= 0 }.thenByDescending { it.value })
            val dust = SilentRepository.dust(pay.size)
            if (sats != null && sats < dust) throw OnchainException(OnchainException.Reason.DUST)
            val next = counters.next(tree.shrincs)
            fun fee(n: Int, outs: List<ByteArray>) = fee(n, next, outs, satVb, tree)
            val chosen = mutableListOf<Coin>()
            var withChange = sats != null
            // ponytail: a flat input cap keeps the worst case (stateless, ~6k WU each) under the 400k WU standard limit;
            // consolidating more coins takes several sends.
            if (sats == null) chosen += coins.take(MAX_INPUTS) else {
                for (c in coins.take(MAX_INPUTS)) {
                    chosen += c
                    if (chosen.sumOf { it.value } >= sats + fee(chosen.size, listOf(pay, tree.script))) break
                }
                val total = chosen.sumOf { it.value }
                if (total - sats - fee(chosen.size, listOf(pay, tree.script)) < SilentRepository.dust(tree.script.size)) {
                    withChange = false
                    if (total < sats + fee(chosen.size, listOf(pay))) throw OnchainException(OnchainException.Reason.NO_FUNDS)
                }
            }
            if (chosen.isEmpty()) throw OnchainException(OnchainException.Reason.NO_FUNDS)
            val total = chosen.sumOf { it.value }
            val amount = sats ?: (total - fee(chosen.size, listOf(pay))).also { if (it < dust) throw OnchainException(OnchainException.Reason.NO_FUNDS) }
            val outs = mutableListOf(RawTx.Out(amount, pay))
            if (withChange) outs += RawTx.Out(total - amount - fee(chosen.size, listOf(pay, tree.script)), tree.script)
            outs.shuffle()
            // Final (no BIP-125 signal): a replacement would need fresh counters, and fee bumps aren't offered here yet.
            val tx = RawTx(2, chosen.map { RawTx.In(it.txid, it.vout, FINAL) }, outs, (e.tip.value ?: 0).toLong())
            OnchainDraft(w.id, PREFIX + (next?.toString() ?: STATELESS) + ":" + tx.serialize().toHex(), address, amount, total - outs.sumOf { it.value }, satVb)
        }
    }

    /** Signs [draft] through the PQC leaf (a counter reserved per input, before signing), checks it, broadcasts; the txid. */
    suspend fun send(w: OnchainWallet, draft: OnchainDraft): String = withContext(Dispatchers.IO) {
        val signer = signer(w) ?: throw OnchainException(OnchainException.Reason.NO_KEY)
        val e = electrum(w.chain)
        lock.withLock {
            val (pricedAt, hex) = draft.psbt.removePrefix(PREFIX).split(':', limit = 2)
            // Its fee was priced for signatures from this counter on; a later one makes them bigger (and the fee short).
            if (pricedAt != (counters.next(signer.tree.shrincs)?.toString() ?: STATELESS)) throw OnchainException(OnchainException.Reason.NOT_READY)
            val tx = RawTx.parse(hex.hexToBytes())
            val byOutpoint = coins(e, signer.tree).associateBy { "${it.txid}:${it.vout}" }
            val prevouts = tx.inputs.map { i -> RawTx.Out((byOutpoint["${i.txid}:${i.vout}"] ?: throw OnchainException(OnchainException.Reason.NO_FUNDS)).value, signer.tree.script) }
            val signed = tx.inputs.indices.fold(tx) { t, i -> t.withWitness(i, P2mr.witness(sign(signer, P2mr.sighash(tx, i, prevouts, signer.tree)), signer.tree)) }
            val txid = e.call("blockchain.transaction.broadcast", JsonArray(listOf(JsonPrimitive(signed.serialize().toHex())))).jsonPrimitive.content
            Trail.add("p2mr", "broadcast ok")
            txid
        }
    }

    /** One SHRINCS signature over [message]: its counter reserved (durably) first, then verified before it's used. */
    private fun sign(signer: Signer, message: ByteArray): ByteArray {
        val counter = counters.reserve(signer.tree.shrincs)
        val sig = shrincsSign(message, signer.tree.context, signer.secret, counter?.toULong())
        check(shrincsVerify(message, sig, signer.tree.context, signer.tree.shrincs)) { "signature didn't verify" }
        return sig
    }

    private suspend fun coins(e: Electrum, tree: P2mr.Tree): List<Coin> =
        e.call("blockchain.scripthash.listunspent", JsonArray(listOf(JsonPrimitive(Descriptors.scripthash(tree.script))))).jsonArray.map {
            val o = it.jsonObject
            Coin(o["tx_hash"]!!.jsonPrimitive.content, o["tx_pos"]!!.jsonPrimitive.int, o["value"]!!.jsonPrimitive.long, o["height"]!!.jsonPrimitive.int)
        }

    /**
     * Each SHRINCS key's next stateful counter, in its own prefs file, kept when a wallet is removed (re-adding it on
     * this phone carries on safely). Written with commit(): on disk before a signature with it exists.
     */
    class Counters(private val sp: SharedPreferences) {
        private fun key(pk: ByteArray) = "next:" + pk.toHex()

        /** A key made on this phone: it starts at 0. Never touches one already recorded. */
        @Synchronized fun register(pk: ByteArray) { if (!sp.contains(key(pk))) check(sp.edit().putLong(key(pk), 0).commit()) }

        /** The next counter, or null when this phone doesn't know the key's state (stateless only). */
        fun next(pk: ByteArray): Long? = key(pk).takeIf(sp::contains)?.let { sp.getLong(it, 0) }

        /** The counter to sign with, recorded as used before it's returned; null: sign statelessly (unknown or exhausted). */
        @Synchronized fun reserve(pk: ByteArray): Long? {
            val n = next(pk) ?: return null
            if (n >= CAPACITY) return null
            check(sp.edit().putLong(key(pk), n + 1).commit()) { "counter not saved" }
            return n
        }
    }

    companion object {
        /** What marks an [OnchainDraft] holding a raw unsigned P2MR transaction (not a PSBT): `p2mrtx:<counter|s>:<hex>`. */
        const val PREFIX = "p2mrtx:"
        /** Stateful signatures a [P2mr.DEPTH] key holds. */
        const val CAPACITY = P2mr.DEPTH + 1L
        private const val STATELESS = "s"
        private const val MAX_INPUTS = 60
        private const val FINAL = 0xfffffffeL

        /** The secret of a wallet imported from a wallet.shrincsnet.com backup: `shrincs:<seed hex>:<depth>`. */
        fun webSecret(seed: ByteArray, depth: Int) = "shrincs:${seed.toHex()}:$depth"
        private fun webSeed(s: String): Pair<ByteArray, Int>? = s.split(':').takeIf { it.size == 3 && it[0] == "shrincs" }?.let { it[1].hexToBytes() to it[2].toInt() }

        /** The fee of a spend of [inputs] coins signed from counter [next] on (null: statelessly), paying [outs]. */
        fun fee(inputs: Int, next: Long?, outs: List<ByteArray>, satVb: Double, tree: P2mr.Tree): Long {
            val sizes = List(inputs) { i -> shrincsSignatureSize(P2mr.DEPTH.toUByte(), next?.let { (it + i).toULong() }).toInt() }
            return kotlin.math.ceil(vsize(sizes, outs, tree) * satVb).toLong()
        }

        /** The virtual size of a spend of [tree]'s SHRINCS leaf whose inputs carry signatures of [sigSizes] bytes. */
        fun vsize(sigSizes: List<Int>, outs: List<ByteArray>, tree: P2mr.Tree): Int = RawTx(
            2, sigSizes.map { RawTx.In("00".repeat(32), 0, FINAL, P2mr.witness(ByteArray(it), tree)) },
            outs.map { RawTx.Out(0, it) }, 0,
        ).vsize
    }
}
