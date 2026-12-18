package com.savewave.app.network

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe rotating file log sink (`tuneark.log` + `tuneark.log.1`, default 2 MB each = 4 MB cap)
 * plus a bounded single-file crash marker (`last_crash.txt`).
 */
class RollingFileLogSink(
    val logDir: File,
    private val maxFileBytes: Long = 2L * 1024L * 1024L
) {
    private val lock = Any()
    val activeLogFile: File = File(logDir, "tuneark.log")
    val backupLogFile: File = File(logDir, "tuneark.log.1")
    val lastCrashFile: File = File(logDir, "last_crash.txt")

    fun appendLine(sanitizedLine: String, immediateFlush: Boolean = false) {
        synchronized(lock) {
            runCatching {
                logDir.mkdirs()
                val bytes = (sanitizedLine + "\n").toByteArray(StandardCharsets.UTF_8)
                if (activeLogFile.isFile && activeLogFile.length() + bytes.size > maxFileBytes) {
                    rotateLocked()
                }
                FileOutputStream(activeLogFile, true).use { out ->
                    out.write(bytes)
                    if (immediateFlush) {
                        out.flush()
                        runCatching { out.fd.sync() }
                    }
                }
            }
        }
    }

    fun writeCrashReport(sanitizedReport: String) {
        synchronized(lock) {
            runCatching {
                logDir.mkdirs()
                val capped = sanitizedReport.take(32_768)
                FileOutputStream(lastCrashFile, false).use { out ->
                    out.write(capped.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    runCatching { out.fd.sync() }
                }
            }
        }
    }

    fun readLastCrash(): String? = synchronized(lock) {
        runCatching {
            if (lastCrashFile.isFile) LogSanitizer.sanitize(lastCrashFile.readText(StandardCharsets.UTF_8)).trim().takeIf { it.isNotBlank() }
            else null
        }.getOrNull()
    }

    fun readSnapshotBytes(): Map<String, ByteArray> = synchronized(lock) {
        val out = LinkedHashMap<String, ByteArray>()
        for (f in listOf(activeLogFile, backupLogFile, lastCrashFile)) {
            if (f.isFile && f.length() > 0L) {
                runCatching {
                    val raw = f.readText(StandardCharsets.UTF_8)
                    val clean = LogSanitizer.sanitize(raw)
                    out[f.name] = clean.toByteArray(StandardCharsets.UTF_8)
                }
            }
        }
        out
    }

    fun readRecentLines(maxLines: Int = 80): List<String> = synchronized(lock) {
        if (!activeLogFile.isFile) return@synchronized emptyList()
        runCatching {
            val text = activeLogFile.readText(StandardCharsets.UTF_8)
            text.lineSequence().filter { it.isNotBlank() }.toList().takeLast(maxLines).map(LogSanitizer::sanitize)
        }.getOrDefault(emptyList())
    }

    fun clearFiles() {
        synchronized(lock) {
            runCatching { if (activeLogFile.exists()) activeLogFile.delete() }
            runCatching { if (backupLogFile.exists()) backupLogFile.delete() }
            runCatching { if (lastCrashFile.exists()) lastCrashFile.delete() }
        }
    }

    private fun rotateLocked() {
        runCatching {
            if (backupLogFile.exists()) backupLogFile.delete()
            if (activeLogFile.exists() && !activeLogFile.renameTo(backupLogFile)) {
                activeLogFile.copyTo(backupLogFile, overwrite = true)
                activeLogFile.delete()
            }
        }
    }
}

object CrashHandlerInstaller {
    private val installed = AtomicBoolean(false)

    fun install(
        sink: RollingFileLogSink,
        appInfoProvider: () -> String
    ) {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val header = LogSanitizer.sanitize(appInfoProvider())
                val stack = LogSanitizer.sanitizeThrowable(throwable, maxLines = 48)
                val report = buildString {
                    appendLine("TuneArk Crash Report ($ts)")
                    appendLine("Thread: ${thread.name}")
                    appendLine(header)
                    appendLine("---")
                    appendLine(stack)
                }
                sink.writeCrashReport(report)
                sink.appendLine("$ts [CRASH] ${LogSanitizer.sanitize(throwable.javaClass.simpleName + ": " + (throwable.message ?: ""))}", immediateFlush = true)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
