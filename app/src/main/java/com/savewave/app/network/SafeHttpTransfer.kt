package com.savewave.app.network

import com.savewave.app.healer.AudioHealer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** Shared SSRF-safe OkHttp client builder respecting active proxy selection and blocking non-public direct DNS. */
object SafeHttpTransfer {

    fun buildClientForUrl(
        baseClient: OkHttpClient,
        url: String,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
        callTimeoutSec: Long
    ): OkHttpClient {
        val explicitProxy = baseClient.proxy?.takeIf { it.type() != Proxy.Type.DIRECT }
        val selectedProxy = explicitProxy ?: url.toHttpUrlOrNull()?.let { httpUrl ->
            runCatching {
                baseClient.proxySelector.select(httpUrl.toUri())
                    .firstOrNull { it.type() != Proxy.Type.DIRECT }
            }.getOrNull()
        }
        return baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .apply {
                if (selectedProxy != null) {
                    proxy(selectedProxy)
                } else {
                    proxy(Proxy.NO_PROXY)
                    dns(AudioHealer.publicOnlyDns)
                }
            }
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(callTimeoutSec, TimeUnit.SECONDS)
            .build()
    }
}
