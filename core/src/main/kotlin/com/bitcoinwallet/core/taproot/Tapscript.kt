package com.bitcoinwallet.core.taproot

import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import java.io.ByteArrayOutputStream

/**
 * The curated tapscript policies (BIP-342) Taproot Studio offers, built in
 * their CANONICAL miniscript form so a tr() descriptor round-trips to the
 * same script other wallets compile:
 *
 *  k-of-n                and_v-style:  <k1> AC <k2> ACS … <k> NUMEQUAL
 *  k-of-n + date         … <k> NUMEQUALVERIFY <T> CLTV
 *  k-of-n + delay        … <k> NUMEQUALVERIFY <N> CSV
 *  key + date            <xk> ACV <T> CLTV
 *  key + delay           <xk> ACV <N> CSV
 *  key + secret          <xk> ACV SIZE 0x20 EQUALVERIFY SHA256 <h> EQUAL
 *  k-of-n + secret       … <k> NUMEQUALVERIFY SIZE 0x20 EQUALVERIFY SHA256 <h> EQUAL
 *
 * Notes (BIP-342 + miniscript reference):
 *  - keys inside tapscript are 32-byte X-ONLY; 33-byte inputs are converted.
 *  - CLTV/CSV leave their operand as the truthy stack top — no DROP, or the
 *    script would end on an empty stack and always fail.
 *  - v:pk(K) is <K> CHECKSIGVERIFY; v:multi_a ends in NUMEQUALVERIFY.
 *  - the sha256() fragment enforces a 32-byte preimage via SIZE.
 */
object Tapscript {

    // ------------------------------------------------------------ opcodes
    private const val OP_0 = 0x00
    private const val OP_1 = 0x51
    private const val OP_SIZE = 0x82
    private const val OP_EQUAL = 0x87
    private const val OP_EQUALVERIFY = 0x88
    private const val OP_ADD = 0x93
    private const val OP_BOOLAND = 0x9a
    private const val OP_BOOLOR = 0x9b
    private const val OP_NUMEQUAL = 0x9c
    private const val OP_NUMEQUALVERIFY = 0x9d
    private const val OP_CHECKSIG = 0xac
    private const val OP_CHECKSIGVERIFY = 0xad
    private val HASH_OPS = setOf(OP_RIPEMD160, OP_SHA256, OP_HASH160, OP_HASH256)
    private const val OP_CHECKSIGADD = 0xba

    /**
     * The x-only key a leaf script commits as its single signing key —
     * `<key> CHECKSIG` or a v:pk(K)-led combination (CHECKSIGVERIFY) — or null
     * when the script is not of that shape. Used to route FROST script-path
     * signing requests.
     */
    fun groupKeyOf(script: ByteArray): ByteArray? {
        if (script.size >= 34 && script[0] == 0x20.toByte() &&
            (script[33] == OP_CHECKSIG.toByte() || script[33] == OP_CHECKSIGVERIFY.toByte())
        ) {
            return script.copyOfRange(1, 33)
        }
        return null
    }
    private const val OP_CHECKLOCKTIMEVERIFY = 0xb1
    private const val OP_CHECKSEQUENCEVERIFY = 0xb2
    private const val OP_RIPEMD160 = 0xa6
    private const val OP_SHA256 = 0xa8
    private const val OP_HASH160 = 0xa9
    private const val OP_HASH256 = 0xaa
    private const val OP_DROP = 0x75
    private const val OP_VERIFY = 0x69
    private const val OP_IF = 0x63
    private const val OP_ELSE = 0x67
    private const val OP_ENDIF = 0x68
    private const val OP_TOALTSTACK = 0x6b
    private const val OP_FROMALTSTACK = 0x6c

    /** Minimal CScriptNum push (OP_0 / OP_N / minimal little-endian data push). */
    private fun num(value: Long): ByteArray {
        require(value >= 0) { "Only non-negative numbers" }
        if (value == 0L) return op(OP_0)
        if (value in 1..16L) return op(OP_1 + value.toInt() - 1)
        val le = ArrayList<Byte>()
        var v = value
        while (v != 0L) {
            le.add((v and 0xff).toByte())
            v = v ushr 8
        }
        var bytes = le.toByteArray()
        if (bytes.last().toInt() and 0x80 != 0) bytes += 0x00 // keep the sign bit clear
        return push(bytes)
    }

