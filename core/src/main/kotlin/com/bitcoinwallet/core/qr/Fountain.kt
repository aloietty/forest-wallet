package com.bitcoinwallet.core.qr

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * Luby-transform fountain codes for BC-UR multipart payloads, ported line for
 * line from the reference implementations (BlockchainCommons URKit /
 * sparrowwallet hummingbird) so parts produced by Sparrow, BlueWallet,
 * Keystone, Nunchuk … decode here, and our parts decode there.
 */
object Fountain {

    class FountainException(message: String) : Exception(message)

    // ------------------------------------------------------------ xoshiro256** RNG

    /**
     * xoshiro256** seeded from arbitrary bytes via SHA-256. Exactly matches
     * RandomXoshiro256StarStar from the reference implementation, including
     * nextDouble / nextInt(lower, count) semantics.
     */
    class Xoshiro256StarStar(seed: ByteArray) {
        private var s0: Long
        private var s1: Long
        private var s2: Long
        private var s3: Long

        constructor(seed: String) : this(seed.toByteArray(Charsets.UTF_8))

        init {
            val digest = MessageDigest.getInstance("SHA-256").digest(seed)
            fun be64(off: Int): Long {
                var v = 0L
                for (n in 0 until 8) v = (v shl 8) or (digest[off + n].toLong() and 0xFF)
                return v
            }
            s0 = be64(0); s1 = be64(8); s2 = be64(16); s3 = be64(24)
        }

        fun nextLong(): Long {
            val result = rotl(s1 * 5, 7) * 9
            val t = s1 shl 17
            s2 = s2 xor s0
            s3 = s3 xor s1
            s1 = s1 xor s2
            s0 = s0 xor s3
            s2 = s2 xor t
            s3 = rotl(s3, 45)
            return result
        }

        fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

        /** Reference nextInt(lowerBound, count): floor(nextDouble() * count) + lowerBound. */
        fun nextInt(lowerBound: Int, count: Int): Int =
            (nextDouble() * count).toInt() + lowerBound

        /** Fills data with random bytes, matching reference nextData(). */
        fun nextData(data: ByteArray) {
            for (i in data.indices) data[i] = nextInt(0, 256).toByte()
        }

        private fun rotl(x: Long, k: Int): Long = (x shl k) or (x ushr (64 - k))
    }

    // ------------------------------------------------------------ Walker-Vose alias sampler

    /** Samples an index from a weighted distribution; exact port of reference RandomSampler. */
    class RandomSampler(probabilities: List<Double>) {
        private val probs: DoubleArray
        private val aliases: IntArray

        init {
            if (probabilities.any { it < 0 }) throw IllegalArgumentException("probabilities must be >= 0")
            val sum = probabilities.sum()
            val n = probabilities.size
            val p = probabilities.map { it * n / sum }.toMutableList()

            // reference note: "at variance from Schwarz, we reverse the index order"
            val small = ArrayDeque<Int>()
            val large = ArrayDeque<Int>()
            for (i in n - 1 downTo 0) {
                if (p[i] < 1.0) small.addLast(i) else large.addLast(i)
            }

            probs = DoubleArray(n)
            aliases = IntArray(n)
            while (small.isNotEmpty() && large.isNotEmpty()) {
                val a = small.removeLast()
                val g = large.removeLast()
                probs[a] = p[a]
                aliases[a] = g
                p[g] = p[g] + p[a] - 1
                if (p[g] < 1.0) small.addLast(g) else large.addLast(g)
            }
            while (large.isNotEmpty()) probs[large.removeLast()] = 1.0
            while (small.isNotEmpty()) probs[small.removeLast()] = 1.0
        }

        fun next(rng: Xoshiro256StarStar): Int {
            val r1 = rng.nextDouble()
            val r2 = rng.nextDouble()
            val n = probs.size
            val i = (n * r1).toInt()
            return if (r2 < probs[i]) i else aliases[i]
        }
    }

    // ------------------------------------------------------------ fragment selection

    /**
     * Which fragments are XOR-mixed into part [seqNum]. Parts 1..seqLen are
     * the unmixed fragments themselves; later parts are pseudo-random mixtures
     * chosen deterministically from (seqNum, checksum).
     */
    fun chooseFragments(seqNum: Long, seqLen: Int, checksum: Long): List<Int> {
        if (seqNum <= seqLen) {
            return listOf((seqNum - 1).toInt())
        }
        val seed = ByteArray(8)
        fun putBe32(off: Int, v: Long) {
            val vv = v and 0xFFFFFFFFL // reference truncates to int first
            for (i in 0 until 4) seed[off + i] = ((vv ushr (24 - 8 * i)) and 0xFF).toByte()
        }
        putBe32(0, seqNum)
        putBe32(4, checksum)
        val rng = Xoshiro256StarStar(seed)
        val degree = chooseDegree(seqLen, rng)
        val indexes = (0 until seqLen).toMutableList()
        val shuffled = mutableListOf<Int>()
        while (indexes.isNotEmpty()) {
            val index = rng.nextInt(0, indexes.size)
            shuffled.add(indexes.removeAt(index))
        }
        return shuffled.subList(0, degree)
    }

