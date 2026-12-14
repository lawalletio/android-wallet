package io.lawallet.wallet.core.btc

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.sha256
import io.lawallet.wallet.core.nostr.toHex
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A transaction as plain bytes, for what BDK can't hold: a silent payment wallet's coins are one-off taproot keys, not
 * a descriptor's, so its sends are built, signed (BIP-341 key path) and serialised here.
 */
class RawTx(val version: Int, val inputs: List<In>, val outputs: List<Out>, val lockTime: Long) {
    /** [txid] as shown (big-endian hex). */
    class In(val txid: String, val vout: Int, val sequence: Long, val witness: List<ByteArray> = emptyList())
    class Out(val value: Long, val script: ByteArray)

    fun serialize(withWitness: Boolean = inputs.any { it.witness.isNotEmpty() }): ByteArray = ByteArrayOutputStream().apply {
        le32(version.toLong())
        if (withWitness) { write(0); write(1) }
        varInt(inputs.size.toLong())
        inputs.forEach { i -> write(i.txid.hexToBytes().reversedArray()); le32(i.vout.toLong()); varInt(0); le32(i.sequence) }
        varInt(outputs.size.toLong())
        outputs.forEach { o -> le64(o.value); bytes(o.script) }
        if (withWitness) inputs.forEach { i -> varInt(i.witness.size.toLong()); i.witness.forEach { bytes(it) } }
        le32(lockTime)
    }.toByteArray()

    val txid get() = sha256(sha256(serialize(false))).reversedArray().toHex()
    /** BIP-141 virtual size of this (signed) transaction. */
    val vsize get() = (serialize(false).size * 3 + serialize().size + 3) / 4

    fun withWitness(index: Int, witness: List<ByteArray>) =
        RawTx(version, inputs.mapIndexed { i, x -> if (i == index) In(x.txid, x.vout, x.sequence, witness) else x }, outputs, lockTime)

    companion object {
        fun parse(bytes: ByteArray): RawTx {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun varInt(): Long = when (val f = b.get().toInt() and 0xff) {
                0xfd -> (b.short.toInt() and 0xffff).toLong()
                0xfe -> b.int.toLong() and 0xffffffffL
                0xff -> b.long
                else -> f.toLong()
            }
            fun take(n: Int) = ByteArray(n).also { b.get(it) }
            val version = b.int
            val segwit = bytes[4] == 0.toByte() && bytes[5] == 1.toByte()
            if (segwit) b.position(6)
            val ins = List(varInt().toInt()) {
                val txid = take(32).reversedArray().toHex()
                val vout = b.int
                take(varInt().toInt()) // scriptSig: ours are always empty (segwit), others' don't matter here
                In(txid, vout, b.int.toLong() and 0xffffffffL)
            }
            val outs = List(varInt().toInt()) { Out(b.long, take(varInt().toInt())) }
            val witnessed = if (!segwit) ins else ins.map { i -> In(i.txid, i.vout, i.sequence, List(varInt().toInt()) { take(varInt().toInt()) }) }
            return RawTx(version, witnessed, outs, b.int.toLong() and 0xffffffffL)
        }

        private fun ByteArrayOutputStream.le32(v: Long) = repeat(4) { write(((v ushr (8 * it)) and 0xff).toInt()) }
        private fun ByteArrayOutputStream.le64(v: Long) = repeat(8) { write(((v ushr (8 * it)) and 0xff).toInt()) }
        private fun ByteArrayOutputStream.varInt(v: Long) = when {
            v < 0xfd -> write(v.toInt())
            v <= 0xffff -> { write(0xfd); repeat(2) { write(((v ushr (8 * it)) and 0xff).toInt()) } }
            else -> { write(0xfe); le32(v) }
        }
        private fun ByteArrayOutputStream.bytes(b: ByteArray) { varInt(b.size.toLong()); write(b) }

        internal fun outputBytes(o: Out) = ByteArrayOutputStream().apply { le64(o.value); bytes(o.script) }.toByteArray()
        internal fun scriptBytes(s: ByteArray) = ByteArrayOutputStream().apply { bytes(s) }.toByteArray()
        internal fun u32(v: Long) = ByteArrayOutputStream().apply { le32(v) }.toByteArray()
        internal fun u64(v: Long) = ByteArrayOutputStream().apply { le64(v) }.toByteArray()
    }
}

