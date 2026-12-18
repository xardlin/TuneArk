package com.savewave.app.ui.coordinators

import com.savewave.app.BuildConfig
import com.savewave.app.SaveWaveApp
import com.savewave.app.data.TrackStore
import com.savewave.app.healer.HealWorker
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.network.ApkDownloadProgress
import com.savewave.app.network.AppUpdater
import com.savewave.app.network.DiagnosticsBundleBuilder
import com.savewave.app.network.DiagnosticsEnvironment
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.network.NetworkDiagnostics
import com.savewave.app.network.NetworkDiagnosticsReport
import com.savewave.app.network.ReleaseUpdateInfo
import com.savewave.app.vpn.VpnRuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/** Coordinates built-in VPN, proxy checks, network diagnostics, and app self-updates. */
internal class NetworkAndUpdateCoordinator(
    private val app: SaveWaveApp,
    private val store: TrackStore,
    private val scope: CoroutineScope,
    private val onBusy: (String?) -> Unit,
    private val onBanner: (String) -> Unit
) {
    val vpnState: StateFlow<VpnRuntimeState> = app.vpnManager.state
    val diagnosticsLogs: StateFlow<List<String>> = DiagnosticsLog.logs

    private val _diagnosticsReport = MutableStateFlow<NetworkDiagnosticsReport?>(null)
    val diagnosticsReport: StateFlow<NetworkDiagnosticsReport?> = _diagnosticsReport.asStateFlow()

    private val _updateInfo = MutableStateFlow<ReleaseUpdateInfo?>(null)
    val updateInfo: StateFlow<ReleaseUpdateInfo?> = _updateInfo.asStateFlow()

    private val _dismissedUpdateVersion = MutableStateFlow<String?>(null)
    val dismissedUpdateVersion: StateFlow<String?> = _dismissedUpdateVersion.asStateFlow()

    private val _updateProgress = MutableStateFlow<ApkDownloadProgress?>(null)
    val updateProgress: StateFlow<ApkDownloadProgress?> = _updateProgress.asStateFlow()

    @Volatile
    private var activeUpdateJob: kotlinx.coroutines.Job? = null
    private val updateSeq = AtomicLong(0L)

    fun updateProxyConfig(proxy: ProxyConfig) {
        store.updateProxyConfig(proxy)
        scope.launch {
            when (proxy.mode) {
                ProxyMode.BUILTIN_ALWAYS -> app.vpnManager.connect(proxy.selectedNodeIndex)
                ProxyMode.BUILTIN_AUTO -> Unit
                else -> app.vpnManager.stop()
            }
        }
    }

    fun connectBuiltInVpn() {
        scope.launch {
            val ok = app.vpnManager.connect()
            onBanner(
                if (ok) "Встроенный VPN подключён: ${app.vpnManager.state.value.activeNodeName}"
                else app.vpnManager.state.value.lastError ?: "Не удалось подключить встроенный VPN"
            )
        }
    }

    fun disconnectBuiltInVpn() {
        scope.launch {
            app.vpnManager.stop()
            onBanner("Встроенный VPN отключён")
        }
    }

    fun selectVpnNode(index: Int) {
        scope.launch {
            val always = store.state.value.proxy.mode == ProxyMode.BUILTIN_ALWAYS
            val ok = app.vpnManager.switchNode(index, reconnectIfActive = always)
            if (ok && app.vpnManager.isRunning()) {
                onBanner("Сервер: ${app.vpnManager.state.value.activeNodeName}")
            }
        }
    }

    fun refreshVpnSubscription() {
        scope.launch {
            onBusy("Обновляем подписку VPN…")
            val res = app.vpnManager.refreshSubscription(app.httpClient)
            onBusy(null)
            res.onSuccess { cnt -> onBanner("Подписка обновлена: $cnt серверов") }
                .onFailure { err -> onBanner("Не удалось обновить подписку: ${err.message}") }
        }
    }

    fun testProxyConnection(host: String, port: Int) {
        scope.launch {
            val cleanHost = host.trim()
            if (cleanHost.isBlank() || port !in 1..65535) {
                onBanner("Укажите корректный хост и порт (1..65535)")
                return@launch
            }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    Socket().use { s -> s.connect(InetSocketAddress(cleanHost, port), 2500) }
                    true
                }.getOrDefault(false)
            }
            onBanner(
                if (ok) "Прокси $cleanHost:$port доступен и отвечает!"
                else "Не удалось подключиться к $cleanHost:$port (запустите Happ / Hiddify / ByeByeDPI)"
            )
        }
    }

    fun runNetworkDiagnostics() {
        if (!app.isNetworkAllowed()) {
            onBanner("Включён оффлайн-режим — диагностика сети отключена")
            return
        }
        scope.launch {
            onBusy("Проверяем сеть и доступность площадок…")
            _diagnosticsReport.value = NetworkDiagnostics.runDiagnostics(app.httpClient)
            onBusy(null)
        }
    }

    fun clearDiagnosticsLogs() = DiagnosticsLog.clear()

    fun buildDiagnosticsEnvironment(): DiagnosticsEnvironment {
        val db = store.state.value
        val offline = db.tracks.count { it.isPlayableOffline }
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }
        val vpnStatus = app.vpnManager.state.value
        return DiagnosticsEnvironment(
            appVersion = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            platform = "Android",
            osInfo = "Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})",
            arch = abi,
            audioEngineStatus = "Media3 ExoPlayer (Android)",
            trackCount = db.tracks.size,
            offlineTrackCount = offline,
            extraLines = listOf(
                "ProxyMode: ${db.proxy.mode.name} | VPN running: ${vpnStatus.activePort > 0} | OfflineOnly: ${db.offlineOnly}",
                "AutoExportMusic: ${db.autoExportToPhoneMusic}"
            )
        )
    }

    fun buildDiagnosticsSummary(): String {
        val sink = DiagnosticsLog.fileSink
        val recent = sink?.readRecentLines(40).orEmpty().ifEmpty { DiagnosticsLog.recentChronological(40) }
        return DiagnosticsBundleBuilder.buildSummaryText(buildDiagnosticsEnvironment(), recent, sink?.readLastCrash())
    }

    fun buildGitHubIssueUrl(): String {
        val sink = DiagnosticsLog.fileSink
        val recent = sink?.readRecentLines(20).orEmpty().ifEmpty { DiagnosticsLog.recentChronological(20) }
        return DiagnosticsBundleBuilder.buildGitHubIssueUrl(buildDiagnosticsEnvironment(), recent, sink?.readLastCrash())
    }

    fun exportDiagnosticsZip(onReady: (File) -> Unit) {
        scope.launch {
            onBusy("Собираем пакет диагностики…")
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
                    DiagnosticsBundleBuilder.pruneOldBundles(dir, maxKeep = 4)
                    val target = File(dir, DiagnosticsBundleBuilder.defaultBundleFileName())
                    DiagnosticsBundleBuilder.exportZipBundle(
                        targetZipFile = target,
                        env = buildDiagnosticsEnvironment(),
                        sink = DiagnosticsLog.fileSink
                    )
                }
            }
            onBusy(null)
            res.onSuccess(onReady)
                .onFailure { err -> onBanner("Не удалось собрать логи: ${err.message}") }
        }
    }

    fun dismissUpdateBanner(version: String) {
        _dismissedUpdateVersion.value = version
    }

    fun checkAppUpdateSilently() {
        if (!app.isNetworkAllowed()) return
        scope.launch {
            AppUpdater.checkLatestRelease(app.httpClient).onSuccess { info ->
                _updateInfo.value = info
                if (info.isNewer && !info.apkUrl.isNullOrBlank()) {
                    AppUpdater.postUpdateNotification(app, info)
                }
            }
        }
    }

    fun checkAppUpdate() {
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для проверки обновлений")
            return
        }
        _dismissedUpdateVersion.value = null
        scope.launch {
            onBusy("Проверяем релизы TuneArk на GitHub…")
            val res = AppUpdater.checkLatestRelease(app.httpClient)
            onBusy(null)
            res.onSuccess { info ->
                _updateInfo.value = info
                if (info.isNewer && !info.apkUrl.isNullOrBlank()) {
                    AppUpdater.postUpdateNotification(app, info)
                }
                onBanner(
                    if (info.isNewer) "Доступно обновление v${info.version}"
                    else "У вас актуальная версия (v${BuildConfig.VERSION_NAME})"
                )
            }.onFailure { err ->
                onBanner("Не удалось проверить обновления: ${err.message}")
            }
        }
    }

    fun cancelUpdateDownload() {
        updateSeq.incrementAndGet()
        activeUpdateJob?.cancel()
        activeUpdateJob = null
        _updateProgress.value = null
        onBanner("Загрузка обновления отменена")
    }

    fun downloadAndInstallUpdate(onApkReady: (File) -> Unit) {
        val info = _updateInfo.value ?: return
        val apkUrl = info.apkUrl ?: return
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для загрузки обновления")
            return
        }
        if (activeUpdateJob?.isActive == true) return
        val seq = updateSeq.incrementAndGet()
        val job = scope.launch {
            try {
                if (updateSeq.get() == seq) {
                    _updateProgress.value = ApkDownloadProgress(0L, -1L, "Скачиваем v${info.version}…")
                }
                var res = AppUpdater.downloadAndVerifyApk(app, app.httpClient, apkUrl, info.expectedSha256) { prog ->
                    if (updateSeq.get() == seq) _updateProgress.value = prog
                }
                val err = res.exceptionOrNull()
                if (res.isFailure && err !is SecurityException &&
                    com.savewave.app.vpn.BuiltInVpnManager.isNetworkOrBlockError(err) &&
                    app.trackStore.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                    !app.vpnManager.isRunning()
                ) {
                    if (updateSeq.get() == seq) {
                        _updateProgress.value = ApkDownloadProgress(0L, -1L, "Подключаем встроенный VPN и повторяем…")
                    }
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        res = AppUpdater.downloadAndVerifyApk(app, app.httpClient, apkUrl, info.expectedSha256) { prog ->
                            if (updateSeq.get() == seq) _updateProgress.value = prog
                        }
                    }
                }
                if (updateSeq.get() == seq) {
                    res.onSuccess(onApkReady)
                        .onFailure { e -> onBanner("Ошибка обновления: ${e.message}") }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } finally {
                if (updateSeq.get() == seq) {
                    _updateProgress.value = null
                    activeUpdateJob = null
                }
            }
        }
        activeUpdateJob = job
    }
}
