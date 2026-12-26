package dev.shellkit.app.engine

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

enum class ProfileBinTarget(val label: String, val schemaVersion: Long) {
    PEANUTS_0_2_2_1("0.2.2.1 (stable)", 1548651394L),
    PEANUTS_DEV("0.2.3 / dev", 2564921149L),
}

/**
 * Pure-Kotlin binary encoder for Peanuts Native's generic host `dm_game_profile_t` (`<TID>.profile.bin`).
 * Mirrors `gen_runtime_profile.py` natural C struct alignment byte-for-byte so unsigned build kits
 * for newly added games work out-of-the-box without requiring a PC build.
 */
object RuntimeProfileEncoder {
    private const val PROFILE_MAGIC = 0x504E5052L // "PNPR"

    private const val CAP_MODULES = 8
    private const val CAP_DISPLAY_VERSIONS = 16
    private const val CAP_WINDOW_FN = 8
    private const val CAP_SUBGROUP_ONE_LANE = 16
    private const val CAP_MESH_VEGETATION_CUT = 128
    private const val CAP_MESH_PREPASS_CUT = 64
    private const val CAP_FPS_STEPS = 8
    private const val CAP_DRS_CTL = 8
    private const val CAP_CENTROID_INPUT = 16
    private const val CAP_D16_PASS_END = 8

    private class Packer {
        private val buf = ByteArrayOutputStream()
        var align: Int = 1
            private set

        private fun alignTo(a: Int) {
            if (a > align) align = a
            val rem = buf.size() % a
            if (rem != 0) {
                repeat(a - rem) { buf.write(0) }
            }
        }

        fun u32(v: Long) {
            alignTo(4)
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((v and 0xFFFFFFFFL).toInt()).array()
            buf.write(b)
        }

        fun u64(v: Long) {
            alignTo(8)
            val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
            buf.write(b)
        }

        fun raw(s: String, cap: Int) {
            alignTo(1)
            val src = s.toByteArray(Charsets.UTF_8)
            val n = minOf(src.size, cap - 1)
            if (n > 0) buf.write(src, 0, n)
            repeat(cap - n) { buf.write(0) }
        }

        fun sub(bytes: ByteArray, subAlign: Int) {
            alignTo(subAlign)
            buf.write(bytes)
        }

        fun finish(): Pair<ByteArray, Int> {
            val rem = buf.size() % align
            if (rem != 0) {
                repeat(align - rem) { buf.write(0) }
            }
            return buf.toByteArray() to align
        }
    }

    private fun rowDisplayVersion(buildId: String, displayVer: String): Pair<ByteArray, Int> {
        val p = Packer()
        p.raw(buildId, 48)
        p.raw(displayVer, 16)
        return p.finish()
    }

    private fun zeroRowWindowFn(): Pair<ByteArray, Int> {
        val p = Packer()
        p.raw("", 48)
        p.u64(0L); p.u64(0L); p.u32(0L); p.u32(0L)
        return p.finish()
    }

    private fun zeroRowMeshPrepassCut(): Pair<ByteArray, Int> {
        val p = Packer()
        repeat(4) { p.u64(0L) }
        return p.finish()
    }

    private fun zeroRowFpsSteps(): Pair<ByteArray, Int> {
        val p = Packer()
        p.raw("", 48)
        p.u64(0L); p.u32(0L); p.u32(0L); p.u32(0L)
        val sub = Packer()
        repeat(3) { sub.u64(0L) }
        val (sb, sa) = sub.finish()
        p.sub(sb, sa)
        return p.finish()
    }

    private fun zeroRowDrsCtl(): Pair<ByteArray, Int> {
        val p = Packer()
        p.raw("", 48)
        repeat(4) { p.u64(0L) }
        return p.finish()
    }

    private fun packZeroRows(cap: Int, zeroRow: Pair<ByteArray, Int>): Pair<ByteArray, Int> {
        val p = Packer()
        repeat(cap) { p.sub(zeroRow.first, zeroRow.second) }
        return p.finish()
    }

    private fun parseLong(raw: String?, defaultVal: Long): Long {
        val s = raw?.trim()?.trimEnd('u', 'U', 'l', 'L').orEmpty()
        if (s.isEmpty()) return defaultVal
        when (s.lowercase()) {
            "on", "true", "yes" -> return 1L
            "off", "false", "no" -> return 0L
        }
        return runCatching {
            if (s.startsWith("0x", ignoreCase = true)) {
                java.lang.Long.parseUnsignedLong(s.substring(2), 16)
            } else {
                java.lang.Long.parseUnsignedLong(s, 10)
            }
        }.getOrDefault(defaultVal)
    }

