package dev.shellkit.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import dev.shellkit.app.data.CacheTracker
import dev.shellkit.app.data.KeyVault
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.ui.SelectedDump
import dev.shellkit.app.ui.ShellKitApp
import dev.shellkit.app.ui.theme.ShellKitTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var keyVault: KeyVault
    private lateinit var cacheTracker: CacheTracker

    private var keyStatus by mutableStateOf(KeyVault(File("")).status())
    private var storageSnapshot by mutableStateOf(
        CacheTracker(File(""), File("")).scan()
    )
    private var baseDump by mutableStateOf<SelectedDump?>(null)
    private var updateDump by mutableStateOf<SelectedDump?>(null)
    private var soundMuted by mutableStateOf(false)
    private var autoCleanCache by mutableStateOf(true)
    private var statusBanner by mutableStateOf<String?>(null)

    private val prefs by lazy { getSharedPreferences("shellkit_prefs", Context.MODE_PRIVATE) }

    private val pickKeysLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            val result = keyVault.importKeys(text)
            keyStatus = keyVault.status()
            statusBanner = if (result.isReady) {
                "Imported prod.keys (${result.validKeyCount} keys verified)."
            } else {
                result.errorMessage ?: "Could not validate prod.keys."
            }
        }
    }

    private val pickBaseLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            baseDump = resolveDump(uri)
            statusBanner = null
        }
    }

    private val pickUpdateLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            updateDump = resolveDump(uri)
            statusBanner = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        keyVault = KeyVault(File(filesDir, "vault"))
        cacheTracker = CacheTracker(
            cacheRoot = File(cacheDir, "shellkit_work"),
            filesRoot = File(filesDir, "shellkit_store"),
            freeSpaceProvider = {
                val stat = StatFs(filesDir.absolutePath)
                stat.availableBytes to stat.totalBytes
            }
        )

        soundMuted = prefs.getBoolean("sound_muted", false)
        autoCleanCache = prefs.getBoolean("auto_clean_cache", true)
        keyStatus = keyVault.status()
        storageSnapshot = cacheTracker.scan()

        setContent {
            ShellKitTheme {
                ShellKitApp(
                    keyStatus = keyStatus,
                    storage = storageSnapshot,
                    baseDump = baseDump,
                    updateDump = updateDump,
                    soundMuted = soundMuted,
                    autoCleanCache = autoCleanCache,
                    statusBanner = statusBanner,
                    onToggleMute = {
                        soundMuted = !soundMuted
                        prefs.edit().putBoolean("sound_muted", soundMuted).apply()
                    },
                    onToggleAutoClean = { enabled ->
                        autoCleanCache = enabled
                        prefs.edit().putBoolean("auto_clean_cache", enabled).apply()
                    },
                    onPickKeys = { pickKeysLauncher.launch(arrayOf("*/*")) },
                    onPickBaseDump = { pickBaseLauncher.launch(arrayOf("*/*")) },
                    onPickUpdateDump = { pickUpdateLauncher.launch(arrayOf("*/*")) },
                    onClearUpdateDump = { updateDump = null },
                    onRefreshStorage = { storageSnapshot = cacheTracker.scan() },
                    onClearCategory = { category ->
                        val freed = cacheTracker.clearCategory(category)
                        storageSnapshot = cacheTracker.scan()
                        statusBanner = "Cleared ${category.label} (${formatBytes(freed)} freed)."
                    },
                    onClearAllCache = {
                        val freed = cacheTracker.clearAllCache()
                        storageSnapshot = cacheTracker.scan()
                        statusBanner = "Cleared temporary cache (${formatBytes(freed)} freed)."
                    },
                    onActionPlaceholder = { msg -> statusBanner = msg },
                )
            }
        }
    }

    private fun resolveDump(uri: Uri): SelectedDump {
        val doc = DocumentFile.fromSingleUri(this, uri)
        return SelectedDump(
            uri = uri,
            displayName = doc?.name ?: (uri.lastPathSegment ?: "Selected dump"),
            sizeBytes = doc?.length() ?: 0L,
        )
    }
}
