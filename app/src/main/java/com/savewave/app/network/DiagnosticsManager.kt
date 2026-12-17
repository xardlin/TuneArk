package com.savewave.app.network

import com.savewave.app.healer.AudioHealer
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
    private const val MAX_ENTRIES = 80
    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val SECRET_QUERY_RE = Regex(
        """(?i)(access_token|oauth_token|token|cookie|password|secret|auth|key)=[^&\s]+"""
    )

    fun record(tag: String, message: String) {
        val scrubbed = SECRET_QUERY_RE.replace(message.trim(), "$1=***")
            .take(220)
        synchronized(lock) {
            val line = "${fmt.format(Date())} [$tag] $scrubbed"
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(line)
            _logs.value = entries.toList().asReversed()
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            _logs.value = emptyList()
        }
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
                if (!AudioHealer.isSafePublicHttpsUrl(url, vkHostsOnly = false)) {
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
