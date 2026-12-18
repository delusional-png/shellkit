package dev.shellkit.app.data

import java.io.File

data class KeyVaultStatus(
    val installed: Boolean,
    val validKeyCount: Int,
    val hasHeaderKey: Boolean,
    val hasMasterKey00: Boolean,
    val errorMessage: String? = null,
) {
    val isReady: Boolean get() = installed && hasHeaderKey && hasMasterKey00
}

class KeyVault(private val vaultDir: File) {
    private val keyFile: File get() = File(vaultDir, "prod.keys")

    fun status(): KeyVaultStatus {
        if (!keyFile.exists()) {
            return KeyVaultStatus(false, 0, hasHeaderKey = false, hasMasterKey00 = false)
        }
        return parseAndValidate(keyFile.readText())
    }

    fun importKeys(rawText: String): KeyVaultStatus {
        val parsed = parseAndValidate(rawText)
        if (!parsed.isReady) {
            return parsed.copy(
                installed = false,
                errorMessage = parsed.errorMessage
                    ?: "File is missing required Switch keys (header_key and master_key_00)."
            )
        }
        vaultDir.mkdirs()
        keyFile.writeText(rawText)
        return parsed.copy(installed = true, errorMessage = null)
    }

    fun clearKeys(): Boolean {
        return !keyFile.exists() || keyFile.delete()
    }

    companion object {
        private val KEY_LINE = Regex("""^\s*([a-z0-9_]+)\s*=\s*([0-9a-fA-F]{16,64})\s*$""")

        fun parseAndValidate(rawText: String): KeyVaultStatus {
            var count = 0
            var hasHeader = false
            var hasMaster00 = false
            rawText.lineSequence().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) return@forEach
                val match = KEY_LINE.matchEntire(trimmed) ?: return@forEach
                val name = match.groupValues[1]
                count += 1
                if (name == "header_key") hasHeader = true
                if (name == "master_key_00") hasMaster00 = true
            }
            val err = if (count == 0) "No valid key entries found." else null
            return KeyVaultStatus(
                installed = count > 0,
                validKeyCount = count,
                hasHeaderKey = hasHeader,
                hasMasterKey00 = hasMaster00,
                errorMessage = err,
            )
        }
    }
}
