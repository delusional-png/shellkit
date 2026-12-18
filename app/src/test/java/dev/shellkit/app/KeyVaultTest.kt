package dev.shellkit.app

import dev.shellkit.app.data.KeyVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeyVaultTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun acceptsValidKeysAndStoresPrivately() {
        val vault = KeyVault(tempFolder.newFolder("vault"))
        val sample = """
            # sample
            header_key = 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
            master_key_00 = fedcba9876543210fedcba9876543210
        """.trimIndent()

        val result = vault.importKeys(sample)
        assertTrue(result.isReady)
        assertEquals(2, result.validKeyCount)
        assertTrue(vault.status().isReady)
    }

    @Test
    fun rejectsInvalidOrIncompleteKeyFile() {
        val vault = KeyVault(tempFolder.newFolder("vault_bad"))
        val result = vault.importKeys("not_a_key_file")
        assertFalse(result.isReady)
        assertFalse(vault.status().installed)
    }
}