/**
 * BIP-341 signature hashes (no annex): key path, or with [leaf] the BIP-342 script path extension, whose `key_version`
 * SHRINCSnet's P2MR PQC leaves set to the key's type ([P2mr]). Plus BIP-340 key-path signing.
 */
object Taproot {
    const val DEFAULT = 0x00
    private const val SINGLE = 0x03
    private const val NONE = 0x02
    private const val ANYONECANPAY = 0x80

    /**
     * The signature hash of input [index] of [tx], spending [prevouts] (one per input, in order). With [leaf] (a tapleaf
     * hash) it's a script path spend: ext_flag 1, then the leaf, [keyVersion] and no code separator.
     */
    fun sighash(tx: RawTx, index: Int, prevouts: List<RawTx.Out>, hashType: Int = DEFAULT, leaf: ByteArray? = null, keyVersion: Int = 0): ByteArray {
        val out = hashType and 0x03
        val anyone = hashType and ANYONECANPAY != 0
        val m = ByteArrayOutputStream()
        m.write(0) // epoch
        m.write(hashType)
        m.write(RawTx.u32(tx.version.toLong()))
        m.write(RawTx.u32(tx.lockTime))
        if (!anyone) {
            m.write(sha256(tx.inputs.fold(ByteArray(0)) { a, i -> a + i.txid.hexToBytes().reversedArray() + RawTx.u32(i.vout.toLong()) }))
            m.write(sha256(prevouts.fold(ByteArray(0)) { a, p -> a + RawTx.u64(p.value) }))
            m.write(sha256(prevouts.fold(ByteArray(0)) { a, p -> a + RawTx.scriptBytes(p.script) }))
            m.write(sha256(tx.inputs.fold(ByteArray(0)) { a, i -> a + RawTx.u32(i.sequence) }))
        }
        if (out != NONE && out != SINGLE) m.write(sha256(tx.outputs.fold(ByteArray(0)) { a, o -> a + RawTx.outputBytes(o) }))
        m.write(if (leaf == null) 0 else 2) // spend type: ext_flag * 2, no annex
        if (anyone) {
            val i = tx.inputs[index]
            m.write(i.txid.hexToBytes().reversedArray() + RawTx.u32(i.vout.toLong()))
            m.write(RawTx.u64(prevouts[index].value))
            m.write(RawTx.scriptBytes(prevouts[index].script))
            m.write(RawTx.u32(i.sequence))
        } else {
            m.write(RawTx.u32(index.toLong()))
        }
        if (out == SINGLE) m.write(sha256(RawTx.outputBytes(tx.outputs[index])))
        if (leaf != null) { m.write(leaf); m.write(keyVersion); m.write(RawTx.u32(0xffffffffL)) }
        val tag = sha256("TapSighash".toByteArray())
        return sha256(tag + tag + m.toByteArray())
    }

    /** Signs every input of [tx] with its key ([keys], one per input: the private key of that output's taproot key). */
    fun signAll(tx: RawTx, prevouts: List<RawTx.Out>, keys: List<ByteArray>, aux: () -> ByteArray): RawTx =
        tx.inputs.indices.fold(tx) { t, i -> t.withWitness(i, listOf(Secp256k1.signSchnorr(sighash(tx, i, prevouts), keys[i], aux()))) }

    /** OP_1 <x-only key>: a taproot output's x-only key, or null for any other script. */
    fun key(script: ByteArray) = script.takeIf { it.size == 34 && it[0] == 0x51.toByte() && it[1] == 0x20.toByte() }?.copyOfRange(2, 34)
}
