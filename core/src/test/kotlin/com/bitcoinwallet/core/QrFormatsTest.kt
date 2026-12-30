package com.bitcoinwallet.core

import com.bitcoinwallet.core.qr.Bbqr
import com.bitcoinwallet.core.qr.Bytewords
import com.bitcoinwallet.core.qr.Fountain
import com.bitcoinwallet.core.qr.QrIngest
import com.bitcoinwallet.core.qr.Ur
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.zip.Deflater

/**
 * Interop tests for the animated-QR formats (BBQr + BC-UR 1.0).
 *
 * The UR vectors below are copied verbatim from the reference implementations
 * (BlockchainCommons URKit / sparrowwallet hummingbird test suites), so passing
 * them means this wallet is byte-compatible with Sparrow, BlueWallet, Keystone,
 * Nunchuk etc. — in both directions.
 */
class QrFormatsTest {

    // ------------------------------------------------------------ bytewords

    @Test
    fun `bytewords minimal - golden vector from the reference test suite`() {
        val data = Hex.decode("d9012ca20150c7098580125e2ab0981253468b2dbc5202d8641947da")
        val encoded = Bytewords.encodeMinimal(data)
        assertEquals(
            "taaddwoeadgdstaslplabghydrpfmkbggufgludprfgmaotpiecffltntddwgmrp",
            encoded,
        )
        assertArrayEquals(data, Bytewords.decodeMinimal(encoded))
    }

    @Test
    fun `bytewords rejects a corrupted checksum`() {
        val encoded = Bytewords.encodeMinimal(byteArrayOf(1, 2, 3, 4, 5))
        val corrupted = encoded.dropLast(2) + if (encoded.takeLast(2) == "xy") "zw" else "xy"
        var threw = false
        try {
            Bytewords.decodeMinimal(corrupted)
        } catch (e: Exception) {
            threw = true
        }
        assertTrue(threw)
    }

    // ------------------------------------------------------------ xoshiro / sampler / fragments

    private fun wolfMessage(len: Int): ByteArray {
        val rng = Fountain.Xoshiro256StarStar("Wolf")
        val message = ByteArray(len)
        rng.nextData(message)
        return message
    }

    @Test
    fun `xoshiro256 seeded with Wolf matches the reference RNG output`() {
        val rng = Fountain.Xoshiro256StarStar("Wolf")
        val expected = intArrayOf(6, 5, 8, 4, 10, 5, 7, 10, 4, 9, 10, 9, 7, 7, 1, 1, 2, 9, 9, 2)
        val got = IntArray(expected.size) { rng.nextInt(1, 10) }
        assertArrayEquals(expected, got)
    }

    @Test
    fun `xoshiro nextData matches the reference test vector`() {
        // first 10 bytes produced by seed "Wolf" in the reference suite
        assertEquals("916ec65cf77cadf55cd7", Hex.encode(wolfMessage(10)))
    }

    @Test
    fun `alias sampler with weights 1-2-4-8 matches the reference output`() {
        val rng = Fountain.Xoshiro256StarStar("Wolf")
        val sampler = Fountain.RandomSampler(listOf(1.0, 2.0, 4.0, 8.0))
        val expected = intArrayOf(3, 3, 3, 3, 3, 3, 3, 0, 2, 3, 3, 3, 3, 1, 2, 2, 1, 3, 3, 2)
        val got = IntArray(expected.size) { sampler.next(rng) }
        assertArrayEquals(expected, got)
    }