    private fun chooseDegree(seqLen: Int, rng: Xoshiro256StarStar): Int {
        val probabilities = (1..seqLen).map { 1.0 / it }
        val sampler = RandomSampler(probabilities)
        return sampler.next(rng) + 1
    }

    // ------------------------------------------------------------ encoder

    /** One fountain part: [seqNum, seqLen, messageLen, checksum, data] as CBOR. */
    class Part(
        val seqNum: Long,
        val seqLen: Int,
        val messageLen: Int,
        val checksum: Long,
        val data: ByteArray,
    ) {
        val cborBytes: ByteArray
            get() {
                val out = ByteArrayOutputStream()
                Cbor.writeArrayHeader(out, 5)
                Cbor.writeUint(out, seqNum)
                Cbor.writeUint(out, seqLen.toLong())
                Cbor.writeUint(out, messageLen.toLong())
                Cbor.writeUint(out, checksum)
                Cbor.writeBytes(out, data)
                return out.toByteArray()
            }

        override fun equals(other: Any?): Boolean =
            other is Part && other.seqNum == seqNum && other.seqLen == seqLen &&
                other.messageLen == messageLen && other.checksum == checksum &&
                other.data.contentEquals(data)

        override fun hashCode(): Int {
            var r = (seqNum xor (seqNum ushr 32)).toInt()
            r = 31 * r + seqLen
            r = 31 * r + messageLen
            r = 31 * r + (checksum xor (checksum ushr 32)).toInt()
            r = 31 * r + data.contentHashCode()
            return r
        }

        companion object {
            fun fromCborBytes(cbor: ByteArray): Part {
                val reader = Cbor.Reader(cbor)
                val items = reader.parseArray() ?: throw FountainException("bad fountain part CBOR")
                if (items.size != 5) throw FountainException("bad fountain part CBOR")
                val seqNum = (items[0] as Cbor.Item.Uint).value
                val seqLen = (items[1] as Cbor.Item.Uint).value
                val messageLen = (items[2] as Cbor.Item.Uint).value
                val checksum = (items[3] as Cbor.Item.Uint).value
                val data = (items[4] as Cbor.Item.Bytes).value
                return Part(seqNum, seqLen.toInt(), messageLen.toInt(), checksum, data)
            }
        }
    }

    class Encoder(message: ByteArray, maxFragmentLen: Int, minFragmentLen: Int = 10, firstSeqNum: Long = 0) {
        val messageLen = message.size
        val checksum: Long
        val fragmentLen: Int
        val fragments: List<ByteArray>
        var seqNum = firstSeqNum
            private set
        val seqLen: Int get() = fragments.size

        init {
            val crc = CRC32()
            crc.update(message)
            checksum = crc.value
            fragmentLen = findNominalFragmentLength(messageLen, minFragmentLen, maxFragmentLen)
            fragments = partitionMessage(message, fragmentLen)
        }

        fun isSinglePart(): Boolean = seqLen == 1

        fun nextPart(): Part {
            seqNum += 1
            val indexes = chooseFragments(seqNum, seqLen, checksum)
            val mixed = mix(indexes)
            return Part(seqNum, seqLen, messageLen, checksum, mixed)
        }

        private fun mix(indexes: List<Int>): ByteArray {
            val result = ByteArray(fragmentLen)
            for (index in indexes) {
                val f = fragments[index]
                for (i in result.indices) result[i] = (result[i].toInt() xor f[i].toInt()).toByte()
            }
            return result
        }

        companion object {
            internal fun partitionMessage(message: ByteArray, fragmentLen: Int): List<ByteArray> {
                val count = Math.ceil(message.size / fragmentLen.toDouble()).toInt()
                val out = mutableListOf<ByteArray>()
                var start = 0
                repeat(count) {
                    val end = minOf(start + fragmentLen, message.size)
                    val frag = message.copyOfRange(start, end)
                    // pad the final fragment up to fragmentLen
                    out.add(if (frag.size < fragmentLen) frag + ByteArray(fragmentLen - frag.size) else frag)
                    start += fragmentLen
                }
                return out
            }

            internal fun findNominalFragmentLength(messageLen: Int, minFragmentLen: Int, maxFragmentLen: Int): Int {
                val maxFragmentCount = maxOf(1, messageLen / minFragmentLen)
                var fragmentLen = 0
                for (fragmentCount in 1..maxFragmentCount) {
                    fragmentLen = Math.ceil(messageLen / fragmentCount.toDouble()).toInt()
                    if (fragmentLen <= maxFragmentLen) break
                }
                return fragmentLen
            }

            internal fun joinFragments(fragments: List<ByteArray>, messageLen: Int): ByteArray {
                val all = ByteArrayOutputStream()
                for (f in fragments) all.write(f)
                return all.toByteArray().copyOf(messageLen)
            }
        }
    }

