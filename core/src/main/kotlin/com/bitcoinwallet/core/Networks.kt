package com.bitcoinwallet.core

import kotlinx.serialization.Serializable

/** Bitcoin networks supported by the wallet. */
@Serializable
enum class NetworkType(
    val displayName: String,
    val bech32Hrp: String,
    val coinType: Long,
    val explorerBase: String,
    val xprvVersion: String,
    val xpubVersion: String,
) {
    MAINNET("Mainnet", "bc", 0L, "https://mempool.space", "0488ade4", "0488b21e"),
    TESTNET3("Testnet3", "tb", 1L, "https://mempool.space/testnet", "04358394", "043587cf"),
    TESTNET4("Testnet4", "tb", 1L, "https://mempool.space/testnet4", "04358394", "043587cf"),
    ;

    val isTestnet: Boolean get() = this != MAINNET

    fun explorerTxUrl(txid: String): String = "$explorerBase/tx/$txid"
    fun explorerAddressUrl(address: String): String = "$explorerBase/address/$address"

    companion object {
        fun fromName(name: String): NetworkType = entries.firstOrNull { it.name == name } ?: TESTNET4
    }
}
