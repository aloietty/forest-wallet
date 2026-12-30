package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import java.math.BigInteger

class ExtendedKeyException(message: String) : Exception(message)

/** What kind of script an extended key version (SLIP-132) suggests. */
enum class ScriptTypeHint { LEGACY, P2WPKH, P2SH_P2WPKH, P2WSH }

/**
 * BIP-32 extended keys: parsing/serialization (xprv/xpub, tprv/tpub, zprv/zpub, ...) and
 * hardened / public child derivation.
 */
class ExtendedKey(
    /** 33 bytes: 0x00 + 32-byte private key, or a compressed public key. */
    val keyBytes: ByteArray,
    val chainCode: ByteArray,
    val depth: Int,
    val parentFingerprint: ByteArray,
    val childNumber: Long,
) {
    init {
        require(keyBytes.size == 33) { "Key data must be 33 bytes" }
        require(chainCode.size == 32) { "Chain code must be 32 bytes" }
        require(depth in 0..255) { "Depth must be 0..255" }
        require(parentFingerprint.size == 4) { "Parent fingerprint must be 4 bytes" }
        require(childNumber in 0..0xffffffffL) { "Child number out of range" }
        if (!isPrivate) {
            require(keyBytes[0] == 0x02.toByte() || keyBytes[0] == 0x03.toByte()) {
                "Public key must be compressed"
            }
        }
    }

    val isPrivate: Boolean get() = keyBytes[0] == 0x00.toByte()

    val privKey: BigInteger?
        get() = if (isPrivate) BigInteger(1, keyBytes.copyOfRange(1, 33)) else null

    /** Compressed public key bytes. */
    val pubKey: ByteArray
        get() = if (isPrivate) Ecc.pubKeyFromPriv(privKey!!) else keyBytes

    /** First 4 bytes of hash160(pubKey). */
    val fingerprint: ByteArray get() = Hashes.hash160(pubKey).copyOf(4)

    val hardened: Boolean get() = childNumber >= HARDENED_OFFSET

    fun deriveChild(index: Long, hardened: Boolean): ExtendedKey {
        require(index in 0 until HARDENED_OFFSET) { "Index out of range" }
        val data: ByteArray
        val childKey: ByteArray
        if (hardened) {
            val priv = privKey ?: throw ExtendedKeyException("Cannot derive a hardened child from a public key")
            data = byteArrayOf(0x00) + keyBytes.copyOfRange(1, 33) + Bytes.uint32BE(index + HARDENED_OFFSET)
            val i = Hashes.hmacSha512(chainCode, data)
            val il = BigInteger(1, i.copyOfRange(0, 32))
            if (il >= Ecc.CURVE_ORDER || il.signum() == 0) throw ExtendedKeyException("Invalid child key (IL >= n)")
            val childPriv = il.add(priv).mod(Ecc.CURVE_ORDER)
            if (childPriv.signum() == 0) throw ExtendedKeyException("Invalid child key (zero)")
            childKey = byteArrayOf(0x00) + Bytes.bigIntToBytes(childPriv, 32)
            return ExtendedKey(
                childKey, i.copyOfRange(32, 64), depth + 1, fingerprint,
                index + HARDENED_OFFSET,
            )
        } else {
            data = pubKey + Bytes.uint32BE(index)
            val i = Hashes.hmacSha512(chainCode, data)
            val il = BigInteger(1, i.copyOfRange(0, 32))
            if (il >= Ecc.CURVE_ORDER) throw ExtendedKeyException("Invalid child key (IL >= n)")
            childKey = if (isPrivate) {
                val childPriv = il.add(privKey!!).mod(Ecc.CURVE_ORDER)
                if (childPriv.signum() == 0) throw ExtendedKeyException("Invalid child key (zero)")
                byteArrayOf(0x00) + Bytes.bigIntToBytes(childPriv, 32)
            } else {
                val gMul = Ecc.multiplyG(il)
                Ecc.pointAdd(pubKey, gMul)
                    ?: throw ExtendedKeyException("Point at infinity during public derivation")
            }
            return ExtendedKey(childKey, i.copyOfRange(32, 64), depth + 1, fingerprint, index)
        }
    }

    /**
     * Derives a path such as "m/84'/0'/0'/0/5" (absolute) or "0/5" (relative to this key).
     * Hardened markers: ', h or H.
     */
    fun derivePath(path: String): ExtendedKey {
        val p = path.trim()
        if (p.isEmpty() || p == "m" || p == "M") return this
        var rest = p
        if (rest.startsWith("m/") || rest.startsWith("M/")) rest = rest.substring(2)
        var key = this
        for (part in rest.split("/")) {
            if (part.isEmpty()) throw ExtendedKeyException("Empty element in path: $path")
            val hardened = part.endsWith("'") || part.endsWith("h") || part.endsWith("H")
            val numberPart = if (hardened) part.dropLast(1) else part
            val index = numberPart.toLongOrNull()
                ?: throw ExtendedKeyException("Invalid path element '$part' in $path")
            if (index < 0 || index >= HARDENED_OFFSET) throw ExtendedKeyException("Index out of range in $path")
            key = key.deriveChild(index, hardened)
        }
        return key
    }

    /**
     * Serializes with the given version bytes. When [serializePublic] is true the public
     * key is written even if this is a private key (i.e. xpub serialization).
     */
    fun serialize(versionBytes: ByteArray, serializePublic: Boolean = false): String {
        val keyData = if (serializePublic) pubKey else keyBytes
        val data = versionBytes +
            byteArrayOf(depth.toByte()) +
            parentFingerprint +
            Bytes.uint32BE(childNumber) +
            chainCode +
            keyData
        return Base58Check.encode(data)
    }

    fun serializeXprv(networkVersionHex: String): String {
        require(isPrivate) { "Cannot serialize a public key as xprv" }
        return serialize(Hex.decode(networkVersionHex), serializePublic = false)
    }

    fun serializeXpub(networkVersionHex: String): String =
        serialize(Hex.decode(networkVersionHex), serializePublic = true)

    override fun equals(other: Any?): Boolean =
        other is ExtendedKey &&
            keyBytes.contentEquals(other.keyBytes) &&
            chainCode.contentEquals(other.chainCode) &&
            depth == other.depth &&
            childNumber == other.childNumber

    override fun hashCode(): Int = keyBytes.contentHashCode() * 31 + chainCode.contentHashCode()

    data class Parsed(
        val key: ExtendedKey,
        val versionHex: String,
        val isPrivate: Boolean,
        val scriptHint: ScriptTypeHint,
    )

    companion object {
        const val HARDENED_OFFSET = 0x80000000L

        /** master key from a BIP-39 seed. */
        fun fromSeed(seed: ByteArray): ExtendedKey {
            require(seed.size in 16..64) { "Seed length out of range" }
            val i = Hashes.hmacSha512("Bitcoin seed".toByteArray(Charsets.US_ASCII), seed)
            val il = BigInteger(1, i.copyOfRange(0, 32))
            require(il.signum() > 0 && il < Ecc.CURVE_ORDER) { "Invalid master key" }
            return ExtendedKey(
                byteArrayOf(0x00) + i.copyOfRange(0, 32),
                i.copyOfRange(32, 64),
                0,
                ByteArray(4),
                0,
            )
        }

        // SLIP-132 version bytes -> (isPrivate, script hint)
        private val VERSIONS: Map<String, Pair<Boolean, ScriptTypeHint>> = mapOf(
            "0488ade4" to Pair(true, ScriptTypeHint.LEGACY),   // xprv
            "0488b21e" to Pair(false, ScriptTypeHint.LEGACY),  // xpub
            "04358394" to Pair(true, ScriptTypeHint.LEGACY),   // tprv
            "043587cf" to Pair(false, ScriptTypeHint.LEGACY),  // tpub
            "04b2430c" to Pair(true, ScriptTypeHint.P2WPKH),   // zprv
            "04b24746" to Pair(false, ScriptTypeHint.P2WPKH),  // zpub
            "045f18bc" to Pair(true, ScriptTypeHint.P2WPKH),   // vprv
            "045f1cf6" to Pair(false, ScriptTypeHint.P2WPKH),  // vpub
            "0295b005" to Pair(true, ScriptTypeHint.P2SH_P2WPKH), // yprv
            "0295b43f" to Pair(false, ScriptTypeHint.P2SH_P2WPKH),// ypub
            "044a4e28" to Pair(true, ScriptTypeHint.P2SH_P2WPKH), // uprv
            "044a5262" to Pair(false, ScriptTypeHint.P2SH_P2WPKH),// upub
        )

        /** Parses a base58 extended key of any known version. */
        fun parse(encoded: String): Parsed {
            val trimmed = encoded.trim()
            val payload = try {
                Base58Check.decode(trimmed)
            } catch (e: IllegalArgumentException) {
                throw ExtendedKeyException("Not a valid extended key: ${e.message}")
            }
            if (payload.size != 78) throw ExtendedKeyException("Extended key must decode to 78 bytes")
            val versionHex = Hex.encode(payload.copyOfRange(0, 4))
            val meta = VERSIONS[versionHex]
                ?: throw ExtendedKeyException("Unknown extended key version $versionHex")
            val depth = payload[4].toInt() and 0xff
            val parentFingerprint = payload.copyOfRange(5, 9)
            val childNumber = Bytes.readUint32BE(payload, 9)
            val chainCode = payload.copyOfRange(13, 45)
            val keyData = payload.copyOfRange(45, 78)
            if (meta.first && keyData[0] != 0x00.toByte()) {
                throw ExtendedKeyException("Private extended key must have 0x00-padded key data")
            }
            val key = ExtendedKey(keyData, chainCode, depth, parentFingerprint, childNumber)
            if (!key.isPrivate) {
                try {
                    Ecc.decodePubKey(key.keyBytes)
                } catch (e: Exception) {
                    throw ExtendedKeyException("Invalid public key data")
                }
            }
            return Parsed(key, versionHex, meta.first, meta.second)
        }
    }
}
