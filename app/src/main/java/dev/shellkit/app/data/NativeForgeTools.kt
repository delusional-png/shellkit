package dev.shellkit.app.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import dev.shellkit.app.engine.PnkPacker
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

data class UpstreamGameMatch(
    val titleId: String,
    val label: String,
    val released: Boolean,
)

data class UpstreamPrMatch(
    val number: Int,
    val title: String,
    val url: String,
)

data class UpstreamSearchResult(
    val games: List<UpstreamGameMatch>,
    val prs: List<UpstreamPrMatch>,
    val error: String? = null,
)

object UpstreamProfileClient {
    const val UPSTREAM_REPO = "igawa6/peanuts-native"
    const val UPSTREAM_BRANCH = "dev"
    private val TID_RE = Regex("\\b(0100[0-9A-Fa-f]{12})\\b")

    @Volatile private var cachedCatalog: String? = null
    @Volatile private var cachedRelUpper: String? = null
    @Volatile private var cacheTimestampMs: Long = 0L

    private fun httpGetText(
        urlStr: String,
        accept: String = "*/*",
        timeoutMs: Int = 12_000,
    ): Pair<String?, String?> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "ShellKit-Android/2.0")
                setRequestProperty("Accept", accept)
            }
            try {
                val code = conn.responseCode
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    body to null
                } else {
                    null to "HTTP $code"
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            null to (e.javaClass.simpleName + ": " + (e.message ?: "network error"))
        }
    }

    /**
     * Fetches a repo file using raw.githubusercontent.com first, then falls back to
     * api.github.com (raw media type) so ISP blocks on raw.githubusercontent.com still work.
     */
    private fun fetchRepoFile(path: String, branches: List<String> = listOf(UPSTREAM_BRANCH, "main")): Pair<String?, String?> {
        var lastErr: String? = null
        for (branch in branches) {
            val (rawText, rawErr) = httpGetText(
                "https://raw.githubusercontent.com/$UPSTREAM_REPO/$branch/$path",
                accept = "text/plain, */*",
            )
            if (!rawText.isNullOrBlank()) return rawText to null
            lastErr = rawErr
        }
        for (branch in branches) {
            val (apiText, apiErr) = httpGetText(
                "https://api.github.com/repos/$UPSTREAM_REPO/contents/$path?ref=$branch",
                accept = "application/vnd.github.raw+json",
            )
            if (!apiText.isNullOrBlank()) return apiText to null
            lastErr = apiErr
        }
        return null to lastErr
    }

    private fun fetchCatalogAndReleaseList(force: Boolean = false): Triple<String, String, String?> {
        val now = System.currentTimeMillis()
        val cCat = cachedCatalog
        val cRel = cachedRelUpper
        if (!force && !cCat.isNullOrBlank() && cRel != null && (now - cacheTimestampMs) < 5 * 60_000L) {
            return Triple(cCat, cRel, null)
        }
        val (rootReadme, err1) = fetchRepoFile("README.md")
        val (gamesReadmeNew, err2) = fetchRepoFile("games/README.md")
        val (gamesReadmeOld, err3) = if (gamesReadmeNew.isNullOrBlank()) fetchRepoFile("dm/games/README.md") else (null to null)
        val combined = buildString {
            if (!rootReadme.isNullOrBlank()) appendLine(rootReadme)
            if (!gamesReadmeNew.isNullOrBlank()) appendLine(gamesReadmeNew)
            if (!gamesReadmeOld.isNullOrBlank()) appendLine(gamesReadmeOld)
        }
        val (relNew, _) = fetchRepoFile("release-titles.txt")
        val (relRaw, _) = if (!relNew.isNullOrBlank()) (relNew to null) else fetchRepoFile("peanuts/release-titles.txt")
        val rel = relRaw.orEmpty().uppercase(Locale.US)
        if (combined.isNotBlank()) {
            cachedCatalog = combined
            cachedRelUpper = rel
            cacheTimestampMs = now
            return Triple(combined, rel, null)
        }
        return Triple("", rel, err1 ?: err2 ?: err3 ?: "network unavailable")
    }

    fun fetchExistingGameTsv(titleId: String): String? {
        val tid = titleId.trim().uppercase(Locale.US)
        if (!Regex("^[0-9A-F]{16}$").matches(tid)) return null
        return runCatching {
            val (tNew, _) = fetchRepoFile("games/$tid/game.tsv")
            val text = if (!tNew.isNullOrBlank()) tNew else fetchRepoFile("dm/games/$tid/game.tsv").first
            text?.takeIf { it.contains("title_id\t") || it.contains("build\t") }
        }.getOrNull()
    }

    fun searchGamesAndPrs(query: String, onlyUnreleased: Boolean = false): UpstreamSearchResult {
        return runCatching {
            val (catalog, relUpper, catErr) = fetchCatalogAndReleaseList()
            val ql = query.trim().lowercase(Locale.US)
            val seen = HashSet<String>()
            val matches = mutableListOf<UpstreamGameMatch>()
            if (catalog.isNotBlank()) {
                for (line in catalog.lineSequence()) {
                    if (ql.isNotEmpty() && !line.lowercase(Locale.US).contains(ql)) continue
                    val m = TID_RE.find(line) ?: continue
                    val tid = m.groupValues[1].uppercase(Locale.US)
                    if (!seen.add(tid)) continue
                    val isRel = relUpper.contains(tid)
                    if (onlyUnreleased && isRel) continue
                    val clean = line.replace(Regex("[|`*]"), " ").replace(Regex("\\s+"), " ").trim().take(85)
                    matches.add(UpstreamGameMatch(tid, clean, isRel))
                    if (matches.size >= 30) break
                }
            }

            val prs = mutableListOf<UpstreamPrMatch>()
            var prErr: String? = null
            if (ql.isNotEmpty() && !onlyUnreleased) {
                val enc = URLEncoder.encode("repo:$UPSTREAM_REPO is:pr is:open $query", "UTF-8")
                val (prJson, err) = httpGetText(
                    "https://api.github.com/search/issues?q=$enc&per_page=8",
                    accept = "application/vnd.github+json",
                )
                prErr = err
                if (!prJson.isNullOrBlank()) {
                    val items = JSONObject(prJson).optJSONArray("items")
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            val obj = items.optJSONObject(i) ?: continue
                            prs.add(
                                UpstreamPrMatch(
                                    number = obj.optInt("number", 0),
                                    title = obj.optString("title", ""),
                                    url = obj.optString("html_url", ""),
                                )
                            )
                        }
                    }
                }
            }

            if (catalog.isBlank() && prs.isEmpty()) {
                val detail = listOfNotNull(catErr, prErr).distinct().joinToString(" / ")
                return UpstreamSearchResult(
                    emptyList(),
                    emptyList(),
                    "Could not reach GitHub ($UPSTREAM_REPO): ${detail.ifBlank { "check internet connection" }}",
                )
            }
            UpstreamSearchResult(matches, prs, null)
        }.getOrElse { err ->
            UpstreamSearchResult(emptyList(), emptyList(), "Search error: ${err.message}")
        }
    }
}

