package com.bitcoinwallet.core.psbt

import com.bitcoinwallet.core.util.Hex
import java.math.BigInteger

/**
 * Parses and satisfies the tapscript leaves this project's compilers produce
 * (Tapscript.pk / multiA / keyAfter / keyOlder / keyAndSecret / multiAAfter /
 * multiAOlder / multiAAndSecret, plus their general and/or/at-least-k
 * combinations) and produces the witness stack a script-path spend pushes
 * before the script and control block.
 *
 * The parser mirrors the compiler one-to-one: atoms are self-delimiting
 * (key pushes carry their length), combinators (BOOLAND / BOOLOR / ADD /
 * k NUMEQUAL) trail their operands, so a single left-to-right pass with an
 * expression stack recovers the condition tree unambiguously.
 */
/** A leaf-signing key resolved from a wallet's tree tokens. */
data class LeafPrivKey(val xonlyHex: String, val priv: BigInteger)

object TapscriptSatisfier {

    // opcodes used by the compiler
    private const val OP_0 = 0x00
    private const val OP_PUSHDATA1 = 0x4c
    private const val OP_1 = 0x51
    private const val OP_SIZE = 0x82
    private const val OP_EQUAL = 0x87
    private const val OP_EQUALVERIFY = 0x88
    private const val OP_ADD = 0x93
    private const val OP_BOOLAND = 0x9a
    private const val OP_BOOLOR = 0x9b
    private const val OP_NUMEQUAL = 0x9c
    private const val OP_NUMEQUALVERIFY = 0x9d
    private const val OP_IF = 0x63
    private const val OP_ELSE = 0x67
    private const val OP_ENDIF = 0x68
    private const val OP_VERIFY = 0x69
    private const val OP_DROP = 0x75
    private const val OP_TOALTSTACK = 0x6b
    private const val OP_FROMALTSTACK = 0x6c
    private const val OP_RIPEMD160 = 0xa6
    private const val OP_SHA256 = 0xa8
    private const val OP_HASH160 = 0xa9
    private const val OP_HASH256 = 0xaa
    private val HASH_OPS = setOf(OP_RIPEMD160, OP_SHA256, OP_HASH160, OP_HASH256)
    private const val OP_CHECKSIG = 0xac
    private const val OP_CHECKSIGVERIFY = 0xad
    private const val OP_CLTV = 0xb1
    private const val OP_CSV = 0xb2
    private const val OP_CSA = 0xba

    /** A condition tree recovered from a compiled leaf script. */
    sealed class Ast {
        /** pk(K) — [verify] = CHECKSIGVERIFY form (consumes, pushes nothing). */
        data class Key(val xonly: ByteArray, val verify: Boolean) : Ast()
        /** multi_a(k, …) — CHECKSIGADD form. */
        data class Keys(val k: Int, val xonlys: List<ByteArray>, val verify: Boolean) : Ast()
        /** after(T) — CLTV; truthy once the locktime reaches T. */
        data class After(val t: Long) : Ast()
        /** older(n) — CSV; truthy once the input ages n blocks / n×512 seconds. */
        data class Older(val n: Int, val seconds: Boolean) : Ast()
        /** sha256(H) — satisfied by the 20-byte preimage. */
        data class Secret(val hash: ByteArray) : Ast()
        data class And(val l: Ast, val r: Ast) : Ast()
        /** or(l, r). [selector] = IF/ELSE form: the witness carries a 1-byte
         *  IF selector for the chosen branch (legacy BOOLOR runs both sides). */
        data class Or(val l: Ast, val r: Ast, val selector: Boolean = false) : Ast()
        data class AtLeast(val k: Int, val parts: List<Ast>) : Ast()
        data class Sum(val l: Ast, val r: Ast) : Ast()
    }

    /** What a leaf needs from the transaction itself to be spendable. */
    data class Locks(
        /** CLTV: the transaction's nLockTime must be ≥ this (and non-zero). */
        val maxAfter: Long? = null,
        /** CSV in blocks: every input's sequence must encode ≥ this. */
        val olderBlocks: Int? = null,
        /** CSV in 512-second units: every input's sequence must encode ≥ this. */
        val olderSeconds: Int? = null,
    )

