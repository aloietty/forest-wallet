package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.psbt.TapscriptSatisfier
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.FixedKeyAccount
import com.bitcoinwallet.core.wallet.TapLeafKeys
import com.bitcoinwallet.core.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.security.SecureRandom

/**
 * Script-path (taproot tree) spending end to end: leaf scripts compile, the
 * satisfier recovers their condition trees, PSBTs carry BIP-371 leaf data,
 * signatures verify under the BIP-342 script sighash, and the final witness
 * — items + script + control block — actually EXECUTES (checked with a small
 * tapscript interpreter covering our compiler's opcode set).
 */
class TapscriptSpendTest {

    private val network = NetworkType.MAINNET
    private val rng = SecureRandom()

    private fun key(n: Long): BigInteger =
        BigInteger(1, ByteArray(32).also { rng.nextBytes(it) }).add(BigInteger.valueOf(n))
            .mod(Ecc.CURVE_ORDER.subtract(BigInteger.ONE)).add(BigInteger.ONE)

    private fun xonly(priv: BigInteger) = Taproot.xonly(Ecc.pubKeyFromPriv(priv))

    // ------------------------------------------------------------ satisfier

    @Test
    fun `satisfier parses and satisfies every atom and combination`() {
        val (k1, k2, k3) = listOf(key(1), key(2), key(3))
        val x1 = Hex.encode(xonly(k1))

        fun sig() = ByteArray(65)
        val sigs = mapOf(x1 to sig())

        // pk
        var script = Tapscript.pk(xonly(k1))
        var ast = TapscriptSatisfier.parse(script)
        assertNotNull(ast)
        assertEquals(listOf(65), TapscriptSatisfier.satisfy(ast!!, sigs, emptyMap())!!.map { it.size })

        // multi_a 2-of-3 with only one key held → unsatisfiable
        script = Tapscript.multiA(2, listOf(xonly(k1), xonly(k2), xonly(k3)))
        ast = TapscriptSatisfier.parse(script)!!
        assertNull(TapscriptSatisfier.satisfy(ast, sigs, emptyMap()))

        // and(pk, after) — canonical keyAfter
        script = Tapscript.keyAfter(xonly(k1), 650_000)
        ast = TapscriptSatisfier.parse(script)!!
        assertEquals(listOf(65), TapscriptSatisfier.satisfy(ast, sigs, emptyMap())!!.map { it.size })
        val locks = TapscriptSatisfier.locks(script)
        assertEquals(650_000L, locks.maxAfter)

        // secret
        val hash = ByteArray(32) { it.toByte() }
        script = Tapscript.keyAndSecret(xonly(k1), hash)
        ast = TapscriptSatisfier.parse(script)!!
        assertNull(TapscriptSatisfier.satisfy(ast, sigs, emptyMap())) // no preimage yet
        val pre = ByteArray(32) { (it + 1).toByte() }
        val satisfied = TapscriptSatisfier.satisfy(ast, sigs, mapOf(Hex.encode(hash) to pre))!!
        assertEquals(2, satisfied.size) // [sig, preimage]

        // general groups: or(pk(k1), pk(k2)) — IF/ELSE with a selector byte
        script = Tapscript.orBool(Tapscript.pk(xonly(k1)), Tapscript.pk(xonly(k2)))
        ast = TapscriptSatisfier.parse(script)!!
        val orItems = TapscriptSatisfier.satisfy(ast, sigs, emptyMap())!!
        // bottom→top: pk1's sig, then the IF selector (1 = left branch)
        assertEquals(listOf(65, 1), orItems.map { it.size })
        assertTrue("orItems=${orItems.map { it.size }} script=${Hex.encode(script)}", miniExecute(script, orItems, sigValid = null))

        // at-least-2 of [pk1, pk2, after]
        script = Tapscript.atLeastBool(
            2,
            listOf(Tapscript.pk(xonly(k1)), Tapscript.pk(xonly(k2)), Tapscript.afterBool(700_000)),
        )
        ast = TapscriptSatisfier.parse(script)!!
        // pk1 satisfiable + after truthy = 2 → works with just one signature
        val atLeast = TapscriptSatisfier.satisfy(ast, sigs, emptyMap())!!
        // bottom→top: pk2's empty, pk1's sig; the matured after part emits none
        assertEquals(listOf(0, 65), atLeast.map { it.size })
        // and the compiled script actually executes true with them
        assertTrue(
            "script=${Hex.encode(script)} items=${atLeast.map { it.size }}",
            miniExecute(script, atLeast, sigValid = null),
        )

        // csv lock extraction
        script = Tapscript.keyOlder(xonly(k1), 144)
        assertEquals(144L, TapscriptSatisfier.csvSequence(script))
        script = Tapscript.multiAOlder(2, listOf(xonly(k1), xonly(k2)), 16, inSeconds = true)
        assertEquals(0x400010L, TapscriptSatisfier.csvSequence(script))
    }

