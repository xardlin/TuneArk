package com.savewave.app.network

/**
 * Redacts credentials, OAuth/VK/YM tokens, cookies, VPN URIs, and OS user paths
 * from diagnostic log lines, crash reports, and exported bundles.
 */
object LogSanitizer {

    private val AUTH_HEADER_RE = Regex(
        """(?i)(authorization\s*[:=]\s*)(?:bearer|oauth|basic|token)\s+[^\s,;'"}\]]+"""
    )
    private val BEARER_INLINE_RE = Regex(
        """(?i)\b(Bearer|OAuth|Basic)\s+[A-Za-z0-9._~+/=-]{12,}"""
    )
    private val COOKIE_HEADER_RE = Regex(
        """(?i)((?:set-)?cookie\s*[:=]\s*)[^\r\n]+"""
    )
    private val SENSITIVE_COOKIE_RE = Regex(
        """(?i)\b(remixsid|remixnsid|remixstlid|Session_id|sessionid2|yandexuid|L)\s*=\s*[^;\s,'"\r\n]+"""
    )
    private val QUERY_SECRET_RE = Regex(
        """(?i)(\b(?:access_token|oauth_token|refresh_token|vkAccessToken|ymOAuthToken|token|cookie|password|passphrase|secret|auth|api_key|key|sig|sk|session)\s*(?:=|%3D))[^&\s#,'"\r\n;}\]]+"""
    )
    private val JSON_SECRET_RE = Regex(
        """(?i)("(?:ymOAuthToken|vkCookieHeader|vkAccessToken|vkWebToken|cloudAuthToken|cloudVaultKeyB64|cloudRecoveryKey|webDavPassword|password|passphrase|secret|sessionKey|listenBrainzToken|lastFmSecret|lastFmSessionKey|subscriptionUrl|fallbackUrl|access_token|refresh_token)"\s*:\s*")[^"]*(")"""
    )
    private val VPN_URI_RE = Regex(
        """(?i)\b(?:vless|vmess|trojan|ss|ssr|hysteria2|hy2|tuic)://[^\s'"<>}\]]+"""
    )
    private val URL_USERINFO_RE = Regex(
        """(?i)(https?://)([^/\s:@]+):([^/\s@]+)@"""
    )
    private val WIN_USER_PATH_RE = Regex(
        """(?i)([A-Z]:[/\\]Users[/\\])[^/\\\s'"]+"""
    )
    private val MAC_USER_PATH_RE = Regex(
        """(/Users/)[^/\s'"]+"""
    )
    private val LINUX_USER_PATH_RE = Regex(
        """(/home/)[^/\s'"]+"""
    )

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        s = VPN_URI_RE.replace(s, "[REDACTED_VPN_URI]")
        s = URL_USERINFO_RE.replace(s, "$1***:***@")
        s = AUTH_HEADER_RE.replace(s, "$1***")
        s = COOKIE_HEADER_RE.replace(s, "$1***")
        s = JSON_SECRET_RE.replace(s, "$1***$2")
        s = SENSITIVE_COOKIE_RE.replace(s, "$1=***")
        s = QUERY_SECRET_RE.replace(s, "$1***")
        s = BEARER_INLINE_RE.replace(s, "$1 ***")
        s = WIN_USER_PATH_RE.replace(s, "$1<USER>")
        s = MAC_USER_PATH_RE.replace(s, "$1<USER>")
        s = LINUX_USER_PATH_RE.replace(s, "$1<USER>")
        return s
    }

    fun sanitizeThrowable(t: Throwable, maxLines: Int = 32): String {
        val sb = StringBuilder()
        var cur: Throwable? = t
        var lines = 0
        val visited = HashSet<Throwable>()
        while (cur != null && visited.add(cur) && lines < maxLines) {
            if (lines > 0) sb.append("Caused by: ")
            sb.append(cur.javaClass.name)
            val msg = cur.message?.takeIf { it.isNotBlank() }
            if (msg != null) sb.append(": ").append(msg)
            sb.append('\n')
            lines++
            for (frame in cur.stackTrace) {
                if (lines >= maxLines) break
                sb.append("    at ").append(frame.toString()).append('\n')
                lines++
            }
            cur = cur.cause
        }
        return sanitize(sb.toString().trimEnd())
    }
}