data class PlaytestLogSummary(
    val fileName: String,
    val titleId: String,
    val driver: String,
    val isTurnip: Boolean,
    val minutes: Double,
    val frames: Int,
    val medianFps: Double,
    val minFps: Double,
    val maxFps: Double,
    val slowestMs: Double,
    val droppedText: String,
    val peakMib: Int,
    val peakGib: Double,
    val audioUnderruns: Int,
    val audioCallbacks: Int,
    val saveCommits: Int,
    val leakDetected: Boolean,
    val leakRange: String,
    val crashInfo: String,
    val verdict: String,
    val isHealthy: Boolean,
    val prMarkdown: String,
)

object PlaytestLogAnalyzer {
    private val TID_RE = Regex("(0100[0-9A-Fa-f]{12})")
    private val VK_VER_RE = Regex("Vulkan\\s+([\\d.]+)")
    private val PACE_RE = Regex("pace up to frame (\\d+) \\(([\\d.]+) s\\).*?([\\d.]+) fps")
    private val ONSCREEN_RE = Regex("on-screen up to frame (\\d+): (\\d+) frames, dropped (\\d+).*?footprint (\\d+) MiB")
    private val SLOWEST_RE = Regex("slowest\\s+([\\d.]+)\\s*ms")
    private val AUDIO_RE = Regex("in these (\\d+), (\\d+) underruns")
    private val UNMAP_RE = Regex("kept after vkUnmapMemory[^0-9]*(\\d+)")
    private val CRASH_RE = Regex("CRASH sig=(\\d+)\\s+addr=([^\\s]+)\\s+pc=[^\\s]+\\s+\\(([^)]+)\\)")
    private val SAVE_RE = Regex("save commit #(\\d+)")

