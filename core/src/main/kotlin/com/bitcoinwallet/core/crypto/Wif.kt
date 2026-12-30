package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.util.Bytes
import java.math.BigInteger

/** Wallet Import Format: base58check(0x80/0xEF || key || 0x01) for compressed keys. */
object Wif {
    fun encode(secretKey: BigInteger, network: NetworkType): String {
        val version = if (network.isTestnet) 0xef else 0x80
        val payload = byteArrayOf(version.toByte()) +
            Bytes.bigIntToBytes(secretKey, 32) +
            byteArrayOf(0x01) // compressed
        return Base58Check.encode(payload)
    }

    /** Decodes a WIF string; returns the secret scalar (network of the WIF is not checked). */
    /** True when [s] is plausibly a WIF string (base58, 51-52 chars, K/L/c/Q prefix). */
    fun looksLikeWif(s: String): Boolean =
        s.length in 51..52 && s[0] in "KLEQc"

    fun decode(wif: String): BigInteger {
        val data = Base58Check.decode(wif.trim())
        require(data.size == 33 || data.size == 34) { "Not a valid WIF key" }
        val version = data[0].toInt() and 0xff
        require(version == 0x80 || version == 0xef) { "Not a WIF version byte" }
        val key = BigInteger(1, data.copyOfRange(1, 33))
        require(key.signum() > 0 && key < Ecc.CURVE_ORDER) { "WIF key out of range" }
        return key
    }
}
