package com.savewave.app.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ServiceProbeResult(
    val name: String,
    val ok: Boolean,
    val code: Int,
    val latencyMs: Long,
    val detail: String
)

data class NetworkDiagnosticsReport(
    val exitIp: String?,
    val probes: List<ServiceProbeResult>,
    val checkedAtMs: Long = System.currentTimeMillis()
)

object DiagnosticsLog {
    private const val MAX_ENTRIES = 120
    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val shortFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    var fileSink: RollingFileLogSink? = null
        private set

    fun attachFileSink(logDir: File, maxFileBytes: Long = 2L * 1024L * 1024L): RollingFileLogSink {
        val sink = RollingFileLogSink(logDir, maxFileBytes)
        fileSink = sink
        return sink
    }

    fun record(tag: String, message: String) {
        val scrubbed = LogSanitizer.sanitize(message.trim()).take(320)
        val now = Date()
        val shortLine: String
        val fullLine: String
        synchronized(lock) {
            shortLine = "${shortFmt.format(now)} [$tag] $scrubbed"
            fullLine = "${fullFmt.format(now)} [$tag] $scrubbed"
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(shortLine)
            _logs.value = entries.toList().asReversed()
        }
        val flush = tag.equals("ERROR", true) || tag.equals("CRASH", true) || tag.equals("MPV", true)
        fileSink?.appendLine(fullLine, immediateFlush = flush)
    }

    fun recordError(tag: String, message: String, throwable: Throwable? = null) {
        val errDetail = throwable?.let { " | ${it.javaClass.simpleName}: ${it.message.orEmpty()}" }.orEmpty()
        record(tag, "$message$errDetail")
        if (throwable != null) {
            val trace = LogSanitizer.sanitizeThrowable(throwable, maxLines = 18)
            fileSink?.appendLine(trace, immediateFlush = true)
        }
    }

    fun recentChronological(maxLines: Int = 50): List<String> = synchronized(lock) {
        entries.toList().takeLast(maxLines)
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            _logs.value = emptyList()
        }
        fileSink?.clearFiles()
    }
}

object NetworkDiagnostics {
    private val json = Json { ignoreUnknownKeys = true }
    private val PROBE_TARGETS = listOf(
        "ВК" to "https://vk.com/",
        "Яндекс Музыка" to "https://music.yandex.ru/",
        "YouTube" to "https://www.youtube.com/generate_204",
        "SoundCloud" to "https://soundcloud.com/",
        "LRCLIB" to "https://lrclib.net/"
    )

    suspend fun runDiagnostics(client: OkHttpClient): NetworkDiagnosticsReport = withContext(Dispatchers.IO) {
        val probeClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()

        val exitIp = runCatching {
            val req = Request.Builder()
                .url("https://api.ipify.org?format=json")
                .header("User-Agent", "TuneArk-Diagnostics/1.0")
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else json.parseToJsonElement(resp.body?.string().orEmpty())
                    .jsonObject["ip"]?.jsonPrimitive?.content
            }
        }.getOrNull()

        val results = PROBE_TARGETS.map { (name, url) ->
            val t0 = System.currentTimeMillis()
            try {
                if (!UrlSafety.isSafePublicHttpsUrl(url, vkHostsOnly = false)) {
                    ServiceProbeResult(name, false, 0, 0, "Blocked URL")
                } else {
                    val req = Request.Builder()
                        .url(url)
                        .head()
                        .header("User-Agent", "TuneArk-Diagnostics/1.0")
                        .build()
                    probeClient.newCall(req).execute().use { resp ->
                        val dt = System.currentTimeMillis() - t0
                        val ok = resp.code in 200..399
                        ServiceProbeResult(name, ok, resp.code, dt, if (ok) "OK (${resp.code})" else "HTTP ${resp.code}")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val dt = System.currentTimeMillis() - t0
                val err = t.javaClass.simpleName + ": " + (t.message?.take(60) ?: "сбой")
                DiagnosticsLog.record("PROBE", "$name -> $err")
                ServiceProbeResult(name, false, 0, dt, err)
            }
        }
        NetworkDiagnosticsReport(exitIp = exitIp, probes = results)
    }
}
