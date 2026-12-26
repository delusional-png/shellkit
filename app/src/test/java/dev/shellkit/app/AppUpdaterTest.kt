package dev.shellkit.app

import dev.shellkit.app.data.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun validatesHttpsGitHubDownloadUrlsOnly() {
        assertTrue(AppUpdater.isAllowedGitHubUrl("https://github.com/delusional-png/shellkit/releases/download/v0.1.14-beta-pnk/ShellKit.apk"))
        assertTrue(AppUpdater.isAllowedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset-123/test.apk"))
        assertFalse(AppUpdater.isAllowedGitHubUrl("http://github.com/delusional-png/shellkit/releases/download/v0.1.14-beta-pnk/ShellKit.apk"))
        assertFalse(AppUpdater.isAllowedGitHubUrl("https://evil.example.com/ShellKit.apk"))
        assertFalse(AppUpdater.isAllowedGitHubUrl("file:///etc/passwd"))
    }

    @Test
    fun sanitizesApkAssetNames() {
        assertEquals("ShellKit-PNK-Only-v0.1.14-beta-pnk-arm64.apk", AppUpdater.sanitizeApkAssetName("ShellKit-PNK-Only-v0.1.14-beta-pnk-arm64.apk"))
        assertEquals("ShellKit.apk", AppUpdater.sanitizeApkAssetName("../../ShellKit.apk"))
        assertTrue(runCatching { AppUpdater.sanitizeApkAssetName("not_an_apk.zip") }.isFailure)
        assertTrue(runCatching { AppUpdater.sanitizeApkAssetName("..apk") }.isFailure)
    }

    @Test
    fun comparesBetaAndPnkVersionTagsCorrectly() {
        assertTrue(AppUpdater.isNewerVersion("v0.1.15-beta-pnk", "0.1.14-beta-pnk"))
        assertTrue(AppUpdater.isNewerVersion("v0.1.14", "0.1.14-beta-pnk"))
        assertFalse(AppUpdater.isNewerVersion("v0.1.14-beta-pnk", "0.1.14-beta-pnk"))
        assertFalse(AppUpdater.isNewerVersion("v0.1.13-beta-pnk", "0.1.14-beta-pnk"))
    }
}
