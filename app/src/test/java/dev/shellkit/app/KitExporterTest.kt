package dev.shellkit.app

import dev.shellkit.app.engine.KitExportOptions
import dev.shellkit.app.engine.KitExporter
import dev.shellkit.app.engine.KitFormat
import dev.shellkit.app.engine.KitFpsCapMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

class KitExporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun createSampleProfileDir(tid: String = "010044500CF8E000"): File {
        val dir = tmp.newFolder("profiles", tid)
        File(dir, "game.tsv").writeText(
            """
            title_id	$tid
            program_id	$tid
            name	Sample Adventure
            romfs_marker	Game/Content/Paks/pakchunk0.pak
            mem_reserve	0x480000000
            mem_alias	0x410000000
            app_pool	0xCD500000
            fps_limit	30
            op_mode	handheld
            build	v0	1.0.0	main=00112233445566778899AABBCCDDEEFF	sdk=11223344556677889900AABBCCDDEEFF
            build	v65536	1.1.0	main=AABBCCDDEEFF00112233445566778899	sdk=11223344556677889900AABBCCDDEEFF
            package	v65536
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
        File(dir, "shader_map.tsv").writeText(
            "0123456789abcdef\t/pakchunk0.pak#shader0\nfedcba9876543210\t/pakchunk0.pak#shader1\n",
            Charsets.UTF_8,
        )
        File(dir, "shader_facts.tsv").writeText("0123456789abcdef\tfrag\n", Charsets.UTF_8)
        File(dir, "patches.py").writeText("# should never be included in unsigned kit\n", Charsets.UTF_8)
        return dir
    }

    @Test
    fun exportUnsignedBuildKit_passesStrictPeanutsNativeRules() {
        val profileDir = createSampleProfileDir()
        val outDir = tmp.newFolder("out_bk")
        val result = KitExporter.exportUnsignedBuildKit(
            profileDir = profileDir,
            outputDir = outDir,
            options = KitExportOptions(kitVersion = "1.0.2", indexColumnCount = 57),
        )

        assertEquals(KitFormat.BUILD_KIT, result.format)
        assertTrue(result.verified)
        assertTrue(result.outputFile.name == "kit-010044500CF8E000-unsigned.zip")

        ZipFile(result.outputFile).use { zf ->
            assertTrue(zf.getEntry("kit.tsv") != null)
            assertTrue(zf.getEntry("dm/games/010044500CF8E000/game.tsv") != null)
            assertTrue(zf.getEntry("dm/games/010044500CF8E000/shader_map.tsv") != null)
            assertTrue(zf.getEntry("profiles/010044500CF8E000.profile.bin") != null)
            // Code files must be stripped
            assertTrue(zf.getEntry("dm/games/010044500CF8E000/patches.py") == null)
            val kitTsv = zf.getInputStream(zf.getEntry("kit.tsv")).bufferedReader().readText()
            assertTrue(kitTsv.contains("format\t1\n"))
            assertTrue(kitTsv.contains("title_id\t010044500CF8E000\n"))
            assertTrue(kitTsv.contains("profile_schema\t52504e50828b4e5c\n"))
            assertTrue(kitTsv.contains("version\t1.0.2\n"))
            val indexLine = kitTsv.lines().first { it.startsWith("index\t") }.removePrefix("index\t")
            val cols = indexLine.split('\t')
            assertEquals(57, cols.size)
            assertEquals("010044500CF8E000", cols[0])
            assertEquals("2", cols[2])
            assertEquals(
                "0 @1.0.0 main=00112233445566778899aabbccddeeff sdk=11223344556677889900aabbccddeeff;" +
                    "65536 @1.1.0 main=aabbccddeeff00112233445566778899 sdk=11223344556677889900aabbccddeeff",
                cols[4],
            )
            assertEquals("handheld", cols[47])
            assertEquals("", cols[48])
        }

        val verify = KitExporter.verifyUnsignedBuildKit(result.outputFile, expectedIndexColumns = 57)
        assertTrue(verify.errors.joinToString(), verify.ok)
    }

    @Test
    fun exportPnkV1Kit_hasOffsetZeroUncompressedKitTomlAndValidDigests() {
        val profileDir = createSampleProfileDir()
        val outDir = tmp.newFolder("out_pnk")
        val result = KitExporter.exportPnkV1Kit(
            profileDir = profileDir,
            outputDir = outDir,
            options = KitExportOptions(kitVersion = "1.0.0"),
        )

        assertEquals(KitFormat.PNK_V1, result.format)
        assertTrue(result.verified)
        assertTrue(result.outputFile.name.endsWith(".pnk"))

        // Raw ZIP offset-0 check matching davdxpx/pnk-crates container.rs
        val raw = result.outputFile.readBytes()
        val sig = ByteBuffer.wrap(raw, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val method = ByteBuffer.wrap(raw, 8, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        val nameLen = ByteBuffer.wrap(raw, 26, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        val firstName = String(raw, 30, nameLen, Charsets.UTF_8)
        assertEquals(0x04034B50, sig)
        assertEquals(0, method)
        assertEquals("kit.toml", firstName)

        ZipFile(result.outputFile).use { zf ->
            val kitToml = zf.getInputStream(zf.getEntry("kit.toml")).bufferedReader().readText()
            assertTrue(kitToml.startsWith("format = \"pnk/1\"\n"))
            assertTrue(kitToml.contains("id = \"peanuts/010044500cf8e000\"\n"))
            assertTrue(kitToml.contains("[builds.\"1.0.0\"]\n"))
            assertTrue(kitToml.contains("[builds.\"1.1.0\"]\n"))
            assertTrue(kitToml.contains("profile = { sha256 = \""))
            assertTrue(kitToml.contains("impact = \"code\" }"))
            assertTrue(kitToml.contains("shaders = { sha256 = \""))
            assertTrue(kitToml.contains("impact = \"shaders\" }"))
            assertTrue(kitToml.contains("engine = \"ue4\"\n"))
            assertTrue(kitToml.contains("source = \"https://github.com/davdxpx/peanuts-kits/tree/main/kits/010044500CF8E000\"\n"))
            assertFalse(kitToml.contains("ShellKit"))
            assertTrue(zf.getEntry("profile/game.tsv") != null)
            val gameTsv = zf.getInputStream(zf.getEntry("profile/game.tsv")).bufferedReader().readText()
            assertFalse(gameTsv.contains("Generated by ShellKit"))
            val runtimeToml = zf.getInputStream(zf.getEntry("profile/runtime.toml")).bufferedReader().readText()
            assertTrue(runtimeToml.startsWith("format = \"pnk-runtime/1\"\n"))
            assertTrue(runtimeToml.contains("[engine]\nfamily = \"ue4\"\npreset = \"ue4_v1\"\n"))
            assertTrue(runtimeToml.contains("mem_map_limit = true\n"))
            assertTrue(runtimeToml.contains("[policies.gpu]\n"))
            assertTrue(runtimeToml.contains("baseline = 0\n"))
            assertTrue(runtimeToml.contains("package = \"v65536\"\n"))
            assertTrue(runtimeToml.contains("    \"v0\\t1.0.0\\tmain="))
            assertFalse(runtimeToml.contains("\\\\t"))
            assertTrue(runtimeToml.contains("android_builds = []\n"))
            assertTrue(runtimeToml.contains("\n[legacy_env]\n"))
            assertTrue(zf.getEntry("shaders/base/shader_map.tsv") != null)
        }

        val verify = KitExporter.verifyPnkV1Kit(result.outputFile)
        assertTrue(verify.errors.joinToString(), verify.ok)
    }

    @Test
    fun discoverProfiles_findsExtractedFolder() {
        val profileDir = createSampleProfileDir()
        val discovered = KitExporter.discoverProfiles(listOf(profileDir.parentFile!!))
        assertEquals(1, discovered.size)
        assertEquals("010044500CF8E000", discovered[0].titleId)
        assertEquals("Sample Adventure", discovered[0].name)
        assertEquals(2, discovered[0].shaderCount)
        assertEquals("ue4", discovered[0].detectedEngine)
    }

    @Test
    fun verifyPnkV1Kit_rejectsNonZipFile() {
        val bad = tmp.newFile("bad.pnk").apply { writeText("not a zip") }
        val report = KitExporter.verifyPnkV1Kit(bad)
        assertFalse(report.ok)
    }

    @Test
    fun runtimeProfileEncoder_matchesPeanuts0221ByteForByte() {
        val dir = tmp.newFolder("01003DA010E8A000")
        File(dir, "game.tsv").writeText(
            """
            # Generated by ShellKit for Peanuts Native Core v2
            title_id	01003DA010E8A000
            program_id	01003DA010E8A000
            name	Miitopia
            app_category	public.app-category.action-games
            screen_mode	default
            pad_layout	full
            build	v0	1.0.0	main=38a937bb6d6c8f3d4c4dd2c6aaf61041
            build	v196608	1.0.3	main=3378b75a3dd2ada9f31bc38ae8d8428e
            package	v196608
            shader_versions	v0 v196608
            modules	main sdk
            romfs_marker	cmn/eft/battle.ptcl.szs
            mem_reserve	0x100000000
            mem_alias	0x10000000
            mem_stack	0x10000000
            app_pool	0xCD500000
            shader_groups	/Shader/=shaders
            shader_note	Miitopia shaders (nintendo)
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
        File(dir, "shader_map.tsv").writeText("0123456789abcdef\t/cmn/eft/battle.ptcl.szs#s0\n", Charsets.UTF_8)
        val outDir = tmp.newFolder("out_miitopia")
        val res = KitExporter.exportUnsignedBuildKit(dir, outDir)
        ZipFile(res.outputFile).use { zf ->
            val pb = zf.getInputStream(zf.getEntry("profiles/01003DA010E8A000.profile.bin")).readBytes()
            assertEquals(8672, pb.size)
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(pb)
                .joinToString("") { "%02x".format(it) }
            assertEquals("5aacb2dee16070c4b9ca9efe977d3df1e3e11ce8f1f657767010ca42a6a54752", sha)
        }
    }

