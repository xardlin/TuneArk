package com.savewave.app

import android.app.Application
import com.savewave.app.data.TrackStore
import com.savewave.app.media.ArtworkAndLyricsRepository
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.network.CrashHandlerInstaller
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.network.OkHttpDownloader
import com.savewave.app.network.ScrobbleManager
import com.savewave.app.station.YandexStationCastManager
import com.savewave.app.vpn.BuiltInVpnManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

class SaveWaveApp : Application() {

    lateinit var httpClient: OkHttpClient
        private set

    lateinit var trackStore: TrackStore
        private set

    lateinit var artworkLyricsRepo: ArtworkAndLyricsRepository
        private set

    lateinit var vpnManager: BuiltInVpnManager
        private set

    lateinit var stationCastManager: YandexStationCastManager
        private set

    lateinit var scrobbleManager: ScrobbleManager
        private set

    val cloudSyncMutex = Mutex()

    fun isNetworkAllowed(): Boolean = !trackStore.state.value.offlineOnly

    override fun onCreate() {
        super.onCreate()
        val logSink = DiagnosticsLog.attachFileSink(java.io.File(filesDir, "logs"))
        CrashHandlerInstaller.install(logSink) {
            "App: TuneArk Android v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) | Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}) | ABI: ${android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}"
        }
        DiagnosticsLog.record("APP", "Startup TuneArk Android v${BuildConfig.VERSION_NAME} (SDK ${android.os.Build.VERSION.SDK_INT})")
        ProxyConfig.defaultSubscriptionUrl = BuildConfig.VPN_SUBSCRIPTION_URL
        ProxyConfig.fallbackSubscriptionUrl = BuildConfig.VPN_FALLBACK_URL
        trackStore = TrackStore(this)
        vpnManager = BuiltInVpnManager(this, trackStore)

        val smartProxySelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val cfg = trackStore.state.value.proxy
                val reqHost = uri?.host?.lowercase().orEmpty()
                if (reqHost == "localhost" || reqHost == "127.0.0.1" || reqHost == "::1") {
                    return listOf(Proxy.NO_PROXY)
                }
                if (cfg.mode == ProxyMode.OFF) return listOf(Proxy.NO_PROXY)
                if (cfg.foreignOnly && isDirectDomesticHost(reqHost)) {
                    return listOf(Proxy.NO_PROXY)
                }
                return when (cfg.mode) {
                    ProxyMode.BUILTIN_AUTO -> {
                        val port = vpnManager.activeSocksPort
                        if (port in 1..65535) {
                            listOf(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
                        } else {
                            listOf(Proxy.NO_PROXY)
                        }
                    }
                    ProxyMode.BUILTIN_ALWAYS -> {
                        val port = vpnManager.activeSocksPort
                        // Fail closed when user selected Always-On VPN until the local Xray inbound is ready
                        val targetPort = if (port in 1..65535) port else 9
                        listOf(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", targetPort)))
                    }
                    ProxyMode.SOCKS5, ProxyMode.HTTP -> {
                        val host = cfg.host.trim()
                        if (host.isBlank() || cfg.port !in 1..65535) return listOf(Proxy.NO_PROXY)
                        val type = if (cfg.mode == ProxyMode.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP
                        listOf(Proxy(type, InetSocketAddress(host, cfg.port)))
                    }
                    ProxyMode.OFF -> listOf(Proxy.NO_PROXY)
                }
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {}
        }

        val offlineInterceptor = Interceptor { chain ->
            if (!isNetworkAllowed()) {
                throw IOException("Включён строгий оффлайн-режим")
            }
            chain.proceed(chain.request())
        }

        httpClient = OkHttpClient.Builder()
            .addInterceptor(offlineInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .proxySelector(smartProxySelector)
            .build()

        NewPipe.init(OkHttpDownloader(httpClient))
        artworkLyricsRepo = ArtworkAndLyricsRepository(this, httpClient)
        stationCastManager = YandexStationCastManager(this, trackStore, httpClient)
        scrobbleManager = ScrobbleManager(trackStore, httpClient)
        val abCfg = trackStore.state.value.autoBackup
        if (abCfg.enabled) {
            com.savewave.app.export.AutoBackupWorker.schedule(this, true, abCfg.intervalDays, abCfg.uploadToWebDav)
        }
        val syncCfg = trackStore.state.value.playlistAutoSync
        if (syncCfg.enabled) {
            com.savewave.app.sync.PlaylistAutoSyncWorker.schedule(this, true, syncCfg.intervalHours, syncCfg.autoDownloadWifiOnly)
        }
        com.savewave.app.sync.CloudSyncWorker.schedule(
            context = this,
            config = trackStore.state.value.cloudAccount,
            hasVaultKey = trackStore.getCloudVaultKeyB64().isNotBlank()
        )

        if (isNetworkAllowed() && trackStore.state.value.proxy.mode == ProxyMode.BUILTIN_ALWAYS) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                runCatching { vpnManager.connect() }
                    .onFailure { DiagnosticsLog.record("VPN", it.message ?: "Startup VPN error") }
            }
        }
    }

    private fun isDirectDomesticHost(host: String): Boolean {
        if (host.isBlank()) return true
        val domesticSuffixes = listOf(
            "vk.com", "vk.ru", "userapi.com", "okcdn.ru", "vkuseraudio.ru",
            "vkuseraudio.net", "vk-cdn.net", "vkuser.net",
            "yandex.ru", "yandex.net", "yandex.com", "yastatic.net",
            "lrclib.net"
        )
        return domesticSuffixes.any { host == it || host.endsWith(".$it") }
    }
}
