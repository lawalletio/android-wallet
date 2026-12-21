package io.lawallet.wallet.app

import io.lawallet.wallet.BuildConfig
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.Electrum
import io.lawallet.wallet.core.btc.ElectrumException
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.Taproot
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bitcoindevkit.Address
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * Silent payment wallets (BIP-352). Their coins are one-off taproot keys, not a descriptor's, so BDK can't follow them.
 * A silent payments server (Frigate) is given the scan key (never the spend key) and reports each transaction that may
 * pay us with its tweak; we fetch those, find our outputs ([SilentPayment.scan]) and follow each coin by scripthash on
 * the same server (spent, confirmed). What a wallet knows is the transactions themselves (files/onchain/<id>.sp.json):
 * coins, balance and history are worked out from them. Sends are built and signed here; change pays our change label.
 */
internal class SilentRepository(
    private val dir: File,
    private val store: OnchainStore,
    private val scope: CoroutineScope,
    private val setState: (String, (OnchainState) -> OnchainState) -> Unit,
    private val setBalance: (String, OnchainBalance) -> Unit,
    private val received: (OnchainWallet, OnchainTx) -> Unit,
    private val confirmed: (OnchainWallet, OnchainTx) -> Unit,
    /** The silent payment address a send of ours paid, when it paid one. */
    private val paidSp: (String) -> String?,
    /** Tests: a wallet's keys without the Keystore (Robolectric has none). Null reads them from [store]. */
    private val keysOf: ((OnchainWallet) -> SilentPayment.Keys?)? = null,
) {
    @Serializable
    private data class Known(val hex: String, val height: Int, val tweak: String? = null, val time: Long = 0)

    @Serializable
    private data class Saved(val scanned: Int = 0, val txs: Map<String, Known> = emptyMap(), val statuses: Map<String, String> = emptyMap())

    /** A coin of ours: an output [SilentPayment.scan] found, its [tweak] what its key adds to the spend key. */
    private class Coin(val txid: String, val vout: Int, val value: Long, val script: ByteArray, val tweak: ByteArray, val height: Int, val spentBy: String?) {
        val outpoint get() = "$txid:$vout"
    }

    private inner class Handle(@Volatile var w: OnchainWallet, val keys: SilentPayment.Keys) {
        val lock = Mutex()
        var saved = Saved()
        var coins: List<Coin> = emptyList()
        /** scripthash → outpoint, for every coin we've had. */
        @Volatile var hashes: Map<String, String> = emptyMap()
        var synced = false
        var subscribed = false
        /** Reported transactions that couldn't be fetched: until they are, the scan hasn't got past them. */
        val missed = mutableSetOf<String>()
        val file get() = File(dir, "${w.id}.sp.json")
    }

    private val json = io.lawallet.wallet.core.relaxedJson
    private val handles = ConcurrentHashMap<String, Handle>()
    private val servers = ConcurrentHashMap<Chain, Electrum>()
    private val jobs = ConcurrentHashMap<Chain, List<Job>>()
    private val times = ConcurrentHashMap<Int, Long>()
    @Volatile private var running = false

    fun has(id: String) = handles.containsKey(id)
    fun ids(): Set<String> = handles.keys.toSet()

    /** Whether the silent payments server for [chain] is connected (false when none is set). */
    fun connected(chain: Chain): StateFlow<Boolean> = (if (handles.values.any { it.w.chain == chain }) server(chain) else null)?.connected ?: offline

    private val offline = MutableStateFlow(false)

    /** The scan key and spend public key, as `spscan…` (BIP-392): what another app watches this wallet with. */
    fun watchKey(id: String): String? = handles[id]?.keys?.export()

    // ---- lifecycle ----------------------------------------------------------------------------------------------

    fun start() {
        running = true
        handles.values.map { it.w.chain }.distinct().forEach { server(it)?.start() }
    }

    fun stop() {
        running = false
        servers.values.forEach { it.stop() }
    }

    /** The server for [chain] changed: a new connection, every wallet on it subscribed again. */
    fun restart(chain: Chain) {
        jobs.remove(chain)?.forEach { it.cancel() }
        servers.remove(chain)?.stop()
        handles.values.filter { it.w.chain == chain }.forEach { it.subscribed = false; it.saved = it.saved.copy(statuses = emptyMap()) }
        if (handles.values.any { it.w.chain == chain }) server(chain)
    }

    private fun server(chain: Chain): Electrum? {
        val url = store.frigate(chain).value ?: return null
        return servers.getOrPut(chain) {
            Electrum(url, scope, allowTcp = BuildConfig.DEBUG).also { e ->
                jobs[chain] = listOf(
                    scope.launch(Dispatchers.IO) { e.connected.filter { it }.collect { handles.values.filter { h -> h.w.chain == chain }.forEach { subscribe(it, e) } } },
                    scope.launch(Dispatchers.IO) { e.silent.collect { onSilent(chain, it) } },
                    scope.launch(Dispatchers.IO) { e.status.collect { (hash, status) -> onStatus(hash, status) } },
                )
                e.watch(handles.values.filter { it.w.chain == chain }.flatMap { it.hashes.keys })
                if (running) e.start()
            }
        }
    }

    /** Blocking (Keystore). The wallet's keys: with the spend key when [spending] and this phone holds it. */
    private fun keys(w: OnchainWallet, spending: Boolean): SilentPayment.Keys? {
        val k = keysOf?.invoke(w) ?: when {
            w.watch == WatchKind.SILENT -> w.source?.let(SilentPayment::parseKeys)
            w.keyOnly -> store.privateKey(w.id)?.let(SilentPayment::parseKeys)
            else -> store.secret(w.id)?.let { (words, pass) -> Descriptors.secretKey(words, pass, w.chain).use { SilentPayment.keys(it, w.chain) } }
        } ?: return null
        return if (spending) k.takeIf { it.spend != null } else SilentPayment.Keys(k.scan, k.spendPub, null, k.chain)
    }

    /** Blocking. Loads [w]: its known transactions, and what they make of it, shown at once. */
    fun load(w: OnchainWallet) {
        val keys = keys(w, spending = false) ?: error("no keys")
        val h = Handle(w, keys)
        h.saved = runCatching { json.decodeFromString(Saved.serializer(), h.file.readText()) }.getOrDefault(Saved())
        h.synced = h.saved.scanned > 0
        if (w.address == null) store.update(w.id) { it.copy(address = keys.address()) }
        handles[w.id] = h
        rebuild(h, announce = false)
        val e = server(w.chain)
        if (e == null) setState(w.id) { it.copy(receive = keys.address(), error = NO_SERVER) }
        else if (e.connected.value) scope.launch(Dispatchers.IO) { subscribe(h, e) }
    }

    fun update(w: OnchainWallet) { handles[w.id]?.w = w }

    fun drop(id: String) {
        val h = handles.remove(id) ?: return
        h.file.delete()
        val e = servers[h.w.chain] ?: return
        if (h.subscribed) scope.launch(Dispatchers.IO) {
            runCatching { e.call("blockchain.silentpayments.unsubscribe", JsonArray(listOf(JsonPrimitive(h.keys.scan.toHex()), JsonPrimitive(h.keys.spendPub.toHex())))) }
        }
    }

    // ---- scanning -----------------------------------------------------------------------------------------------

    /**
     * Asks the server to scan for [h] from its birthday (or a little before the last height it had scanned to, for
     * reorgs). Its answers come as notifications ([onSilent]).
     */
    private suspend fun subscribe(h: Handle, e: Electrum) {
        val tip = e.tip.value
        val birthday = h.w.birthday ?: tip?.also { b -> store.update(h.w.id) { it.copy(birthday = b) }; h.w = h.w.copy(birthday = b) } ?: return
        val start = if (h.saved.scanned > 0) (h.saved.scanned - REORG).coerceAtLeast(birthday) else birthday
        setState(h.w.id) { it.copy(syncing = true, error = null, progress = if (h.synced) it.progress else 0f) }
        runCatching {
            e.call("blockchain.silentpayments.subscribe", JsonArray(listOf(JsonPrimitive(h.keys.scan.toHex()), JsonPrimitive(h.keys.spendPub.toHex()), JsonPrimitive(start))))
            h.subscribed = true
        }.onFailure { x ->
            Trail.add("silent", "subscribe failed: ${x.javaClass.simpleName}", error = true)
            setState(h.w.id) { it.copy(syncing = false, error = x.javaClass.simpleName) }
        }
    }

    /** One notification: transactions that may pay this wallet (`tx_hash`, `height`, `tweak_key`), and how far the scan is. */
    private suspend fun onSilent(chain: Chain, params: JsonArray) {
        val address = params.getOrNull(0)?.jsonObject?.get("address")?.jsonPrimitive?.contentOrNull ?: return
        val h = handles.values.firstOrNull { it.w.chain == chain && it.keys.address() == address } ?: return
        val progress = params.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: 0.0
        val history = params.getOrNull(2) as? JsonArray ?: JsonArray(emptyList())
        val e = servers[chain] ?: return
        h.lock.withLock {
            var failure: Exception? = null
            try {
                for (item in history) {
                    val o = item.jsonObject
                    val txid = o["tx_hash"]?.jsonPrimitive?.contentOrNull ?: continue
                    val height = o["height"]?.jsonPrimitive?.int ?: 0
                    val tweak = o["tweak_key"]?.jsonPrimitive?.contentOrNull
                    // The connection failed: the rest would only wait for it one by one.
                    if (failure != null && failure !is ElectrumException) { h.missed += txid; continue }
                    try {
                        know(h, e, txid, height, tweak)
                        h.missed -= txid
                    } catch (x: Exception) {
                        currentCoroutineContext().ensureActive()
                        h.missed += txid
                        failure = x
                    }
                }
                // Not past a transaction we don't have: the next subscribe asks for it again.
                if (progress >= 1.0 && h.missed.isEmpty()) {
                    e.tip.value?.let { tip -> h.saved = h.saved.copy(scanned = tip) }
                    h.synced = true
                }
                save(h)
                rebuild(h, announce = true)
                failure?.let { Trail.add("silent", "fetch failed: ${it.javaClass.simpleName}", error = true) }
                setState(h.w.id) { it.copy(syncing = progress < 1.0, progress = progress.toFloat().takeIf { p -> p < 1f }, error = failure?.javaClass?.simpleName ?: it.error.takeIf { h.missed.isNotEmpty() }) }
            } catch (x: Exception) {
                Trail.add("silent", "scan failed: ${x.javaClass.simpleName}", error = true)
                setState(h.w.id) { it.copy(syncing = false, error = x.javaClass.simpleName) }
            }
        }
    }

    /** Adds [txid] (fetched once) at [height], keeping a [tweak] it was reported with. */
    private suspend fun know(h: Handle, e: Electrum, txid: String, height: Int, tweak: String?) {
        val old = h.saved.txs[txid]
        val hex = old?.hex ?: e.call("blockchain.transaction.get", JsonArray(listOf(JsonPrimitive(txid)))).jsonPrimitive.content
        val time = if (height > 0) blockTime(e, height) ?: old?.time ?: now() else old?.time?.takeIf { it > 0 } ?: now()
        h.saved = h.saved.copy(txs = h.saved.txs + (txid to Known(hex, height, tweak ?: old?.tweak, time)))
    }

    private suspend fun blockTime(e: Electrum, height: Int): Long? = times[height] ?: runCatching {
        val header = e.call("blockchain.block.header", JsonArray(listOf(JsonPrimitive(height)))).jsonPrimitive.content.hexToBytes()
        (0..3).fold(0L) { acc, i -> acc or ((header[68 + i].toLong() and 0xff) shl (8 * i)) } * 1000
    }.getOrNull()?.also { times[height] = it }

    /** A coin's scripthash changed (confirmed, spent, a spend replaced): its history, again. */
    private suspend fun onStatus(hash: String, status: String?) {
        val h = handles.values.firstOrNull { hash in it.hashes } ?: return
        if (status == null || h.saved.statuses[hash] == status) return
        val e = servers[h.w.chain] ?: return
        h.lock.withLock {
            runCatching {
                val outpoint = h.hashes[hash] ?: return@runCatching
                val history = e.call("blockchain.scripthash.get_history", JsonArray(listOf(JsonPrimitive(hash)))).jsonArray
                val listed = history.associate { it.jsonObject["tx_hash"]!!.jsonPrimitive.content to it.jsonObject["height"]!!.jsonPrimitive.int.coerceAtLeast(0) }
                listed.forEach { (txid, height) -> know(h, e, txid, height, null) }
                // A pending spend of this coin the server no longer lists was replaced or dropped.
                val gone = h.saved.txs.filter { (txid, k) -> k.height == 0 && txid !in listed && RawTx.parse(k.hex.hexToBytes()).inputs.any { "${it.txid}:${it.vout}" == outpoint } }.keys
                h.saved = h.saved.copy(txs = h.saved.txs - gone, statuses = h.saved.statuses + (hash to status))
                save(h)
                rebuild(h, announce = true)
            }.onFailure { Trail.add("silent", "coin sync failed: ${it.javaClass.simpleName}") }
        }
    }

    suspend fun refresh(id: String) {
        val h = handles[id] ?: return
        val e = servers[h.w.chain] ?: return
        h.hashes.keys.forEach { hash -> h.saved = h.saved.copy(statuses = h.saved.statuses - hash) }
        if (e.connected.value) subscribe(h, e)
    }

    private fun save(h: Handle) = runCatching { h.file.writeText(json.encodeToString(Saved.serializer(), h.saved)) }

    /** Coins, balance and history from the known transactions; [announce]: payments new since the last time, too. */
    private fun rebuild(h: Handle, announce: Boolean) {
        val w = h.w
        val txs = h.saved.txs.mapValues { RawTx.parse(it.value.hex.hexToBytes()) }
        val spentBy = txs.flatMap { (txid, tx) -> tx.inputs.map { "${it.txid}:${it.vout}" to txid } }.toMap()
        val coins = h.saved.txs.flatMap { (txid, k) ->
            val tweak = k.tweak ?: return@flatMap emptyList()
            val tx = txs.getValue(txid)
            val outs = tx.outputs.mapIndexedNotNull { i, o -> Taproot.key(o.script)?.let { i to it } }
            runCatching { SilentPayment.scan(h.keys, tweak.hexToBytes(), outs) }.getOrDefault(emptyList()).map { f ->
                val o = tx.outputs[f.vout]
                Coin(txid, f.vout, o.value, o.script, f.tweak, k.height, spentBy["$txid:${f.vout}"])
            }
        }
        val mine = coins.associateBy { it.outpoint }
        val before = _known[w.id].orEmpty()
        val history = h.saved.txs.mapNotNull { (txid, k) ->
            val tx = txs.getValue(txid)
            val received = coins.filter { it.txid == txid }.sumOf { it.value }
            val ins = tx.inputs.mapNotNull { mine["${it.txid}:${it.vout}"] }
            val sent = ins.sumOf { it.value }
            if (received == 0L && sent == 0L) return@mapNotNull null
            val ours = coins.filter { it.txid == txid }.map { it.vout }.toSet()
            val others = tx.outputs.withIndex().filter { it.index !in ours }.map { it.value }
            val fee = if (ins.size == tx.inputs.size && sent > 0) sent - tx.outputs.sumOf { it.value } else null
            OnchainTx(
                txid, received - sent, fee, fee?.let { f -> f.toDouble() / tx.vsize }, k.height.takeIf { it > 0 }, k.time,
                if (sent > 0) paidSp(txid) ?: others.firstOrNull()?.let { addressOf(it.script, w.chain) } else h.keys.address(),
                rbf = sent > 0 && tx.inputs.any { it.sequence < 0xfffffffeL },
                paid = others.sumOf { it.value }.takeIf { sent > 0 && it > 0 },
            )
        }.sortedWith(compareBy<OnchainTx> { !it.pending }.thenByDescending { it.time })
        val unspent = coins.filter { it.spentBy == null }
        val confirmedSats = unspent.filter { it.height > 0 }.sumOf { it.value }
        val total = unspent.sumOf { it.value }
        h.coins = coins
        val fresh = coins.associate { Descriptors.scripthash(it.script) to it.outpoint }
        if (fresh.keys != h.hashes.keys) { h.hashes = fresh; servers[w.chain]?.watch(fresh.keys) }
        setBalance(w.id, OnchainBalance(total, confirmedSats, total - confirmedSats))
        setState(w.id) { it.copy(txs = history, receive = h.keys.address()) }
        if (announce && h.synced) {
            history.filter { it.incoming && it.txid !in before.keys }.forEach { received(w, it) }
            history.filter { !it.pending && before[it.txid] == true }.forEach { confirmed(w, it) }
        }
        _known[w.id] = history.associate { it.txid to it.pending }
    }

    /** txid → pending, as last shown: what's new or newly confirmed the next time. */
    private val _known = ConcurrentHashMap<String, Map<String, Boolean>>()

    // ---- send ---------------------------------------------------------------------------------------------------

    /**
     * Builds (doesn't sign) a payment of [sats] to [address] (null: everything, no change). Coins are taken largest
     * first; change goes to our change label. A silent payment recipient's output, and our change, are derived from
     * the coins spent, so both are fixed once the inputs are.
     */
    suspend fun draft(w: OnchainWallet, address: String, sats: Long?, satVb: Double): OnchainDraft = withContext(Dispatchers.IO) {
        val h = handles[w.id] ?: throw OnchainException(OnchainException.Reason.NOT_READY)
        val keys = keys(w, spending = true) ?: throw OnchainException(OnchainException.Reason.NO_KEY)
        val sp = SilentPayment.parse(address)
        val script = if (sp == null) Address(address, w.chain.bdk).scriptPubkey().toBytes() else null
        h.lock.withLock {
            val coins = h.coins.filter { it.spentBy == null }.sortedWith(compareBy<Coin> { it.height == 0 }.thenByDescending { it.value })
            val recipientLen = script?.size ?: 34
            val dust = dust(recipientLen)
            if (sats != null && sats < dust) throw OnchainException(OnchainException.Reason.DUST)
            val chosen = mutableListOf<Coin>()
            var withChange = true
            if (sats == null) chosen += coins else {
                for (c in coins) {
                    chosen += c
                    val total = chosen.sumOf { it.value }
                    if (total >= sats + fee(chosen.size, listOf(recipientLen, 34), satVb)) break
                }
                val total = chosen.sumOf { it.value }
                val change = total - sats - fee(chosen.size, listOf(recipientLen, 34), satVb)
                if (change < dust(34)) {
                    withChange = false
                    if (total < sats + fee(chosen.size, listOf(recipientLen), satVb)) throw OnchainException(OnchainException.Reason.NO_FUNDS)
                }
            }
            if (chosen.isEmpty()) throw OnchainException(OnchainException.Reason.NO_FUNDS)
            val total = chosen.sumOf { it.value }
            val amount = sats ?: (total - fee(chosen.size, listOf(recipientLen), satVb)).also { if (it < dust) throw OnchainException(OnchainException.Reason.NO_FUNDS) }
            val inputs = chosen.map { SilentPayment.Input(it.txid, it.vout, SilentPayment.outputPrivate(keys, it.tweak), taproot = true) }
            val pay = script ?: SilentPayment.script(SilentPayment.outputKey(sp!!, inputs))
            val outs = mutableListOf(RawTx.Out(amount, pay))
            if (withChange) {
                // Two outputs to the same scan key in one transaction are k = 0 and k = 1.
                val k = if (sp != null && sp.scan.contentEquals(keys.scanPub)) 1 else 0
                outs += RawTx.Out(total - amount - fee(chosen.size, listOf(recipientLen, 34), satVb), SilentPayment.script(SilentPayment.outputKey(keys.change, inputs, k)))
            }
            outs.shuffle(random)
            val tx = RawTx(2, chosen.map { RawTx.In(it.txid, it.vout, RBF) }, outs, (servers[w.chain]?.tip?.value ?: 0).toLong())
            OnchainDraft(w.id, PREFIX + tx.serialize().toHex(), address, amount, total - outs.sumOf { it.value }, satVb)
        }
    }

    /** The same payment at [satVb], replacing our pending send [txid] (BIP-125): the same coins, less change. */
    suspend fun bump(w: OnchainWallet, txid: String, satVb: Double): OnchainDraft = withContext(Dispatchers.IO) {
        val h = handles[w.id] ?: throw OnchainException(OnchainException.Reason.NOT_READY)
        h.lock.withLock {
            val old = RawTx.parse((h.saved.txs[txid] ?: throw OnchainException(OnchainException.Reason.NOT_READY)).hex.hexToBytes())
            val byOutpoint = h.coins.associateBy { it.outpoint }
            val ins = old.inputs.map { byOutpoint["${it.txid}:${it.vout}"] ?: throw OnchainException(OnchainException.Reason.NO_KEY) }
            val change = h.coins.filter { it.txid == txid }.map { it.vout }.toSet()
            val others = old.outputs.filterIndexed { i, _ -> i !in change }
            val changeOut = old.outputs.filterIndexed { i, _ -> i in change }.firstOrNull()
            val total = ins.sumOf { it.value }
            val lens = others.map { it.script.size } + listOfNotNull(changeOut?.script?.size)
            val left = total - others.sumOf { it.value } - fee(ins.size, lens, satVb)
            val outs = when {
                changeOut != null && left >= dust(34) -> old.outputs.map { if (it === changeOut) RawTx.Out(left, it.script) else it }
                total - others.sumOf { it.value } - fee(ins.size, others.map { it.script.size }, satVb) >= 0 -> others
                else -> throw OnchainException(OnchainException.Reason.NO_FUNDS)
            }
            val fee = total - outs.sumOf { it.value }
            if (fee <= total - old.outputs.sumOf { it.value }) throw OnchainException(OnchainException.Reason.FEE_TOO_LOW)
            val tx = RawTx(old.version, old.inputs.map { RawTx.In(it.txid, it.vout, RBF) }, outs, old.lockTime)
            val to = others.firstOrNull()
            OnchainDraft(w.id, PREFIX + tx.serialize().toHex(), paidSp(txid) ?: to?.let { addressOf(it.script, w.chain) }.orEmpty(), others.sumOf { it.value }, fee, satVb, replaces = txid)
        }
    }

    /** Signs [draft] (each input with its coin's key) and broadcasts it; the txid. */
    suspend fun send(w: OnchainWallet, draft: OnchainDraft): String = withContext(Dispatchers.IO) {
        val h = handles[w.id] ?: throw OnchainException(OnchainException.Reason.NOT_READY)
        val keys = keys(w, spending = true) ?: throw OnchainException(OnchainException.Reason.NO_KEY)
        val e = server(w.chain) ?: throw OnchainException(OnchainException.Reason.NOT_READY)
        h.lock.withLock {
            val tx = RawTx.parse(draft.psbt.removePrefix(PREFIX).hexToBytes())
            val byOutpoint = h.coins.associateBy { it.outpoint }
            val coins = tx.inputs.map { byOutpoint["${it.txid}:${it.vout}"] ?: throw OnchainException(OnchainException.Reason.NO_FUNDS) }
            val privs = coins.map { SilentPayment.outputPrivate(keys, it.tweak) }
            val signed = Taproot.signAll(tx, coins.map { RawTx.Out(it.value, it.script) }, privs) { ByteArray(32).also(random::nextBytes) }
            val hex = signed.serialize().toHex()
            val txid = e.call("blockchain.transaction.broadcast", JsonArray(listOf(JsonPrimitive(hex)))).jsonPrimitive.content
            // Our change is found from our own inputs, at once: no need to wait for the server to report it.
            val tweak = SilentPayment.tweakKey(coins.zip(privs).map { (c, k) -> SilentPayment.Input(c.txid, c.vout, k, taproot = true) }).toHex()
            val replaced = draft.replaces?.let { setOf(it) }.orEmpty()
            h.saved = h.saved.copy(txs = h.saved.txs - replaced + (txid to Known(hex, 0, tweak, now())))
            save(h)
            rebuild(h, announce = false)
            Trail.add("silent", "broadcast ok")
            txid
        }
    }

    private fun addressOf(script: ByteArray, chain: Chain) = runCatching { Address.fromScript(org.bitcoindevkit.Script(script), chain.bdk).toString() }.getOrNull()

    private fun now() = System.currentTimeMillis()

    companion object {
        /** What marks an [OnchainDraft] holding a raw unsigned transaction (not a PSBT). */
        const val PREFIX = "sptx:"
        /** The error a wallet shows while no silent payments server is set for its chain. */
        const val NO_SERVER = "NoServer"
        /** Blocks rescanned below the last scanned height on every reconnect, for reorgs (Frigate's advice). */
        private const val REORG = 100
        private const val RBF = 0xfffffffdL
        private val random = SecureRandom()

        /** A key-path taproot spend is 57.5 vB; each output 9 vB plus its script; 10.5 vB for the rest. */
        fun fee(inputs: Int, outputScripts: List<Int>, satVb: Double): Long =
            ceil((10.5 + 57.5 * inputs + outputScripts.sumOf { 9 + it }) * satVb).toLong()

        /** Below this an output isn't relayed: 330 sats to a taproot or witness v0 script, 546 to anything else. */
        fun dust(scriptLen: Int) = if (scriptLen == 34 || scriptLen == 22) 330L else 546L
    }
}