    fun defaultDeviceSpec(): String {
        return "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
    }

    fun analyze(fileName: String, input: InputStream, deviceSpec: String = defaultDeviceSpec()): PlaytestLogSummary {
        val lines = input.bufferedReader(Charsets.UTF_8).use { it.readLines() }
        val fpsList = mutableListOf<Double>()
        val footprints = mutableListOf<Int>()
        val unmapKept = mutableListOf<Int>()

        var totFrames = 0
        var totDropped = 0
        var audCb = 0
        var audUnder = 0
        var saveCommits = 0
        var totalSec = 0.0
        var maxFrameNum = 0
        var slowestMs = 0.0
        var driverShort = "Unknown driver"
        var isTurnip = false
        var driverDetected = false
        var vkVer = ""
        var fpsTarget = ""
        var crashInfo = ""
        val tid = TID_RE.find(fileName)?.groupValues?.get(1)?.uppercase(Locale.US).orEmpty()

        for (l in lines) {
            if (l.contains("[nxlaunch] env DM_VK_DRIVER=")) {
                val raw = l.substringAfter("DM_VK_DRIVER=").trim().trimEnd('/')
                val base = raw.substringAfterLast('/')
                if (base.contains("turnip", true) || base.contains("purple", true) || base.contains("mesa", true)) {
                    isTurnip = true
                    driverShort = base.replace('_', ' ').take(42)
                } else {
                    isTurnip = false
                    driverShort = "Qualcomm $base"
                }
                driverDetected = true
            } else if (l.contains("[readiness]") && l.contains("Vulkan")) {
                VK_VER_RE.find(l)?.let { vkVer = it.groupValues[1] }
                if (!driverDetected) {
                    if (l.contains("Qualcomm")) {
                        isTurnip = false
                        driverShort = if (vkVer.isNotEmpty()) "Qualcomm stock (Vulkan $vkVer)" else "Qualcomm stock"
                        driverDetected = true
                    } else if (l.contains("Turnip") || l.contains("Mesa") || l.contains("PurpleVK")) {
                        isTurnip = true
                        driverShort = if (vkVer.isNotEmpty()) "Turnip (Vulkan $vkVer)" else "Turnip"
                        driverDetected = true
                    }
                }
            } else if (l.contains("[nxlaunch] env DM_FPS_TARGET=")) {
                fpsTarget = l.substringAfter("DM_FPS_TARGET=").trim()
            }

            PACE_RE.find(l)?.let { m ->
                val fnum = m.groupValues[1].toIntOrNull() ?: 0
                val sec = m.groupValues[2].toDoubleOrNull() ?: 0.0
                val fv = m.groupValues[3].toDoubleOrNull() ?: 0.0
                if (fnum > maxFrameNum) maxFrameNum = fnum
                totalSec += sec
                fpsList.add(fv)
            }
            ONSCREEN_RE.find(l)?.let { m ->
                val fnum = m.groupValues[1].toIntOrNull() ?: 0
                if (fnum > maxFrameNum) maxFrameNum = fnum
                totFrames += m.groupValues[2].toIntOrNull() ?: 0
                totDropped += m.groupValues[3].toIntOrNull() ?: 0
                m.groupValues[4].toIntOrNull()?.let { footprints.add(it) }
            }
            SLOWEST_RE.find(l)?.groupValues?.get(1)?.toDoubleOrNull()?.let {
                if (it > slowestMs) slowestMs = it
            }
            AUDIO_RE.find(l)?.let { m ->
                audCb += m.groupValues[1].toIntOrNull() ?: 0
                audUnder += m.groupValues[2].toIntOrNull() ?: 0
            }
            UNMAP_RE.find(l)?.groupValues?.get(1)?.toIntOrNull()?.let { unmapKept.add(it) }
            if (crashInfo.isEmpty()) {
                CRASH_RE.find(l)?.let { m ->
                    crashInfo = "SIGSEGV (sig=${m.groupValues[1]}, addr=${m.groupValues[2]}) in ${m.groupValues[3]}"
                }
            }
            SAVE_RE.find(l)?.groupValues?.get(1)?.toIntOrNull()?.let {
                if (it > saveCommits) saveCommits = it
            }
        }

        val sortedFps = fpsList.sorted()
        val medFps = if (sortedFps.isEmpty()) 0.0 else {
            val mid = sortedFps.size / 2
            val rawMed = if (sortedFps.size % 2 == 0) (sortedFps[mid - 1] + sortedFps[mid]) / 2.0 else sortedFps[mid]
            (rawMed * 10.0).roundToInt() / 10.0
        }
        val minFps = if (sortedFps.isEmpty()) 0.0 else (sortedFps.first() * 10.0).roundToInt() / 10.0
        val maxFps = if (sortedFps.isEmpty()) 0.0 else (sortedFps.last() * 10.0).roundToInt() / 10.0
        val framesFinal = maxOf(totFrames, maxFrameNum)
        val mins = if (totalSec > 0.0) ((totalSec / 60.0) * 10.0).roundToInt() / 10.0
        else ((framesFinal / 1800.0) * 10.0).roundToInt() / 10.0
        val peakMib = footprints.maxOrNull() ?: 0
        val peakGib = ((peakMib / 1024.0) * 100.0).roundToInt() / 100.0
        val dropPct = if (totFrames > 0) ((totDropped.toDouble() / totFrames) * 10000.0).roundToInt() / 100.0 else 0.0
        val tail = lines.takeLast(20).joinToString("\n").lowercase(Locale.US)
        val cleanExit = tail.contains("stopped by the user")
        val leakDetected = unmapKept.size >= 2 && (unmapKept.last() - unmapKept.first() >= 100 || unmapKept.last() >= 400)
        val oomDetected = tail.contains("out of memory") || (leakDetected && peakMib >= 5500 && !cleanExit)
        val leakRange = when {
            unmapKept.size >= 2 -> "${unmapKept.first()} -> ${unmapKept.last()}"
            unmapKept.size == 1 -> unmapKept.first().toString()
            else -> ""
        }
        val verdict = when {
            crashInfo.isNotEmpty() -> "SIGSEGV"
            oomDetected -> "OOM / Leak"
            leakDetected -> "Mem Leak"
            cleanExit -> "Clean"
            else -> "Check end"
        }

        val extras = mutableListOf<String>()
        if (crashInfo.isNotEmpty()) extras.add(crashInfo)
        if (leakDetected) extras.add("CPU map leak (`kept after vkUnmapMemory` $leakRange)")
        if (oomDetected) extras.add("ended in Android OOM kill")
        if (saveCommits > 0) extras.add("$saveCommits saves")

        val extraTxt = if (extras.isNotEmpty()) ", ${extras.joinToString("; ")}" else ""
        val fpsSuffix = if (fpsTarget.isNotEmpty()) ", `DM_FPS_TARGET=$fpsTarget`" else ""
        val md = buildString {
            appendLine("## Checked")
            appendLine()
            appendLine("- **Device:** $deviceSpec$fpsSuffix")
            appendLine(
                "- **`$fileName` ($driverShort):** `~$mins min` (`$framesFinal` frames), " +
                    "median `$medFps fps` (range `$minFps-$maxFps`), slowest `${(slowestMs * 10).roundToInt() / 10.0} ms`, " +
                    "peak `$peakMib MiB` (`$peakGib GiB`), `$audUnder` audio underruns$extraTxt — **$verdict**"
            )
        }

        return PlaytestLogSummary(
            fileName = fileName,
            titleId = tid,
            driver = driverShort,
            isTurnip = isTurnip,
            minutes = mins,
            frames = framesFinal,
            medianFps = medFps,
            minFps = minFps,
            maxFps = maxFps,
            slowestMs = (slowestMs * 10.0).roundToInt() / 10.0,
            droppedText = "$totDropped ($dropPct%)",
            peakMib = peakMib,
            peakGib = peakGib,
            audioUnderruns = audUnder,
            audioCallbacks = audCb,
            saveCommits = saveCommits,
            leakDetected = leakDetected,
            leakRange = leakRange,
            crashInfo = crashInfo,
            verdict = verdict,
            isHealthy = verdict == "Clean",
            prMarkdown = md,
        )
    }
}

