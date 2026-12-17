package com.savewave.app.vpn

import android.app.Application
import com.savewave.app.data.AtomicFiles
import com.savewave.app.data.TrackStore
import com.savewave.app.model.ProxyConfig
import go.Seq
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class VpnStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    FAILED
}

data class VpnRuntimeState(
    val status: VpnStatus = VpnStatus.IDLE,
    val activeNodeIndex: Int = 0,
    val activeNodeName: String = "",
    val activePort: Int = 0,
    val nodes: List<String> = emptyList(),
    val lastError: String? = null
)

class BuiltInVpnManager(
    private val app: Application,
    private val store: TrackStore
) {
    private val opMutex = Mutex()
    private val xrayDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TuneArk-Xray").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val subCacheFile = File(app.filesDir, "vpn_subscription_cache.json")
    private val _state = MutableStateFlow(VpnRuntimeState())
    val state: StateFlow<VpnRuntimeState> = _state.asStateFlow()

    @Volatile
    var activeSocksPort: Int = 0
        private set

    @Volatile
    private var lastFullFailureMs: Long = 0L

    @Volatile
    private var coreInitialized = false

    private var controller: CoreController? = null

    init {
        val initialNodes = runCatching { loadProfiles().map { it.remarks } }.getOrDefault(emptyList())
        _state.value = _state.value.copy(
            activeNodeIndex = store.state.value.proxy.selectedNodeIndex,
            nodes = initialNodes
        )
    }

    @Synchronized
    private fun ensureController(): CoreController {
        if (!coreInitialized) {
            Seq.setContext(app)
            Libv2ray.initCoreEnv(app.filesDir.absolutePath, "")
            coreInitialized = true
        }
        val existing = controller
        if (existing != null) return existing
        val created = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun onEmitStatus(p0: Long, p1: String?): Long = 0L
            override fun startup(): Long = 0L
            override fun shutdown(): Long = 0L
        })
        controller = created
        return created
    }

    fun isRunning(): Boolean = activeSocksPort in 1..65535 && (controller?.isRunning == true)

    suspend fun ensureConnectedForAutoFallback(): Boolean {
        if (isRunning()) return true
        val now = System.currentTimeMillis()
        if (now - lastFullFailureMs < 25_000L) return false
        return connect(store.state.value.proxy.selectedNodeIndex)
    }

    suspend fun connect(preferredIndex: Int = store.state.value.proxy.selectedNodeIndex): Boolean =
        opMutex.withLock {
            if (isRunning()) return true
            val profiles = loadProfiles()
            if (profiles.isEmpty()) {
                _state.value = _state.value.copy(status = VpnStatus.FAILED, lastError = "Нет серверов VPN")
                lastFullFailureMs = System.currentTimeMillis()
                return false
            }
            val names = profiles.map { it.remarks }
            val candidates = (listOf(preferredIndex) + profiles.indices.toList())
                .filter { it in profiles.indices }
                .distinct()
                .take(6)

            val ctrl = ensureController()
            var lastErr = "Не удалось подключиться к серверу"
            for (idx in candidates) {
                val profile = profiles[idx]
                _state.value = VpnRuntimeState(
                    status = VpnStatus.CONNECTING,
                    activeNodeIndex = idx,
                    activeNodeName = profile.remarks,
                    activePort = 0,
                    nodes = names,
                    lastError = null
                )
                val port = allocateFreeLocalPort() ?: continue
                val configJson = XrayConfigSanitizer.renderConfigForPort(profile, port)
                val started = withContext(xrayDispatcher) {
                    runCatching {
                        if (ctrl.isRunning) ctrl.stopLoop()
                        ctrl.startLoop(configJson, 0)
                    }
                }
                if (started.isFailure) {
                    lastErr = started.exceptionOrNull()?.message ?: lastErr
                    continue
                }
                val ok = try {
                    probePortAndTunnel(ctrl, port)
                } catch (ce: CancellationException) {
                    withContext(NonCancellable + xrayDispatcher) {
                        runCatching { if (ctrl.isRunning) ctrl.stopLoop() }
                    }
                    activeSocksPort = 0
                    _state.value = _state.value.copy(status = VpnStatus.IDLE, activeNodeName = "", activePort = 0)
                    throw ce
                }
                if (ok) {
                    activeSocksPort = port
                    lastFullFailureMs = 0L
                    _state.value = VpnRuntimeState(
                        status = VpnStatus.CONNECTED,
                        activeNodeIndex = idx,
                        activeNodeName = profile.remarks,
                        activePort = port,
                        nodes = names,
                        lastError = null
                    )
                    return true
                } else {
                    lastErr = "Таймаут узла «${profile.remarks}»"
                    withContext(xrayDispatcher) { runCatching { if (ctrl.isRunning) ctrl.stopLoop() } }
                }
            }
            activeSocksPort = 0
            lastFullFailureMs = System.currentTimeMillis()
            _state.value = VpnRuntimeState(
                status = VpnStatus.FAILED,
                activeNodeIndex = preferredIndex.coerceIn(0, (names.size - 1).coerceAtLeast(0)),
                activeNodeName = "",
                activePort = 0,
                nodes = names,
                lastError = lastErr
            )
            return false
        }

    suspend fun stop() {
        opMutex.withLock {
            activeSocksPort = 0
            val ctrl = controller
            if (ctrl != null) {
                withContext(NonCancellable + xrayDispatcher) { runCatching { if (ctrl.isRunning) ctrl.stopLoop() } }
            }
            val names = _state.value.nodes
            _state.value = VpnRuntimeState(
                status = VpnStatus.IDLE,
                activeNodeIndex = store.state.value.proxy.selectedNodeIndex,
                nodes = names
            )
        }
    }

    suspend fun switchNode(index: Int, reconnectIfActive: Boolean): Boolean {
        val wasRunning = isRunning()
        stop()
        store.updateProxyConfig { it.copy(selectedNodeIndex = index) }
        return if (wasRunning || reconnectIfActive) connect(index) else true
    }

    suspend fun refreshSubscription(httpClient: OkHttpClient): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val cfgUrl = store.state.value.proxy.subscriptionUrl.trim()
                .ifBlank { ProxyConfig.DEFAULT_SUBSCRIPTION_URL }
            val urls = listOf(cfgUrl, ProxyConfig.FALLBACK_SUBSCRIPTION_URL).distinct()
            var fetchedProfiles: List<VpnProfileEntry> = emptyList()
            var lastErr: String? = null
            for (u in urls) {
                if (!u.startsWith("https://", ignoreCase = true)) continue
                val res = runCatching {
                    val req = Request.Builder().url(u).header("User-Agent", "v2rayNG/1.9.10").build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body?.string().orEmpty()
                        require(body.length in 64..5_000_000) { "Некорректный размер подписки" }
                        body
                    }
                }
                val txt = res.getOrNull()
                if (!txt.isNullOrBlank()) {
                    val parsed = XrayConfigSanitizer.parseSubscriptionProfiles(txt)
                    if (parsed.isNotEmpty()) {
                        fetchedProfiles = parsed
                        break
                    } else {
                        lastErr = "Подписка не содержит поддерживаемых профилей"
                    }
                } else {
                    lastErr = res.exceptionOrNull()?.message
                }
            }
            require(fetchedProfiles.isNotEmpty()) { lastErr ?: "Не удалось загрузить подписку" }
            val cachedList = fetchedProfiles.take(16)
            val compactJson = XrayConfigSanitizer.serializeCache(cachedList)
            AtomicFiles.writeTextAtomic(subCacheFile, compactJson, sync = false)
            _state.value = _state.value.copy(nodes = cachedList.map { it.remarks })
            Result.success(fetchedProfiles.size)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun loadProfiles(): List<VpnProfileEntry> {
        if (subCacheFile.isFile) {
            val cached = runCatching {
                XrayConfigSanitizer.parseSubscriptionProfiles(subCacheFile.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
            if (cached.isNotEmpty()) return cached
        }
        val seedJson = runCatching {
            app.assets.open("vpn_seed.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
        return XrayConfigSanitizer.parseSubscriptionProfiles(seedJson)
    }

    private fun allocateFreeLocalPort(): Int? = runCatching {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }.getOrNull()

    private suspend fun probePortAndTunnel(ctrl: CoreController, port: Int): Boolean = withContext(Dispatchers.IO) {
        var tcpReady = false
        for (attempt in 0 until 40) {
            if (!ctrl.isRunning) return@withContext false
            val connected = runCatching {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress("127.0.0.1", port), 200)
                }
            }.isSuccess
            if (connected) {
                tcpReady = true
                break
            }
            delay(80L)
        }
        if (!tcpReady) return@withContext false

        val probeClient = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            for (probeUrl in listOf("https://www.gstatic.com/generate_204", "https://cp.cloudflare.com/generate_204")) {
                val ok = runCatching {
                    val req = Request.Builder().url(probeUrl).header("User-Agent", "TuneArk/1.0").build()
                    probeClient.newCall(req).execute().use { it.isSuccessful || it.code in 200..399 }
                }.getOrDefault(false)
                if (ok) return@withContext true
            }
            false
        } finally {
            probeClient.dispatcher.executorService.shutdown()
            probeClient.connectionPool.evictAll()
        }
    }

    companion object {
        fun isNetworkOrBlockError(err: Throwable?): Boolean {
            if (err == null) return true
            val msg = generateSequence(err) { it.cause }
                .mapNotNull { it.message?.lowercase() }
                .joinToString(" | ")
            val cls = err::class.java.simpleName.lowercase()
            return cls.contains("timeout") || cls.contains("connect") || cls.contains("unknownhost") ||
                cls.contains("ssl") || cls.contains("socket") || cls.contains("extraction") ||
                msg.contains("timeout") || msg.contains("таймаут") || msg.contains("timed out") ||
                msg.contains("http 403") || msg.contains("http 429") || msg.contains("http 451") ||
                msg.contains("reset") || msg.contains("eof") || msg.contains("failed to connect") ||
                msg.contains("unavailable") || msg.contains("недоступ") || msg.contains("нет доступ") ||
                msg.contains("не получен")
        }
    }
}
