package com.bitcoinwallet.core.explorer

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory

@Serializable
private data class RpcRequest(
    val jsonrpc: String = "2.0",
    val id: Int,
    val method: String,
    val params: JsonArray = JsonArray(emptyList()),
)

/** One line of an Electrum scripthash history. */
internal data class ElectrumHistoryEntry(val txHash: String, val height: Int)

/**
 * Electrum-protocol client (ElectrumX / electrs / Esplora-electrs) speaking
 * JSON-RPC over one TCP or TLS socket. Implements the same [ExplorerApi]
 * surface the Esplora client provides, so syncing, history and broadcasting
 * work identically against a private Electrum server.
 *
 * Raw transactions are decoded locally into the Esplora DTO shape; parent
 * transactions are fetched (capped) to resolve input addresses and fees.
 */
class ElectrumApi(
    private val network: NetworkType,
    private val host: String,
    private val port: Int,
    private val tls: Boolean,
) : ExplorerApi {

    companion object {
        /** History transactions pulled per address (newest first). */
        const val MAX_HISTORY_PER_ADDRESS = 50

        /** Parent-tx fetches per addressTxs call (prevout resolution / fees). */
        const val MAX_PARENT_FETCHES = 100

        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 60_000

        /** Electrum scripthash: SHA-256 of the scriptPubKey, byte-reversed, hex. */
        fun scripthashOf(scriptPubKey: ByteArray): String =
            Hex.encode(Hashes.sha256(scriptPubKey).reversedArray())

        /** Extracts a [Transaction] from raw hex and fills the shared Esplora DTO. */
        fun decodeTx(rawHex: String, txid: String, height: Int?, blockTime: Long?): EsploraTx {
            val tx = Transaction.parse(Hex.decode(rawHex.trim()))
            val vin = tx.inputs.map { input ->
                val prevZero = input.prevTxid.all { it == 0.toByte() }
                EsploraVin(
                    is_coinbase = prevZero,
                    txid = if (prevZero) null else Hex.encode(Bytes.reversed(input.prevTxid)),
                    vout = if (prevZero) null else input.prevIndex,
                    scriptsig = Hex.encode(input.scriptSig),
                    sequence = input.sequence,
                    witness = input.witness?.map { Hex.encode(it) },
                    prevout = null, // filled by resolvePrevouts
                )
            }
            val vout = tx.outputs.map { out ->
                EsploraVout(
                    scriptpubkey = Hex.encode(out.scriptPubKey),
                    scriptpubkey_address = null, // filled below (needs network)
                    value = out.value,
                )
            }
            return EsploraTx(
                txid = txid,
                version = tx.version,
                locktime = tx.lockTime,
                size = rawHex.trim().length / 2L,
                weight = tx.weight(),
                vsize = tx.vsize(),
                fee = null, // filled by resolvePrevouts
                status = if (height != null && height > 0) {
                    EsploraTxStatus(confirmed = true, block_height = height.toLong(), block_time = blockTime)
                } else {
                    EsploraTxStatus(confirmed = false)
                },
                vin = vin,
                vout = vout,
            )
        }

        /** Attaches output addresses to a decoded transaction. */
        fun attachAddresses(tx: EsploraTx, network: NetworkType): EsploraTx =
            tx.copy(vout = tx.vout.map { v ->
                v.copy(scriptpubkey_address = v.scriptpubkey?.let { Addresses.scriptToAddress(Hex.decode(it), network) })
            })
    }

    private val json = Json { ignoreUnknownKeys = true }

    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var nextId = 1
    private var version = ""

    private val mutex = Mutex()

    /** txid -> raw hex (access-ordered LRU; shared across all addresses). */
    private val txCache = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > 600
    }

    /** block height -> header timestamp (unix seconds). */
    private val headerTimes = HashMap<Int, Long>()

    // ------------------------------------------------------------ socket plumbing

    private fun ensureConnected() {
        val s = socket
        if (s != null && s.isConnected && !s.isClosed) return
        closeQuietly()
        val fresh = if (tls) {
            SSLSocketFactory.getDefault().createSocket() as Socket
        } else {
            Socket()
        }
        fresh.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        fresh.soTimeout = READ_TIMEOUT_MS
        fresh.tcpNoDelay = true
        socket = fresh
        reader = BufferedReader(InputStreamReader(fresh.getInputStream(), Charsets.UTF_8))
        writer = BufferedWriter(OutputStreamWriter(fresh.getOutputStream(), Charsets.UTF_8))
        // Handshake (some servers refuse requests before server.version).
        val result = roundTrip(
            listOf(
                RpcRequest(id = nextId++, method = "server.version", params = buildJsonArray {
                    add(JsonPrimitive("bitkey-wallet")); add(JsonPrimitive("1.4"))
                }),
            ),
        ).first().jsonObject
        version = result["result"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content ?: "unknown"
    }

    private fun closeQuietly() {
        runCatching { socket?.close() }
        runCatching { reader?.close() }
        runCatching { writer?.close() }
        socket = null; reader = null; writer = null
    }

    /**
     * Writes a batch of requests as one JSON array line and reads the matching
     * array response, skipping any server notifications. Single-threaded under
     * [mutex]; a broken connection is closed and surfaced as an exception.
     */
    private fun roundTrip(requests: List<RpcRequest>): List<JsonObject> {
        val pending = requests.associateBy { it.id }.toMutableMap()
        writer!!.write(
            json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(RpcRequest.serializer()),
                requests,
            ),
        )
        writer!!.newLine()
        writer!!.flush()
        val out = ArrayList<JsonObject>(requests.size)
        while (pending.isNotEmpty()) {
            val line = reader!!.readLine() ?: throw IOException("connection closed by server")
            if (line.isBlank()) continue
            val element = json.parseToJsonElement(line)
            val responses = when (element) {
                is kotlinx.serialization.json.JsonArray -> element.filterIsInstance<JsonObject>()
                is JsonObject -> listOf(element)
                else -> continue
            }
            for (resp in responses) {
                if (resp.containsKey("method")) continue // unsolicited notification
                val id = resp["id"]?.jsonPrimitive?.content?.toIntOrNull() ?: continue
                val req = pending.remove(id) ?: continue
                val error = resp["error"]
                if (error != null && error !is kotlinx.serialization.json.JsonNull) {
                    val msg = (error as? JsonObject)?.get("message")?.jsonPrimitive?.content ?: "Electrum error"
                    throw ExplorerException("Electrum server: $msg")
                }
                out.add(resp)
            }
        }
        return requests.map { r -> out.first { it["id"]?.jsonPrimitive?.content?.toIntOrNull() == r.id } }
    }

    /** Single JSON-RPC call; returns the response object (with "result"). */
    private suspend fun callRaw(method: String, params: List<Any?> = emptyList()): JsonObject =
        callRawBatch(listOf(method to params)).first()

    /** Batched JSON-RPC calls on one round trip; responses returned in order. */
    private suspend fun callRawBatch(requests: List<Pair<String, List<Any?>>>): List<JsonObject> =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val rpc = requests.map { (m, p) ->
                    RpcRequest(
                        id = nextId++,
                        method = m,
                        params = buildJsonArray {
                            p.forEach { v ->
                                add(
                                    when (v) {
                                        is Int -> JsonPrimitive(v)
                                        is Long -> JsonPrimitive(v)
                                        is Boolean -> JsonPrimitive(v)
                                        is Double -> JsonPrimitive(v)
                                        else -> JsonPrimitive(v?.toString() ?: "")
                                    },
                                )
                            }
                        },
                    )
                }
                // One retry: persistent connections go stale between syncs (or a
                // server-side batch limit dropped us) — reconnect and try again.
                var attempt = 0
                while (true) {
                    try {
                        ensureConnected()
                        return@withContext roundTrip(rpc)
                    } catch (e: ExplorerException) {
                        throw e
                    } catch (e: Exception) {
                        closeQuietly()
                        attempt++
                        if (attempt > 1) {
                            throw ExplorerException(
                                "Electrum server unreachable ($host:$port) — check the server, port and TLS setting.",
                                e,
                            )
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                emptyList<JsonObject>()
            }
        }

    // ------------------------------------------------------------ helpers

    private fun scripthashFor(address: String): String {
        val parsed = Addresses.parse(address, network)
        return scripthashOf(parsed.scriptPubKey)
    }

    private suspend fun fetchRaw(txids: List<String>) {
        val missing = txids.distinct().filter { it !in txCache }
        // Conservative batch size: public servers commonly cap a batch at ~20
        // requests or a few KB per line and drop the connection beyond that.
        for (chunk in missing.chunked(10)) {
            val responses = callRawBatch(chunk.map { "blockchain.transaction.get" to listOf(it) })
            chunk.forEachIndexed { i, txid ->
                responses[i]["result"]?.jsonPrimitive?.contentOrNull?.let { txCache[txid] = it }
            }
        }
    }

    /** Block timestamp from the 80-byte header (bytes 68..72, little-endian). */
    private suspend fun headerTime(height: Int): Long? {
        if (height <= 0) return null
        headerTimes[height]?.let { return it }
        return try {
            val hex = callRaw("blockchain.block.header", listOf(height))["result"]?.jsonPrimitive?.content ?: ""
            val header = Hex.decode(hex)
            if (header.size >= 72) {
                val t = Bytes.readUint32LE(header, 68)
                headerTimes[height] = t
                t
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun parseHistory(result: JsonObject): List<ElectrumHistoryEntry> {
        val arr = result["result"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val hash = o["tx_hash"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val height = o["height"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            ElectrumHistoryEntry(hash, height)
        }
    }

    /**
     * Fills vin.prevout (address + value) and tx.fee from parent transactions
     * already in the cache; missing parents are fetched up to [MAX_PARENT_FETCHES].
     */
    private suspend fun resolvePrevouts(txs: List<EsploraTx>): List<EsploraTx> {
        val parentsWanted = txs.flatMap { tx ->
            tx.vin.filter { !it.is_coinbase && it.txid != null }.mapNotNull { it.txid }
        }.distinct()
        fetchRaw(parentsWanted.take(MAX_PARENT_FETCHES))

        fun parentOf(txid: String?): Transaction? =
            txid?.let { txCache[it] }?.let { runCatching { Transaction.parse(Hex.decode(it.trim())) }.getOrNull() }

        return txs.map { tx ->
            var inputSum = 0L
            val allFound = tx.vin.all { it.is_coinbase || parentOf(it.txid) != null }
            val vin = tx.vin.map { v ->
                val parent = parentOf(v.txid)
                if (v.is_coinbase || parent == null) {
                    v
                } else {
                    val out = parent.outputs.getOrNull(v.vout?.toInt() ?: -1)
                    inputSum += out?.value ?: 0L
                    v.copy(
                        prevout = EsploraPrevout(
                            scriptpubkey_address = out?.scriptPubKey?.let { Addresses.scriptToAddress(it, network) },
                            value = out?.value ?: 0L,
                        ),
                    )
                }
            }
            val outputSum = tx.vout.sumOf { it.value }
            val fee = if (!tx.vin.any { it.is_coinbase } && allFound && inputSum > 0L) {
                inputSum - outputSum
            } else {
                null
            }
            tx.copy(vin = vin, fee = fee)
        }
    }

    private suspend fun decodeCached(txid: String, height: Int?): EsploraTx? {
        val raw = txCache[txid] ?: return null
        val time = if ((height ?: 0) > 0) headerTime(height ?: 0) else null
        return attachAddresses(decodeTx(raw, txid, height, time), network)
    }

    // ------------------------------------------------------------ ExplorerApi

    /** Server version string for connection tests. */
    suspend fun ping(): String {
        callRaw("server.version", listOf("bitkey-wallet", "1.4"))
        return version.ifBlank { "connected" }
    }

    override suspend fun addressInfo(address: String): EsploraAddressInfo {
        val sh = scripthashFor(address)
        val responses = callRawBatch(
            listOf(
                "blockchain.scripthash.listunspent" to listOf(sh),
                "blockchain.scripthash.get_history" to listOf(sh),
            ),
        )
        val balance = (responses[0]["result"] as? JsonArray)
            ?.sumOf { el -> (el as? JsonObject)?.get("value")?.jsonPrimitive?.longOrNull ?: 0L } ?: 0L
        val txCount = ((responses[1]["result"] as? JsonArray)?.size ?: 0).toLong()
        return EsploraAddressInfo(
            address = address,
            chain_stats = EsploraChainStats(funded_txo_sum = balance, tx_count = txCount),
            mempool_stats = EsploraChainStats(),
        )
    }

    override suspend fun addressUtxos(address: String): List<EsploraUtxo> {
        val sh = scripthashFor(address)
        val entries = (callRaw("blockchain.scripthash.listunspent", listOf(sh))["result"] as? JsonArray)
            ?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val txHash = o["tx_hash"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val pos = o["tx_pos"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val value = o["value"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val height = o["height"]?.jsonPrimitive?.intOrNull ?: 0
                Triple(txHash, pos, value) to height
            } ?: emptyList()
        val times = HashMap<Int, Long>()
        entries.map { it.second }.distinct().filter { it > 0 }.forEach { h ->
            headerTime(h)?.let { times[h] = it }
        }
        return entries.map { (pv, height) ->
            val (txHash, pos, value) = pv
            EsploraUtxo(
                txid = txHash,
                vout = pos.toLong(),
                value = value,
                status = EsploraUtxoStatus(
                    confirmed = height > 0,
                    block_height = if (height > 0) height.toLong() else null,
                    block_time = times[height],
                ),
            )
        }
    }

    override suspend fun addressTxs(address: String): List<EsploraTx> {
        val sh = scripthashFor(address)
        val history = parseHistory(callRaw("blockchain.scripthash.get_history", listOf(sh)))
        if (history.isEmpty()) return emptyList()
        // Electrum returns oldest-first; mirror Esplora's newest-first, capped.
        val recent = history.takeLast(MAX_HISTORY_PER_ADDRESS).reversed()
        fetchRaw(recent.map { it.txHash })
        val decoded = recent.mapNotNull { e -> decodeCached(e.txHash, e.height) }
        return resolvePrevouts(decoded)
    }

    override suspend fun addressTxsChain(address: String, beforeTxid: String): List<EsploraTx> =
        emptyList() // get_history already returns the address's full history

    override suspend fun tx(txid: String): EsploraTx {
        fetchRaw(listOf(txid))
        val raw = txCache[txid] ?: throw ExplorerException("Transaction $txid not found on the Electrum server")
        return attachAddresses(decodeTx(raw, txid, null, null), network)
    }

    override suspend fun txHex(txid: String): String {
        fetchRaw(listOf(txid))
        return txCache[txid] ?: throw ExplorerException("Transaction $txid not found on the Electrum server")
    }

    override suspend fun broadcast(rawTxHex: String): String {
        val result = callRaw("blockchain.transaction.broadcast", listOf(rawTxHex.trim()))["result"]
            ?.jsonPrimitive?.contentOrNull
        if (!result.isNullOrBlank()) return result
        // Some servers return nothing on success; the txid is computable locally.
        return Transaction.parse(Hex.decode(rawTxHex.trim())).txid()
    }

    override suspend fun feeEstimates(): FeeEstimates {
        fun btcKbToSatVb(btc: Double?): Long =
            ((btc ?: 0.0) * 100_000.0).toLong().coerceAtLeast(1) // 1 BTC/kB = 100_000 sat/vB
        val responses = callRawBatch(
            listOf(2, 4, 12, 24).map { "blockchain.estimatefee" to listOf(it) },
        )
        fun rate(i: Int): Double? = responses[i]["result"]?.jsonPrimitive?.doubleOrNull
        return FeeEstimates(
            fastestFee = btcKbToSatVb(rate(0)),
            halfHourFee = btcKbToSatVb(rate(1)),
            hourFee = btcKbToSatVb(rate(2)),
            economyFee = btcKbToSatVb(rate(3)),
            minimumFee = 1,
        )
    }

    override suspend fun prices(): Map<String, Double> = emptyMap() // no price data on Electrum
}