data class PrewarmKeysInfo(
    val fileName: String,
    val sizeBytes: Long,
    val valid: Boolean,
    val magic: String,
    val gkeySize: Int,
    val keyCount: Int,
    val zippedFile: File? = null,
)

object PrewarmKeysTool {
    fun inspectAndZip(fileName: String, input: InputStream, outputDir: File): PrewarmKeysInfo {
        val raw = input.use { it.readBytes() }
        val size = raw.size.toLong()
        if (raw.size < 16) {
            return PrewarmKeysInfo(fileName, size, false, "", 0, 0, null)
        }
        val magicBytes = raw.copyOfRange(0, 7)
        val magic = String(magicBytes, Charsets.US_ASCII)
        val valid = magic == "NXVKPW2"
        val bb = ByteBuffer.wrap(raw, 8, 8).order(ByteOrder.LITTLE_ENDIAN)
        val gkeySize = if (valid) bb.int else 0
        val keyCount = if (valid) bb.int else 0

        val outZip = if (valid) {
            outputDir.mkdirs()
            val cleanBase = fileName.substringAfterLast('/').ifBlank { "vk_pipelines.keys" }
            val zipFile = File(outputDir, "$cleanBase.zip")
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                val entry = ZipEntry(cleanBase)
                entry.method = ZipEntry.DEFLATED
                zos.putNextEntry(entry)
                zos.write(raw)
                zos.closeEntry()
            }
            zipFile
        } else null

