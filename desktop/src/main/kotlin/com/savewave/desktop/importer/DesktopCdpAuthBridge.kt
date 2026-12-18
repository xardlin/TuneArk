package com.savewave.desktop.importer

import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.network.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class VkCdpExtractResult(
    val rawJson: String,
    val cookieHeader: String
)

/**
 * Automates in-app-style VK and Yandex Music sign-in on Desktop (Windows/macOS/Linux)
 * by launching the user's installed Chromium-based browser (Edge/Chrome/Brave/Chromium)
 * in clean `--app` popup mode with an isolated temp profile and loopback-only CDP WebSocket.
 * Captures Yandex OAuth tokens and runs the shared `:core` VK audio extractor automatically —
 * zero manual token/URL copy-pasting required.
 */
object DesktopCdpAuthBridge {

    private val json = Json { ignoreUnknownKeys = true }
    private val cdpHttp = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    fun findChromiumBinary(osName: String = System.getProperty("os.name").orEmpty()): File? {
        val os = osName.lowercase(Locale.US)
        val candidates: List<File> = when {
            os.contains("win") -> {
                val pf86 = System.getenv("ProgramFiles(x86)").orEmpty()
                val pf = System.getenv("ProgramFiles").orEmpty()
                val local = System.getenv("LOCALAPPDATA").orEmpty()
                listOfNotNull(
                    pf86.takeIf { it.isNotBlank() }?.let { File(it, "Microsoft/Edge/Application/msedge.exe") },
                    pf.takeIf { it.isNotBlank() }?.let { File(it, "Microsoft/Edge/Application/msedge.exe") },
                    pf.takeIf { it.isNotBlank() }?.let { File(it, "Google/Chrome/Application/chrome.exe") },
                    pf86.takeIf { it.isNotBlank() }?.let { File(it, "Google/Chrome/Application/chrome.exe") },
                    local.takeIf { it.isNotBlank() }?.let { File(it, "Google/Chrome/Application/chrome.exe") },
                    pf.takeIf { it.isNotBlank() }?.let { File(it, "BraveSoftware/Brave-Browser/Application/brave.exe") },
                    local.takeIf { it.isNotBlank() }?.let { File(it, "Chromium/Application/chrome.exe") }
                )
            }
            os.contains("mac") -> listOf(
                File("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"),
                File("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"),
                File("/Applications/Brave Browser.app/Contents/MacOS/Brave Browser"),
                File("/Applications/Chromium.app/Contents/MacOS/Chromium")
            )
            else -> {
                val pathDirs = System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }
                val names = listOf("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge", "brave-browser")
                pathDirs.flatMap { dir -> names.map { n -> File(dir, n) } }
            }
        }
        return candidates.firstOrNull { it.isFile && it.canExecute() }
    }

    fun savedAuthProfileDir(dataDir: File): File = File(dataDir, "auth_profile")

    fun hasSavedAuthSession(dataDir: File): Boolean {
        val dir = savedAuthProfileDir(dataDir)
        val candidates = listOf(
            File(dir, "Default/Network/Cookies"),
            File(dir, "Default/Cookies")
        )
        return candidates.any { it.isFile && it.length() > 0L }
    }

    fun clearSavedAuthProfile(dataDir: File): Boolean =
        runCatching { savedAuthProfileDir(dataDir).deleteRecursively() }.getOrDefault(false)

    private fun prepareRestrictedProfileDir(dataDir: File): File {
        val dir = savedAuthProfileDir(dataDir).apply { mkdirs() }
        runCatching {
            dir.setReadable(false, false)
            dir.setWritable(false, false)
            dir.setExecutable(false, false)
            dir.setReadable(true, true)
            dir.setWritable(true, true)
            dir.setExecutable(true, true)
        }
        return dir
    }

    suspend fun loginYandexMusicAuto(
        dataDir: File,
        onStatus: (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        val browser = findChromiumBinary()
            ?: return@withContext Result.failure(IllegalStateException("Не найден браузер Edge/Chrome/Chromium для автовхода"))
        val port = allocateLoopbackPort()
        val profileDir = prepareRestrictedProfileDir(dataDir)
        DiagnosticsLog.record("AUTH_YM", "Launching TuneArk auth window (${browser.name})")
        val proc = launchAppBrowser(browser, DesktopPlaylistImporter.YANDEX_OAUTH_URL, port, profileDir)
        var session: CdpPageSession? = null
        try {
            onStatus("Открыто окно входа Яндекс Музыки (сессия сохраняется после первого входа)…")
            val wsUrl = waitForPageWsUrl(port, proc)
                ?: error("Не удалось подключиться к окну браузера")
            session = CdpPageSession(wsUrl).also { it.connect() }
            session.call("Page.enable")
            session.call("Runtime.enable")

            val deadline = System.currentTimeMillis() + 5L * 60_000L
            while (System.currentTimeMillis() < deadline) {
                currentCoroutineContext().ensureActive()
                if (!proc.isAlive) error("Окно входа было закрыто")

                // 1) Check full location.href (includes #access_token=... fragment)
                val href = session.evalString("window.location.href")
                if (!href.isNullOrBlank() && href.contains("access_token=", ignoreCase = true)) {
                    val tok = DesktopPlaylistImporter.extractYandexOAuthToken(href)
                    if (!tok.isNullOrBlank()) {
                        onStatus("Токен Яндекс Музыки получен автоматически!")
                        return@withContext Result.success(tok)
                    }
                }
                // 2) Also scan /json/list in case auth completed in a popup/new tab
                val allUrls = fetchAllPageUrls(port)
                for (u in allUrls) {
                    if (u.contains("access_token=", ignoreCase = true)) {
                        val tok = DesktopPlaylistImporter.extractYandexOAuthToken(u)
                        if (!tok.isNullOrBlank()) {
                            onStatus("Токен Яндекс Музыки получен автоматически!")
                            return@withContext Result.success(tok)
                        }
                    }
                }
                delay(350L)
            }
            error("Превышено время ожидания входа (5 мин)")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            gracefulCloseBrowser(session, proc)
        }
    }

    suspend fun loginVkAndExtractAuto(
        dataDir: File,
        onStatus: (String) -> Unit = {}
    ): Result<VkCdpExtractResult> = withContext(Dispatchers.IO) {
        val browser = findChromiumBinary()
            ?: return@withContext Result.failure(IllegalStateException("Не найден браузер Edge/Chrome/Chromium для автовхода"))
        val port = allocateLoopbackPort()
        val profileDir = prepareRestrictedProfileDir(dataDir)
        DiagnosticsLog.record("AUTH_VK", "Launching TuneArk VK auth window (${browser.name}, savedSession=${hasSavedAuthSession(dataDir)})")
        val proc = launchAppBrowser(browser, VkPlaylistImporter.LOGIN_ENTRY_URL, port, profileDir)
        var session: CdpPageSession? = null
        try {
            onStatus("Открыто окно входа ВКонтакте (после первого входа сессия сохранится)…")
            val wsUrl = waitForPageWsUrl(port, proc)
                ?: error("Не удалось подключиться к окну браузера")
            session = CdpPageSession(wsUrl).also { it.connect() }
            session.call("Page.enable")
            session.call("Network.enable")
            session.call("Runtime.enable")

            // Phase 1: Wait until VK auth cookies (remixsid / remixnsid) appear
            var cookieHeader = ""
            val authDeadline = System.currentTimeMillis() + 5L * 60_000L
            while (System.currentTimeMillis() < authDeadline) {
                currentCoroutineContext().ensureActive()
                if (!proc.isAlive) error("Окно входа ВК было закрыто")

                cookieHeader = fetchVkCookieHeader(session)
                if (VkPlaylistImporter.hasVkAuthCookie(cookieHeader)) {
                    break
                }
                delay(650L)
            }
            if (!VkPlaylistImporter.hasVkAuthCookie(cookieHeader)) {
                error("Превышено время ожидания входа в ВК")
            }

            // Phase 2: Navigate to VK Audio library & wait for page load
            onStatus("Вход в ВК выполнен! Открываем ваши аудиозаписи…")
            val curHref = session.evalString("window.location.href").orEmpty()
            if (!curHref.contains("/audio", ignoreCase = true) || curHref.contains("id.vk.", ignoreCase = true)) {
                session.call(
                    "Page.navigate",
                    buildJsonObject { put("url", JsonPrimitive(VkPlaylistImporter.AUDIO_LIBRARY_URL)) }
                )
            }
            // Wait until document is ready on vk.com/vk.ru
            for (i in 0 until 25) {
                currentCoroutineContext().ensureActive()
                delay(350L)
                val ready = session.evalString("document.readyState")
                val loc = session.evalString("window.location.href").orEmpty()
                if (ready == "complete" && (loc.contains("vk.com", true) || loc.contains("vk.ru", true)) && !loc.contains("id.vk.", true)) {
                    break
                }
            }
            delay(1200L)

            // Phase 3: Run shared :core VK extractor JS & poll until done
            onStatus("Собираем ваши аудиозаписи и плейлисты ВК…")
            session.call(
                "Runtime.evaluate",
                buildJsonObject {
                    put("expression", JsonPrimitive(VkPlaylistImporter.WEBVIEW_START_EXTRACT_JS))
                    put("returnByValue", JsonPrimitive(false))
                }
            )
            val extractDeadline = System.currentTimeMillis() + 60_000L
            while (System.currentTimeMillis() < extractDeadline) {
                currentCoroutineContext().ensureActive()
                if (!proc.isAlive) error("Окно браузера было закрыто до завершения сбора треков")
                val rawPoll = session.evalString(VkPlaylistImporter.WEBVIEW_POLL_EXTRACT_JS)
                val parsed = parseVkPollResult(rawPoll)
                if (parsed != null) {
                    val finalCookies = fetchVkCookieHeader(session).ifBlank { cookieHeader }
                    onStatus("Аудиозаписи ВК собраны!")
                    return@withContext Result.success(VkCdpExtractResult(parsed, finalCookies))
                }
                delay(550L)
            }
            error("Не удалось дождаться завершения сбора треков ВК")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            gracefulCloseBrowser(session, proc)
        }
    }

    private fun allocateLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    private fun launchAppBrowser(browser: File, url: String, port: Int, profileDir: File): Process {
        val args = listOf(
            browser.absolutePath,
            "--app=$url",
            "--window-size=540,780",
            "--remote-debugging-address=127.0.0.1",
            "--remote-debugging-port=$port",
            "--remote-allow-origins=http://127.0.0.1:$port",
            "--user-data-dir=${profileDir.absolutePath}",
            "--profile-directory=Default",
            "--no-first-run",
            "--no-default-browser-check",
            "--disable-features=Translate"
        )
        return ProcessBuilder(args).redirectErrorStream(true).start().also { p ->
            // Drain process stdout/stderr so pipes never fill
            Thread({ runCatching { p.inputStream.bufferedReader().useLines { it.forEach {} } } }, "TuneArk-CdpProcDrain")
                .apply { isDaemon = true; start() }
        }
    }

    private suspend fun waitForPageWsUrl(port: Int, proc: Process): String? {
        for (i in 0 until 45) {
            currentCoroutineContext().ensureActive()
            if (!proc.isAlive) return null
            val ws = runCatching {
                val req = Request.Builder().url("http://127.0.0.1:$port/json/list").get().build()
                cdpHttp.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    parseCdpPageWsUrl(r.body?.string().orEmpty())
                }
            }.getOrNull()
            if (!ws.isNullOrBlank()) return ws
            delay(250L)
        }
        return null
    }

    private fun fetchAllPageUrls(port: Int): List<String> = runCatching {
        val req = Request.Builder().url("http://127.0.0.1:$port/json/list").get().build()
        cdpHttp.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use emptyList()
            val arr = json.parseToJsonElement(r.body?.string().orEmpty()).jsonArray
            arr.mapNotNull { el -> (el as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
        }
    }.getOrDefault(emptyList())

    private suspend fun fetchVkCookieHeader(session: CdpPageSession): String {
        val res = session.call(
            "Network.getCookies",
            buildJsonObject {
                put(
                    "urls",
                    kotlinx.serialization.json.buildJsonArray {
                        add(JsonPrimitive("https://vk.com"))
                        add(JsonPrimitive("https://m.vk.com"))
                        add(JsonPrimitive("https://vk.ru"))
                        add(JsonPrimitive("https://m.vk.ru"))
                        add(JsonPrimitive("https://id.vk.com"))
                    }
                )
            }
        ) ?: return ""
        val cookies = res["cookies"]?.jsonArray ?: return ""
        return cookies.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val n = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val v = obj["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            "$n=$v"
        }.distinct().joinToString("; ")
    }

    private suspend fun gracefulCloseBrowser(session: CdpPageSession?, proc: Process) {
        // Ask Chromium to shut down cleanly via CDP so NetworkService flushes SQLite cookies to auth_profile
        runCatching {
            if (session != null && proc.isAlive) {
                session.call("Browser.close")
            }
        }
        runCatching { session?.close() }
        terminateBrowser(proc)
    }

    private fun terminateBrowser(proc: Process) {
        runCatching {
            if (proc.isAlive && proc.waitFor(3500L, TimeUnit.MILLISECONDS)) {
                return
            }
            if (proc.isAlive) {
                proc.destroy()
                if (proc.waitFor(1200L, TimeUnit.MILLISECONDS)) {
                    return
                }
            }
            proc.descendants().forEach { child -> runCatching { child.destroyForcibly() } }
            proc.destroyForcibly()
            proc.waitFor(800L, TimeUnit.MILLISECONDS)
        }
    }

    internal fun parseCdpPageWsUrl(rawJson: String): String? = runCatching {
        val arr = json.parseToJsonElement(rawJson).jsonArray
        val pages = arr.mapNotNull { it as? JsonObject }.filter {
            it["type"]?.jsonPrimitive?.contentOrNull == "page" &&
                !it["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
        }
        val preferred = pages.firstOrNull {
            val u = it["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            !u.startsWith("devtools://") && !u.startsWith("chrome-extension://")
        } ?: pages.firstOrNull()
        preferred?.get("webSocketDebuggerUrl")?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    internal fun parseVkPollResult(rawPollJson: String?): String? {
        if (rawPollJson.isNullOrBlank()) return null
        return runCatching {
            val obj = json.parseToJsonElement(rawPollJson).jsonObject
            val done = obj["done"]?.jsonPrimitive?.booleanOrNull == true
            if (!done) null else obj["json"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
    }

    private class CdpPageSession(private val wsUrl: String) {
        private val idSeq = AtomicInteger(1)
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject?>>()
        private val opened = CompletableDeferred<Unit>()
        @Volatile private var ws: WebSocket? = null

        suspend fun connect() {
            val req = Request.Builder().url(wsUrl).build()
            ws = cdpHttp.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching {
                        val obj = json.parseToJsonElement(text).jsonObject
                        val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return
                        val res = obj["result"] as? JsonObject
                        pending.remove(id)?.complete(res)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!opened.isCompleted) opened.completeExceptionally(t)
                    pending.values.forEach { it.complete(null) }
                    pending.clear()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!opened.isCompleted) opened.completeExceptionally(IllegalStateException("CDP closed"))
                    pending.values.forEach { it.complete(null) }
                    pending.clear()
                }
            })
            withTimeoutOrNull(8_000L) { opened.await() } ?: error("Таймаут подключения к CDP")
        }

        suspend fun call(method: String, params: JsonObject? = null): JsonObject? {
            val socket = ws ?: return null
            val id = idSeq.getAndIncrement()
            val deferred = CompletableDeferred<JsonObject?>()
            pending[id] = deferred
            val payload = buildJsonObject {
                put("id", JsonPrimitive(id))
                put("method", JsonPrimitive(method))
                if (params != null) put("params", params)
            }.toString()
            if (!socket.send(payload)) {
                pending.remove(id)
                return null
            }
            return try {
                withTimeoutOrNull(10_000L) { deferred.await() }
            } finally {
                pending.remove(id)
            }
        }

        suspend fun evalString(js: String): String? {
            val res = call(
                "Runtime.evaluate",
                buildJsonObject {
                    put("expression", JsonPrimitive(js))
                    put("returnByValue", JsonPrimitive(true))
                }
            ) ?: return null
            val inner = res["result"] as? JsonObject ?: return null
            return inner["value"]?.jsonPrimitive?.contentOrNull
        }

        fun close() {
            runCatching { ws?.close(1000, "done") }
            ws = null
            pending.values.forEach { it.complete(null) }
            pending.clear()
        }
    }
}
