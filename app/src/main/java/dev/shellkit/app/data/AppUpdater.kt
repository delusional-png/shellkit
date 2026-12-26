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
    private const val RELEASES_API = "https://api.github.com/repos/delusional-png/shellkit/releases?per_page=30"
    private const val RELEASES_ATOM = "https://github.com/delusional-png/shellkit/releases.atom"
    private const val EXPANDED_ASSETS_BASE = "https://github.com/delusional-png/shellkit/releases/expanded_assets/"
    private const val GITHUB_BASE = "https://github.com"
    private const val MAX_APK_SIZE_BYTES = 256L * 1024L * 1024L // 256 MiB safety cap
    private val ALLOWED_DOWNLOAD_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "codeload.github.com",
    )

    internal fun isAllowedGitHubUrl(urlStr: String): Boolean {
        val parsed = runCatching { URL(urlStr) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase()
        return host in ALLOWED_DOWNLOAD_HOSTS
    }

    internal fun sanitizeApkAssetName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        require(base.endsWith(".apk", ignoreCase = true) && !base.contains("..") && !base.startsWith(".")) {
            "Unsafe APK filename: $raw"
        }
        return base
    }

    fun checkForUpdate(currentVersionName: String = BuildConfig.VERSION_NAME): Result<AppUpdateInfo?> {
        val apiResult = runCatching { checkViaGitHubApi(currentVersionName) }
        if (apiResult.isSuccess) return apiResult
        // GitHub's unauthenticated REST API (60 req/hr per IP) often returns HTTP 403/429 on mobile
        // carrier / CGNAT networks. Fall back to the public Atom feed + expanded_assets page, which
        // are served from github.com without REST API rate limits.
        val atomResult = runCatching { checkViaReleasesAtom(currentVersionName) }
        return if (atomResult.isSuccess) atomResult else apiResult
    }

    private fun matchesFlavorApk(name: String, isPnkOnly: Boolean): Boolean {
        if (!name.endsWith(".apk", ignoreCase = true)) return false
        return if (isPnkOnly) {
            name.startsWith("ShellKit-PNK-Only-", ignoreCase = true)
        } else {
            name.startsWith("ShellKit-Full-", ignoreCase = true) ||
                (name.startsWith("ShellKit-v", ignoreCase = true) && !name.contains("PNK", ignoreCase = true))
        }
    }

    private fun checkViaGitHubApi(currentVersionName: String): AppUpdateInfo? {
        val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            useCaches = false
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "ShellKit-Android/$currentVersionName")
        }
        val body = try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub API returned HTTP $code")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }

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
                if (matchesFlavorApk(name, isPnkOnly)) {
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
        return best
    }

    private fun checkViaReleasesAtom(currentVersionName: String): AppUpdateInfo? {
        val conn = (URL(RELEASES_ATOM).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            useCaches = false
            requestMethod = "GET"
            setRequestProperty("Accept", "application/atom+xml, application/xml, text/xml")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "ShellKit-Android/$currentVersionName")
        }
        val xml = try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub releases feed returned HTTP $code")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }

        val isPnkOnly = BuildConfig.PNK_ONLY
        val entryRegex = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
        val linkRegex = Regex("""<link[^>]+href="([^"]+/releases/tag/([^"]+))"""")
        val titleRegex = Regex("<title[^>]*>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
        val contentRegex = Regex("<content[^>]*>(.*?)</content>", RegexOption.DOT_MATCHES_ALL)

        var best: AppUpdateInfo? = null
        for (entryMatch in entryRegex.findAll(xml)) {
            val block = entryMatch.groupValues[1]
            val linkMatch = linkRegex.find(block) ?: continue
            val htmlUrl = decodeHtmlEntities(linkMatch.groupValues[1]).trim()
            val tag = Uri.decode(linkMatch.groupValues[2]).trim()
            if (tag.isEmpty() || !isNewerVersion(tag, currentVersionName)) continue
            if (best != null && !isNewerVersion(tag, best.tagName)) continue

            val asset = fetchExpandedAssetApk(tag, currentVersionName, isPnkOnly) ?: continue
            val title = titleRegex.find(block)?.groupValues?.get(1)?.let { decodeHtmlEntities(it).trim() }
                .orEmpty().ifBlank { "ShellKit $tag" }
            val rawNotes = contentRegex.find(block)?.groupValues?.get(1).orEmpty()
            val notes = decodeHtmlEntities(rawNotes)
                .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "• ")
                .replace(Regex("</?(p|div|li|br|h[1-6]|ul|ol)[^>]*>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), "")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()

            best = AppUpdateInfo(
                tagName = tag,
                displayVersion = normalizeVersionLabel(tag),
                title = title,
                releaseNotes = notes,
                downloadUrl = asset.first,
                assetName = asset.second,
                assetSizeBytes = 0L,
                htmlUrl = htmlUrl.ifBlank { "https://github.com/delusional-png/shellkit/releases/tag/$tag" },
            )
        }
        return best
    }

    private fun fetchExpandedAssetApk(
        tag: String,
        currentVersionName: String,
        isPnkOnly: Boolean,
    ): Pair<String, String>? {
        val url = "$EXPANDED_ASSETS_BASE${Uri.encode(tag)}"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            useCaches = false
            requestMethod = "GET"
            setRequestProperty("Accept", "text/html")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "ShellKit-Android/$currentVersionName")
        }
        val html = try {
            val code = conn.responseCode
            if (code !in 200..299) {
                return null
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }

        val hrefRegex = Regex("""href="(/delusional-png/shellkit/releases/download/[^"]+\.apk)"""")
        for (m in hrefRegex.findAll(html)) {
            val path = decodeHtmlEntities(m.groupValues[1])
            val name = Uri.decode(path.substringAfterLast('/'))
            if (matchesFlavorApk(name, isPnkOnly)) {
                return Pair("$GITHUB_BASE$path", name)
            }
        }
        return null
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    fun downloadUpdateApk(
        context: Context,
        update: AppUpdateInfo,
        onProgress: (Long, Long) -> Unit,
    ): Result<File> {
        return runCatching {
            val safeAssetName = sanitizeApkAssetName(update.assetName)
            val dir = File(context.cacheDir, "app_updates").apply { mkdirs() }
            dir.listFiles()?.forEach { old ->
                if (old.name != safeAssetName) old.delete()
            }
            val tmpFile = File(dir, "$safeAssetName.part")
            val finalFile = File(dir, safeAssetName)
            if (tmpFile.exists()) tmpFile.delete()

            var currentUrl = update.downloadUrl
            var conn: HttpURLConnection? = null
            var redirects = 0
            while (redirects < 5) {
                require(isAllowedGitHubUrl(currentUrl)) {
                    "Blocked untrusted APK download URL."
                }
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    useCaches = false
                    instanceFollowRedirects = false
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("User-Agent", "ShellKit-Android/${BuildConfig.VERSION_NAME}")
                }
                val code = c.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val location = c.getHeaderField("Location")
                    c.disconnect()
                    if (location.isNullOrBlank()) {
                        throw IllegalStateException("Download redirect missing Location header")
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirects++
                    continue
                }
                conn = c
                break
            }
            val activeConn = conn ?: throw IllegalStateException("Too many redirects while downloading APK")
            var downloaded = 0L
            val expectedSize: Long
            try {
                val code = activeConn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Download failed (HTTP $code)")
                }
                val contentLen = activeConn.contentLengthLong.takeIf { it > 0L } ?: 0L
                expectedSize = update.assetSizeBytes.takeIf { it > 0L } ?: contentLen
                if (expectedSize > MAX_APK_SIZE_BYTES) {
                    throw IllegalStateException("APK exceeds maximum allowed size.")
                }
                activeConn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            downloaded += n
                            if (downloaded > MAX_APK_SIZE_BYTES) {
                                throw IllegalStateException("Downloaded APK exceeded maximum allowed size.")
                            }
                            out.write(buf, 0, n)
                            onProgress(downloaded, expectedSize)
                        }
                    }
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                throw t
            } finally {
                activeConn.disconnect()
            }
            if (downloaded < 1024L || (expectedSize > 0L && downloaded < expectedSize)) {
                tmpFile.delete()
                throw IllegalStateException("Downloaded APK is incomplete ($downloaded bytes). Please retry.")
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
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .replace(Regex("-pnk$", RegexOption.IGNORE_CASE), "")
    }

    private fun parseVersionParts(raw: String): Pair<List<Int>, String?> {
        val clean = normalizeVersionLabel(raw)
        val dashIdx = clean.indexOf('-')
        val core = if (dashIdx >= 0) clean.substring(0, dashIdx) else clean
        val pre = if (dashIdx >= 0) clean.substring(dashIdx + 1).lowercase().ifBlank { null } else null
        val nums = core.split('.').map { it.toIntOrNull() ?: 0 }
        return Pair(nums, pre)
    }

    private fun preReleaseRank(pre: String): Pair<Int, Int> {
        val stage = when {
            pre.startsWith("rc") -> 3
            pre.startsWith("beta") -> 2
            pre.startsWith("alpha") -> 1
            else -> 0
        }
        val trailingNum = Regex("(\\d+)$").find(pre)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return Pair(stage, trailingNum)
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
        // Same major.minor.patch: stable beats pre-release; newer pre-release beats older
        if (candPre == null && currPre != null) return true
        if (candPre != null && currPre == null) return false
        if (candPre != null && currPre != null && candPre != currPre) {
            val (cStage, cNum) = preReleaseRank(candPre)
            val (uStage, uNum) = preReleaseRank(currPre)
            if (cStage != uStage) return cStage > uStage
            if (cNum != uNum) return cNum > uNum
            return candPre > currPre
        }
        return false
    }
}