        return PrewarmKeysInfo(
            fileName = fileName,
            sizeBytes = size,
            valid = valid,
            magic = magic,
            gkeySize = gkeySize,
            keyCount = keyCount,
            zippedFile = outZip,
        )
    }
}

data class ProfileInspectReport(
    val fileName: String,
    val sizeBytes: Long,
    val valid: Boolean,
    val titleId: String,
    val gameName: String,
    val shaderCount: Int,
    val pairCount: Int,
    val computeCount: Int,
    val shaderFilesCount: Int,
    val entryNames: List<String>,
    val gameTsvPreview: String,
    val summary: String,
)

object ProfileInspector {
    fun inspect(fileName: String, input: InputStream): ProfileInspectReport {
        val bytes = input.use { it.readBytes() }
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    zis.copyTo(out)
                    entries[entry.name] = out.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (entries.isEmpty()) {
            return ProfileInspectReport(fileName, bytes.size.toLong(), false, "", "", 0, 0, 0, 0, emptyList(), "", "Empty or invalid zip archive.")
        }
        for (name in entries.keys) {
            val violation = PnkPacker.checkZeroGameData(name)
            if (violation != null) {
                return ProfileInspectReport(fileName, bytes.size.toLong(), false, "", "", 0, 0, 0, 0, entries.keys.toList(), "", violation)
            }
        }
        val gameKey = entries.keys.firstOrNull { it.endsWith("/game.tsv") || it == "game.tsv" }
        val mapKey = entries.keys.firstOrNull { it.endsWith("/shader_map.tsv") || it == "shader_map.tsv" }
        val pairsKey = entries.keys.firstOrNull { it.endsWith("/shader_pairs.tsv") || it == "shader_pairs.tsv" }
        val factsKey = entries.keys.firstOrNull { it.endsWith("/shader_facts.tsv") || it == "shader_facts.tsv" }
        val filesKey = entries.keys.firstOrNull { it.endsWith("/shader_files.tsv") || it == "shader_files.tsv" }

        val gameTsv = gameKey?.let { String(entries[it]!!, Charsets.UTF_8) }.orEmpty()
        val mapTsv = mapKey?.let { String(entries[it]!!, Charsets.UTF_8) }.orEmpty()
        val pairsTsv = pairsKey?.let { String(entries[it]!!, Charsets.UTF_8) }.orEmpty()
        val factsTsv = factsKey?.let { String(entries[it]!!, Charsets.UTF_8) }.orEmpty()
        val filesTsv = filesKey?.let { String(entries[it]!!, Charsets.UTF_8) }.orEmpty()

        val titleId = gameTsv.lineSequence().firstOrNull { it.startsWith("title_id\t") }?.substringAfter('\t')?.trim().orEmpty()
        val gameName = gameTsv.lineSequence().firstOrNull { it.startsWith("name\t") }?.substringAfter('\t')?.trim().orEmpty()
        val shaderCount = PnkPacker.countShaderDataRows(mapTsv)
        val pairCount = pairsTsv.lineSequence().count { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("vs\t") }
        val computeCount = factsTsv.lineSequence().count { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("key\t") }
        val filesCount = filesTsv.lineSequence().count { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("path\t") }
        val valid = gameKey != null && shaderCount > 0

        val summary = if (valid) {
            "Valid Peanuts Native profile: $shaderCount shaders, $pairCount pairs, $computeCount facts" +
                if (filesCount > 0) ", $filesCount targeted RomFS file(s)." else "."
        } else {
            "Incomplete profile archive (missing game.tsv or 0 shaders)."
        }

        return ProfileInspectReport(
            fileName = fileName,
            sizeBytes = bytes.size.toLong(),
            valid = valid,
            titleId = titleId.ifBlank { "Unknown" },
            gameName = gameName.ifBlank { fileName },
            shaderCount = shaderCount,
            pairCount = pairCount,
            computeCount = computeCount,
            shaderFilesCount = filesCount,
            entryNames = entries.keys.sorted(),
            gameTsvPreview = gameTsv.lines().take(24).joinToString("\n"),
            summary = summary,
        )
    }
}

