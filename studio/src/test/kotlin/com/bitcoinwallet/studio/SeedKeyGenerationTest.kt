package com.bitcoinwallet.studio

import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.taproot.TrDescriptors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Regression check for the reported "seed key button generates the same key":
 * replicates the exact UI mutate sequence, including save/load round-trips.
 */
class SeedKeyGenerationTest {

    private val mnemonic = Bip39.generate(128).joinToString(" ")

    private fun newProjectLikeDialog(): StudioProject {
        val id = UUID.randomUUID().toString()
        val project = StudioProject(
            id = id,
            name = "T",
            networkName = "TESTNET4",
            mnemonic = mnemonic,
            numsKeyHex = PolicyBuilder.generateNumsHex(id),
            createdAt = 0L,
            internalKind = InternalKind.SEED_CHAIN,
        )
        project.ring.add(RingKey(UUID.randomUUID().toString(), "Seed key 1", fromSeed = true, childIndex = 0))
        project.nextSeedKeyIndex = 1
        return project
    }

    @Test
    fun `repeated seed key adds derive distinct keys across save-load cycles`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "seedkey-test-${System.nanoTime()}")
        val store = ProjectStore(dir)
        var project = newProjectLikeDialog()
        store.save(project)

        // simulate: leave the screen (reload from store), then press "+ seed key" 4 times,
        // each press doing copy -> mutate -> save (the UI's mutate())
        repeat(4) { n ->
            project = store.load(project.id)!! // re-entering the screen reloads
            val copy = project.copy(
                ring = project.ring.map { it.copy() }.toMutableList(),
                leaves = project.leaves.map { it.copy(keyIds = it.keyIds.toMutableList()) }.toMutableList(),
            )
            val idx = copy.nextSeedKeyIndex
            copy.nextSeedKeyIndex = idx + 1
            copy.ring.add(RingKey(UUID.randomUUID().toString(), "Seed key ${idx + 1}", true, idx))
            store.save(copy)
            project = copy
        }

        val ring = store.load(project.id)!!.ring
        assertEquals("Seed key 1 (dialog) plus 4 presses", 5, ring.size)
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), ring.map { it.childIndex })

        val p = store.load(project.id)!!
        val tokens = ring.map { PolicyBuilder.tokenFor(p, it, privateVersion = false) }
        assertEquals("all tokens distinct", tokens.size, tokens.toSet().size)
        val xonlys = ring.map { PolicyBuilder.keyExpr(p, it, false).xonlyKey }
        assertEquals("all x-only keys distinct", xonlys.size, xonlys.map { it.contentHashCode() }.toSet().size)
        assertTrue(tokens[0].endsWith("/1/0"))
        assertTrue(tokens[4].endsWith("/1/4"))

        // and in a descriptor the keys are distinct too
        p.leaves.add(
            LeafConfig(
                id = "l", kind = LeafKind.MULTI_A, k = 2,
                keyIds = mutableListOf(ring[0].id, ring[1].id, ring[4].id),
            ),
        )
        val desc = PolicyBuilder.build(p, privateVersion = false).descriptor
        val parsed = TrDescriptors.parse(desc)
        assertTrue(desc.contains("/1/0") && desc.contains("/1/4"))
        assertEquals(desc, TrDescriptors.encode(parsed))

        dir.deleteRecursively()
    }
}
