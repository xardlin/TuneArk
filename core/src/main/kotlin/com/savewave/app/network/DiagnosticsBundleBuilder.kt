package com.savewave.app.network

import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DiagnosticsEnvironment(
    val appVersion: String,
    val platform: String,
    val osInfo: String,
    val arch: String,
    val audioEngineStatus: String,
    val trackCount: Int,
    val offlineTrackCount: Int,
    val extraLines: List<String> = emptyList()
)

object DiagnosticsBundleBuilder {

    const val GITHUB_NEW_ISSUE_BASE = "https://github.com/xardlin/TuneArk/issues/new"
    const val MAX_ISSUE_URL_CHARS = 1800

    fun buildSummaryText(
        env: DiagnosticsEnvironment,
        recentLogs: List<String>,
        lastCrash: String?
    ): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val raw = buildString {
            appendLine("=== TuneArk Diagnostics Summary ===")
            appendLine("Timestamp: $ts")
            appendLine("Version: ${env.appVersion}")
            appendLine("Platform: ${env.platform}")
            appendLine("OS: ${env.osInfo} (${env.arch})")
            appendLine("Audio Engine: ${env.audioEngineStatus}")
            appendLine("Library: ${env.trackCount} tracks (${env.offlineTrackCount} offline)")
            env.extraLines.forEach { appendLine(it) }
            if (!lastCrash.isNullOrBlank()) {
                appendLine()
                appendLine("=== Last Crash ===")
                appendLine(lastCrash.lines().take(20).joinToString("\n"))
            }
            if (recentLogs.isNotEmpty()) {
                appendLine()
                appendLine("=== Recent Events (${recentLogs.size}) ===")
                recentLogs.takeLast(40).forEach { appendLine(it) }
            }
        }
        return LogSanitizer.sanitize(raw).trim()
    }

    fun buildGitHubIssueUrl(
        env: DiagnosticsEnvironment,
        recentLogs: List<String>,
        lastCrash: String?
    ): String {
        val title = LogSanitizer.sanitize("Bug report: TuneArk ${env.appVersion} (${env.platform})")
        val encodedTitle = urlEncode(title)
        val prefix = "$GITHUB_NEW_ISSUE_BASE?title=$encodedTitle&body="
        val maxEncodedBody = (MAX_ISSUE_URL_CHARS - prefix.length).coerceAtLeast(200)

        val rawBody = buildString {
            appendLine("### Описание проблемы")
            appendLine("Опишите шаги воспроизведения. При необходимости прикрепите файл `tuneark-diagnostics-*.zip`.")
            appendLine()
            appendLine("### Окружение")
            appendLine("- Версия: `${env.appVersion}`")
            appendLine("- Платформа: `${env.platform}` • `${env.osInfo}` (`${env.arch}`)")
            appendLine("- Аудиодвижок: `${env.audioEngineStatus.take(120)}`")
            appendLine("- Медиатека: ${env.trackCount} треков (${env.offlineTrackCount} офлайн)")
            if (!lastCrash.isNullOrBlank()) {
                appendLine()
                appendLine("### Последний сбой")
                appendLine("```")
                appendLine(lastCrash.lines().take(6).joinToString("\n"))
                appendLine("```")
            }
            if (recentLogs.isNotEmpty()) {
                appendLine()
                appendLine("### Последние события")
                appendLine("```")
                recentLogs.takeLast(12).forEach { appendLine(it.take(120)) }
                appendLine("```")
            }
        }
        var cleanBody = LogSanitizer.sanitize(rawBody)
        var encodedBody = urlEncode(cleanBody)
        while (encodedBody.length > maxEncodedBody && cleanBody.length > 80) {
            val cut = (cleanBody.length * 0.78).toInt().coerceAtLeast(60)
            cleanBody = cleanBody.take(cut) + "\n...(truncated)"
            encodedBody = urlEncode(cleanBody)
        }
        if (encodedBody.length > maxEncodedBody) {
            encodedBody = encodedBody.take(maxEncodedBody).substringBeforeLast('%')
        }
        return prefix + encodedBody
    }

    fun exportZipBundle(
        targetZipFile: File,
        env: DiagnosticsEnvironment,
        sink: RollingFileLogSink?,
        inMemoryLogs: List<String> = DiagnosticsLog.logs.value.asReversed()
    ): File {
        targetZipFile.parentFile?.mkdirs()
        val lastCrash = sink?.readLastCrash()
        val recent = (sink?.readRecentLines(60).orEmpty().ifEmpty { inMemoryLogs }).takeLast(60)
        val summary = buildSummaryText(env, recent, lastCrash)
        val snapshots = sink?.readSnapshotBytes().orEmpty()

        val tmp = File(targetZipFile.parentFile, targetZipFile.name + ".tmp")
        try {
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                zos.putNextEntry(ZipEntry("diagnostics_summary.txt"))
                zos.write(summary.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()

                if (snapshots.isEmpty() && inMemoryLogs.isNotEmpty()) {
                    zos.putNextEntry(ZipEntry("tuneark_memory.log"))
                    val memText = inMemoryLogs.joinToString("\n") { LogSanitizer.sanitize(it) }
                    zos.write(memText.toByteArray(StandardCharsets.UTF_8))
                    zos.closeEntry()
                } else {
                    snapshots.forEach { (name, bytes) ->
                        zos.putNextEntry(ZipEntry(name))
                        zos.write(bytes)
                        zos.closeEntry()
                    }
                }
            }
            if (targetZipFile.exists()) targetZipFile.delete()
            if (!tmp.renameTo(targetZipFile)) {
                tmp.copyTo(targetZipFile, overwrite = true)
                tmp.delete()
            }
            return targetZipFile
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    fun pruneOldBundles(dir: File, maxKeep: Int = 5) {
        runCatching {
            val zips = dir.listFiles { f -> f.isFile && f.name.startsWith("tuneark-diagnostics-") && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            zips.drop(maxKeep).forEach { runCatching { it.delete() } }
        }
    }

    fun defaultBundleFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "tuneark-diagnostics-$ts.zip"
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
