package com.savewave.app

import com.savewave.app.network.DesktopReleaseAsset
import com.savewave.app.network.DesktopUpdateChecker
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopUpdateCheckerTest {

    @Test
    fun semverComparisonHandlesMultiDigitAndPrerelease() {
        assertTrue(DesktopUpdateChecker.isNewerVersion("1.10.0", "1.9.0"))
        assertTrue(DesktopUpdateChecker.isNewerVersion("v1.1.0", "1.0.9"))
        assertTrue(DesktopUpdateChecker.isNewerVersion("1.1.0", "1.1.0-rc1"))
        assertFalse(DesktopUpdateChecker.isNewerVersion("1.1.0-beta", "1.1.0"))
        assertFalse(DesktopUpdateChecker.isNewerVersion("1.1.0", "1.1.0"))
        assertNull(DesktopUpdateChecker.parseSemVer("invalid"))
    }

    @Test
    fun pickAssetMatchesOsAndArchitectureAndBlocksUntrustedHosts() {
        val assets = listOf(
            DesktopReleaseAsset("TuneArk-1.1.0.msi", "https://github.com/xardlin/TuneArk/releases/download/v1.1.0/TuneArk-1.1.0.msi"),
            DesktopReleaseAsset("TuneArk-1.1.0-arm64.dmg", "https://github.com/xardlin/TuneArk/releases/download/v1.1.0/TuneArk-1.1.0-arm64.dmg"),
            DesktopReleaseAsset("TuneArk-1.1.0-x64.dmg", "https://github.com/xardlin/TuneArk/releases/download/v1.1.0/TuneArk-1.1.0-x64.dmg"),
            DesktopReleaseAsset("tuneark_1.1.0_amd64.deb", "https://github.com/xardlin/TuneArk/releases/download/v1.1.0/tuneark_1.1.0_amd64.deb"),
            DesktopReleaseAsset("evil.msi", "https://evil.example.com/evil.msi")
        )
        assertEquals("TuneArk-1.1.0.msi", DesktopUpdateChecker.pickAssetForOs(assets, "Windows 11", "amd64")?.name)
        assertEquals("TuneArk-1.1.0-arm64.dmg", DesktopUpdateChecker.pickAssetForOs(assets, "Mac OS X", "aarch64")?.name)
        assertEquals("TuneArk-1.1.0-x64.dmg", DesktopUpdateChecker.pickAssetForOs(assets, "Mac OS X", "x86_64")?.name)
        assertEquals("tuneark_1.1.0_amd64.deb", DesktopUpdateChecker.pickAssetForOs(assets, "Linux", "amd64")?.name)
        assertFalse(DesktopUpdateChecker.isAllowedGitHubUrl("https://evil.example.com/foo.msi"))
        assertFalse(DesktopUpdateChecker.isAllowedGitHubUrl("http://github.com/foo.msi"))
    }
}
