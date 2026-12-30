package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.crypto.Hashes
import kotlinx.serialization.Serializable

/**
 * The single-key script types the wallet can create: legacy (BIP-44), nested SegWit
 * (BIP-49), native SegWit (BIP-84) and Taproot (BIP-86). Multisig wallets are always
 * P2WSH and are not described by this enum.
 */
@Serializable
enum class ScriptType(
    val displayName: String,
    /** BIP-43 purpose value (44, 49, 84, 86). */
    val purpose: Int,
) {
    P2PKH("Legacy (P2PKH)", 44),
    P2SH_P2WPKH("Nested SegWit (P2SH)", 49),
    P2WPKH("Native SegWit (P2WPKH)", 84),
    P2TR("Taproot (P2TR)", 86);

    /** m/purpose'/coin'/account' */
    fun accountPath(coinType: Long, account: Int = 0): String = "m/$purpose'/$coinType'/$account'"

    /** Account-level xpub serialization version (SLIP-132) for this script type. */
    fun xpubVersion(network: NetworkType): String = when (this) {
        P2PKH -> network.xpubVersion // xpub / tpub
        P2SH_P2WPKH -> if (network.isTestnet) "044a5262" else "0295b43f" // upub / ypub
        P2WPKH -> if (network.isTestnet) "045f1cf6" else "04b24746" // vpub / zpub
        P2TR -> network.xpubVersion // no SLIP-132 standard for taproot
    }

    /** Account-level xprv serialization version (SLIP-132) for this script type. */
    fun xprvVersion(network: NetworkType): String = when (this) {
        P2PKH -> network.xprvVersion // xprv / tprv
        P2SH_P2WPKH -> if (network.isTestnet) "044a4e28" else "0295b005" // uprv / yprv
        P2WPKH -> if (network.isTestnet) "045f18bc" else "04b2430c" // vprv / zprv
        P2TR -> network.xprvVersion
    }

    /** Address for a compressed public key on [network]. */
    fun address(pubKey: ByteArray, network: NetworkType): String = when (this) {
        P2PKH -> Addresses.p2pkh(pubKey, network)
        P2SH_P2WPKH -> Addresses.p2shP2wpkh(pubKey, network)
        P2WPKH -> Addresses.p2wpkh(pubKey, network)
        P2TR -> Addresses.p2tr(pubKey, network)
    }

    /** scriptPubKey for a compressed public key. */
    fun scriptPubKey(pubKey: ByteArray): ByteArray = when (this) {
        P2PKH -> Scripts.p2pkhScriptPubKey(Hashes.hash160(pubKey))
        P2SH_P2WPKH -> Scripts.p2shScriptPubKey(Hashes.hash160(Addresses.p2shP2wpkhRedeemScript(pubKey)))
        P2WPKH -> Scripts.p2wpkhScriptPubKey(Hashes.hash160(pubKey))
        P2TR -> Taproot.outputScript(pubKey)
    }

    /** The BIP-174 redeem script for PSBT inputs of this type (nested SegWit only). */
    fun redeemScriptFor(pubKey: ByteArray): ByteArray? =
        if (this == P2SH_P2WPKH) Addresses.p2shP2wpkhRedeemScript(pubKey) else null

    /** Estimated input size (vbytes) for fee estimation. */
    fun inputVb(): Long = when (this) {
        P2PKH -> 149L
        P2SH_P2WPKH -> 91L
        P2WPKH -> 69L
        P2TR -> 58L
    }

    /** Change output size (vbytes). */
    fun changeVb(): Long = when (this) {
        P2PKH -> 34L
        P2SH_P2WPKH -> 32L
        P2WPKH -> 31L
        P2TR -> 43L
    }

    /** Address prefix examples for UI hints, per network (testnets use their own prefixes). */
    fun addressHint(network: NetworkType): String = when (this) {
        P2PKH -> if (network.isTestnet) "m/n…" else "1…"
        P2SH_P2WPKH -> if (network.isTestnet) "2…" else "3…"
        P2WPKH -> network.bech32Hrp + "1q…" // bc1q… / tb1q…
        P2TR -> network.bech32Hrp + "1p…" // bc1p… / tb1p…
    }

    companion object {
        fun fromPurpose(purpose: Int): ScriptType? = entries.firstOrNull { it.purpose == purpose }

        /** Best-effort inference from a parsed extended key's SLIP-132 hint. */
        fun fromKeyHint(hint: com.bitcoinwallet.core.crypto.ScriptTypeHint): ScriptType = when (hint) {
            com.bitcoinwallet.core.crypto.ScriptTypeHint.LEGACY -> P2PKH
            com.bitcoinwallet.core.crypto.ScriptTypeHint.P2SH_P2WPKH -> P2SH_P2WPKH
            else -> P2WPKH
        }
    }
}
