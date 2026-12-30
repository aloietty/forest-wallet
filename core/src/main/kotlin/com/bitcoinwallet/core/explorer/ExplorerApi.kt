package com.bitcoinwallet.core.explorer

import com.bitcoinwallet.core.NetworkType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class ExplorerException(message: String, cause: Throwable? = null) : Exception(message, cause)

@Serializable
data class EsploraChainStats(
    val funded_txo_sum: Long = 0,
    val spent_txo_sum: Long = 0,
    val tx_count: Long = 0,
)

@Serializable
data class EsploraAddressInfo(
    val address: String = "",
    val chain_stats: EsploraChainStats = EsploraChainStats(),
    val mempool_stats: EsploraChainStats = EsploraChainStats(),
) {
    val txCount: Int get() = (chain_stats.tx_count + mempool_stats.tx_count).toInt()
    val balanceSats: Long
        get() = (chain_stats.funded_txo_sum - chain_stats.spent_txo_sum) +
            (mempool_stats.funded_txo_sum - mempool_stats.spent_txo_sum)
}

@Serializable
data class EsploraUtxoStatus(
    val confirmed: Boolean = false,
    val block_height: Long? = null,
    val block_time: Long? = null,
)

@Serializable
data class EsploraUtxo(
    val txid: String = "",
    val vout: Long = 0,
    val value: Long = 0,
    val status: EsploraUtxoStatus? = null,
)

@Serializable
data class EsploraPrevout(
    val scriptpubkey_address: String? = null,
    val value: Long = 0,
)

@Serializable
data class EsploraVin(
    val is_coinbase: Boolean = false,
    val txid: String? = null,
    val vout: Long? = null,
    val scriptsig: String? = null,
    val sequence: Long? = null,
    val is_pegin: Boolean? = null,
    val witness: List<String>? = null,
    val prevout: EsploraPrevout? = null,
)

@Serializable
data class EsploraVout(
    val scriptpubkey: String? = null,
    val scriptpubkey_asm: String? = null,
    val scriptpubkey_type: String? = null,
    val scriptpubkey_address: String? = null,
    val value: Long = 0,
)

@Serializable
data class EsploraTxStatus(
    val confirmed: Boolean = false,
    val block_height: Long? = null,
    val block_time: Long? = null,
)

@Serializable
data class EsploraTx(
    val txid: String = "",
    val version: Long? = null,
    val locktime: Long? = null,
    val size: Long? = null,
    val weight: Long? = null,
    val vsize: Long? = null,
    val fee: Long? = null,
    val status: EsploraTxStatus? = null,
    val vin: List<EsploraVin> = emptyList(),
    val vout: List<EsploraVout> = emptyList(),
)

@Serializable
data class FeeEstimates(
    val fastestFee: Long = 0,
    val halfHourFee: Long = 0,
    val hourFee: Long = 0,
    val economyFee: Long = 0,
    val minimumFee: Long = 1,
)

/**
 * Blockchain data source for one wallet: address lookups, transactions,
 * fee estimates, prices and broadcasting. Implementations: the default
 * [EsploraApi] (public or custom Esplora server), [ElectrumApi] (Electrum
 * protocol over TCP/TLS) and [OfflineApi] (refuses every network call).
 */
interface ExplorerApi {
    suspend fun addressInfo(address: String): EsploraAddressInfo
    suspend fun addressUtxos(address: String): List<EsploraUtxo>
    suspend fun addressTxs(address: String): List<EsploraTx>
    suspend fun addressTxsChain(address: String, beforeTxid: String): List<EsploraTx>
    suspend fun tx(txid: String): EsploraTx
    /** Raw transaction hex, for QR export of any transaction. */
    suspend fun txHex(txid: String): String
    suspend fun broadcast(rawTxHex: String): String
    suspend fun feeEstimates(): FeeEstimates
    suspend fun prices(): Map<String, Double>
}

/** A wallet in offline mode: no network call ever leaves the device. */
class OfflineApi : ExplorerApi {
    private fun refuse(): Nothing =
        throw ExplorerException("This wallet is offline — nothing is sent to the network. Export the transaction and broadcast it from an online device.")