    // ------------------------------------------------------------ end to end

    /** A fixed-key (watch-only-style) account with a 3-leaf tree, like a studio policy. */
    private fun fixture(): Triple<FixedKeyAccount, List<BigInteger>, ByteArray> {
        val internal = key(100)
        val internal33 = Ecc.pubKeyFromPriv(internal)
        val leafKeys = listOf(key(1), key(2), key(3))
        val xs = leafKeys.map { xonly(it) }
        val secretPre = ByteArray(32) { (it * 3).toByte() } // this repo's hashlocks use 32-byte preimages
        val secretHash = com.bitcoinwallet.core.crypto.Hashes.sha256(secretPre)

        val leaf1 = Tapscript.multiA(2, xs)                                   // 2-of-3 keys
        val leaf2 = Tapscript.keyAfter(xs[0], 650_000)                        // key + time lock
        val leaf3 = Tapscript.keyAndSecret(xs[1], secretHash)                 // key + secret
        val fragment = "{raw(${Hex.encode(leaf1)}),{raw(${Hex.encode(leaf2)}),raw(${Hex.encode(leaf3)})}}"
        val account = FixedKeyAccount(network, internal33, fragment)
        return Triple(account, leafKeys, secretPre)
    }

    private fun spendPsbt(account: FixedKeyAccount): Psbt {
        val spk = account.scriptPubKey(0, 0)
        val tx = Transaction(version = 2, lockTime = 650_000) // satisfies leaf 2's CLTV
        tx.inputs.add(TxInput.fromTxidHex("ab".repeat(32), 0))
        tx.outputs.add(TxOutput(90_000, byteArrayOf(0x51.toByte(), 20) + ByteArray(20))) // OP_1 <20B>
        val psbt = Psbt(unsignedTx = tx)
        psbt.inputs.add(PsbtInput(witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(spk)))
        tx.outputs.forEach { _ -> psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput()) }
        return psbt
    }

    @Test
    fun `all four hashlock dialects parse satisfy and execute`() {
        val k1 = key(11)
        val sigs = mapOf(Hex.encode(xonly(k1)) to ByteArray(65))
        val pre = ByteArray(32) { (it * 7).toByte() }

        for ((algo, hash) in listOf(
            "sha256" to com.bitcoinwallet.core.crypto.Hashes.sha256(pre),
            "ripemd160" to com.bitcoinwallet.core.crypto.Hashes.ripemd160(pre),
            "hash160" to com.bitcoinwallet.core.crypto.Hashes.hash160(pre),
            "hash256" to com.bitcoinwallet.core.crypto.Hashes.sha256d(pre),
        )) {
            val script = Tapscript.andBool(Tapscript.pk(xonly(k1)), Tapscript.hashLockBool(algo, hash))
            val ast = TapscriptSatisfier.parse(script)
            assertNotNull("parse $algo", ast)
            // no preimage → unsatisfiable; with it → [preimage, sig] (bottom→top)
            assertNull(algo, TapscriptSatisfier.satisfy(ast!!, sigs, emptyMap()))
            val items = TapscriptSatisfier.satisfy(ast, sigs, mapOf(Hex.encode(hash) to pre))!!
            assertEquals(algo, listOf(32, 65), items.map { it.size })
            assertTrue(algo, miniExecute(script, items, sigValid = null))
            assertTrue(algo, Tapscript.describeAny(script)!!.contains("secret"))
        }
    }

    @Test
    fun `hash160 secret leaf spends end to end`() {
        // studio-style tree with one hash160 leaf: build → decorate → sign →
        // finalize with the preimage → the witness executes
        val internal = key(200)
        val leafKey = key(201)
        val pre = ByteArray(32) { (it * 5).toByte() }
        val h160 = com.bitcoinwallet.core.crypto.Hashes.hash160(pre)
        val leaf = Tapscript.andBool(Tapscript.pk(xonly(leafKey)), Tapscript.hash160Bool(h160))
        val account = FixedKeyAccount(
            network, Ecc.pubKeyFromPriv(internal),
            "raw(${Hex.encode(leaf)})",
        )
        val psbt = spendPsbt(account)
        TapLeafKeys.decorate(psbt, { account.internalKey33 }, account.taprootTreeFragment!!)
        val chosen = TapLeafKeys.leavesOf(account.taprootTreeFragment!!)[0]
        val leafHashHex = Hex.encode(Taptrees.leafHash(chosen))
        assertTrue(psbt.signTapScriptInput(0, leafKey, Ecc.pubKeyFromPriv(leafKey), leafHashHex, chosen.script))
        psbt.finalizeInput(0, mapOf(leafHashHex to pre))
        val witness = psbt.inputs[0].finalScriptWitness!!
        assertEquals(4, witness.size) // [preimage][sig][script][control block]
        val sighash = Sighash.bip341ScriptSigHash(
            psbt.unsignedTx!!, 0, listOf(100_000L), listOf(account.scriptPubKey(0, 0)), 0x01, chosen.script,
        )
        val realCheck: (ByteArray, ByteArray) -> Boolean = { sig, pub ->
            Schnorr.verify(pub, sighash, sig.copyOfRange(0, 64))
        }
        assertTrue(miniExecute(chosen.script, witness.dropLast(2), sigValid = realCheck))
    }

    @Test
    fun `script-path spend of the 2-of-3 leaf signs verifies and finalizes`() {
        val (account, leafKeys, _) = fixture()
        val psbt = spendPsbt(account)
        TapLeafKeys.decorate(psbt, { account.internalKey33 }, account.taprootTreeFragment!!)

        val leaves = TapLeafKeys.leavesOf(account.taprootTreeFragment!!)
        assertEquals(3, leaves.size)
        val chosen = leaves[0]
        val leafHashHex = Hex.encode(Taptrees.leafHash(chosen))

        var signed = 0
        leafKeys.forEach { priv ->
            val pub = Ecc.pubKeyFromPriv(priv)
            if (psbt.signTapScriptInput(0, priv, pub, leafHashHex, chosen.script)) signed++
        }
        assertEquals(3, signed) // all three keys sign; the satisfier uses exactly 2

        psbt.finalizeInput(0)
        val witness = psbt.inputs[0].finalScriptWitness!!
        // [sig1][sig2][sig3][script][control block]
        assertEquals(5, witness.size)
        assertTrue(witness[3].contentEquals(chosen.script))
        val cb = witness[4]
        assertEquals(33 + 32 * 1, cb.size) // one sibling hash (3 leaves → depth 1 for leaf 0)

        // exactly k=2 signatures; bottom→top = [empty(K3), sig(K2), sig(K1)]
        assertEquals(listOf(0, 65, 65), witness.take(3).map { it.size })
        val amounts = listOf(100_000L)
        val spks = listOf(account.scriptPubKey(0, 0))
        val sighash = Sighash.bip341ScriptSigHash(psbt.unsignedTx!!, 0, amounts, spks, 0x01, chosen.script)
        val keyOrder = TapscriptSatisfier.keyXonlys(chosen.script)
        // every signature verifies against its OWN key under the script sighash
        witness.take(3).forEachIndexed { idx, sig ->
            if (sig.isNotEmpty()) {
                val keyIdx = 2 - idx // topmost sig pairs with the first key
                assertTrue(
                    "witness slot $idx (key $keyIdx) does not verify",
                    Schnorr.verify(Hex.decode(keyOrder[keyIdx]), sighash, sig.copyOfRange(0, 64)),
                )
            }
        }
        val realCheck: (ByteArray, ByteArray) -> Boolean = { sig, pub ->
            Schnorr.verify(pub, sighash, sig.copyOfRange(0, 64))
        }
        // and the witness + script actually execute to true
        val exec = try {
            miniExecute(chosen.script, witness.dropLast(2), sigValid = realCheck)
        } catch (e: Exception) {
            throw AssertionError(
                "miniExecute threw ${e.message}; script=${Hex.encode(chosen.script)}; " +
                    "items=${witness.dropLast(2).map { Hex.encode(it).take(6) + "(${it.size})" }}",
                e,
            )
        }
        assertTrue(exec)
        // the finalized transaction extracts
        assertTrue(psbt.extract().inputs[0].witness!!.isNotEmpty())
    }

    @Test
    fun `script-path spend of the secret leaf needs the preimage`() {
        val (account, leafKeys, preimage) = fixture()
        val psbt = spendPsbt(account)
        TapLeafKeys.decorate(psbt, { account.internalKey33 }, account.taprootTreeFragment!!)
        val leaves = TapLeafKeys.leavesOf(account.taprootTreeFragment!!)
        val chosen = leaves[2] // key + secret
        val leafHashHex = Hex.encode(Taptrees.leafHash(chosen))

        val pub = Ecc.pubKeyFromPriv(leafKeys[1])
        assertTrue(psbt.signTapScriptInput(0, leafKeys[1], pub, leafHashHex, chosen.script))

        // no preimage → finalization fails
        try {
            psbt.finalizeInput(0)
            fail("finalized without the preimage")
        } catch (e: Exception) {
            assertTrue(e.message!!.contains("script path"))
        }
        // with the preimage → the witness executes
        psbt.finalizeInput(0, mapOf(leafHashHex to preimage))
        val witness = psbt.inputs[0].finalScriptWitness!!
        assertEquals(4, witness.size) // [preimage][sig][script][control block]
        val amounts2 = listOf(100_000L)
        val spks2 = listOf(account.scriptPubKey(0, 0))
        val sighash2 = Sighash.bip341ScriptSigHash(psbt.unsignedTx!!, 0, amounts2, spks2, 0x01, chosen.script)
        val realCheck2: (ByteArray, ByteArray) -> Boolean = { sig, pub ->
            Schnorr.verify(pub, sighash2, sig.copyOfRange(0, 64))
        }
        assertTrue(
            "witness=${witness.dropLast(2).map { it.size }}",
            miniExecute(chosen.script, witness.dropLast(2), sigValid = realCheck2),
        )
    }

    @Test
    fun `insufficient leaf signatures cannot finalize`() {
        val (account, leafKeys, _) = fixture()
        val psbt = spendPsbt(account)
        TapLeafKeys.decorate(psbt, { account.internalKey33 }, account.taprootTreeFragment!!)
        val leaves = TapLeafKeys.leavesOf(account.taprootTreeFragment!!)
        val chosen = leaves[0] // 2-of-3
        val leafHashHex = Hex.encode(Taptrees.leafHash(chosen))
        val pub = Ecc.pubKeyFromPriv(leafKeys[0])
        psbt.signTapScriptInput(0, leafKeys[0], pub, leafHashHex, chosen.script)
        try {
            psbt.finalizeInput(0)
            fail("finalized a 2-of-3 with one signature")
        } catch (e: Exception) { }
    }

    @Test
    fun `psbt round-trips leaf scripts and script signatures`() {
        val (account, leafKeys, preimage) = fixture()
        val psbt = spendPsbt(account)
        TapLeafKeys.decorate(psbt, { account.internalKey33 }, account.taprootTreeFragment!!)
        val leaves = TapLeafKeys.leavesOf(account.taprootTreeFragment!!)
        val chosen = leaves[2]
        val leafHashHex = Hex.encode(Taptrees.leafHash(chosen))
        val pub = Ecc.pubKeyFromPriv(leafKeys[1])
        psbt.signTapScriptInput(0, leafKeys[1], pub, leafHashHex, chosen.script)

        val text = psbt.toBase64()
        val back = Psbt.parseText(text)
        assertEquals(3, back.inputs[0].tapLeafScripts.size)
        val ls = back.inputs[0].tapLeafScripts[leafHashHex]!!
        assertTrue(ls.script.contentEquals(chosen.script))
        assertTrue(ls.controlBlock.contentEquals(psbt.inputs[0].tapLeafScripts[leafHashHex]!!.controlBlock))
        assertEquals(1, back.inputs[0].tapScriptSigs.size)
        back.finalizeInput(0, mapOf(leafHashHex to preimage))
        assertTrue(back.inputs[0].finalScriptWitness!!.isNotEmpty())
    }

    @Test
    fun `control block proves membership in the committed tree`() {
        val (account, _, _) = fixture()
        val psbt = spendPsbt(account)
        TapLeafKeys.decorate(psbt, { account.internalKey33 }, account.taprootTreeFragment!!)
        val root = account.taprootMerkleRoot!!
        for ((_, ls) in psbt.inputs[0].tapLeafScripts) {
            var h = Taptrees.leafHash(com.bitcoinwallet.core.taproot.TapLeaf(script = ls.script))
            var i = 33
            while (i < ls.controlBlock.size) {
                h = Taptrees.branchHash(h, ls.controlBlock.copyOfRange(i, i + 32))
                i += 32
            }
            assertTrue(h.contentEquals(root))
        }
    }

    // ------------------------------------------------------------ leaf key resolution

    @Test
    fun `leaf keys resolve from the account xprv and a private tree`() {
        // studio-style: account m/86'/0'/0' with ring keys at /1/<idx>
        val seed = com.bitcoinwallet.core.crypto.Bip39.toSeed(
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" "),
        )
        val master = com.bitcoinwallet.core.crypto.ExtendedKey.fromSeed(seed)
        val account = master.derivePath("m/86'/0'/0'")
        val accountXprv = account.serializeXprv(network.xprvVersion)
        val accountXpub = account.serializeXpub(network.xpubVersion)

        val ring0 = account.derivePath("1/0")
        val ring1 = account.derivePath("1/1")
        val watchTree = "{pk([${
            Hex.encode(ring0.parentFingerprint)
        }/86h/0h/0h]$accountXpub/1/0),pk([${Hex.encode(ring1.parentFingerprint)}/86h/0h/0h]$accountXpub/1/1)}"

        // no private tree: keys derive from the account xprv via the tokens
        var keys = TapLeafKeys.resolve(accountXprv, null, watchTree, network)
        assertEquals(2, keys.size)
        assertTrue(keys.any { it.xonlyHex == Hex.encode(xonly(ring0.privKey!!)) })
        assertTrue(keys.any { it.xonlyHex == Hex.encode(xonly(ring1.privKey!!)) })

        // private tree tokens win even without an account xprv (NUMS/FROST internal)
        val privTree = "pk($accountXprv/1/0)" // single leaf: no braces in the descriptor
        keys = TapLeafKeys.resolve(null, privTree, watchTree, network)
        assertEquals(1, keys.size)
        assertEquals(Hex.encode(xonly(ring0.privKey!!)), keys[0].xonlyHex)
    }

    // ------------------------------------------------------------ mini tapscript interpreter

    private val OP_0 = 0x00; private val OP_1 = 0x51; private val OP_SIZE = 0x82
    private val OP_IF = 0x63; private val OP_ELSE = 0x67; private val OP_ENDIF = 0x68
    private val OP_VERIFY = 0x69; private val OP_DROP = 0x75
    private val OP_TOALT = 0x6b; private val OP_FROMALT = 0x6c
    private val OP_EQUAL = 0x87; private val OP_EQUALVERIFY = 0x88; private val OP_ADD = 0x93
    private val OP_BOOLAND = 0x9a; private val OP_BOOLOR = 0x9b
    private val OP_NUMEQUAL = 0x9c; private val OP_NUMEQUALVERIFY = 0x9d
    private val OP_RIPEMD160 = 0xa6; private val OP_SHA256 = 0xa8
    private val OP_HASH160 = 0xa9; private val OP_HASH256 = 0xaa; private val OP_CHECKSIG = 0xac
    private val OP_CHECKSIGVERIFY = 0xad; private val OP_CLTV = 0xb1; private val OP_CSV = 0xb2
    private val OP_CSA = 0xba

    /**
     * Executes the compiled leaf script against the witness stack items —
     * a mini tapscript VM covering our compiler's opcode set, including
     * IF/ELSE/ENDIF and the altstack. CLTV/CSV are mature no-ops (they
     * validate tx context, not stack data). Signatures are checked with
     * [sigValid] when given, else only by size (unit tests without a tx).
     */
    private fun miniExecute(
        script: ByteArray,
        stackItems: List<ByteArray>,
        sigValid: ((sig: ByteArray, pubXonly: ByteArray) -> Boolean)? = null,
    ): Boolean {
        val stack = ArrayDeque<ByteArray>()
        val alt = ArrayDeque<ByteArray>()
        stackItems.forEach { stack.addLast(it.copyOf()) }

        fun num(b: ByteArray): Long {
            if (b.isEmpty()) return 0
            var v = 0L
            for (j in b.indices.reversed()) v = (v shl 8) or (b[j].toLong() and 0xff)
            return v
        }
        fun pushNum(v: Long) {
            if (v == 0L) { stack.addLast(ByteArray(0)); return }
            var n = v; val bytes = ArrayList<Byte>()
            while (n > 0) { bytes.add((n and 0xff).toByte()); n = n shr 8 }
            stack.addLast(bytes.toByteArray())
        }
        fun pop(): ByteArray = stack.removeLast()
        fun checkSig(sig: ByteArray, pub: ByteArray): Boolean =
            if (sigValid != null && sig.size >= 64) sigValid(sig, pub)
            else sig.size in 64..65 // lenient mode (unit tests without a tx)

        fun exec(from: Int, to: Int): Boolean {
            var i = from
            while (i < to) {
                val op = script[i].toInt() and 0xff
                when {
                    op in 1..0x4b -> { stack.addLast(script.copyOfRange(i + 1, i + 1 + op)); i += 1 + op }
                    op == OP_0 -> { pushNum(0); i++ }
                    op in OP_1..0x60 -> { pushNum((op - OP_1 + 1).toLong()); i++ }
                    op == OP_IF -> {
                        // MINIMALIF: the selector is exactly empty or 0x01
                        val sel = pop()
                        if (sel.size > 1) return false
                        val truthy = sel.isNotEmpty()
                        var depth = 1; var elseIdx = -1; var j = i + 1
                        while (j < to && (elseIdx < 0 || depth > 0)) {
                            val sj = script[j].toInt() and 0xff
                            when {
                                sj in 1..0x4b -> j += 1 + sj // skip pushed data
                                else -> when (sj) {
                                    OP_IF -> depth++
                                    OP_ENDIF -> depth--
                                    OP_ELSE -> if (depth == 1 && elseIdx < 0) elseIdx = j
                                }
                            }
                            j++
                        }
                        if (depth != 0) return false
                        if (truthy) {
                            if (!exec(i + 1, if (elseIdx >= 0) elseIdx else j - 1)) return false
                        } else if (elseIdx >= 0) {
                            if (!exec(elseIdx + 1, j - 1)) return false
                        }
                        i = j
                    }
                    op == OP_TOALT -> { alt.addLast(pop()); i++ }
                    op == OP_FROMALT -> { stack.addLast(alt.removeLast()); i++ }
                    op == OP_DROP -> { pop(); i++ }
                    op == OP_VERIFY -> { if (num(pop()) == 0L) return false; i++ }
                    op == OP_SIZE -> { val t = pop(); stack.addLast(t); pushNum(t.size.toLong()); i++ }
                    op == OP_EQUAL -> { val b = pop(); val a = pop(); pushNum(if (a.contentEquals(b)) 1 else 0); i++ }
                    op == OP_EQUALVERIFY -> { val b = pop(); val a = pop(); if (!a.contentEquals(b)) return false; i++ }
                    op == OP_ADD -> { val b = pop(); val a = pop(); pushNum(num(a) + num(b)); i++ }
                    op == OP_BOOLAND -> { val b = pop(); val a = pop(); pushNum(if (num(a) != 0L && num(b) != 0L) 1 else 0); i++ }
                    op == OP_BOOLOR -> { val b = pop(); val a = pop(); pushNum(if (num(a) != 0L || num(b) != 0L) 1 else 0); i++ }
                    op == OP_NUMEQUAL -> { val b = pop(); val a = pop(); pushNum(if (num(a) == num(b)) 1 else 0); i++ }
                    op == OP_NUMEQUALVERIFY -> { val b = pop(); val a = pop(); if (num(a) != num(b)) return false; i++ }
                    op == OP_RIPEMD160 || op == OP_SHA256 || op == OP_HASH160 || op == OP_HASH256 -> {
                        val d = pop()
                        val h = when (op) {
                            OP_RIPEMD160 -> com.bitcoinwallet.core.crypto.Hashes.ripemd160(d)
                            OP_HASH160 -> com.bitcoinwallet.core.crypto.Hashes.hash160(d)
                            OP_HASH256 -> com.bitcoinwallet.core.crypto.Hashes.sha256d(d)
                            else -> com.bitcoinwallet.core.crypto.Hashes.sha256(d)
                        }
                        stack.addLast(h)
                        i++
                    }
                    op == OP_CHECKSIG -> { val pub = pop(); val sig = pop(); pushNum(if (checkSig(sig, pub)) 1 else 0); i++ }
                    op == OP_CHECKSIGVERIFY -> { val pub = pop(); val sig = pop(); if (!checkSig(sig, pub)) return false; i++ }
                    op == OP_CSA -> { val pub = pop(); val n = num(pop()); val sig = pop(); pushNum(n + (if (checkSig(sig, pub)) 1 else 0)); i++ }
                    op == OP_CLTV || op == OP_CSV -> i++ // mature no-op here
                    else -> return false
                }
            }
            return true
        }
        return exec(0, script.size) && stack.isNotEmpty() && num(stack.last()) != 0L
    }
}