    private fun firstStr(rawMap: Map<String, List<List<String>>>, key: String, defaultVal: String = ""): String {
        val row = rawMap[key]?.firstOrNull() ?: return defaultVal
        return row.joinToString("\t").trim().ifEmpty { defaultVal }
    }

    private fun firstInt(rawMap: Map<String, List<List<String>>>, key: String, defaultVal: Long): Long {
        val row = rawMap[key]?.firstOrNull() ?: return defaultVal
        return parseLong(row.firstOrNull(), defaultVal)
    }

    fun encode(
        titleId: String,
        programId: String,
        name: String,
        romfsMarker: String,
        builds: List<Pair<String, String>>,
        rawMap: Map<String, List<List<String>>>,
        target: ProfileBinTarget = ProfileBinTarget.PEANUTS_0_2_2_1,
    ): ByteArray {
        val progIdVal = runCatching {
            java.lang.Long.parseUnsignedLong(programId.ifBlank { titleId }, 16)
        }.getOrDefault(0L)

        val modules = rawMap["modules"]
            ?.firstOrNull()
            ?.flatMap { it.trim().split(Regex("\\s+")) }
            ?.filter { it.isNotEmpty() }
            ?.take(CAP_MODULES)
            ?.ifEmpty { listOf("main", "sdk") }
            ?: listOf("main", "sdk")

        val padLayoutVal = when (firstStr(rawMap, "pad_layout", "simple").lowercase(Locale.US)) {
            "full" -> 1L
            "touch" -> 2L
            else -> 0L
        }
        val opModeVal = when (firstStr(rawMap, "op_mode", "console").lowercase(Locale.US)) {
            "handheld" -> 0L
            else -> 1L
        }
        val avcLowLatencyVal = when (firstStr(rawMap, "avc_low_latency", "on").lowercase(Locale.US)) {
            "off", "0" -> 0L
            else -> 1L
        }
        val audioClockOwnVal = when (firstStr(rawMap, "audio_clock", "frames").lowercase(Locale.US)) {
            "own", "1" -> 1L
            else -> 0L
        }
        val depthModeVal = when (firstStr(rawMap, "depth_mode", "").lowercase(Locale.US)) {
            "gl", "1" -> 1L
            "zero", "2" -> 2L
            else -> 0L
        }
        val memFilebackVal = when (firstStr(rawMap, "mem_fileback", "on").lowercase(Locale.US)) {
            "off", "0" -> 0L
            else -> 1L
        }
        val poolGivebackAsyncVal = when (firstStr(rawMap, "pool_giveback", "sync").lowercase(Locale.US)) {
            "async", "1" -> 1L
            else -> 0L
        }

        val p = Packer()
        p.u32(PROFILE_MAGIC)
        p.u32(target.schemaVersion)
        p.raw(titleId, 32)
        p.raw(name, 128)
        p.raw(romfsMarker, 192)
        p.u64(progIdVal)

        p.u64(firstInt(rawMap, "mem_reserve", 0x100000000L))
        p.u64(firstInt(rawMap, "mem_alias", 0x10000000L))
        p.u64(firstInt(rawMap, "mem_stack", 0x10000000L))
        p.u64(firstInt(rawMap, "app_pool", 0xCD500000L))
        p.u64(firstInt(rawMap, "mem_used", 0x4000000L))
        p.u64(firstInt(rawMap, "sys_resource", 0x2000000L))
        p.u64(firstInt(rawMap, "stdalloc_cap", 0L))

        p.raw(firstStr(rawMap, "args"), 256)
        p.raw(firstStr(rawMap, "env"), 256)
        p.raw(firstStr(rawMap, "fastboot_env"), 256)
        p.raw(firstStr(rawMap, "devtools"), 256)
        p.raw(firstStr(rawMap, "romfs_substitute"), 512)

        p.u32(firstInt(rawMap, "mem_map_limit", 1L))
        p.u32(firstInt(rawMap, "present_display", 0L))
        p.u32(firstInt(rawMap, "core_preempt", 0L))
        p.u32(firstInt(rawMap, "alloc_big_align", 0L))
        p.u32(firstInt(rawMap, "fps_target", 0L))
        p.u32(firstInt(rawMap, "fps_hold", 1L))
        p.u32(firstInt(rawMap, "fps_limit", 0L))
        p.u32(firstInt(rawMap, "ue_texture_pool", 0L))
        p.raw(firstStr(rawMap, "ue_fps_cvar", "t.MaxFPS"), 32)
        p.u32(firstInt(rawMap, "present_snap", 0L))
        p.u32(firstInt(rawMap, "pso_mtl4", 0L))
        p.u32(firstInt(rawMap, "enc_thread", 0L))
        p.u32(padLayoutVal)
        p.u32(opModeVal)
        p.u32(firstInt(rawMap, "perf_boost", 0L))
        p.u32(firstInt(rawMap, "tex_flush_upload", 0L))
        p.u64(firstInt(rawMap, "shader_key_skip_off", 0L))
        p.u64(firstInt(rawMap, "shader_key_skip_len", 0L))
        p.u32(firstInt(rawMap, "render_cond", 1L))
        p.u32(firstInt(rawMap, "tex_dirty_upload", 0L))
        p.u32(firstInt(rawMap, "tex_soft", 0L))
        p.u32(firstInt(rawMap, "gpu_ts_segment", 0L))
        p.u32(firstInt(rawMap, "vconv_range", 0L))

        // modules[8][32]
        p.u32(modules.size.toLong())
        val modPacker = Packer()
        for (i in 0 until CAP_MODULES) {
            modPacker.raw(modules.getOrElse(i) { "" }, 32)
        }
        val (modBytes, modAlign) = modPacker.finish()
        p.sub(modBytes, modAlign)

        // display_versions[16]: {buildId[48], displayVer[16]}
        val dvList = builds.filter { it.first.isNotBlank() }.take(CAP_DISPLAY_VERSIONS)
        p.u32(dvList.size.toLong())
        val dvPacker = Packer()
        val zeroDv = rowDisplayVersion("", "")
        for (i in 0 until CAP_DISPLAY_VERSIONS) {
            val row = if (i < dvList.size) rowDisplayVersion(dvList[i].first, dvList[i].second) else zeroDv
            dvPacker.sub(row.first, row.second)
        }
        val (dvBytes, dvAlign) = dvPacker.finish()
        p.sub(dvBytes, dvAlign)

        // Fixed-capacity empty code/hook tables (unsigned kits are data-only)
        p.u32(0L)
        val (wfnB, wfnA) = packZeroRows(CAP_WINDOW_FN, zeroRowWindowFn())
        p.sub(wfnB, wfnA)

        p.u32(0L)
        val solPacker = Packer()
        repeat(CAP_SUBGROUP_ONE_LANE) { solPacker.u64(0L) }
        val (solB, solA) = solPacker.finish()
        p.sub(solB, solA)

        p.u32(0L)
        val vegPacker = Packer()
        repeat(CAP_MESH_VEGETATION_CUT) { vegPacker.u64(0L) }
        val (vegB, vegA) = vegPacker.finish()
        p.sub(vegB, vegA)

        p.u32(0L)
        val (mpcB, mpcA) = packZeroRows(CAP_MESH_PREPASS_CUT, zeroRowMeshPrepassCut())
        p.sub(mpcB, mpcA)

        p.u32(0L)
        val (fstB, fstA) = packZeroRows(CAP_FPS_STEPS, zeroRowFpsSteps())
        p.sub(fstB, fstA)

        p.u32(0L)
        val (drsB, drsA) = packZeroRows(CAP_DRS_CTL, zeroRowDrsCtl())
        p.sub(drsB, drsA)

        // Appended scalars after drs_ctl (exact LAYOUT order)
        p.u32(if (firstStr(rawMap, "push_desc_qcom_old").equals("off", ignoreCase = true)) 1L else 0L)
        p.u32(avcLowLatencyVal)
        p.u32(firstInt(rawMap, "movie_nv12_colorspace", 0L))
        p.u32(firstInt(rawMap, "sb_gw", 0L))
        p.u32(firstInt(rawMap, "image_raw32", 0L))
        p.u32(firstInt(rawMap, "tbuf_copy", 0L))
        p.u32(firstInt(rawMap, "sparse_plain_all", 0L))
        p.u32(firstInt(rawMap, "baseline", 0L))
        p.u32(firstInt(rawMap, "address_space", 0L))
        p.u32(firstInt(rawMap, "ikb_appear_delay", 0L))
        p.u32(firstInt(rawMap, "ikb_word_guard", 0L))
        p.u32(audioClockOwnVal)
        p.u32(depthModeVal)
        p.u32(memFilebackVal)
        p.u32(poolGivebackAsyncVal)

        if (target == ProfileBinTarget.PEANUTS_DEV) {
            p.u32(0L)
            val ciPacker = Packer()
            repeat(CAP_CENTROID_INPUT) { ciPacker.u64(0L) }
            val (ciB, ciA) = ciPacker.finish()
            p.sub(ciB, ciA)

            p.u32(0L)
            val d16Packer = Packer()
            repeat(CAP_D16_PASS_END) { d16Packer.u64(0L) }
            val (d16B, d16A) = d16Packer.finish()
            p.sub(d16B, d16A)
        }

        return p.finish().first
    }
}