    @Test
    fun `chooseFragments matches the reference part-index table`() {
        val message = wolfMessage(1024)
        val crc = java.util.zip.CRC32().apply { update(message) }.value
        val fragmentLen = Fountain.Encoder.findNominalFragmentLength(message.size, 10, 100)
        val fragments = Fountain.Encoder.partitionMessage(message, fragmentLen)
        assertEquals(11, fragments.size)
        val expected = listOf(
            listOf(0), listOf(1), listOf(2), listOf(3), listOf(4), listOf(5), listOf(6),
            listOf(7), listOf(8), listOf(9), listOf(10), listOf(9),
            listOf(2, 5, 6, 8, 9, 10), listOf(8), listOf(1, 5), listOf(1),
            listOf(0, 2, 4, 5, 8, 10), listOf(5), listOf(2), listOf(2),
            listOf(0, 1, 3, 4, 5, 7, 9, 10), listOf(0, 1, 2, 3, 5, 6, 8, 9, 10),
            listOf(0, 2, 4, 5, 7, 8, 9, 10), listOf(3, 5), listOf(4),
            listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10), listOf(0, 1, 3, 4, 5, 6, 7, 9, 10),
            listOf(6), listOf(5, 6), listOf(7),
        )
        val got = (1..30).map { nonce ->
            Fountain.chooseFragments(nonce.toLong(), fragments.size, crc).sorted()
        }
        assertEquals(expected, got)
    }

    // ------------------------------------------------------------ fountain part CBOR

    @Test
    fun `fountain part CBOR matches the reference golden parts`() {
        val message = wolfMessage(256)
        val encoder = Fountain.Encoder(message, 30, 10, 0)
        val expected = listOf(
            "8501091901001a0167aa07581d916ec65cf77cadf55cd7f9cda1a1030026ddd42e905b77adc36e4f2d3c",
            "8502091901001a0167aa07581dcba44f7f04f2de44f42d84c374a0e149136f25b01852545961d55f7f7a",
            "8503091901001a0167aa07581d8cde6d0e2ec43f3b2dcb644a2209e8c9e34af5c4747984a5e873c9cf5f",
        )
        val parts = (1..3).map { Hex.encode(encoder.nextPart().cborBytes) }
        assertEquals(expected, parts)
    }

    @Test
    fun `fountain encoder and decoder round-trip a big message in any part order`() {
        val message = wolfMessage(32767)
        val encoder = Fountain.Encoder(message, 1000, 10, 0)
        val decoder = Fountain.Decoder()
        val parts = mutableListOf<Fountain.Part>()
        while (decoder.result == null) {
            parts.add(encoder.nextPart())
            decoder.receivePart(parts.last())
        }
        assertEquals(null, decoder.result!!.error)
        assertArrayEquals(message, decoder.result!!.data)

        // same parts, reversed order, fresh decoder
        val decoder2 = Fountain.Decoder()
        parts.reversed().forEach { decoder2.receivePart(it) }
        assertEquals(null, decoder2.result!!.error)
        assertArrayEquals(message, decoder2.result!!.data)
    }

    @Test
    fun `fountain decoder reconstructs from mixed parts only`() {
        val message = wolfMessage(300)
        val encoder = Fountain.Encoder(message, 40, 10, 0)
        val seqLen = encoder.seqLen
        // skip all pure parts (1..seqLen), use only mixed parts seqLen+1 .. 4*seqLen
        val mixed = (1..(4 * seqLen)).map { encoder.nextPart() }.drop(seqLen)
        val decoder = Fountain.Decoder()
        mixed.forEach { decoder.receivePart(it) }
        assertTrue("decoder should finish from mixed parts", decoder.result != null)
        assertArrayEquals(message, decoder.result!!.data)
    }

    // ------------------------------------------------------------ UR wire format

    @Test
    fun `single-part UR matches the reference encoding`() {
        val message = wolfMessage(50)
        val encoder = Ur.Encoder(message, "bytes", maxFragmentLen = 200)
        assertTrue(encoder.isSinglePart())
        assertEquals(
            "ur:bytes/hdeymejtswhhylkepmykhhtsytsnoyoyaxaedsuttydmmhhpktpmsrjtgwdpfnsboxgwlbaawzuefywkdplrsrjynbvygabwjldapfcsdwkbrkch",
            encoder.nextPart().lowercase(),
        )
    }

    @Test
    fun `multipart UR parts match the reference encoding`() {
        val message = wolfMessage(256)
        val encoder = Ur.Encoder(message, "bytes", maxFragmentLen = 30, minFragmentLen = 10)
        assertEquals(9, encoder.seqLen)
        val expected = listOf(
            "ur:bytes/1-9/lpadascfadaxcywenbpljkhdcahkadaemejtswhhylkepmykhhtsytsnoyoyaxaedsuttydmmhhpktpmsrjtdkgslpgh",
            "ur:bytes/2-9/lpaoascfadaxcywenbpljkhdcagwdpfnsboxgwlbaawzuefywkdplrsrjynbvygabwjldapfcsgmghhkhstlrdcxaefz",
            "ur:bytes/3-9/lpaxascfadaxcywenbpljkhdcahelbknlkuejnbadmssfhfrdpsbiegecpasvssovlgeykssjykklronvsjksopdzmol",
        )
        val got = (1..3).map { encoder.nextPart().lowercase() }
        assertEquals(expected, got)
    }

    @Test
    fun `UR encoder-decoder round-trip, parts scanned out of order`() {
        val psbt = Hex.decode("70736274ff" + "0500020000")
        val encoder = Ur.Encoder(psbt, Ur.TYPE_CRYPTO_PSBT, maxFragmentLen = 40)
        val parts = (1..(encoder.seqLen * 3)).map { encoder.nextPart() }
        // scan order: shuffled, case-mixed, with duplicates
        val scrambled = parts.shuffled(java.util.Random(42)) + parts.take(3)
        val decoder = Ur.Decoder()
        var last: Ur.Decoder.Result? = null
        for (p in scrambled) {
            decoder.receivePart(p.lowercase())
            if (decoder.result != null) {
                last = decoder.result
                break
            }
        }
        assertTrue("UR should complete", last != null)
        assertEquals(Ur.TYPE_CRYPTO_PSBT, last!!.type)
        assertArrayEquals(psbt, last!!.message)
    }

    @Test
    fun `UR decoder accepts a real-world style part with tag-37 payload`() {
        // payload = CBOR tag 37 (raw PSBT bytes), as some wallets emit
        val psbt = Hex.decode("70736274ff0000")
        val tagged = Fountain.Cbor.encodeTaggedBytes(37, psbt)
        val body = Bytewords.encodeMinimal(tagged)
        val ur = "UR:CRYPTO-PSBT/" + body
        val result = Ur.decodeSingle(ur)
        assertArrayEquals(psbt, result.message)
    }

    // ------------------------------------------------------------ BBQr

    @Test
    fun `BBQr split and join round-trip large PSBT-sized data`() {
        val data = wolfMessage(2500)
        val frames = Bbqr.split(data, Bbqr.TYPE_PSBT)
        assertTrue(frames.size > 1)
        assertTrue(frames.all { it.startsWith("B$2P") && it.length <= 1000 })
        val joined = Bbqr.join(frames.reversed() + frames.take(1)) // out of order + duplicate
        assertEquals(Bbqr.TYPE_PSBT, joined.fileType)
        assertArrayEquals(data, joined.bytes)
    }

    @Test
    fun `BBQr single-frame hex decoding follows the spec example`() {
        val psbt = Hex.decode("70736274ff0000")
        // hand-built: B$ + H + P + 01 part + 00 index + uppercase hex
        val frame = "B\$HP0100" + Hex.encode(psbt).uppercase()
        val joined = Bbqr.join(listOf(frame))
        assertEquals('H', joined.encoding)
        assertEquals(Bbqr.TYPE_PSBT, joined.fileType)
        assertArrayEquals(psbt, joined.bytes)
    }

    @Test
    fun `BBQr decodes lowercase frames and hex multi-frames`() {
        val data = wolfMessage(1000)
        val hex = Hex.encode(data).uppercase()
        val perPart = 900
        val chunks = hex.chunked(perPart)
        val frames = chunks.mapIndexed { i, c ->
            "B\$HP" + b36(chunks.size) + b36(i) + c
        }
        val joined = Bbqr.join(frames.map { it.lowercase() })
        assertArrayEquals(data, joined.bytes)
    }

    @Test
    fun `BBQr decodes zlib-compressed frames`() {
        val data = wolfMessage(500)
        val deflater = Deflater(6, true) // raw deflate, like wbits=-10
        deflater.setInput(data)
        deflater.finish()
        val compressed = java.io.ByteArrayOutputStream().also { out ->
            val buf = ByteArray(4096)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                out.write(buf, 0, n)
            }
        }.toByteArray()
        val b32 = Bbqr.base32Encode(compressed)
        val perPart = ((992) / 8) * 8
        val chunks = b32.chunked(perPart)
        val frames = chunks.mapIndexed { i, c -> "B\$ZP" + b36(chunks.size) + b36(i) + c }
        val joined = Bbqr.join(frames)
        assertEquals('Z', joined.encoding)
        assertArrayEquals(data, joined.bytes)
    }

    private fun b36(n: Int): String {
        val digits = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        return "${digits[n / 36]}${digits[n % 36]}"
    }

    // ------------------------------------------------------------ the universal collector

    @Test
    fun `QrIngest passes through plain payloads`() {
        val c = QrIngest.Collector()
        val r = c.feed("bc1qexampleaddress")
        assertTrue(r is QrIngest.Result.Done)
        assertEquals("bc1qexampleaddress", (r as QrIngest.Result.Done).payload)
        assertEquals(QrIngest.PayloadKind.TEXT, r.kind)
    }

    @Test
    fun `QrIngest assembles BBQr frames out of order and returns base64 psbt`() {
        val psbt = Hex.decode("70736274ff" + Hex.encode(wolfMessage(1200)))
        val frames = Bbqr.split(psbt, Bbqr.TYPE_PSBT)
        val c = QrIngest.Collector()
        val order = frames.indices.shuffled(java.util.Random(7))
        var result: QrIngest.Result = QrIngest.Result.NeedMore("?")
        for (i in order) {
            result = c.feed(frames[i])
        }
        assertTrue(result is QrIngest.Result.Done)
        val done = result as QrIngest.Result.Done
        assertEquals(QrIngest.PayloadKind.PSBT_B64, done.kind)
        assertArrayEquals(psbt, Base64.getDecoder().decode(done.payload))
    }

    @Test
    fun `QrIngest assembles multi-part UR frames`() {
        val psbt = Hex.decode("70736274ff" + Hex.encode(wolfMessage(900)))
        val encoder = Ur.Encoder(psbt, Ur.TYPE_CRYPTO_PSBT, maxFragmentLen = 100)
        val parts = (1..(encoder.seqLen * 2)).map { encoder.nextPart() }
        val c = QrIngest.Collector()
        var result: QrIngest.Result = QrIngest.Result.NeedMore("?")
        for (p in parts.shuffled(java.util.Random(3))) {
            result = c.feed(p)
            if (result is QrIngest.Result.Done) break
        }
        assertTrue("expected Done, got $result", result is QrIngest.Result.Done)
        val done = result as QrIngest.Result.Done
        assertEquals(QrIngest.PayloadKind.PSBT_B64, done.kind)
        assertArrayEquals(psbt, Base64.getDecoder().decode(done.payload))
    }

    @Test
    fun `QrIngest assembles legacy Forest P-frames`() {
        val payload = "cHNld" + "x".repeat(700) // > single-frame limit
        val chunks = payload.chunked(600).mapIndexed { i, c -> "P${i + 1}/2:$c" }
        val c = QrIngest.Collector()
        val first = c.feed(chunks[1])
        assertTrue(first is QrIngest.Result.NeedMore)
        val second = c.feed(chunks[0])
        assertTrue(second is QrIngest.Result.Done)
        assertEquals(payload, (second as QrIngest.Result.Done).payload)
    }

    @Test
    fun `QrIngest rejects conflicting BBQr sequences`() {
        val c = QrIngest.Collector()
        c.feed("B\$HP0200AAAA")
        val r = c.feed("B\$HP0300AAAA")
        assertTrue(r is QrIngest.Result.Invalid)
    }

    @Test
    fun `QrIngest decodes a BBQr transaction as hex`() {
        val txBytes = Transaction.fromHex(Vectors.BIP143_TX).serialize()
        val frames = Bbqr.split(txBytes, Bbqr.TYPE_TRANSACTION)
        val c = QrIngest.Collector()
        var r: QrIngest.Result = QrIngest.Result.NeedMore("?")
        for (f in frames) r = c.feed(f)
        assertTrue(r is QrIngest.Result.Done)
        val done = r as QrIngest.Result.Done
        assertEquals(QrIngest.PayloadKind.TX_HEX, done.kind)
        assertEquals(Hex.encode(txBytes), done.payload)
    }
}