    /** Opcode sequence from Int constants. */
    private fun op(vararg codes: Int): ByteArray = ByteArray(codes.size) { codes[it].toByte() }

    /** Data push with exact length prefix. */
    private fun push(data: ByteArray): ByteArray = when {
        data.size < 0x4c -> byteArrayOf(data.size.toByte()) + data
        data.size <= 0xff -> op(0x4c, data.size and 0xff) + data
        data.size <= 0xffff -> op(0x4d, data.size and 0xff, (data.size shr 8) and 0xff) + data
        else -> op(0x4e) + Bytes.uint32LE(data.size.toLong()) + data
    }

    /** Tapscript keys are x-only; accept 33-byte compressed keys too. */
    private fun xonlyKey(pub: ByteArray): ByteArray = when (pub.size) {
        33 -> pub.copyOfRange(1, 33)
        32 -> pub.copyOfRange(0, 32)
        else -> throw IllegalArgumentException("Keys must be 33-byte compressed or 32-byte x-only")
    }

    /** k-of-n CHECKSIGADD counting body, ending with <k> on the stack. */
    private fun csaBody(k: Int, xkeys: List<ByteArray>): ByteArray {
        var out = push(xkeys[0]) + op(OP_CHECKSIG)
        for (i in 1 until xkeys.size) {
            out += push(xkeys[i]) + op(OP_CHECKSIGADD)
        }
        return out + num(k.toLong())
    }

    /** Bare single-key leaf — the canonical `pk(KEY)` script. */
    fun pk(pubkey: ByteArray): ByteArray = push(xonlyKey(pubkey)) + op(OP_CHECKSIG)

    /** k-of-n via OP_CHECKSIGADD — canonical `multi_a(k,…)` script. */
    fun multiA(k: Int, pubkeys: List<ByteArray>): ByteArray {
        requireKeys(k, pubkeys)
        return csaBody(k, pubkeys.map { xonlyKey(it) }) + op(OP_NUMEQUAL)
    }

    /** k-of-n AND absolute locktime — `and_v(v:multi_a(k,…),after(T))`. */
    fun multiAAfter(k: Int, pubkeys: List<ByteArray>, locktime: Long): ByteArray {
        requireKeys(k, pubkeys)
        require(locktime in 1 until 0x8000_0000L) { "Locktime must be 1..2^31-1" }
        return csaBody(k, pubkeys.map { xonlyKey(it) }) + op(OP_NUMEQUALVERIFY) +
            num(locktime) + op(OP_CHECKLOCKTIMEVERIFY)
    }

    /** k-of-n AND relative delay — `and_v(v:multi_a(k,…),older(N))`; N encodes the 512s flag. */
    fun multiAOlder(k: Int, pubkeys: List<ByteArray>, delay: Int, inSeconds: Boolean = false): ByteArray {
        requireKeys(k, pubkeys)
        return csaBody(k, pubkeys.map { xonlyKey(it) }) + op(OP_NUMEQUALVERIFY) +
            num(csvSequence(delay, inSeconds)) + op(OP_CHECKSEQUENCEVERIFY)
    }

    /** One key + absolute locktime — `and_v(v:pk(KEY),after(T))`. */
    fun keyAfter(pubkey: ByteArray, locktime: Long): ByteArray {
        require(locktime in 1 until 0x8000_0000L) { "Locktime must be 1..2^31-1" }
        return push(xonlyKey(pubkey)) + op(OP_CHECKSIGVERIFY) +
            num(locktime) + op(OP_CHECKLOCKTIMEVERIFY)
    }

    /** One key + relative delay — `and_v(v:pk(KEY),older(N))`. */
    fun keyOlder(pubkey: ByteArray, delay: Int, inSeconds: Boolean = false): ByteArray =
        push(xonlyKey(pubkey)) + op(OP_CHECKSIGVERIFY) +
            num(csvSequence(delay, inSeconds)) + op(OP_CHECKSEQUENCEVERIFY)

