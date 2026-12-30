package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.BuildSpec
import com.bitcoinwallet.core.wallet.FixedKeyAccount
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.SendBuildResult
import com.bitcoinwallet.core.wallet.Spendable
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.UtxoSet
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import com.bitcoinwallet.core.wallet.ScriptType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Fee math for fixed-key taproot (tree) wallets: the change output is P2TR
 * (43 vB), not P2WPKH (31 vB) — at 1 sat/vB the fee must still cover the
 * whole vsize, and the "zero fee" warning must not fire for a paying tx.
 */
class FeeWarnTest {
    private val net = NetworkType.MAINNET
    private val to = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"

    private fun treeAccount(): FixedKeyAccount {
        val internal = Ecc.pubKeyFromPriv(
            BigInteger(1, Hex.decode("6b973d88838f27366ed61c9ad6367663045cb456e28335c109e30717ae0c6baa")),
        )
        val leaf = Tapscript.multiA(
            2,
            listOf(1L, 2L, 3L).map {
                Taproot.xonly(Ecc.pubKeyFromPriv(BigInteger.valueOf(10_000 + it)))
            },
        )
        return FixedKeyAccount(net, internal, "{raw(${Hex.encode(leaf)})}")
    }

    private fun buildAt(account: FixedKeyAccount, rate: Long, feeSats: Long? = null): Pair<Long, Long> {
        val wallet = WalletData(
            id = "t", name = "t", network = net, kind = WalletKind.WATCH_ONLY,
            scriptType = ScriptType.P2TR, createdAt = 0,
        )
        val utxos = UtxoSet(
            listOf(Spendable("ee".repeat(32), 0, 100_000, 0, 0, confirmed = true)),
            confirmedSats = 100_000, totalSats = 100_000,
        )
        val result = TxBuilder.build(
            account, wallet, utxos,
            BuildSpec(
                outputs = listOf(OutSpec.Payment(to, 50_000), OutSpec.Change),
                feeRateSatVb = rate,
                feeSats = feeSats,
                selectedUtxoIds = listOf("ee".repeat(32) + ":0"),
            ),
        )
        return when (result) {
            is SendBuildResult.ReadyToBroadcast -> result.feeSats to result.vsize
            is SendBuildResult.RequiresSignatures -> result.feeSats to result.vsizeEstimate
        }
    }

    @Test
    fun `1 sat per vB fee covers the whole taproot transaction - no zero-fee warning`() {
        val account = treeAccount()
        val (fee, vsize) = buildAt(account, rate = 1)
        assertTrue("fee $fee must cover vsize $vsize", fee >= vsize)
        val warnings = TxBuilder.warnings(fee, vsize, 50_000, 100_000, 1, 2, false)
        assertTrue(
            "no zero/sub-minimum warning for a paying tx: $warnings",
            warnings.none { it.contains("fee", ignoreCase = true) && it.contains("relay") },
        )
    }

    @Test
    fun `below-minimum fee gets an explicit warning with numbers`() {
        val (fee, vsize) = buildAt(treeAccount(), rate = 1, feeSats = 5)
        val warnings = TxBuilder.warnings(fee, vsize, 50_000, 100_000, 1, 2, false)
        assertTrue(warnings.any { it.contains("below the 1 sat/vB minimum") && it.contains("5 sats") })
    }

    @Test
    fun `zero fee keeps its dedicated warning`() {
        val warnings = TxBuilder.warnings(0, 154, 50_000, 100_000, 1, 2, false)
        assertTrue(warnings.any { it.startsWith("Zero fee") })
    }
}