data class FormatPreflightResult(
    val likelySupported: Boolean,
    val label: String,
    val matchedReader: String,
)

object ShaderFormatPreflight {
    private val KNOWN_RULES: List<Triple<String, String, (String) -> Boolean>> = listOf(
        Triple("Unreal Engine (.pak / IoStore)", "uepak / iostore", { p -> p.endsWith(".pak") || p.endsWith(".utoc") || p.endsWith(".ucas") }),
        Triple("Unity (assets / bundles)", "unity", { p -> p.endsWith(".assets") || p.endsWith(".bundle") || p.endsWith(".ress") || p.contains("globalgamemanagers") || p.contains("sharedassets") || p.contains("unity default resources") }),
        Triple("Nintendo NVN / BNSH / SARC", "bnsh / sarc", { p -> p.endsWith(".bnsh") || p.endsWith(".bfsha") || p.endsWith(".sarc") || p.endsWith(".szs") || p.endsWith(".bfres") || p.endsWith(".zs") }),
        Triple("Crystal Dynamics (.tiger)", "ssr_tiger", { p -> p.endsWith(".tiger") }),
        Triple("Bandai Namco (.drp)", "ssr_drp", { p -> p.endsWith(".drp") }),
        Triple("CRI Middleware (.cpk)", "ssr_cpk", { p -> p.endsWith(".cpk") }),
        Triple("Telltale (.ttarch2)", "ttarch2", { p -> p.endsWith(".ttarch2") }),
        Triple("Yacht Club (.yc)", "ycd", { p -> p.endsWith(".yc") }),
        Triple("Capcom (.arc)", "ssr_arc", { p -> p.endsWith(".arc") }),
        Triple("Frozenbyte (.fbq)", "ssr_fbq", { p -> p.endsWith(".fbq") }),
        Triple("Godot (.pck)", "ssr_godot", { p -> p.endsWith(".pck") }),
        Triple("GameMaker Studio (game.win / data.win)", "gles-no-nvn", { p ->
            val base = p.replace('\\', '/').substringAfterLast('/')
            base == "game.win" || base == "data.win" || base == "game.unx"
        }),
        Triple("FNA / MonoGame (.xnb)", "ssr_xnb", { p -> p.endsWith(".xnb") }),
        Triple("Raw NVN / GLSLC / SPIR-V", "nvn / spv", { p -> p.endsWith(".spv") || p.endsWith(".nvn") || p.endsWith(".fxbnvn") || p.endsWith(".shbin") || p.endsWith(".glsl") }),
    )