    /** One key AND a 32-byte SHA-256 preimage — `and_v(v:pk(KEY),sha256(H))`. */
    fun keyAndSecret(pubkey: ByteArray, secretSha256: ByteArray): ByteArray {
        require(secretSha256.size == 32) { "SHA-256 hash must be 32 bytes" }
        return push(xonlyKey(pubkey)) + op(OP_CHECKSIGVERIFY) +
            op(OP_SIZE) + push(byteArrayOf(0x20)) + op(OP_EQUALVERIFY) +
            op(OP_SHA256) + push(secretSha256) + op(OP_EQUAL)
    }

    /** k-of-n AND a 32-byte SHA-256 preimage — `and_v(v:multi_a(k,…),sha256(H))`. */
    fun multiAAndSecret(k: Int, pubkeys: List<ByteArray>, secretSha256: ByteArray): ByteArray {
        require(secretSha256.size == 32) { "SHA-256 hash must be 32 bytes" }
        return csaBody(k, pubkeys.map { xonlyKey(it) }) + op(OP_NUMEQUALVERIFY) +
            op(OP_SIZE) + push(byteArrayOf(0x20)) + op(OP_EQUALVERIFY) +
            op(OP_SHA256) + push(secretSha256) + op(OP_EQUAL)
    }

    // ------------------------------------------------ boolean policy dialect
    //
    // For spending conditions beyond the canonical miniscript forms (nested
    // AND/OR/k-of-n over keys, timelocks and secrets) every atom compiles to a
    // script that leaves a boolean on the stack, and groups combine them with
    // BOOLAND/BOOLOR or ADD + NUMEQUAL. The result is flat, valid BIP-342
    // tapscript; wallets interop through raw(HEX) descriptors.

    /** `<t> CLTV` as a boolean (t >= 1 is truthy). */
    fun afterBool(locktime: Long): ByteArray {
        require(locktime in 1 until 0x8000_0000L) { "Locktime must be 1..2^31-1" }
        return num(locktime) + op(OP_CHECKLOCKTIMEVERIFY)
    }

    /** `<n> CSV` as a boolean (n >= 1 is truthy). */
    fun olderBool(delay: Int, inSeconds: Boolean = false): ByteArray =
        num(csvSequence(delay, inSeconds)) + op(OP_CHECKSEQUENCEVERIFY)

    /**
     * Hashlock as a boolean: `SIZE 0x20 EQUALVERIFY <HASH-OP> <h> EQUAL`.
     * All four hash functions pin the preimage to 32 bytes (the miniscript
     * convention — see BIP-342's resource notes).
     */
    fun hashLockBool(algo: String, hash: ByteArray): ByteArray {
        val (opCode, size) = when (algo.lowercase()) {
            "sha256" -> OP_SHA256 to 32
            "ripemd160" -> OP_RIPEMD160 to 20
            "hash160" -> OP_HASH160 to 20
            "hash256" -> OP_HASH256 to 32
            else -> throw IllegalArgumentException("Unknown hash algorithm '$algo'")
        }
        require(hash.size == size) { "$algo hash must be $size bytes" }
        return op(OP_SIZE) + push(byteArrayOf(0x20)) + op(OP_EQUALVERIFY) +
            op(opCode) + push(hash) + op(OP_EQUAL)
    }

    /** `SIZE 0x20 EQUALVERIFY SHA256 <h> EQUAL` as a boolean. */
    fun sha256Bool(secretSha256: ByteArray): ByteArray = hashLockBool("sha256", secretSha256)
    fun ripemd160Bool(hash: ByteArray): ByteArray = hashLockBool("ripemd160", hash)
    fun hash160Bool(hash: ByteArray): ByteArray = hashLockBool("hash160", hash)
    fun hash256Bool(hash: ByteArray): ByteArray = hashLockBool("hash256", hash)

    /** Maps a hashlock opcode to its algorithm name (for descriptions). */
    fun hashAlgoOf(opcode: Int): String? = when (opcode) {
        OP_SHA256 -> "sha256"
        OP_RIPEMD160 -> "ripemd160"
        OP_HASH160 -> "hash160"
        OP_HASH256 -> "hash256"
        else -> null
    }

