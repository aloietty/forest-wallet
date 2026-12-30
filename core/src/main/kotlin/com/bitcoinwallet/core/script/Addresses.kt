package com.bitcoinwallet.core.script

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Base58Check
import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.crypto.Taproot

class AddressException(message: String) : Exception(message)

enum class AddressType(val label: String, val short: String) {
    P2PKH("Legacy (P2PKH)", "P2PKH"),
    P2SH("P2SH", "P2SH"),
    P2WPKH("Bech32 (P2WPKH)", "P2WPKH"),
    P2WSH("Bech32 (P2WSH)", "P2WSH"),
    P2TR("Taproot (P2TR)", "P2TR"),
    SEGWIT_OTHER("SegWit v2-16", "SegWit v2-16"),
}

data class ParsedAddress(
    val type: AddressType,
    val scriptPubKey: ByteArray,
    val hrp: String,
)

/** Encoding and parsing of Bitcoin addresses (base58 + bech32/bech32m). */
object Addresses {

    fun p2wpkh(pubKey: ByteArray, network: NetworkType): String =
        Bech32.segwitEncode(network.bech32Hrp, 0, Hashes.hash160(pubKey))

    fun p2wsh(witnessScript: ByteArray, network: NetworkType): String =
        Bech32.segwitEncode(network.bech32Hrp, 0, Hashes.sha256(witnessScript))

    /** Legacy P2PKH: base58check(version || hash160(pubkey)). */
    fun p2pkh(pubKey: ByteArray, network: NetworkType): String {
        val version = if (network.isTestnet) 0x6f else 0x00
        return Base58Check.encode(byteArrayOf(version.toByte()) + Hashes.hash160(pubKey))
    }

    /** Nested SegWit P2SH-P2WPKH: hash160 of the redeem script (0014{keyhash}) inside P2SH. */
    fun p2shP2wpkh(pubKey: ByteArray, network: NetworkType): String {
        val redeem = Scripts.p2wpkhScriptPubKey(Hashes.hash160(pubKey))
        val version = if (network.isTestnet) 0xc4 else 0x05
        return Base58Check.encode(byteArrayOf(version.toByte()) + Hashes.hash160(redeem))
    }

    /** Taproot P2TR: bech32m(witness v1, tweaked output key). */
    fun p2tr(pubKey: ByteArray, network: NetworkType): String =
        Bech32.segwitEncode(network.bech32Hrp, 1, Taproot.outputKey(pubKey))

    /**
     * Best-effort scriptPubKey -> address (used to decode raw transactions from
     * Electrum servers). Returns null for non-standard scripts.
     */
    fun scriptToAddress(script: ByteArray, network: NetworkType): String? = try {
        val n = script.size
        when {
            // P2PKH: OP_DUP OP_HASH160 <20> OP_EQUALVERIFY OP_CHECKSIG
            n == 25 && script[0] == 0x76.toByte() && script[1] == 0xa9.toByte() &&
                script[2] == 20.toByte() && script[23] == 0x88.toByte() && script[24] == 0xac.toByte() ->
                Base58Check.encode(
                    byteArrayOf((if (network.isTestnet) 0x6f else 0x00).toByte()) +
                        script.copyOfRange(3, 23),
                )
            // P2SH: OP_HASH160 <20> OP_EQUAL
            n == 23 && script[0] == 0xa9.toByte() && script[1] == 20.toByte() && script[22] == 0x87.toByte() ->
                Base58Check.encode(
                    byteArrayOf((if (network.isTestnet) 0xc4 else 0x05).toByte()) +
                        script.copyOfRange(2, 22),
                )
            // P2WPKH / P2WSH: OP_0 <20|32>
            n == 22 && script[0] == 0x00.toByte() && script[1] == 20.toByte() ->
                Bech32.segwitEncode(network.bech32Hrp, 0, script.copyOfRange(2, 22))
            n == 34 && script[0] == 0x00.toByte() && script[1] == 32.toByte() ->
                Bech32.segwitEncode(network.bech32Hrp, 0, script.copyOfRange(2, 34))
            // P2TR: OP_1 <32>
            n == 34 && script[0] == 0x51.toByte() && script[1] == 32.toByte() ->
                Bech32.segwitEncode(network.bech32Hrp, 1, script.copyOfRange(2, 34))
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** The P2SH-P2WPKH redeem script: 0014{hash160(pubkey)}. */
    fun p2shP2wpkhRedeemScript(pubKey: ByteArray): ByteArray =
        Scripts.p2wpkhScriptPubKey(Hashes.hash160(pubKey))

    /**
     * Parses an address for use as a send destination. Throws [AddressException] with a
     * user-friendly message (including cross-network mistakes).
     */
    fun parse(address: String, expected: NetworkType): ParsedAddress {
        val a = address.trim()
        if (a.isEmpty()) throw AddressException("Address is empty")
        val lower = a.lowercase()
        if (lower.startsWith("bc1") || lower.startsWith("tb1") || lower.startsWith("bcrt1")) {
            val sw = Bech32.segwitDecode(a) ?: throw AddressException("This is not a valid segwit address")
            when (sw.hrp) {
                expected.bech32Hrp -> Unit
                "bc" -> throw AddressException("This is a Mainnet address but this wallet is on ${expected.displayName}")
                "tb" -> throw AddressException("This is a Testnet address but this wallet is on ${expected.displayName}")
                "bcrt" -> throw AddressException("Regtest addresses are not supported")
                else -> throw AddressException("Unrecognized address prefix '${sw.hrp}'")
            }
            val versionOp = if (sw.witnessVersion == 0) 0x00 else 0x50 + sw.witnessVersion
            val spk = byteArrayOf(versionOp.toByte()) +
                com.bitcoinwallet.core.util.Bytes.varbytes(sw.program)
            val type = when {
                sw.witnessVersion == 0 && sw.program.size == 20 -> AddressType.P2WPKH
                sw.witnessVersion == 0 && sw.program.size == 32 -> AddressType.P2WSH
                sw.witnessVersion == 1 && sw.program.size == 32 -> AddressType.P2TR
                else -> AddressType.SEGWIT_OTHER
            }
            return ParsedAddress(type, spk, sw.hrp)
        }
        // Base58 (legacy / P2SH)
        val payload = try {
            Base58Check.decode(a)
        } catch (e: IllegalArgumentException) {
            throw AddressException("Not a valid Bitcoin address")
        }
        if (payload.size != 21) throw AddressException("Not a valid Bitcoin address")
        val version = payload[0].toInt() and 0xff
        val hash = payload.copyOfRange(1, 21)
        val isMainnetKey = version == 0x00 || version == 0x05
        val isTestnetKey = version == 0x6f || version == 0xc4
        if (expected.isTestnet && isMainnetKey) {
            throw AddressException("This is a Mainnet address but this wallet is on ${expected.displayName}")
        }
        if (!expected.isTestnet && isTestnetKey) {
            throw AddressException("This is a Testnet address but this wallet is on ${expected.displayName}")
        }
        return when (version) {
            0x00, 0x6f -> ParsedAddress(AddressType.P2PKH, Scripts.p2pkhScriptPubKey(hash), "base58")
            0x05, 0xc4 -> ParsedAddress(AddressType.P2SH, Scripts.p2shScriptPubKey(hash), "base58")
            else -> throw AddressException("Not a valid Bitcoin address")
        }
    }

    /** Best-effort validity check without network context (used for previews). */
    fun quickValidate(address: String, network: NetworkType): Boolean = try {
        parse(address, network)
        true
    } catch (e: Exception) {
        false
    }
}
