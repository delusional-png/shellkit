package dev.shellkit.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.shellkit.app.BuildConfig
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val tagName: String,
    val displayVersion: String,
    val title: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val htmlUrl: String,
)

object AppUpdater {
    private const val RELEASES_API = "https://api.github.com/repos/delusional-png/shellkit/releases?per_page=15"

    fun checkForUpdate(currentVersionName: String = BuildConfig.VERSION_NAME): Result<AppUpdateInfo?> {
        return runCatching {
            val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ShellKit-Android/$currentVersionName")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("GitHub API returned HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val arr = JSONArray(body)
            val isPnkOnly = BuildConfig.PNK_ONLY
            var best: AppUpdateInfo? = null
            for (i in 0 until arr.length()) {
                val rel = arr.optJSONObject(i) ?: continue
                if (rel.optBoolean("draft", false)) continue
                val tag = rel.optString("tag_name", "").trim()
                if (tag.isEmpty()) continue
                val assets = rel.optJSONArray("assets") ?: continue
                var matchedUrl: String? = null
                var matchedName: String? = null
                var matchedSize = 0L
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    val name = asset.optString("name", "")
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    val ok = if (isPnkOnly) {
                        name.startsWith("ShellKit-PNK-Only-", ignoreCase = true)
                    } else {
                        name.startsWith("ShellKit-Full-", ignoreCase = true) ||
                            (name.startsWith("ShellKit-v", ignoreCase = true) && !name.contains("PNK", ignoreCase = true))
                    }
                    if (ok) {
                        matchedUrl = asset.optString("browser_download_url", "")
                        matchedName = name
                        matchedSize = asset.optLong("size", 0L)
                        break
                    }
                }
                if (matchedUrl.isNullOrBlank() || matchedName.isNullOrBlank()) continue
                if (isNewerVersion(tag, currentVersionName)) {
                    val candidate = AppUpdateInfo(
                        tagName = tag,
                        displayVersion = normalizeVersionLabel(tag),
                        title = rel.optString("name", "").ifBlank { "ShellKit $tag" },
                        releaseNotes = rel.optString("body", "").trim(),
                        downloadUrl = matchedUrl,
                        assetName = matchedName,
                        assetSizeBytes = matchedSize,
                        htmlUrl = rel.optString("html_url", "https://github.com/delusional-png/shellkit/releases"),
                    )
                    if (best == null || isNewerVersion(candidate.tagName, best.tagName)) {
                        best = candidate
                    }
                }
            }
            best
        }
    }

    fun downloadUpdateApk(
        context: Context,
        update: AppUpdateInfo,
        onProgress: (Long, Long) -> Unit,
    ): Result<File> {
        return runCatching {
            val dir = File(context.cacheDir, "app_updates").apply { mkdirs() }
            dir.listFiles()?.forEach { old ->
                if (old.name != update.assetName) old.delete()
            }
            val tmpFile = File(dir, "${update.assetName}.part")
            val finalFile = File(dir, update.assetName)
            if (tmpFile.exists()) tmpFile.delete()

            val conn = (URL(update.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ShellKit-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("Download failed (HTTP $code)")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: update.assetSizeBytes
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        onProgress(downloaded, total)
                    }
                }
            }
            conn.disconnect()
            if (downloaded < 1024L) {
                tmpFile.delete()
                throw IllegalStateException("Downloaded APK is too small or incomplete.")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            finalFile
        }
    }

    /**
     * Launches Android's package installer for the downloaded APK.
     * Returns true if the installer opened, or false if the user was sent to Settings to enable
     * "Install unknown apps" first.
     */
    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return false
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }

    private fun normalizeVersionLabel(raw: String): String {
        return raw.trim().removePrefix("v").removePrefix("V").removeSuffix("-pnk")
    }

    private fun parseVersionParts(raw: String): Pair<List<Int>, Boolean> {
        val clean = normalizeVersionLabel(raw)
        val isPre = clean.contains('-')
        val core = clean.substringBefore('-')
        val nums = core.split('.').map { it.toIntOrNull() ?: 0 }
        return Pair(nums, isPre)
    }

    internal fun isNewerVersion(candidate: String, current: String): Boolean {
        val (candNums, candPre) = parseVersionParts(candidate)
        val (currNums, currPre) = parseVersionParts(current)
        val maxLen = maxOf(candNums.size, currNums.size)
        for (i in 0 until maxLen) {
            val a = candNums.getOrElse(i) { 0 }
            val b = currNums.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        // Same major.minor.patch: stable beats pre-release
        return !candPre && currPre
    }
}