    /**
     * AND of two boolean parts that is STACK-CORRECT even when both consume
     * witness items: `p1 TOALTSTACK p2 FROMALTSTACK BOOLAND`.
     *
     * A plain `p1 p2 BOOLAND` cannot work: p1's boolean result lands on top of
     * p2's witness items, so p2's CHECKSIG would consume the result instead of
     * its signature. Stashing p1's result on the altstack keeps the main stack
     * clean for p2 (this is how miniscript's `a:` wrapper composes).
     */
    fun andBool(a: ByteArray, b: ByteArray): ByteArray =
        a + op(OP_TOALTSTACK) + b + op(OP_FROMALTSTACK) + op(OP_BOOLAND)

    /**
     * OR of two boolean parts via `IF p1 ELSE p2 ENDIF` — the witness carries
     * a 1-byte selector for IF plus the chosen branch's items. Unlike
     * `p1 p2 BOOLOR`, only the chosen branch executes, so the other branch
     * consumes nothing.
     */
    fun orBool(a: ByteArray, b: ByteArray): ByteArray =
        op(OP_IF) + a + op(OP_ELSE) + b + op(OP_ENDIF)

    /**
     * `p1 TOALTSTACK p2 FROMALTSTACK ADD p3 FROMALTSTACK ADD … <k> NUMEQUAL`
     * — at least k of the parts, stack-correct for arbitrary parts.
     */
    fun atLeastBool(k: Int, parts: List<ByteArray>): ByteArray {
        require(parts.isNotEmpty()) { "Need at least one part" }
        require(k in 1..parts.size) { "k must be 1..${parts.size}" }
        // CLTV/CSV leave their lock value on the stack; inside the ADD
        // arithmetic that would poison the count, so a matured timelock part
        // contributes a normalized 1 (`<T> CLTV DROP 1`).
        val norm = parts.map { part ->
            val last = part.last().toInt() and 0xff
            if (last == OP_CHECKLOCKTIMEVERIFY || last == OP_CHECKSEQUENCEVERIFY)
                part + op(OP_DROP) + num(1L)
            else part
        }
        var out = norm[0]
        for (i in 1 until norm.size) {
            out += op(OP_TOALTSTACK) + norm[i] + op(OP_FROMALTSTACK) + op(OP_ADD)
        }
        return out + num(k.toLong()) + op(OP_NUMEQUAL)
    }

    private fun csvSequence(delay: Int, inSeconds: Boolean): Long {
        require(delay in 1..65535) { "Delay must be 1..65535" }
        return if (inSeconds) delay.toLong() or (1L shl 22) else delay.toLong()
    }

    private fun requireKeys(k: Int, pubkeys: List<ByteArray>) {
        require(pubkeys.isNotEmpty()) { "Need at least one key" }
        require(k in 1..pubkeys.size) { "k must be 1..${pubkeys.size}" }
        pubkeys.forEach {
            require(it.size == 32 || it.size == 33) { "Keys must be 32-byte x-only or 33-byte compressed" }
        }
    }

    // ------------------------------------------------------------ recognition

    private class Op(val op: Int, val data: ByteArray?) {
        val num: Long? get() = when {
            op == OP_0 -> 0L
            op in OP_1..0x60 -> (op - OP_1 + 1).toLong()
            else -> data?.let { scriptNum(it) }
        }
    }

    private fun scriptNum(le: ByteArray): Long {
        if (le.isEmpty()) return 0L
        var v = 0L
        for (i in le.indices.reversed()) v = (v shl 8) or (le[i].toLong() and 0xff)
        return v
    }