    fun check(romfsEntries: List<String>, engineFamily: String): FormatPreflightResult {
        val lower = romfsEntries.map { it.lowercase(Locale.US) }
        for ((label, reader, pred) in KNOWN_RULES) {
            if (lower.any(pred)) {
                return FormatPreflightResult(true, "Supported: $label", reader)
            }
        }
        val ef = engineFamily.trim().lowercase(Locale.US)
        if (ef.isNotEmpty() && ef != "auto" && ef != "unknown") {
            return FormatPreflightResult(true, "Supported: $engineFamily", ef)
        }
        val topExt = lower.mapNotNull { p ->
            val name = p.substringAfterLast('/')
            if ('.' in name) "." + name.substringAfterLast('.') else null
        }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "(no extensions)"
        return FormatPreflightResult(
            likelySupported = false,
            label = "Unrecognized container ($topExt) — scanning with 50 built-in readers",
            matchedReader = "auto-scan",
        )
    }
}

object TermuxHandoff {
    const val DEFAULT_FORK_REPO = "delusional-png/peanuts-native-stray"
    const val DEFAULT_UPSTREAM_BRANCH = "dev"
    const val DEFAULT_BUILDER_BRANCH = "apk-builder"
    const val DEFAULT_WORKFLOW_FILE = "build-test-apk.yml"

    private val SAFE_REPO_RE = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val SAFE_BRANCH_RE = Regex("^[A-Za-z0-9._/-]+$")
    private val SAFE_TID_RE = Regex("^[0-9A-Fa-f]{16}$")