    override suspend fun addressInfo(address: String): EsploraAddressInfo = refuse()
    override suspend fun addressUtxos(address: String): List<EsploraUtxo> = refuse()
    override suspend fun addressTxs(address: String): List<EsploraTx> = refuse()
    override suspend fun addressTxsChain(address: String, beforeTxid: String): List<EsploraTx> = refuse()
    override suspend fun tx(txid: String): EsploraTx = refuse()
    override suspend fun txHex(txid: String): String = refuse()
    override suspend fun broadcast(rawTxHex: String): String = refuse()
    override suspend fun feeEstimates(): FeeEstimates = refuse()
    override suspend fun prices(): Map<String, Double> = refuse()
}

/**
 * Light client for an Esplora-style block explorer (mempool.space by default).
 * Used for balances, history, fee estimates, prices and broadcasting.
 */
class EsploraApi(private val network: NetworkType, private val customBase: String? = null) : ExplorerApi {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private fun url(path: String): String = (customBase ?: network.explorerBase) + "/api" + path

    private suspend fun getBody(path: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url(path))
            .header("User-Agent", "BitcoinWallet-Android/1.0")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    throw ExplorerException("Explorer error ${response.code}: ${body.take(200)}")
                }
                body
            }
        } catch (e: IOException) {
            throw ExplorerException("Network error — check your internet connection", e)
        }
    }

    override suspend fun addressInfo(address: String): EsploraAddressInfo =
        json.decodeFromString(getBody("/address/$address"))

    override suspend fun addressUtxos(address: String): List<EsploraUtxo> =
        json.decodeFromString<List<EsploraUtxo>>(getBody("/address/$address/utxo"))

    override suspend fun addressTxs(address: String): List<EsploraTx> =
        json.decodeFromString<List<EsploraTx>>(getBody("/address/$address/txs"))

    /** Confirmed transactions older than [beforeTxid] (Esplora chain paging, 25 per page). */
    override suspend fun addressTxsChain(address: String, beforeTxid: String): List<EsploraTx> =
        json.decodeFromString<List<EsploraTx>>(getBody("/address/$address/txs/chain/$beforeTxid"))

    /** Full transaction (inputs with prevout addresses, outputs, fee, status). */
    override suspend fun tx(txid: String): EsploraTx =
        json.decodeFromString(getBody("/tx/$txid"))

    /** Raw transaction hex (Esplora /tx/{txid}/hex endpoint). */
    override suspend fun txHex(txid: String): String =
        getBody("/tx/$txid/hex").trim()

    /** Broadcasts a raw transaction; returns the txid. */
    override suspend fun broadcast(rawTxHex: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url("/tx"))
            .header("User-Agent", "BitcoinWallet-Android/1.0")
            .post(rawTxHex.trim().toRequestBody("text/plain".toMediaType()))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    body.trim()
                } else {
                    throw ExplorerException(
                        when {
                            body.contains("missing-or-already-spent", ignoreCase = true) ->
                                "Broadcast rejected: one of the inputs was already spent (try refreshing)."
                            body.contains("mempool min fee", ignoreCase = true) ||
                                body.contains("min relay fee", ignoreCase = true) ->
                                "Broadcast rejected: fee too low. Increase the fee rate and try again."
                            else -> "Broadcast rejected: ${body.take(160)}"
                        },
                    )
                }
            }
        } catch (e: IOException) {
            throw ExplorerException("Network error while broadcasting — check your connection", e)
        }
    }

    override suspend fun feeEstimates(): FeeEstimates =
        json.decodeFromString(getBody("/v1/fees/recommended"))

    /** Map of currency code -> BTC price in that currency. */
    override suspend fun prices(): Map<String, Double> {
        val body = getBody("/v1/prices")
        return try {
            val obj = json.parseToJsonElement(body).jsonObject
            obj.entries.mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.doubleOrNull?.let { key to it }
            }.toMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }
}