    private fun decode(script: ByteArray): List<Op> {
        val out = ArrayList<Op>()
        var i = 0
        while (i < script.size) {
            val b = script[i].toInt() and 0xff
            when {
                b in 1..0x4b -> {
                    out.add(Op(b, script.copyOfRange(i + 1, i + 1 + b))); i += 1 + b
                }
                b == 0x4c && i + 1 < script.size -> {
                    val len = script[i + 1].toInt() and 0xff
                    out.add(Op(b, script.copyOfRange(i + 2, i + 2 + len))); i += 2 + len
                }
                b == 0x4d && i + 2 < script.size -> {
                    val len = (script[i + 1].toInt() and 0xff) or ((script[i + 2].toInt() and 0xff) shl 8)
                    out.add(Op(b, script.copyOfRange(i + 3, i + 3 + len))); i += 3 + len
                }
                b == 0x4e && i + 4 < script.size -> {
                    val len = java.nio.ByteBuffer.wrap(script, i + 1, 4).int
                    out.add(Op(b, script.copyOfRange(i + 5, i + 5 + len))); i += 5 + len
                }
                else -> {
                    out.add(Op(b, null)); i += 1
                }
            }
        }
        return out
    }

    /**
     * Human-readable description of a script built by this object (canonical
     * miniscript layouts only), e.g. "2-of-3 keys after date 1830297600 (epoch)".
     * Null for anything else.
     */
    fun describe(script: ByteArray): String? {
        return try {
            val ops = decode(script)
            var p = 0

            // key list: push32(x-only) CHECKSIGVERIFY? (single-key forms) or
            // push32 CHECKSIG (push32 CHECKSIGADD)* (multi_a forms)
            val keys = ArrayList<ByteArray>()
            var firstIsVerify = false
            if (ops.size >= 2 && ops[0].data?.size == 32) {
                when (ops[1].op) {
                    OP_CHECKSIGVERIFY -> {
                        keys.add(ops[0].data!!); firstIsVerify = true; p = 2
                    }
                    OP_CHECKSIG -> {
                        keys.add(ops[0].data!!); p = 2
                        while (p + 1 < ops.size &&
                            ops[p].data?.size == 32 && ops[p + 1].op == OP_CHECKSIGADD) {
                            keys.add(ops[p].data!!); p += 2
                        }
                    }
                }
            }
            if (keys.isEmpty()) return null

            val keyPart = if (keys.size == 1) "key ${Hex.encode(keys[0]).take(8)}…" else "keys"

            // sha256(h) tail at position q: SIZE 0x20 EQUALVERIFY SHA256 <h> EQUAL (end)
            fun sha256Tail(q: Int): ByteArray? {
                if (q + 5 < ops.size && ops[q].op == OP_SIZE && ops[q + 1].data?.size == 1 &&
                    ops[q + 1].data!![0] == 0x20.toByte() && ops[q + 2].op == OP_EQUALVERIFY &&
                    ops[q + 3].op == OP_SHA256 && ops[q + 4].data?.size == 32 &&
                    ops[q + 5].op == OP_EQUAL && q + 6 == ops.size
                ) {
                    return ops[q + 4].data!!
                }
                return null
            }

            when {
                // multi_a: <k> NUMEQUAL (end)
                !firstIsVerify && p + 2 == ops.size && ops[p].num != null && ops[p + 1].op == OP_NUMEQUAL ->
                    "${ops[p].num}-of-${keys.size} $keyPart"

                // multi_a + timelock: <k> NUMEQUALVERIFY <T> CLTV/CSV (end)
                !firstIsVerify && p + 4 == ops.size && ops[p].num != null &&
                    ops[p + 1].op == OP_NUMEQUALVERIFY && ops[p + 2].num != null &&
                    ops[p + 3].op == OP_CHECKLOCKTIMEVERIFY ->
                    "${ops[p].num}-of-${keys.size} $keyPart after ${locktimeText(ops[p + 2].num!!)}"

                !firstIsVerify && p + 4 == ops.size && ops[p].num != null &&
                    ops[p + 1].op == OP_NUMEQUALVERIFY && ops[p + 2].num != null &&
                    ops[p + 3].op == OP_CHECKSEQUENCEVERIFY ->
                    "${ops[p].num}-of-${keys.size} $keyPart after delay ${delayText(ops[p + 2].num!!)}"

                // multi_a + secret: <k> NUMEQUALVERIFY + sha256 tail
                !firstIsVerify && p + 8 == ops.size && ops[p].num != null &&
                    ops[p + 1].op == OP_NUMEQUALVERIFY && sha256Tail(p + 2) != null ->
                    "${ops[p].num}-of-${keys.size} keys with secret"

                // single key + timelock: (push32 ACV consumed) <T> CLTV/CSV (end)
                firstIsVerify && p + 2 == ops.size && ops[p].num != null &&
                    ops[p + 1].op == OP_CHECKLOCKTIMEVERIFY ->
                    "$keyPart after ${locktimeText(ops[p].num!!)}"

                firstIsVerify && p + 2 == ops.size && ops[p].num != null &&
                    ops[p + 1].op == OP_CHECKSEQUENCEVERIFY ->
                    "$keyPart after delay ${delayText(ops[p].num!!)}"

                // bare single key: push32 CHECKSIG (end) — the pk(K) leaf
                !firstIsVerify && p == ops.size && keys.size == 1 -> keyPart

                // single key + secret: ACV + sha256 tail
                firstIsVerify && p == 2 && sha256Tail(p) != null -> "$keyPart with secret"

                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Decompiles a boolean-dialect script (see the builders above) back into a
     * human-readable expression, e.g. "key a1b2… and (2-of-3 keys or after
     * delay 520 blocks)". Scripts are postfix (stack machine), so this is an
     * exact reconstruction. Null for anything outside the dialect.
     */
    private fun opsToScript(ops: List<Op>): ByteArray {
        val out = ByteArrayOutputStream()
        for (o in ops) {
            if (o.data != null) {
                out.write(byteArrayOf(o.op.toByte()))
                out.write(o.data)
            } else {
                out.write(byteArrayOf(o.op.toByte()))
            }
        }
        return out.toByteArray()
    }

    fun describeBool(script: ByteArray): String? {
        return try {
            val ops = decode(script)
            var i = 0

            fun hex8(b: ByteArray) = Hex.encode(b).take(8) + "…"

            // Matches one atom at the cursor; returns (text, width) or null.
            fun atomAt(): Pair<String, Int>? {
                // key forms: push32 CHECKSIG [push32 CHECKSIGADD]* [k NUMEQUAL]
                if (i + 1 < ops.size && ops[i].data?.size == 32 && ops[i + 1].op == OP_CHECKSIG) {
                    var j = i + 2
                    var count = 1
                    while (j + 1 < ops.size && ops[j].data?.size == 32 &&
                        ops[j + 1].op == OP_CHECKSIGADD
                    ) {
                        count++; j += 2
                    }
                    // multi_a tail: k NUMEQUAL directly after the key list
                    if (j + 1 < ops.size && ops[j].num != null && ops[j + 1].op == OP_NUMEQUAL) {
                        val kk = ops[j].num!!
                        return (if (count == 1 && kk == 1L) "key " + hex8(ops[i].data!!)
                        else "$kk-of-$count keys") to (j + 2 - i)
                    }
                    // bare pk
                    return "key " + hex8(ops[i].data!!) to 2
                }
                // after: num CLTV
                if (i + 1 < ops.size && ops[i].num != null && ops[i + 1].op == OP_CHECKLOCKTIMEVERIFY) {
                    return "after " + locktimeText(ops[i].num!!) to 2
                }
                // older: num CSV
                if (i + 1 < ops.size && ops[i].num != null && ops[i + 1].op == OP_CHECKSEQUENCEVERIFY) {
                    return "after delay " + delayText(ops[i].num!!) to 2
                }
                // hashlock: SIZE 0x20 EQV <HASH-OP> <h> EQUAL
                if (i + 5 < ops.size && ops[i].op == OP_SIZE && ops[i + 1].data?.size == 1 &&
                    ops[i + 1].data!![0] == 0x20.toByte() && ops[i + 2].op == OP_EQUALVERIFY &&
                    ops[i + 3].op in HASH_OPS && ops[i + 4].data != null &&
                    ops[i + 4].data!!.size == (if (ops[i + 3].op == OP_HASH160 || ops[i + 3].op == OP_RIPEMD160) 20 else 32) &&
                    ops[i + 5].op == OP_EQUAL
                ) {
                    val algo = hashAlgoOf(ops[i + 3].op)
                    val label = if (algo == "sha256") "secret" else "secret($algo)"
                    return label + " " + hex8(ops[i + 4].data!!) to 6
                }
                return null
            }

            // RPN walk: atoms push texts; combinators pop and combine.
            val stack = ArrayList<Any>() // String = boolean, MutableList<String> = running sum
            while (i < ops.size) {
                val atom = atomAt()
                if (atom != null) {
                    stack.add(atom.first); i += atom.second; continue
                }
                when (ops[i].op) {
                    OP_IF -> {
                        // or(l, r): IF l ELSE r ENDIF — recurse into both branches
                        var depth = 1; var elseIdx = -1; var j = i + 1
                        while (j < ops.size && (elseIdx < 0 || depth > 0)) {
                            when (ops[j].op) {
                                OP_IF -> depth++
                                OP_ENDIF -> depth--
                                OP_ELSE -> if (depth == 1 && elseIdx < 0) elseIdx = j
                            }
                            j++
                        }
                        if (depth != 0 || elseIdx < 0) return null
                        val l = describeBool(opsToScript(ops.subList(i + 1, elseIdx))) ?: return null
                        val r = describeBool(opsToScript(ops.subList(elseIdx + 1, j - 1))) ?: return null
                        // keep grouping visible for compound branches
                        val rr = if (r.contains(" and ") || r.contains(" or ")) "($r)" else r
                        stack.add("($l or $rr)")
                        i = j
                    }
                    // altstack plumbing + timelock normalization no-ops
                    OP_TOALTSTACK, OP_FROMALTSTACK, OP_DROP -> i++
                    OP_BOOLAND, OP_BOOLOR -> {
                        if (stack.size < 2) return null
                        val b = stack.removeAt(stack.size - 1)
                        val a = stack.removeAt(stack.size - 1)
                        if (a !is String || b !is String) return null
                        val joiner = if (ops[i].op == OP_BOOLAND) " and " else " or "
                        stack.add("(" + a + joiner + b + ")")
                        i++
                    }
                    OP_ADD -> {
                        if (stack.size < 2) return null
                        val b = stack.removeAt(stack.size - 1)
                        val a = stack.removeAt(stack.size - 1)
                        val list = ArrayList<String>()
                        if (a is String) list.add(a) else if (a is List<*>) list.addAll(a as List<String>) else return null
                        if (b is String) list.add(b) else if (b is List<*>) list.addAll(b as List<String>) else return null
                        stack.add(list)
                        i++
                    }
                    OP_NUMEQUAL -> {
                        // pops the running sum; k literal sits right before this opcode
                        if (stack.size < 1 || i < 1 || ops[i - 1].num == null) return null
                        val sum = stack.removeAt(stack.size - 1)
                        if (sum !is List<*> || sum.isEmpty()) return null
                        val k = ops[i - 1].num!!
                        stack.add("at least $k of (" + (sum as List<String>).joinToString(", ") + ")")
                        i++
                    }
                    else -> {
                        // the k literal consumed by the NUMEQUAL above, or the
                        // `1` a matured timelock contributes inside thresholds
                        if (ops[i].num != null && i + 1 < ops.size && ops[i + 1].op == OP_NUMEQUAL) {
                            i++
                        } else if (ops[i].num == 1L) {
                            i++
                        } else {
                            return null
                        }
                    }
                }
            }
            if (stack.size != 1 || stack[0] !is String) return null
            (stack[0] as String).removeSurrounding("(", ")")
        } catch (e: Exception) {
            null
        }
    }

    /** Description of any script this package produces: canonical form first, boolean dialect second. */
    fun describeAny(script: ByteArray): String? = describe(script) ?: describeBool(script)

    private fun locktimeText(v: Long): String =
        if (v >= 500_000_000) "date $v (epoch)" else "block $v"

    private fun delayText(seq: Long): String =
        if (seq and (1L shl 22) != 0L) "${seq and 0xffff} × 512s" else "${seq and 0xffff} blocks"
}