    @Test
    fun convertPnkToUnsignedBuildKit_preservesPnkAndProducesValidBuildKit() {
        val dir = tmp.newFolder("01003DA010E8A001")
        File(dir, "game.tsv").writeText(
            """
            title_id	01003DA010E8A001
            program_id	01003DA010E8A001
            name	Convert Test
            build	v0	1.0.0	main=38a937bb6d6c8f3d4c4dd2c6aaf61041
            modules	main sdk
            romfs_marker	data/test.bin
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
        File(dir, "shader_map.tsv").writeText("0123456789abcdef\t/data/test.bin#s0\n", Charsets.UTF_8)
        val outDir = tmp.newFolder("out_convert")
        val pnkRes = KitExporter.exportPnkV1Kit(dir, outDir)
        assertTrue(KitExporter.verifyPnkV1Kit(pnkRes.outputFile).ok)

        val bkRes = KitExporter.convertPnkToUnsignedBuildKit(
            pnkFile = pnkRes.outputFile,
            outputDir = outDir,
            options = KitExportOptions(indexColumnCount = 57),
        )
        assertTrue(bkRes.outputFile.name.endsWith("-unsigned.zip"))
        assertTrue(KitExporter.verifyUnsignedBuildKit(bkRes.outputFile, expectedIndexColumns = 57).ok)
        assertTrue(KitExporter.verifyPnkV1Kit(pnkRes.outputFile).ok)
    }

    @Test
    fun convertPnkToUnsignedBuildKit_warnsOnThirdPartyAndHigherVersionPnk() {
        val pnkFile = tmp.newFile("thirdparty-v2.pnk")
        java.util.zip.ZipOutputStream(pnkFile.outputStream()).use { zos ->
            fun add(name: String, content: String) {
                zos.putNextEntry(java.util.zip.ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            add(
                "kit.toml",
                """
                format = "pnk/2"
                id = "peanuts/01003da010e8a002"
                title_id = "01003DA010E8A002"
                name = "Third Party Game"
                version = "2.0.0"
                authors = ["Community"]
                source = "external-kit-repo"

                [abi]
                core_api = 3
                min_app = "0.3.0"
                """.trimIndent() + "\n",
            )
            add(
                "profile/game.tsv",
                """
                title_id	01003DA010E8A002
                program_id	01003DA010E8A002
                name	Third Party Game
                build	v0	1.0.0	main=38a937bb6d6c8f3d4c4dd2c6aaf61041
                modules	main sdk
                romfs_marker	data/test.bin
                """.trimIndent() + "\n",
            )
            add("shaders/base/shader_map.tsv", "0123456789abcdef\t/data/test.bin#s0\n")
            add("patches/custom.bin", "patchdata")
        }
        val outDir = tmp.newFolder("out_thirdparty")
        val bkRes = KitExporter.convertPnkToUnsignedBuildKit(pnkFile, outDir)
        assertTrue(KitExporter.verifyUnsignedBuildKit(bkRes.outputFile).ok)
        val joined = bkRes.warnings.joinToString("\n")
        assertTrue("Expected format warning, got: $joined", joined.contains("pnk/2"))
        assertTrue("Expected min_app warning, got: $joined", joined.contains("0.3.0"))
        assertTrue("Expected third-party warning, got: $joined", joined.contains("third-party"))
        assertTrue("Expected skipped module warning, got: $joined", joined.contains("patches"))
    }

    @Test
    fun fpsCapMode_gameOwnedDefaultLeavesProfileUntouched() {
        val dir = tmp.newFolder("01003DA010E8A003")
        File(dir, "game.tsv").writeText(
            """
            title_id	01003DA010E8A003
            program_id	01003DA010E8A003
            name	Frame Counted Indie
            build	v0	1.0.0	main=38a937bb6d6c8f3d4c4dd2c6aaf61041
            modules	main sdk
            romfs_marker	data/test.bin
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
        File(dir, "shader_map.tsv").writeText("0123456789abcdef\t/data/test.bin#s0\n", Charsets.UTF_8)
        val outDir = tmp.newFolder("out_fps_default")

        val pnk = KitExporter.exportPnkV1Kit(dir, outDir, options = KitExportOptions(fpsCapMode = KitFpsCapMode.GAME_OWNED))
        ZipFile(pnk.outputFile).use { zf ->
            val gameTsv = zf.getInputStream(zf.getEntry("profile/game.tsv")).bufferedReader().readText()
            assertFalse(gameTsv.contains("fps_limit_present"))
            assertFalse(gameTsv.contains("fps_limit_max"))
            assertFalse(gameTsv.contains("fps_owned_default"))
            assertFalse(gameTsv.contains("present_interval"))
            val runtimeToml = zf.getInputStream(zf.getEntry("profile/runtime.toml")).bufferedReader().readText()
            assertTrue(runtimeToml.contains("fps_limit = 0\n"))
            assertTrue(runtimeToml.contains("fps_limit_max = 0\n"))
            assertTrue(runtimeToml.contains("fps_limit_present = false\n"))
            assertTrue(runtimeToml.contains("fps_owned_default = false\n"))
            assertTrue(runtimeToml.contains("present_interval = \"game\"\n"))
        }

        val bk = KitExporter.exportUnsignedBuildKit(dir, outDir, options = KitExportOptions(fpsCapMode = KitFpsCapMode.GAME_OWNED))
        ZipFile(bk.outputFile).use { zf ->
            val kitTsv = zf.getInputStream(zf.getEntry("kit.tsv")).bufferedReader().readText()
            val cols = kitTsv.lines().first { it.startsWith("index\t") }.removePrefix("index\t").split('\t')
            assertEquals("", cols[15])
            assertEquals("", cols[17])
            assertEquals("", cols[31])
            assertEquals("", cols[38])
        }
    }

    @Test
    fun fpsCapMode_optInEmitsPresentPacedCapsForBothMainAndStray() {
        val profileDir = createSampleProfileDir("010044500CF8E009")
        val outDir = tmp.newFolder("out_fps_optin")

        for (mode in listOf(KitFpsCapMode.OPT_IN_60, KitFpsCapMode.OPT_IN_90, KitFpsCapMode.OPT_IN_120)) {
            val modeOut = File(outDir, mode.name).apply { mkdirs() }
            val pnk = KitExporter.exportPnkV1Kit(
                profileDir = profileDir,
                outputDir = modeOut,
                options = KitExportOptions(fpsCapMode = mode),
            )
            assertTrue(KitExporter.verifyPnkV1Kit(pnk.outputFile).ok)
            ZipFile(pnk.outputFile).use { zf ->
                val gameTsv = zf.getInputStream(zf.getEntry("profile/game.tsv")).bufferedReader().readText()
                assertFalse("Old fps_limit must be stripped", gameTsv.contains("fps_limit\t30"))
                assertTrue(gameTsv.contains("fps_limit_present\t1\n"))
                assertTrue(gameTsv.contains("fps_limit_max\t${mode.maxFps}\n"))
                assertTrue(gameTsv.contains("fps_owned_default\t1\n"))
                assertFalse("present_interval must stay game-owned by default", gameTsv.contains("present_interval\tdisplay"))

                val runtimeToml = zf.getInputStream(zf.getEntry("profile/runtime.toml")).bufferedReader().readText()
                assertTrue(runtimeToml.contains("fps_limit = 0\n"))
                assertTrue(runtimeToml.contains("fps_limit_max = ${mode.maxFps}\n"))
                assertTrue(runtimeToml.contains("fps_limit_present = true\n"))
                assertTrue(runtimeToml.contains("fps_owned_default = true\n"))
                assertTrue(runtimeToml.contains("present_interval = \"game\"\n"))
            }

            val bk = KitExporter.exportUnsignedBuildKit(
                profileDir = profileDir,
                outputDir = modeOut,
                options = KitExportOptions(indexColumnCount = 57, fpsCapMode = mode),
            )
            assertTrue(KitExporter.verifyUnsignedBuildKit(bk.outputFile, expectedIndexColumns = 57).ok)
            ZipFile(bk.outputFile).use { zf ->
                val kitTsv = zf.getInputStream(zf.getEntry("kit.tsv")).bufferedReader().readText()
                val cols = kitTsv.lines().first { it.startsWith("index\t") }.removePrefix("index\t").split('\t')
                assertEquals("", cols[15])
                assertEquals("1", cols[17])
                assertEquals(mode.maxFps.toString(), cols[31])
                assertEquals("1", cols[38])
                assertEquals("", cols[48])
            }
        }
    }

    @Test
    fun exportPnkV1Kit_preservesCore017TuneTsvWhenPresent() {
        val profileDir = createSampleProfileDir("010044500CF8E00A")
        File(profileDir, "tune.tsv").writeText("build\tshadow_range\tcascades\n00112233445566778899aabbccddeeff\t100\t2\n", Charsets.UTF_8)
        val outDir = tmp.newFolder("out_pnk_tune")
        val pnk = KitExporter.exportPnkV1Kit(profileDir = profileDir, outputDir = outDir)
        assertTrue(KitExporter.verifyPnkV1Kit(pnk.outputFile).ok)
        ZipFile(pnk.outputFile).use { zf ->
            val entry = zf.getEntry("profile/tune.tsv")
            assertTrue("profile/tune.tsv must be preserved for core-0.1.7+", entry != null)
            val text = zf.getInputStream(entry).bufferedReader().readText()
            assertTrue(text.contains("shadow_range"))
        }
    }
}
