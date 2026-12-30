package com.bitcoinwallet.core.transaction

import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import java.io.ByteArrayOutputStream

/** A transaction outpoint: txid (serialization byte order) + output index. */
class TxInput(
    /** 32-byte previous txid in SERIALIZATION order (little-endian vs. the display hex form). */
    val prevTxid: ByteArray,
    val prevIndex: Long,
    var scriptSig: ByteArray = ByteArray(0),
    var sequence: Long = DEFAULT_SEQUENCE,
) {
    var witness: MutableList<ByteArray>? = null

    init {
        require(prevTxid.size == 32) { "prevTxid must be 32 bytes" }
        require(prevIndex >= 0) { "prevIndex must be >= 0" }
        require(sequence in 0..0xffffffffL) { "sequence out of range" }
    }

    /** BIP-125 replace-by-fee signalling. */
    fun markRbf() {
        sequence = 0xfffffffdL
    }

    fun hasWitness(): Boolean = !witness.isNullOrEmpty()

    companion object {
        /** 0xffffffff — final, no RBF. */
        const val DEFAULT_SEQUENCE = 0xffffffffL

        /** Builds an input from the human-readable (big-endian) txid hex. */
        fun fromTxidHex(txidHex: String, prevIndex: Long): TxInput =
            TxInput(Bytes.reversed(Hex.decode(txidHex)), prevIndex)
    }
}

class TxOutput(
    val value: Long,
    val scriptPubKey: ByteArray,
) {
    init {
        require(value >= 0) { "Output value must be >= 0" }
        require(value <= MAX_MONEY) { "Output value above maximum" }
    }

    companion object {
        const val MAX_MONEY = 2_100_000_000_000_000L
    }
}

class Transaction(
    val version: Long = 2L,
    val inputs: MutableList<TxInput> = mutableListOf(),
    val outputs: MutableList<TxOutput> = mutableListOf(),
    val lockTime: Long = 0L,
) {
    fun hasWitness(): Boolean = inputs.any { it.hasWitness() }

    fun serialize(includeWitness: Boolean = hasWitness()): ByteArray {
        val useWitness = includeWitness && hasWitness()
        val out = ByteArrayOutputStream()
        out.write(Bytes.uint32LE(version))
        if (useWitness) {
            out.write(0x00)
            out.write(0x01)
        }
        out.write(Bytes.varint(inputs.size.toLong()))
        for (input in inputs) {
            out.write(input.prevTxid)
            out.write(Bytes.uint32LE(input.prevIndex))
            out.write(Bytes.varbytes(input.scriptSig))
            out.write(Bytes.uint32LE(input.sequence))
        }
        out.write(Bytes.varint(outputs.size.toLong()))
        for (o in outputs) {
            out.write(Bytes.uint64LE(o.value))
            out.write(Bytes.varbytes(o.scriptPubKey))
        }
        if (useWitness) {
            for (input in inputs) {
                val items = input.witness ?: mutableListOf()
                out.write(Bytes.varint(items.size.toLong()))
                for (item in items) out.write(Bytes.varbytes(item))
            }
        }
        out.write(Bytes.uint32LE(lockTime))
        return out.toByteArray()
    }

    fun toHex(): String = Hex.encode(serialize())

    /** txid bytes in DISPLAY order (reversed) for hashing/comparison. */
    fun txidBytes(): ByteArray = Bytes.reversed(Hashes.sha256d(serialize(false)))

    fun txid(): String = Hex.encode(txidBytes())

    fun baseSize(): Int = serialize(false).size

    fun totalSize(): Int = serialize(true).size

    fun weight(): Long = baseSize() * 3L + totalSize()

    /** Virtual size in vbytes. */
    fun vsize(): Long = (weight() + 3) / 4

    /** Deep copy (safe to mutate inputs/outputs). */
    fun copy(): Transaction {
        val tx = Transaction(version, mutableListOf(), mutableListOf(), lockTime)
        for (input in inputs) {
            val i = TxInput(input.prevTxid.copyOf(), input.prevIndex, input.scriptSig.copyOf(), input.sequence)
            input.witness?.let { i.witness = it.map { item -> item.copyOf() }.toMutableList() }
            tx.inputs.add(i)
        }
        for (o in outputs) tx.outputs.add(TxOutput(o.value, o.scriptPubKey.copyOf()))
        return tx
    }

    companion object {
        fun parse(bytes: ByteArray): Transaction {
            var pos = 0
            fun available() = bytes.size - pos

            fun read(n: Int): ByteArray {
                require(available() >= n) { "Transaction data truncated" }
                val r = bytes.copyOfRange(pos, pos + n)
                pos += n
                return r
            }

            fun readVarint(): Long {
                val (value, newPos) = Bytes.readVarint(bytes, pos)
                require(newPos <= bytes.size) { "Transaction data truncated" }
                pos = newPos
                return value
            }

            require(bytes.size >= 10) { "Transaction too short" }
            val version = Bytes.readUint32LE(bytes, 0)
            pos = 4
            var segwit = false
            if (bytes[pos].toInt() and 0xff == 0x00) {
                // marker
                pos++
                require(pos < bytes.size && bytes[pos].toInt() and 0xff == 0x01) { "Bad segwit flag" }
                pos++
                segwit = true
            }
            val inputCount = readVarint()
            require(inputCount in 1..0x7fffffffL) { "Bad input count" }
            val inputs = mutableListOf<TxInput>()
            repeat(inputCount.toInt()) {
                val prevTxid = read(32)
                val prevIndex = Bytes.readUint32LE(bytes, pos)
                pos += 4
                val scriptLen = readVarint().toInt()
                val scriptSig = read(scriptLen)
                val sequence = Bytes.readUint32LE(bytes, pos)
                pos += 4
                inputs.add(TxInput(prevTxid, prevIndex, scriptSig, sequence))
            }
            val outputCount = readVarint()
            require(outputCount in 0..0x7fffffffL) { "Bad output count" }
            val outputs = mutableListOf<TxOutput>()
            repeat(outputCount.toInt()) {
                val value = Bytes.readUint64LE(bytes, pos)
                pos += 8
                val scriptLen = readVarint().toInt()
                val spk = read(scriptLen)
                outputs.add(TxOutput(value, spk))
            }
            if (segwit) {
                for (input in inputs) {
                    val itemCount = readVarint().toInt()
                    val items = mutableListOf<ByteArray>()
                    repeat(itemCount) {
                        val itemLen = readVarint().toInt()
                        items.add(read(itemLen))
                    }
                    if (items.isNotEmpty()) input.witness = items
                }
            }
            val lockTime = Bytes.readUint32LE(bytes, pos)
            pos += 4
            require(pos == bytes.size) { "Trailing bytes after transaction" }
            return Transaction(version, inputs, outputs, lockTime)
        }

        fun fromHex(hex: String): Transaction = parse(Hex.decode(hex))
    }
}
