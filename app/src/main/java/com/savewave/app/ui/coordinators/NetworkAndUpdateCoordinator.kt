package com.savewave.app.ui.coordinators

import com.savewave.app.BuildConfig
import com.savewave.app.SaveWaveApp
import com.savewave.app.data.TrackStore
import com.savewave.app.healer.HealWorker
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.network.AppUpdater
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

    fun downloadAndInstallUpdate(onApkReady: (File) -> Unit) {
        val info = _updateInfo.value ?: return
        val apkUrl = info.apkUrl ?: return
        if (!app.isNetworkAllowed()) return
        scope.launch {
            HealWorker.cancelAll(app)
            onBusy("Скачиваем APK v${info.version}…")
            val res = AppUpdater.downloadAndVerifyApk(app, app.httpClient, apkUrl, info.expectedSha256)
            onBusy(null)
            res.onSuccess(onApkReady)
                .onFailure { err -> onBanner("Ошибка обновления: ${err.message}") }
        }
    }
}
