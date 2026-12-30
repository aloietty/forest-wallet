package com.bitcoinwallet.core.qr

import java.util.zip.CRC32

/**
 * Bytewords (Blockchain Commons BCR-2020-012): maps bytes to short words so
 * binary data stays human-readable and QR-friendly. UR payloads use the
 * "minimal" style: first + last letter of each word = 2 characters per byte.
 *
 * A 4-byte big-endian CRC32 checksum is appended before encoding and verified
 * on decode, so a mis-scanned UR part is rejected instead of silently
 * corrupting the transaction.
 */
object Bytewords {

    class BytewordsException(message: String) : Exception(message)

    // The 256 words, in value order, 4 letters each.
    private const val WORDS =
        "ableacidalsoapexaquaarchatomauntawayaxisbackbaldbarnbeltbetabias" +
            "bluebodybragbrewbulbbuzzcalmcashcatschefcityclawcodecolacookcost" +
            "cruxcurlcuspcyandarkdatadaysdelidicedietdoordowndrawdropdrumdull" +
            "dutyeacheasyechoedgeepicevenexamexiteyesfactfairfernfigsfilmfish" +
            "fizzflapflewfluxfoxyfreefrogfuelfundgalagamegeargemsgiftgirlglow" +
            "goodgraygrimgurugushgyrohalfhanghardhawkheathelphighhillholyhope" +
            "hornhutsicedideaidleinchinkyintoirisironitemjadejazzjoinjoltjowl" +
            "judojugsjumpjunkjurykeepkenokeptkeyskickkilnkingkitekiwiknoblamb" +
            "lavalazyleaflegsliarlimplionlistlogoloudloveluaulucklungmainmany" +
            "mathmazememomenumeowmildmintmissmonknailnavyneednewsnextnoonnote" +
            "numbobeyoboeomitonyxopenovalowlspaidpartpeckplaypluspoempoolpose" +
            "puffpumapurrquadquizraceramprealredorichroadrockroofrubyruinruns" +
            "rustsafesagascarsetssilkskewslotsoapsolosongstubsurfswantacotask" +
            "taxitenttiedtimetinytoiltombtoystriptunatwinuglyundouniturgeuser" +
            "vastveryvetovialvibeviewvisavoidvowswallwandwarmwaspwavewaxywebs" +
            "whatwhenwhizwolfworkyankyawnyellyogayurtzapszerozestzinczonezoom"

    private val words: List<String> by lazy {
        val out = mutableListOf<String>()
        var i = 0
        while (i < WORDS.length) {
            out.add(WORDS.substring(i, i + 4))
            i += 4
        }
        require(out.size == 256)
        out
    }

    private val wordToIndex: Map<String, Int> by lazy { words.withIndex().associate { (i, w) -> w to i } }

    /** value -> first + last letter, e.g. 0x00 "able" -> "ae". */
    private val minimalByIndex: List<String> by lazy { words.map { it.take(1) + it.takeLast(1) } }

    private val minimalToIndex: Map<String, Int> by lazy { minimalByIndex.withIndex().associate { (i, w) -> w to i } }

    /** Bytewords with spaces (used by some tools for display). */
    fun encodeStandard(data: ByteArray): String =
        (data + checksum(data)).joinToString(" ") { words[it.toInt() and 0xFF] }

    fun decodeStandard(text: String): ByteArray {
        val values = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { w ->
            (wordToIndex[w.lowercase()] ?: throw BytewordsException("unknown byteword '$w'")).toByte()
        }
        return stripChecksum(values.toByteArray())
    }

    /** Minimal bytewords (2 chars per byte) including the trailing checksum. */
    fun encodeMinimal(data: ByteArray): String {
        val withCrc = data + checksum(data)
        val sb = StringBuilder(withCrc.size * 2)
        for (b in withCrc) sb.append(minimalByIndex[b.toInt() and 0xFF])
        return sb.toString()
    }

    fun decodeMinimal(text: String): ByteArray {
        val t = text.lowercase().filter { !it.isWhitespace() }
        if (t.length % 2 != 0 || t.length < 8) throw BytewordsException("bad bytewords length")
        val values = ByteArray(t.length / 2)
        for (i in values.indices) {
            values[i] = (minimalToIndex[t.substring(i * 2, i * 2 + 2)]
                ?: throw BytewordsException("unknown byteword pair '${t.substring(i * 2, i * 2 + 2)}'")).toByte()
        }
        return stripChecksum(values)
    }

    // ------------------------------------------------------------------ internals

    private fun checksum(data: ByteArray): ByteArray {
        val crc = CRC32()
        crc.update(data)
        val v = crc.value
        return byteArrayOf(
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte(),
        )
    }

    private fun stripChecksum(data: ByteArray): ByteArray {
        if (data.size < 4) throw BytewordsException("bytewords too short")
        val message = data.copyOfRange(0, data.size - 4)
        val expected = data.copyOfRange(data.size - 4, data.size)
        if (!expected.contentEquals(checksum(message))) {
            throw BytewordsException("bytewords checksum mismatch (mis-scanned?)")
        }
        return message
    }
}