    // ------------------------------------------------------------ tokens

    private sealed class Tok
    private data class Push(val data: ByteArray) : Tok()
    private data class Op(val code: Int) : Tok()
    private data class Num(val value: Long) : Tok()

    private fun tokenize(script: ByteArray): List<Tok>? {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < script.size) {
            val op = script[i].toInt() and 0xff
            when {
                op in 1..0x4b -> {
                    if (i + 1 + op > script.size) return null
                    out.add(Push(script.copyOfRange(i + 1, i + 1 + op)))
                    i += 1 + op
                }
                op == OP_PUSHDATA1 -> {
                    if (i + 2 > script.size) return null
                    val n = script[i + 1].toInt() and 0xff
                    if (i + 2 + n > script.size) return null
                    out.add(Push(script.copyOfRange(i + 2, i + 2 + n)))
                    i += 2 + n
                }
                op == OP_0 -> { out.add(Num(0)); i++ }
                op in OP_1..0x60 -> { out.add(Num((op - OP_1 + 1).toLong())); i++ }
                else -> { out.add(Op(op)); i++ }
            }
        }
        return out
    }

    private fun Push.isLen(n: Int) = data.size == n
    private fun numBytes(p: Push): Long? {
        val d = p.data
        if (d.isEmpty() || d.size > 4) return null
        var v = 0L
        for (b in d.indices.reversed()) v = (v shl 8) or (d[b].toLong() and 0xff)
        // CScriptNum sign bit
        if (d.size < 4 && (d.last().toInt() and 0x80) != 0) return null
        return v
    }

    private fun isNumber(t: Tok): Boolean = t is Num || (t is Push && numBytes(t) != null)
    private fun number(t: Tok): Long? = when (t) {
        is Num -> t.value
        is Push -> numBytes(t)
        else -> null
    }

    // ------------------------------------------------------------ parse

    /** Recovers the condition tree, or null when the script is not one of ours. */
    fun parse(script: ByteArray): Ast? {
        val toks = tokenize(script) ?: return null
        return parseTokens(toks)
    }

    private fun parseTokens(toks: List<Tok>): Ast? {
        val stack = ArrayList<Ast>()
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            when {
                // key atom / multi_a body: <K> CS [(<K> CSA)* <k> NUMEQUAL[V]]
                t is Push && t.isLen(32) && i + 1 < toks.size && toks[i + 1] == Op(OP_CHECKSIG) -> {
                    val keys = ArrayList<ByteArray>()
                    keys.add(t.data)
                    var j = i + 2
                    while (j + 1 < toks.size && toks[j] is Push && (toks[j] as Push).isLen(32) &&
                        toks[j + 1] == Op(OP_CSA)
                    ) {
                        keys.add((toks[j] as Push).data)
                        j += 2
                    }
                    if (j + 1 < toks.size && isNumber(toks[j]) && toks[j + 1] is Op &&
                        ((toks[j + 1] as Op).code == OP_NUMEQUAL || (toks[j + 1] as Op).code == OP_NUMEQUALVERIFY)
                    ) {
                        val k = number(toks[j])!!.toInt()
                        val verify = (toks[j + 1] as Op).code == OP_NUMEQUALVERIFY
                        if (k < 1 || k > keys.size) return null
                        stack.add(Ast.Keys(k, keys, verify))
                        i = j + 2
                    } else {
                        stack.add(Ast.Key(t.data, verify = false))
                        i += 2
                    }
                }
                // verify-form pk: <K> CHECKSIGVERIFY
                t is Push && t.isLen(32) && i + 1 < toks.size && toks[i + 1] == Op(OP_CHECKSIGVERIFY) -> {
                    stack.add(Ast.Key(t.data, verify = true))
                    i += 2
                }
                // after(T): <T> CLTV — T may be an OP_N or a minimal data push (epoch)
                isNumber(t) && i + 1 < toks.size && toks[i + 1] == Op(OP_CLTV) -> {
                    val v = number(t)!!
                    if (v < 1) return null
                    stack.add(Ast.After(v))
                    i += 2
                }
                // older(n): <seq> CSV
                isNumber(t) && i + 1 < toks.size && toks[i + 1] == Op(OP_CSV) -> {
                    val v = number(t)!!
                    val seconds = v and 0x400000L != 0L
                    val n = (v and 0xffffL).toInt()
                    if (n < 1) return null
                    stack.add(Ast.Older(n, seconds))
                    i += 2
                }
                // hashlock: SIZE <0x20> EQUALVERIFY <HASH-OP> <H> EQUAL
                // (miniscript pins the preimage at 32 bytes for every hash
                // function; the hash itself is 32 bytes, 20 for hash160)
                t == Op(OP_SIZE) && i + 5 < toks.size &&
                    isNumber(toks[i + 1]) && number(toks[i + 1]) == 32L &&
                    toks[i + 2] == Op(OP_EQUALVERIFY) &&
                    toks[i + 3] is Op && (toks[i + 3] as Op).code in HASH_OPS &&
                    toks[i + 4] is Push &&
                    (toks[i + 4] as Push).isLen(
                        if ((toks[i + 3] as Op).code == OP_HASH160 ||
                            (toks[i + 3] as Op).code == OP_RIPEMD160
                        ) 20 else 32,
                    ) &&
                    toks[i + 5] == Op(OP_EQUAL) -> {
                    stack.add(Ast.Secret((toks[i + 4] as Push).data))
                    i += 6
                }
                // or_i(l, r): IF l ELSE r ENDIF — the witness holds a selector
                t == Op(OP_IF) -> {
                    var depth = 1
                    var elseIdx = -1
                    var j = i + 1
                    while (j < toks.size && (elseIdx < 0 || depth > 0)) {
                        when (toks[j]) {
                            Op(OP_IF) -> depth++
                            Op(OP_ENDIF) -> depth--
                            Op(OP_ELSE) -> if (depth == 1 && elseIdx < 0) elseIdx = j
                            else -> Unit
                        }
                        j++
                    }
                    if (depth != 0 || elseIdx < 0) return null
                    val l = parseTokens(toks.subList(i + 1, elseIdx)) ?: return null
                    val r = parseTokens(toks.subList(elseIdx + 1, j - 1)) ?: return null
                    stack.add(Ast.Or(l, r, selector = true))
                    i = j
                }
                // altstack plumbing and normalization no-ops
                t == Op(OP_TOALTSTACK) || t == Op(OP_FROMALTSTACK) ||
                    t == Op(OP_VERIFY) || t == Op(OP_DROP) -> i++
                // `1` terminator (timelock normalization inside thresholds)
                t is Num && t.value == 1L -> i++
                // combinators
                t == Op(OP_BOOLAND) && stack.size >= 2 -> {
                    val r = stack.removeAt(stack.size - 1)
                    val l = stack.removeAt(stack.size - 1)
                    stack.add(Ast.And(l, r))
                    i++
                }
                t == Op(OP_BOOLOR) && stack.size >= 2 -> {
                    val r = stack.removeAt(stack.size - 1)
                    val l = stack.removeAt(stack.size - 1)
                    stack.add(Ast.Or(l, r, selector = false))
                    i++
                }
                t == Op(OP_ADD) && stack.size >= 2 -> {
                    val r = stack.removeAt(stack.size - 1)
                    val l = stack.removeAt(stack.size - 1)
                    stack.add(Ast.Sum(l, r) as Ast)
                    i++
                }
                // at-least-k terminator: <k> NUMEQUAL after a sum of parts
                isNumber(t) && i + 1 < toks.size && toks[i + 1] == Op(OP_NUMEQUAL) && stack.size >= 1 -> {
                    val k = number(t)!!.toInt()
                    val expr = stack.removeAt(stack.size - 1)
                    val parts = ArrayList<Ast>()
                    fun flatten(e: Ast) {
                        if (e is Ast.Sum) { flatten(e.l); flatten(e.r) } else parts.add(e)
                    }
                    flatten(expr)
                    if (k < 1 || k > parts.size) return null
                    stack.add(Ast.AtLeast(k, parts))
                    i += 2
                }
                else -> return null
            }
        }
        return when {
            stack.size == 1 -> stack[0]
            // canonical and_v forms (verify-form key atom + trailing lock/hash
            // atoms, e.g. <K> CSVERIFY <T> CLTV) fold into an implicit AND:
            // every part must hold
            stack.size >= 2 -> stack.reduce { acc, e -> Ast.And(acc, e) }
            else -> null
        }
    }

    // ------------------------------------------------------------ satisfy

    /**
     * The witness stack items this leaf needs (in push order, before the
     * script and control block), or null when it cannot be satisfied with
     * what was given. [sigs] maps x-only pubkey hex → 65-byte signature
     * (64 + sighash type byte); [preimages] maps sha256 hex → 32-byte preimage.
     *
     * Witness items are ordered bottom→top: tapscript consumes the stack
     * TOP-first, so the FIRST script fragment's items come LAST in the list.
     */
    fun satisfy(
        ast: Ast,
        sigs: Map<String, ByteArray>,
        preimages: Map<String, ByteArray>,
    ): List<ByteArray>? = satisfyWant(ast, sigs, preimages, true)

    private fun satisfyWant(
        ast: Ast,
        sigs: Map<String, ByteArray>,
        preimages: Map<String, ByteArray>,
        want: Boolean,
    ): List<ByteArray>? {
        return when (ast) {
        is Ast.Key ->
            if (want) sigs[Hex.encode(ast.xonly)]?.let { listOf(it) }
            else listOf(ByteArray(0))
        is Ast.Keys -> {
            // CHECKSIGADD requires the count to EQUAL k exactly — sign the
            // first k keys we hold (script order), push empty (OP_0) for the
            // rest. The first key's CHECKSIG consumes the TOP witness item,
            // so the list is reversed key order.
            var signed = 0
            val scriptOrder = ast.xonlys.map { x ->
                val sig = sigs[Hex.encode(x)]
                if (sig != null && signed < ast.k) { signed++; sig } else ByteArray(0)
            }
            if (want && signed < ast.k) null else scriptOrder.asReversed()
        }
        is Ast.After, is Ast.Older ->
            // locks take no witness items; they are preconditions of the
            // transaction itself (nLockTime / nSequence), truthy when mature
            emptyList()
        is Ast.Secret -> {
            val pre = preimages[Hex.encode(ast.hash)]
            if (want && (pre == null || pre.size != 32)) null else listOf(pre ?: ByteArray(32))
        }
        is Ast.And -> {
            // script = L R BOOLAND: L executes FIRST and consumes the TOP
            // items, so R's items go underneath: [R…, L…]
            val l = satisfyWant(ast.l, sigs, preimages, true) ?: return null
            val r = satisfyWant(ast.r, sigs, preimages, true) ?: return null
            r + l
        }
        is Ast.Or -> {
            val l = satisfyWant(ast.l, sigs, preimages, true)
            val r = satisfyWant(ast.r, sigs, preimages, true)
            if (l == null && r == null) return null
            if (ast.selector) {
                // IF/ELSE form: [chosen branch's items…, selector] — the
                // selector is consumed by IF, so it goes on TOP
                if (l != null) l + byteArrayOf(1) else r!! + ByteArray(0)
            } else {
                // legacy BOOLOR: both branches execute; satisfy one,
                // zero-fill the other
                if (want) (r ?: zeroFill(ast.r)) + (l ?: zeroFill(ast.l))
                else zeroFill(ast.r) + zeroFill(ast.l)
            }
        }
        is Ast.AtLeast -> {
            // script = P1 P2 ADD P3 ADD …: P1 executes first, so parts emit
            // in REVERSE script order
            val results = ast.parts.map { satisfyWant(it, sigs, preimages, true) }
            val have = results.count { it != null }
            if (want && have < ast.k) return null
            val chosen = ArrayList<Int>()
            var satisfied = 0
            ast.parts.forEachIndexed { idx, r ->
                if (results[idx] != null && satisfied < ast.k) { chosen += idx; satisfied++ }
            }
            ast.parts.indices.reversed().flatMap { idx ->
                if (idx in chosen) results[idx]!! else zeroFill(ast.parts[idx])
            }
        }
        is Ast.Sum -> null // consumed by AtLeast; never evaluated directly
        }
    }

    /** Items that make an expression evaluate to 0 (or fail closed harmlessly).
     *  Mirrors satisfyWant's bottom→top ordering. */
    private fun zeroFill(ast: Ast): List<ByteArray> = when (ast) {
        is Ast.Key -> listOf(ByteArray(0))
        is Ast.Keys -> ast.xonlys.map { ByteArray(0) }
        is Ast.After, is Ast.Older -> emptyList() // always truthy when mature
        is Ast.Secret -> listOf(ByteArray(32)) // passes the 32-byte SIZE check, fails the hash
        is Ast.And -> zeroFill(ast.r) + zeroFill(ast.l)
        is Ast.Or ->
            if (ast.selector) zeroFill(ast.l) + byteArrayOf(1) // branch l, harmless
            else zeroFill(ast.r) + zeroFill(ast.l)
        is Ast.AtLeast -> ast.parts.indices.reversed().flatMap { zeroFill(ast.parts[it]) }
        is Ast.Sum -> emptyList()
    }

    // ------------------------------------------------------------ introspection

    fun locks(script: ByteArray): Locks {
        var maxAfter: Long? = null
        var olderBlocks: Int? = null
        var olderSeconds: Int? = null
        fun walk(a: Ast?) {
            when (a) {
                is Ast.After -> maxAfter = maxOf(maxAfter ?: 0L, a.t)
                is Ast.Older ->
                    if (a.seconds) olderSeconds = maxOf(olderSeconds ?: 0, a.n)
                    else olderBlocks = maxOf(olderBlocks ?: 0, a.n)
                is Ast.And -> { walk(a.l); walk(a.r) }
                is Ast.Or -> { walk(a.l); walk(a.r) }
                is Ast.AtLeast -> a.parts.forEach(::walk)
                else -> Unit
            }
        }
        walk(parse(script))
        return Locks(maxAfter, olderBlocks, olderSeconds)
    }

    /** x-only pubkey hex of every key the script checks. */
    fun keyXonlys(script: ByteArray): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(a: Ast?) {
            when (a) {
                is Ast.Key -> out.add(Hex.encode(a.xonly))
                is Ast.Keys -> a.xonlys.forEach { out.add(Hex.encode(it)) }
                is Ast.And -> { walk(a.l); walk(a.r) }
                is Ast.Or -> { walk(a.l); walk(a.r) }
                is Ast.AtLeast -> a.parts.forEach(::walk)
                else -> Unit
            }
        }
        walk(parse(script))
        return out.toList()
    }

    /** sha256 hex of every secret the script demands. */
    fun secretHashes(script: ByteArray): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(a: Ast?) {
            when (a) {
                is Ast.Secret -> out.add(Hex.encode(a.hash))
                is Ast.And -> { walk(a.l); walk(a.r) }
                is Ast.Or -> { walk(a.l); walk(a.r) }
                is Ast.AtLeast -> a.parts.forEach(::walk)
                else -> Unit
            }
        }
        walk(parse(script))
        return out.toList()
    }

    /** True when the script spends solely with signatures (no preimage needed). */
    fun needsPreimage(script: ByteArray): Boolean = secretHashes(script).isNotEmpty()

    /** A display string for the lock requirements of a leaf. */
    fun locksText(script: ByteArray): String? {
        val l = locks(script)
        val parts = ArrayList<String>()
        l.maxAfter?.let { t ->
            parts.add(
                if (t >= 500_000_000) "unlocks at epoch $t (${java.time.Instant.ofEpochSecond(t)})"
                else "unlocks at block $t",
            )
        }
        l.olderBlocks?.let { parts.add("unlocks after $it more blocks") }
        l.olderSeconds?.let { parts.add("unlocks after $it × 512s") }
        return if (parts.isEmpty()) null else parts.joinToString(" + ")
    }

    /** BIP-68 sequence encoding for the leaf's CSV requirement. */
    fun csvSequence(script: ByteArray): Long? {
        val l = locks(script)
        return when {
            l.olderBlocks != null -> l.olderBlocks!!.toLong()
            l.olderSeconds != null -> 0x400000L or l.olderSeconds!!.toLong()
            else -> null
        }
    }

}
