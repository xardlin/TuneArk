package com.savewave.app

import com.savewave.app.healer.DownloadErrorClassifier
import com.savewave.app.healer.DownloadErrorKind
import com.savewave.app.healer.HttpForbiddenException
import com.savewave.app.network.DiagnosticsBundleBuilder
import com.savewave.app.network.DiagnosticsEnvironment
import com.savewave.app.network.LogSanitizer
import com.savewave.app.network.RollingFileLogSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipFile

class DiagnosticsAndErrorClassifierTest {

    @Test
    fun logSanitizerRedactsAllSecretsCookiesVpnUrisAndUserPaths() {
        val dirty = listOf(
            "Authorization: OAuth y0_AgAAAASECRETTOKEN123456",
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.SECRET.SIG",
            "Authorization: Basic dXNlcjpwYXNzMTIz",
            "Cookie: remixsid=1_abcSECRETcookie; Session_id=3:170000.SECRET",
            "https://music.yandex.ru/#access_token=y0_URL_SECRET_999&expires_in=31536000",
            "https://example.com/cb?token%3DENCODED_SECRET_777&ok=1",
            """{"ymOAuthToken":"ym_sec_123","vkCookieHeader":"remixsid=vk_sec","cloudVaultKeyB64":"vaultKeySecret==","webDavPassword":"davPass!"}""",
            "Node failed: vless://11111111-2222-3333-4444-555555555555@1.2.3.4:443?security=reality#my-vpn",
            "Alt: trojan://mySuperSecret@host.example:443#n1 and https://alice:hunter2@webdav.yandex.ru/dav",
            """File C:\Users\AliceSmith\AppData\Roaming\TuneArk\audio\1.mp3""",
            "Mac /Users/bob_dev/Library/Application Support/TuneArk/logs",
            "Linux /home/carol99/.local/share/tuneark"
        ).joinToString("\n")

        val clean = LogSanitizer.sanitize(dirty)
        val forbidden = listOf(
            "y0_AgAAAASECRETTOKEN123456",
            "eyJhbGciOiJIUzI1NiJ9.SECRET.SIG",
            "dXNlcjpwYXNzMTIz",
            "1_abcSECRETcookie",
            "3:170000.SECRET",
            "y0_URL_SECRET_999",
            "ENCODED_SECRET_777",
            "ym_sec_123",
            "vk_sec",
            "vaultKeySecret==",
            "davPass!",
            "11111111-2222-3333-4444-555555555555",
            "mySuperSecret",
            "hunter2",
            "AliceSmith",
            "bob_dev",
            "carol99"
        )
        for (secret in forbidden) {
            assertFalse("Secret '$secret' leaked in sanitized output:\n$clean", clean.contains(secret))
        }
        assertTrue(clean.contains("[REDACTED_VPN_URI]"))
        assertTrue(clean.contains("""C:\Users\<USER>\"""))
        assertTrue(clean.contains("/Users/<USER>/"))
        assertTrue(clean.contains("/home/<USER>/"))
    }

    @Test
    fun rollingFileLogSinkRotatesAndExportsSanitizedZipAndBoundedIssueUrl() {
        val dir = Files.createTempDirectory("tuneark_diag_test").toFile()
        try {
            val sink = RollingFileLogSink(File(dir, "logs"), maxFileBytes = 512L)
            repeat(40) { i ->
                sink.appendLine(LogSanitizer.sanitize("2026-12-18 21:00:$i [NET] line $i token=SUPER_SECRET_$i"))
            }
            assertTrue("Active log should exist", sink.activeLogFile.isFile)
            assertTrue("Rotated backup log should exist", sink.backupLogFile.isFile)
            sink.writeCrashReport(LogSanitizer.sanitize("Crash at /Users/secretUser/app with access_token=CRASH_TOK_999"))

            val env = DiagnosticsEnvironment(
                appVersion = "v1.7.0",
                platform = "Desktop",
                osInfo = "macOS 15.1",
                arch = "aarch64",
                audioEngineStatus = "libmpv active",
                trackCount = 42,
                offlineTrackCount = 12
            )
            val zipOut = File(dir, "bundle.zip")
            DiagnosticsBundleBuilder.exportZipBundle(zipOut, env, sink)
            assertTrue(zipOut.isFile && zipOut.length() > 100L)

            ZipFile(zipOut).use { zf ->
                val names = zf.entries().toList().map { it.name }.toSet()
                assertTrue("diagnostics_summary.txt" in names)
                assertTrue("tuneark.log" in names)
                assertTrue("tuneark.log.1" in names)
                assertTrue("last_crash.txt" in names)
                for (name in names) {
                    val content = zf.getInputStream(zf.getEntry(name)).readBytes().toString(StandardCharsets.UTF_8)
                    assertFalse("Leaked secret in $name", content.contains("SUPER_SECRET"))
                    assertFalse("Leaked crash token in $name", content.contains("CRASH_TOK_999"))
                    assertFalse("Leaked username in $name", content.contains("secretUser"))
                }
            }

            val hugeLogs = (1..80).map { "21:00:00 [ERR] Сетевая ошибка #$it очень длинное описание проблемы с кириллицей" }
            val issueUrl = DiagnosticsBundleBuilder.buildGitHubIssueUrl(env, hugeLogs, sink.readLastCrash())
            assertTrue(issueUrl.startsWith(DiagnosticsBundleBuilder.GITHUB_NEW_ISSUE_BASE))
            assertTrue(
                "Encoded GitHub Issue URL must be <= ${DiagnosticsBundleBuilder.MAX_ISSUE_URL_CHARS}, got ${issueUrl.length}",
                issueUrl.length <= DiagnosticsBundleBuilder.MAX_ISSUE_URL_CHARS
            )
            assertFalse(issueUrl.contains("CRASH_TOK_999"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadErrorClassifierDistinguishesTimeoutDnsAndForbidden() {
        val to = DownloadErrorClassifier.classify(SocketTimeoutException("timeout"), "SoundCloud")
        assertEquals(DownloadErrorKind.READ_TIMEOUT, to.kind)
        assertTrue(to.isTransient)
        assertTrue(to.userMessage.contains("SoundCloud"))
        assertTrue(to.userMessage.contains("таймаут"))

        val dns = DownloadErrorClassifier.classify(UnknownHostException("api.soundcloud.com"), "SoundCloud")
        assertEquals(DownloadErrorKind.DNS, dns.kind)
        assertFalse(dns.isTransient)

        val forb = DownloadErrorClassifier.classify(HttpForbiddenException(403, "HTTP 403"), "YouTube")
        assertEquals(DownloadErrorKind.HTTP_403_OR_GEO, forb.kind)
        assertFalse(forb.isTransient)
        assertTrue(forb.userMessage.contains("403"))
    }
}