    private fun shQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    fun buildPushCommand(
        titleId: String,
        exportFolderOnSdcard: String,
        forkRepo: String = DEFAULT_FORK_REPO,
        upstreamBranch: String = DEFAULT_UPSTREAM_BRANCH,
        autoBuildTestApk: Boolean = true,
    ): String {
        val rawTid = titleId.trim().uppercase(Locale.US)
        val tid = if (SAFE_TID_RE.matches(rawTid)) rawTid else "0000000000000000"
        val tidLow = tid.lowercase(Locale.US)
        val branch = "new-game-$tidLow"
        val safeRepo = forkRepo.trim().takeIf { SAFE_REPO_RE.matches(it) } ?: DEFAULT_FORK_REPO
        val safeBranch = upstreamBranch.trim().takeIf { SAFE_BRANCH_RE.matches(it) } ?: DEFAULT_UPSTREAM_BRANCH
        val qFolder = shQuote(exportFolderOnSdcard)
        val steps = mutableListOf(
            "test -s $qFolder/game.tsv",
            "test \$(wc -l < $qFolder/shader_map.tsv) -ge 2",
            "gh auth setup-git",
            "(gh repo sync \"$safeRepo\" -b \"$safeBranch\" || true)",
            "rm -rf ~/shellkit-push",
            "git clone --depth 1 -b \"$safeBranch\" \"https://github.com/$safeRepo.git\" ~/shellkit-push",
            "cd ~/shellkit-push",
            "git checkout -B \"$branch\"",
            "PROF_DIR=\$([ -d games ] && echo games || echo dm/games)",
            "mkdir -p \"\$PROF_DIR/$tid\"",
            "cp $qFolder/*.tsv \"\$PROF_DIR/$tid/\"",
            "rm -f \"\$PROF_DIR/$tid/vk_prewarm.bin\"",
            "git add \"\$PROF_DIR/$tid/\"",
            "test -z \"\$(git diff --cached --name-only | grep -v \"^\$PROF_DIR/$tid/\")\"",
            "(git commit -m \"Add profile for $tid\" || true)",
            "git push -u origin \"$branch\" --force",
            "cd ~",
            "rm -rf ~/shellkit-push",
        )
        if (autoBuildTestApk) {
            steps.add(
                "(gh workflow run $DEFAULT_WORKFLOW_FILE --repo \"$safeRepo\" --ref $DEFAULT_BUILDER_BRANCH -f branch=\"$branch\" -f title_id=\"$tid\" -f app_label=\"Peanuts Test\" && echo \"PUSHED $branch & STARTED TEST APK BUILD!\" || echo \"PUSHED $branch (workflow trigger skipped — check $DEFAULT_BUILDER_BRANCH branch)\")"
            )
        } else {
            steps.add("echo \"PUSHED $branch TO $safeRepo!\"")
        }
        return steps.joinToString(" && ")
    }

    fun launchOrCopy(
        context: Context,
        titleId: String,
        exportFolderOnSdcard: String,
        forkRepo: String = DEFAULT_FORK_REPO,
        autoBuildTestApk: Boolean = true,
    ): Pair<Boolean, String> {
        val cmd = buildPushCommand(titleId, exportFolderOnSdcard, forkRepo, DEFAULT_UPSTREAM_BRANCH, autoBuildTestApk)
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ShellKit Termux Push", cmd))

        val isTermuxInstalled = runCatching {
            context.packageManager.getPackageInfo("com.termux", 0)
            true
        }.getOrDefault(false)

        if (!isTermuxInstalled) {
            return false to "Termux not installed — PR-checked push command copied to clipboard."
        }

        return runCatching {
            val intent = Intent("com.termux.RUN_COMMAND").apply {
                setClassName("com.termux", "com.termux.app.RunCommandService")
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", cmd))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true to "Sent PR-checked push command to Termux (also copied to clipboard)."
        }.getOrElse {
            false to "PR-checked command copied to clipboard! Paste in Termux (enable allow-external-apps=true for 1-click)."
        }
    }
}

object PeanutsPrChecklist {
    val items = listOf(
        "Played 10+ minutes on a named Turnip driver (never 27.0.0-R3) + tested Qualcomm system driver",
        "Verified game speed & measured median + slowest frame time for tested FPS cap(s)",
        "Tested Save -> Quit -> Reload",
        "Collected vk_pipelines.keys (zipped for GitHub; never attach or commit vk_prewarm.bin)",
        "Included shader_files.tsv & verified non-zero shaders",
        "Exported Turnip + Qualcomm logs via Settings -> Share log",
        "PR targets dev (never main) and only touches dm/games/<TID>/ + dm/games/README.md",
    )
}
