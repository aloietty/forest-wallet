package com.bitcoinwallet.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** App lock persistence + encrypted project backups. */
class StudioSecurityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun project(id: String, name: String, seed: Boolean = true) = StudioProject(
        id = id,
        name = name,
        networkName = "TESTNET4",
        mnemonic = if (seed) "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about" else null,
        numsKeyHex = "02" + "ab".repeat(32),
        createdAt = 1_700_000_000_000 + id.hashCode(),
        internalKind = if (seed) InternalKind.SEED_CHAIN else InternalKind.NUMS,
    )

    // ------------------------------------------------------------ app lock

    @Test
    fun `lock set verify change and remove`() {
        val dir = tmp.newFolder()
        assertFalse(StudioSecurity.initialLockState(dir).enabled)

        assertNull(StudioSecurity.setLock(dir, "pin", "1234"))
        assertTrue(StudioSecurity.initialLockState(dir).enabled) // starts locked
        assertTrue(StudioSecurity.verify(dir, "1234"))
        assertFalse(StudioSecurity.verify(dir, "4321"))

        // change: set replaces
        assertNull(StudioSecurity.setLock(dir, "password", "long secret"))
        assertTrue(StudioSecurity.verify(dir, "long secret"))
        assertFalse(StudioSecurity.verify(dir, "1234"))

        // remove requires the current secret
        assertFalse(StudioSecurity.removeLock(dir, "wrong"))
        assertTrue(StudioSecurity.removeLock(dir, "long secret"))
        assertFalse(StudioSecurity.initialLockState(dir).enabled)
    }

    @Test
    fun `lock validation`() {
        val dir = tmp.newFolder()
        assertNotNull(StudioSecurity.setLock(dir, "pin", "12ab")) // non-digit pin
        assertNotNull(StudioSecurity.setLock(dir, "pin", "123")) // too short
        assertNotNull(StudioSecurity.setLock(dir, "password", "abc")) // too short
    }

    @Test
    fun `lock state survives a fresh read and background setting persists`() {
        val dir = tmp.newFolder()
        StudioSecurity.setLock(dir, "password", "hunter2")
        StudioSecurity.setLockOnBackground(dir, false)
        val state = StudioSecurity.initialLockState(dir)
        assertTrue(state.enabled)
        assertTrue(state.locked)
        assertFalse(state.lockOnBackground)
    }

    // ------------------------------------------------------------ backup

    @Test
    fun `backup round-trip preserves every project including secrets`() {
        val projects = listOf(
            project("a", "Vault", seed = true),
            project("b", "Watch only", seed = false).apply {
                ring.add(RingKey("k1", "Imported", false, tokenBase = "02" + "cd".repeat(32)))
            },
        )
        val text = StudioBackup.encode(projects, "backup-pass")
        assertTrue(StudioBackup.looksLike(text))

        val restored = StudioBackup.decode(text, "backup-pass")
        assertEquals(2, restored.size)
        assertEquals("Vault", restored.first { it.id == "a" }.name)
        assertEquals(projects[0].mnemonic, restored.first { it.id == "a" }.mnemonic)
        assertEquals(1, restored.first { it.id == "b" }.ring.size)
        assertEquals("Imported", restored.first { it.id == "b" }.ring[0].label)
    }

    @Test
    fun `wrong backup password is rejected`() {
        val text = StudioBackup.encode(listOf(project("a", "x")), "right")
        try {
            StudioBackup.decode(text, "wrong")
            fail("wrong password accepted")
        } catch (e: IllegalArgumentException) { }
    }

    @Test
    fun `foreign and garbage backups are rejected`() {
        assertFalse(StudioBackup.looksLike("hello world"))
        assertFalse(StudioBackup.looksLike("{\"v\":1,\"app\":\"BitcoinWallet\",\"salt\":\"x\",\"data\":\"y\"}"))
        try {
            StudioBackup.decode("{\"v\":1,\"app\":\"BitcoinWallet\",\"salt\":\"x\",\"data\":\"y\"}", "pw")
            fail("foreign backup accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("another app"))
        }
        try {
            StudioBackup.encode(listOf(project("a", "x")), "abc")
            fail("short backup password accepted")
        } catch (e: IllegalArgumentException) { }
    }
}
