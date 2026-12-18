package com.savewave.app.network

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.net.UnknownHostException

/** SSRF-safe HTTPS URL & public-routable IP checks shared across :core and :app. */
object UrlSafety {
    private val IP_LITERAL_RE = Regex("""^(\d{1,3}\.){3}\d{1,3}$|.*:.*""")
    private val ALLOWED_VK_STREAM_SUFFIXES = listOf(
        "vkuseraudio.ru",
        "vkuseraudio.net",
        "userapi.com",
        "okcdn.ru",
        "vk.com",
        "vk.ru",
        "vk-cdn.net",
        "vkuser.net"
    )

    val publicOnlyDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addrs = Dns.SYSTEM.lookup(hostname)
            val bad = addrs.firstOrNull { !isPublicRoutableAddress(it) }
            if (bad != null) {
                throw UnknownHostException("Blocked non-public IP for $hostname")
            }
            return addrs
        }
    }

    fun isAllowedVkStreamUrl(raw: String): Boolean = isSafePublicHttpsUrl(raw, vkHostsOnly = true)

    fun isSafePublicHttpsUrl(raw: String, vkHostsOnly: Boolean): Boolean {
        if (raw.isBlank() || raw.length > 8192) return false
        val u = raw.toHttpUrlOrNull() ?: return false
        if (!u.isHttps || u.port != 443) return false
        if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.fragment != null) return false
        val host = u.host.lowercase().trim()
        if (host.isBlank() || host == "localhost" || IP_LITERAL_RE.matches(host)) return false
        if (!vkHostsOnly) return true
        return ALLOWED_VK_STREAM_SUFFIXES.any { suffix -> host == suffix || host.endsWith(".$suffix") }
    }

    fun isPublicRoutableAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) return false
        val b = addr.address
        if (b.size == 4) {
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            val b2 = b[2].toInt() and 0xFF
            if (b0 == 0 || b0 == 10 || b0 == 127) return false
            if (b0 == 100 && b1 in 64..127) return false // CGNAT 100.64.0.0/10
            if (b0 == 169 && b1 == 254) return false // link-local
            if (b0 == 172 && b1 in 16..31) return false // RFC1918
            if (b0 == 192 && b1 == 168) return false // RFC1918
            if (b0 == 192 && b1 == 0 && b2 == 0) return false // IETF protocol
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false // benchmark
            if (b0 >= 224) return false // multicast / reserved
            return true
        }
        if (b.size == 16) {
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return false // fc00::/7 ULA
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false // fe80::/10
            val isV4Mapped = (0..9).all { b[it] == 0.toByte() } &&
                b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()
            if (isV4Mapped) {
                val v4 = InetAddress.getByAddress(b.copyOfRange(12, 16))
                return isPublicRoutableAddress(v4)
            }
            return true
        }
        return false
    }
}