    // ------------------------------------------------------------ decoder

    class DecoderResult(val data: ByteArray, val error: String?)

    private class InnerPart(val indexes: List<Int>, val data: ByteArray) {
        val isSimple get() = indexes.size == 1
        val firstIndex get() = indexes[0]
    }

    /**
     * Incremental fountain decoder: feed parts in any order; solves the system
     * by XOR-reduction (Gaussian elimination over GF(2)) as parts arrive.
     */
    class Decoder {
        private val receivedPartIndexes = sortedSetOf<Int>()
        private val simpleParts = LinkedHashMap<List<Int>, InnerPart>()
        private var mixedParts = LinkedHashMap<List<Int>, InnerPart>()
        private val queuedParts = ArrayDeque<InnerPart>()
        private val processedPartHashes = HashSet<Int>()
        var processedPartsCount = 0
            private set
        var result: DecoderResult? = null
            private set

        private var expectedPartIndexes: Set<Int>? = null
        private var expectedMessageLen = 0
        private var expectedChecksum = 0L
        private var expectedFragmentLen = 0

        val expectedPartCount: Int get() = expectedPartIndexes?.size ?: 0
        val receivedCount: Int get() = receivedPartIndexes.size

        /** Forget all state and start over. */
        fun reset() {
            receivedPartIndexes.clear()
            simpleParts.clear()
            mixedParts = LinkedHashMap()
            queuedParts.clear()
            processedPartHashes.clear()
            processedPartsCount = 0
            result = null
            expectedPartIndexes = null
            expectedMessageLen = 0
            expectedChecksum = 0
            expectedFragmentLen = 0
        }

        /** @return true if the part was accepted (and possibly completed the message). */
        fun receivePart(encoderPart: Part): Boolean {
            if (result != null) return false
            if (!validatePart(encoderPart)) return false

            val part = InnerPart(chooseFragments(encoderPart.seqNum, encoderPart.seqLen, encoderPart.checksum), encoderPart.data)
            queuedParts.addLast(part)

            while (result == null && queuedParts.isNotEmpty()) {
                val next = queuedParts.removeFirst()
                if (next.isSimple) processSimplePart(next) else processMixedPart(next)
            }

            if (processedPartHashes.add(encoderPart.hashCode())) processedPartsCount++
            return true
        }

        private fun validatePart(part: Part): Boolean {
            val expected = expectedPartIndexes
            if (expected == null) {
                expectedPartIndexes = (0 until part.seqLen).toSet()
                expectedMessageLen = part.messageLen
                expectedChecksum = part.checksum
                expectedFragmentLen = part.data.size
                return true
            }
            return expectedPartCount == part.seqLen && expectedMessageLen == part.messageLen &&
                expectedChecksum == part.checksum && expectedFragmentLen == part.data.size
        }

        private fun processSimplePart(part: InnerPart) {
            val fragmentIndex = part.firstIndex
            if (fragmentIndex in receivedPartIndexes) return
            simpleParts[part.indexes] = part
            receivedPartIndexes.add(fragmentIndex)

            if (receivedPartIndexes == expectedPartIndexes) {
                val fragments = simpleParts.values.sortedBy { it.firstIndex }.map { it.data }
                val message = Encoder.joinFragments(fragments, expectedMessageLen)
                val crc = CRC32()
                crc.update(message)
                result = if (crc.value == expectedChecksum) {
                    DecoderResult(message, null)
                } else {
                    DecoderResult(ByteArray(0), "fountain checksum mismatch")
                }
            } else {
                reduceMixed(part)
            }
        }

        private fun processMixedPart(part: InnerPart) {
            if (mixedParts.containsKey(part.indexes)) return
            // reduce this part by all the others
            var p = part
            for (other in simpleParts.values) p = reducePart(p, other)
            for (other in mixedParts.values) p = reducePart(p, other)

            if (p.isSimple) {
                queuedParts.addLast(p)
            } else {
                reduceMixed(p)
                mixedParts[p.indexes] = p
            }
        }

        /** Reduce all mixed parts by [by]; any that become simple are queued. */
        private fun reduceMixed(by: InnerPart) {
            val newMixed = LinkedHashMap<List<Int>, InnerPart>()
            for (part in mixedParts.values) {
                val reduced = reducePart(part, by)
                if (reduced.isSimple) queuedParts.addLast(reduced) else newMixed[reduced.indexes] = reduced
            }
            mixedParts = newMixed
        }

