package com.savewave.app.healer

import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

enum class DownloadErrorKind {
    DNS,
    CONNECT_TIMEOUT,
    READ_TIMEOUT,
    HTTP_403_OR_GEO,
    NO_AUTH,
    HTTP_429,
    HTTP_5XX,
    SSL,
    NETWORK_IO,
    OTHER
}

data class ClassifiedDownloadError(
    val kind: DownloadErrorKind,
    val source: String,
    val userMessage: String,
    val isTransient: Boolean
)

/**
 * Classifies network/HTTP exceptions from audio healing so UI displays actionable diagnostics
 * instead of raw "timeout" and fallback skips deterministic source failures immediately.
 */
object DownloadErrorClassifier {

    fun classify(t: Throwable, source: String): ClassifiedDownloadError {
        val root = unwrapCause(t)
        val rawMsg = (t.message ?: root.message ?: "").trim()
        val lower = rawMsg.lowercase()

        if (root is HttpForbiddenException || t is HttpForbiddenException) {
            val code = (t as? HttpForbiddenException)?.code ?: (root as? HttpForbiddenException)?.code ?: 403
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.HTTP_403_OR_GEO,
                source = source,
                userMessage = "$source: доступ ограничен (HTTP $code)",
                isTransient = false
            )
        }
        if (root is UnknownHostException) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.DNS,
                source = source,
                userMessage = "$source: ошибка DNS (сервер недоступен)",
                isTransient = false
            )
        }
        if (root is ConnectException || root is NoRouteToHostException) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.CONNECT_TIMEOUT,
                source = source,
                userMessage = "$source: не удалось подключиться к серверу",
                isTransient = true
            )
        }
        if (root is SocketTimeoutException || root is InterruptedIOException ||
            lower == "timeout" || lower.contains("timed out") || lower.contains("таймаут")
        ) {
            val isConnect = lower.contains("connect")
            return ClassifiedDownloadError(
                kind = if (isConnect) DownloadErrorKind.CONNECT_TIMEOUT else DownloadErrorKind.READ_TIMEOUT,
                source = source,
                userMessage = if (isConnect) "$source: таймаут подключения" else "$source: таймаут ответа сервера",
                isTransient = true
            )
        }
        if (root is SSLException) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.SSL,
                source = source,
                userMessage = "$source: ошибка защищённого соединения (TLS/SSL)",
                isTransient = false
            )
        }
        if (lower.contains("http 401") || lower.contains("нужен токен") || lower.contains("авториз")) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.NO_AUTH,
                source = source,
                userMessage = "$source: требуется вход в аккаунт",
                isTransient = false
            )
        }
        if (lower.contains("http 403") || lower.contains("http 410") || lower.contains("geo") || lower.contains("region")) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.HTTP_403_OR_GEO,
                source = source,
                userMessage = "$source: доступ ограничен (403/регион)",
                isTransient = false
            )
        }
        if (lower.contains("http 429") || lower.contains("recaptcha")) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.HTTP_429,
                source = source,
                userMessage = "$source: временное ограничение запросов (429)",
                isTransient = false
            )
        }
        if (lower.contains("http 50") || lower.contains("http 52") || lower.contains("http 53")) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.HTTP_5XX,
                source = source,
                userMessage = "$source: временный сбой сервера (5xx)",
                isTransient = true
            )
        }
        if (root is SocketException) {
            return ClassifiedDownloadError(
                kind = DownloadErrorKind.NETWORK_IO,
                source = source,
                userMessage = "$source: обрыв сетевого соединения",
                isTransient = true
            )
        }
        val shortDetail = rawMsg.take(80).ifBlank { root.javaClass.simpleName }
        return ClassifiedDownloadError(
            kind = DownloadErrorKind.OTHER,
            source = source,
            userMessage = "$source: $shortDetail",
            isTransient = false
        )
    }

    private fun unwrapCause(t: Throwable): Throwable {
        var cur = t
        var depth = 0
        while (cur.cause != null && cur.cause !== cur && depth < 6) {
            if (cur is HttpForbiddenException || cur is SocketTimeoutException || cur is UnknownHostException) break
            cur = cur.cause!!
            depth++
        }
        return cur
    }
}
