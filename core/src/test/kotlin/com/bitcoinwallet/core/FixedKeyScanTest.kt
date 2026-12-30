package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.explorer.EsploraAddressInfo
import com.bitcoinwallet.core.explorer.EsploraChainStats
import com.bitcoinwallet.core.explorer.EsploraTx
import com.bitcoinwallet.core.explorer.EsploraVout
import com.bitcoinwallet.core.explorer.EsploraUtxo
import com.bitcoinwallet.core.explorer.ExplorerApi
import com.bitcoinwallet.core.explorer.FeeEstimates
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.FixedKeyAccount
import com.bitcoinwallet.core.wallet.ScanService
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A fixed-key taproot wallet (tr(HEX,{TREE})) scanned while its only funding
 * transaction is still UNCONFIRMED — reproduces the "no balance shown" report.
 */
class FixedKeyScanTest {

    private class MockApi(private val addressToWatch: String) : ExplorerApi {
        var lookups = 0
        private val tx = EsploraTx(
            txid = "ff".repeat(32),
            status = null, // unconfirmed
            vout = listOf(
                EsploraVout(
                    scriptpubkey_address = addressToWatch,
                    value = 50_000,
                ),
            ),
        )

        override suspend fun addressInfo(address: String): EsploraAddressInfo {
            lookups++
            return if (address == addressToWatch) {
                EsploraAddressInfo(
                    address = address,
                    chain_stats = EsploraChainStats(funded_txo_sum = 0, spent_txo_sum = 0, tx_count = 0),
                    mempool_stats = EsploraChainStats(funded_txo_sum = 50_000, spent_txo_sum = 0, tx_count = 1),
                )
            } else {
                EsploraAddressInfo(address = address)
            }
        }

        override suspend fun addressUtxos(address: String): List<EsploraUtxo> = emptyList()
        override suspend fun addressTxs(address: String): List<EsploraTx> =
            if (address == addressToWatch) listOf(tx) else emptyList()
        override suspend fun addressTxsChain(address: String, beforeTxid: String): List<EsploraTx> = emptyList()
        override suspend fun tx(txid: String): EsploraTx = tx
        override suspend fun txHex(txid: String): String = ""
        override suspend fun broadcast(rawTxHex: String): String = ""
        override suspend fun feeEstimates(): FeeEstimates = FeeEstimates()
        override suspend fun prices(): Map<String, Double> = emptyMap()
    }

    @Test
    fun `unconfirmed funds show in a fixed-key taproot wallet's balance`() = runBlocking {
        val internal = Ecc.pubKeyFromPriv(
            java.math.BigInteger(1, Hex.decode("6b973d88838f27366ed61c9ad6367663045cb456e28335c109e30717ae0c6baa")),
        )
        val account = FixedKeyAccount(NetworkType.MAINNET, internal, "raw(20${"ab".repeat(31)}ac)")
        val wallet = WalletData(
            id = "w1", name = "tree", network = NetworkType.MAINNET,
            kind = WalletKind.WATCH_ONLY, scriptType = ScriptType.P2TR,
            createdAt = System.currentTimeMillis(),
            fixedInternalKey = Hex.encode(internal),
            taprootTree = account.taprootTreeFragment!!,
        )
        val api = MockApi(account.address(0, 0))
        val result = ScanService(api).scan(wallet, Accounts.fromWallet(wallet))

        println("FIXEDSCAN balance=${result.balanceSats} lookups=${api.lookups} " +
            "history=${result.history.map { it.txid to it.confirmed }}")
        // the unconfirmed coin must appear, exactly once
        assertEquals(50_000L, result.balanceSats)
        assertEquals(1, result.history.size)
    }
}