        /**
         * Reduce part `a` by part `b` when b's fragments are a subset of a's:
         * new indexes = a - b, new data = a XOR b. Returns `a` unchanged when
         * not reducible.
         */
        private fun reducePart(a: InnerPart, b: InnerPart): InnerPart {
            if (!a.indexes.containsAll(b.indexes)) return a
            val newIndexes = a.indexes.toMutableList()
            newIndexes.removeAll(b.indexes)
            val newData = ByteArray(a.data.size)
            for (i in newData.indices) newData[i] = (a.data[i].toInt() xor b.data[i].toInt()).toByte()
            return InnerPart(newIndexes, newData)
        }
    }

    // ------------------------------------------------------------ minimal CBOR (just what UR needs)

    /** Encoder/decoder for the tiny slice of CBOR that UR fountain parts use. */
    object Cbor {
        sealed class Item {
            class Uint(val value: Long) : Item()
            class Bytes(val value: ByteArray) : Item()
            class Tagged(val tag: Long, val inner: Item) : Item()
        }

        fun writeArrayHeader(out: ByteArrayOutputStream, count: Int) {
            writeTypeAndLen(out, 4, count.toLong())
        }

        fun writeUint(out: ByteArrayOutputStream, value: Long) {
            require(value >= 0)
            writeTypeAndLen(out, 0, value)
        }

        fun writeBytes(out: ByteArrayOutputStream, data: ByteArray) {
            writeTypeAndLen(out, 2, data.size.toLong())
            out.write(data)
        }

        fun encodeBytes(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            writeBytes(out, data)
            return out.toByteArray()
        }

        /** Encodes a CBOR byte string wrapped in a tag (e.g. 37 for crypto-psbt). */
        fun encodeTaggedBytes(tag: Long, data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            writeTypeAndLen(out, 6, tag)
            writeBytes(out, data)
            return out.toByteArray()
        }

        private fun writeTypeAndLen(out: ByteArrayOutputStream, major: Int, value: Long) {
            val m = major shl 5
            when {
                value < 24 -> out.write(m or value.toInt())
                value < 0x100 -> {
                    out.write(m or 24); out.write(value.toInt())
                }
                value < 0x10000 -> {
                    out.write(m or 25)
                    out.write((value shr 8).toInt()); out.write(value.toInt())
                }
                value < 0x100000000L -> {
                    out.write(m or 26)
                    out.write(((value shr 24) and 0xFF).toInt())
                    out.write(((value shr 16) and 0xFF).toInt())
                    out.write(((value shr 8) and 0xFF).toInt())
                    out.write((value and 0xFF).toInt())
                }
                else -> {
                    out.write(m or 27)
                    for (shift in 56 downTo 0 step 8) out.write(((value shr shift) and 0xFF).toInt())
                }
            }
        }

        class Reader(private val bytes: ByteArray) {
            private var pos = 0

            fun readItem(): Item? {
                if (pos >= bytes.size) return null
                val first = bytes[pos++].toInt() and 0xFF
                val major = first shr 5
                val len = readLen(first and 0x1F) ?: return null
                return when (major) {
                    0 -> Item.Uint(len)
                    2 -> {
                        val data = bytes.copyOfRange(pos, pos + len.toInt())
                        pos += len.toInt()
                        Item.Bytes(data)
                    }
                    6 -> {
                        val inner = readItem() ?: return null
                        Item.Tagged(len, inner)
                    }
                    4 -> Item.Uint(len) // array header — caller handles specially
                    else -> null
                }
            }

            /** Parses a top-level array of items (uints / byte strings / tags). */
            fun parseArray(): List<Item>? {
                if (pos >= bytes.size) return null
                val first = bytes[pos++].toInt() and 0xFF
                if (first shr 5 != 4) return null
                val count = readLen(first and 0x1F) ?: return null
                val out = mutableListOf<Item>()
                repeat(count.toInt()) {
                    val item = readItem() ?: return null
                    out.add(item)
                }
                return out
            }

            private fun readLen(info: Int): Long? = when {
                info < 24 -> info.toLong()
                info == 24 -> readByte().toLong()
                info == 25 -> ((readByte().toLong() and 0xFF) shl 8) or (readByte().toLong() and 0xFF)
                info == 26 -> {
                    var v = 0L
                    repeat(4) { v = (v shl 8) or (readByte().toLong() and 0xFF) }
                    v
                }
                info == 27 -> {
                    var v = 0L
                    repeat(8) { v = (v shl 8) or (readByte().toLong() and 0xFF) }
                    v
                }
                else -> null // indefinite lengths unsupported
            }

            private fun readByte(): Int = if (pos < bytes.size) bytes[pos++].toInt() and 0xFF else -1
        }
    }
}
