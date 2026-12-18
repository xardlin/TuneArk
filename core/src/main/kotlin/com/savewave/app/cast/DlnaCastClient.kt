package com.savewave.app.cast

import com.savewave.app.sync.LanSyncProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

class DlnaCastClient(
    internal val allowLoopbackForTest: Boolean = false
) {
    data class HttpResponse(val statusCode: Int, val headers: Map<String, String>, val body: String)

    suspend fun discoverDevices(timeoutMs: Int = 2200): List<LanCastDevice> = withContext(Dispatchers.IO) {
        val discoveredLocations = LinkedHashMap<String, String>() // location -> senderIp
        val probeTargets = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1"
        )
        val localIps = enumerateLanIpv4Addresses()
        val bindTargets: List<InetAddress?> = if (localIps.isEmpty()) listOf(null) else localIps

        for (localAddr in bindTargets) {
            runCatching {
                DatagramSocket(0, localAddr).use { sock ->
                    sock.soTimeout = 450
                    val group = InetAddress.getByName("239.255.255.250")
                    for (st in probeTargets) {
                        val req = "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\n" +
                            "ST: $st\r\n\r\n"
                        val bytes = req.toByteArray(Charsets.US_ASCII)
                        sock.send(DatagramPacket(bytes, bytes.size, group, 1900))
                    }
                    val buf = ByteArray(4096)
                    val deadline = System.currentTimeMillis() + (timeoutMs / bindTargets.size.coerceAtLeast(1)).coerceAtLeast(700)
                    while (System.currentTimeMillis() < deadline) {
                        val pkt = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pkt)
                        } catch (_: Throwable) {
                            continue
                        }
                        val senderIp = (pkt.address as? Inet4Address)?.hostAddress ?: continue
                        if (!isAllowedHostIp(senderIp)) continue
                        val text = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val loc = parseHeader(text, "LOCATION") ?: continue
                        discoveredLocations.putIfAbsent(loc, senderIp)
                    }
                }
            }
        }

        val devices = LinkedHashMap<String, LanCastDevice>()
        for ((loc, senderIp) in discoveredLocations) {
            val dev = runCatching { fetchAndParseDevice(loc, senderIp) }.getOrNull() ?: continue
            devices.putIfAbsent(dev.id, dev)
        }
        devices.values.toList()
    }

    internal fun fetchAndParseDevice(locationUrl: String, expectedSenderIp: String): LanCastDevice? {
        val uri = parseValidatedLanUri(locationUrl, expectedSenderIp) ?: return null
        val resp = rawHttpRequest(uri, expectedSenderIp, "GET", emptyMap(), null)
        if (resp.statusCode !in 200..299 || resp.body.isBlank()) return null
        return parseDeviceDescriptionXml(resp.body, uri, expectedSenderIp)
    }

    internal fun parseDeviceDescriptionXml(xmlText: String, baseUri: URI, expectedSenderIp: String): LanCastDevice? {
        val doc = newSecureXmlBuilder().parse(InputSource(StringReader(xmlText)))
        doc.documentElement.normalize()
        val friendlyName = firstTagText(doc.documentElement, "friendlyName").ifBlank { "DLNA Плеер ($expectedSenderIp)" }
        val modelName = firstTagText(doc.documentElement, "modelName")
        val udn = firstTagText(doc.documentElement, "UDN").ifBlank { "${baseUri.host}:${effectivePort(baseUri)}" }

        var avControlUrl = ""
        var avServiceType = ""
        var rcControlUrl = ""
        var rcServiceType = ""

        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val el = services.item(i) as? Element ?: continue
            val sType = firstTagText(el, "serviceType")
            val ctrl = firstTagText(el, "controlURL")
            if (ctrl.isBlank()) continue
            val resolved = runCatching { baseUri.resolve(ctrl).toString() }.getOrNull() ?: continue
            if (parseValidatedLanUri(resolved, expectedSenderIp) == null) continue
            if (sType.contains("AVTransport", ignoreCase = true) && avControlUrl.isBlank()) {
                avControlUrl = resolved
                avServiceType = sType
            } else if (sType.contains("RenderingControl", ignoreCase = true) && rcControlUrl.isBlank()) {
                rcControlUrl = resolved
                rcServiceType = sType
            }
        }
        if (avControlUrl.isBlank()) return null
        return LanCastDevice(
            id = "dlna:$udn",
            name = friendlyName,
            protocol = LanCastProtocol.DLNA,
            host = expectedSenderIp,
            port = effectivePort(baseUri),
            controlUrl = avControlUrl,
            avTransportServiceType = avServiceType,
            renderingControlUrl = rcControlUrl,
            renderingControlServiceType = rcServiceType.ifBlank { "urn:schemas-upnp-org:service:RenderingControl:1" },
            modelName = modelName
        )
    }

    suspend fun playMedia(device: LanCastDevice, mediaUrl: String, track: LanCastTrackRef): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val didl = buildDidlMetadata(mediaUrl, track)
                sendSoapAction(
                    device.controlUrl, device.host, device.avTransportServiceType, "SetAVTransportURI",
                    "<InstanceID>0</InstanceID>" +
                        "<CurrentURI>${escapeXml(mediaUrl)}</CurrentURI>" +
                        "<CurrentURIMetaData>${escapeXml(didl)}</CurrentURIMetaData>"
                )
                sendSoapAction(device.controlUrl, device.host, device.avTransportServiceType, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
            }
        }

    suspend fun play(device: LanCastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { sendSoapAction(device.controlUrl, device.host, device.avTransportServiceType, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>") }
    }

    suspend fun pause(device: LanCastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { sendSoapAction(device.controlUrl, device.host, device.avTransportServiceType, "Pause", "<InstanceID>0</InstanceID>") }
    }

    suspend fun stop(device: LanCastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { sendSoapAction(device.controlUrl, device.host, device.avTransportServiceType, "Stop", "<InstanceID>0</InstanceID>") }
    }

    suspend fun seekSec(device: LanCastDevice, positionSec: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val s = positionSec.coerceAtLeast(0L)
            val hh = s / 3600L
            val mm = (s % 3600L) / 60L
            val ss = s % 60L
            val target = "%02d:%02d:%02d".format(hh, mm, ss)
            sendSoapAction(device.controlUrl, device.host, device.avTransportServiceType, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target>")
        }
    }

    suspend fun setVolume(device: LanCastDevice, volume01: Float): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val rcUrl = device.renderingControlUrl.takeIf { it.isNotBlank() } ?: error("Устройство не поддерживает громкость DLNA")
            val vol = (volume01.coerceIn(0f, 1f) * 100f).toInt()
            sendSoapAction(rcUrl, device.host, device.renderingControlServiceType, "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$vol</DesiredVolume>")
        }
    }

    internal fun buildDidlMetadata(mediaUrl: String, track: LanCastTrackRef): String {
        val didlInner = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${escapeXml(track.title.ifBlank { "Track" })}</dc:title>" +
            "<dc:creator>${escapeXml(track.artist.ifBlank { "Unknown" })}</dc:creator>" +
            "<upnp:artist>${escapeXml(track.artist.ifBlank { "Unknown" })}</upnp:artist>" +
            (track.album?.takeIf { it.isNotBlank() }?.let { "<upnp:album>${escapeXml(it)}</upnp:album>" } ?: "") +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<res protocolInfo=\"http-get:*:${escapeXml(track.mimeType)}:*\">${escapeXml(mediaUrl)}</res>" +
            "</item></DIDL-Lite>"
        return didlInner
    }

    private fun sendSoapAction(url: String, expectedHostIp: String, serviceType: String, action: String, innerArgsXml: String) {
        val uri = parseValidatedLanUri(url, expectedHostIp) ?: error("Небезопасный DLNA controlURL")
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"${escapeXml(serviceType)}\">$innerArgsXml</u:$action></s:Body></s:Envelope>"
        val headers = mapOf(
            "Content-Type" to "text/xml; charset=\"utf-8\"",
            "SOAPAction" to "\"$serviceType#$action\""
        )
        val resp = rawHttpRequest(uri, expectedHostIp, "POST", headers, body.toByteArray(Charsets.UTF_8))
        if (resp.statusCode !in 200..299) error("DLNA SOAP $action HTTP ${resp.statusCode}")
    }

    internal fun parseValidatedLanUri(rawUrl: String, expectedSenderIp: String): URI? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", ignoreCase = true)) return null
        val host = uri.host?.trim()?.lowercase() ?: return null
        if (!isAllowedHostIp(host)) return null
        val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return null
        if (resolved.none { (it as? Inet4Address)?.hostAddress == expectedSenderIp }) return null
        val port = effectivePort(uri)
        if (port !in 1..65535) return null
        return uri
    }

    private fun isAllowedHostIp(ip: String): Boolean =
        LanSyncProtocol.isLanIpv4(ip) || (allowLoopbackForTest && ip == "127.0.0.1")

    private fun effectivePort(uri: URI): Int = if (uri.port > 0) uri.port else 80

    private fun rawHttpRequest(
        uri: URI,
        ip: String,
        method: String,
        extraHeaders: Map<String, String>,
        bodyBytes: ByteArray?
    ): HttpResponse {
        val port = effectivePort(uri)
        val path = (uri.rawPath?.takeIf { it.isNotBlank() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        Socket().use { sock ->
            sock.soTimeout = 3000
            sock.connect(InetSocketAddress(InetAddress.getByName(ip), port), 3000)
            val out = sock.getOutputStream()
            val sb = StringBuilder()
            sb.append("$method $path HTTP/1.1\r\n")
            sb.append("Host: $ip:$port\r\n")
            sb.append("Connection: close\r\n")
            extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            if (bodyBytes != null) sb.append("Content-Length: ${bodyBytes.size}\r\n")
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            if (bodyBytes != null) out.write(bodyBytes)
            out.flush()

            val inp = BufferedInputStream(sock.getInputStream(), 8192)
            val statusLine = readAsciiLine(inp) ?: error("Пустой ответ DLNA")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: error("Неверный HTTP статус DLNA")
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val h = readAsciiLine(inp) ?: break
                if (h.isEmpty()) break
                val idx = h.indexOf(':')
                if (idx > 0) headers[h.substring(0, idx).trim().lowercase()] = h.substring(idx + 1).trim()
            }
            if (code in 300..399) error("Редиректы DLNA запрещены (HTTP $code)")
            val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val contentLen = headers["content-length"]?.toIntOrNull()
            val bodyStr = if (isChunked) {
                readChunkedBounded(inp)
            } else {
                readFixedOrEofBounded(inp, contentLen)
            }
            return HttpResponse(code, headers, bodyStr)
        }
    }

    private fun readFixedOrEofBounded(inp: BufferedInputStream, contentLen: Int?): String {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        val limit = if (contentLen != null && contentLen >= 0) minOf(contentLen, MAX_XML_BYTES) else MAX_XML_BYTES
        while (baos.size() < limit) {
            val n = inp.read(buf, 0, minOf(buf.size, limit - baos.size()))
            if (n <= 0) break
            baos.write(buf, 0, n)
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    private fun readChunkedBounded(inp: BufferedInputStream): String {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (baos.size() < MAX_XML_BYTES) {
            val szLine = readAsciiLine(inp)?.substringBefore(';')?.trim() ?: break
            val chunkLen = szLine.toIntOrNull(16) ?: break
            if (chunkLen <= 0) break
            var rem = chunkLen
            while (rem > 0 && baos.size() < MAX_XML_BYTES) {
                val n = inp.read(buf, 0, minOf(buf.size, rem, MAX_XML_BYTES - baos.size()))
                if (n <= 0) break
                baos.write(buf, 0, n)
                rem -= n
            }
            readAsciiLine(inp) // trailing CRLF
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    private fun readAsciiLine(inp: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var c = 0
        while (c < 8192) {
            val b = inp.read()
            if (b < 0) return if (c == 0) null else String(buf.toByteArray(), Charsets.US_ASCII)
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            c++
        }
        return String(buf.toByteArray(), Charsets.US_ASCII)
    }

    private fun newSecureXmlBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isXIncludeAware = false
        isExpandEntityReferences = false
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
        runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
    }.newDocumentBuilder()

    private fun firstTagText(el: Element, tag: String): String {
        val list = el.getElementsByTagName(tag)
        if (list.length == 0) return ""
        return list.item(0)?.textContent?.trim().orEmpty()
    }

    private fun parseHeader(raw: String, name: String): String? =
        raw.lineSequence().firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()

    private fun enumerateLanIpv4Addresses(): List<Inet4Address> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { LanSyncProtocol.isLanIpv4(it.hostAddress) }
    }.getOrDefault(emptyList())

    companion object {
        private const val MAX_XML_BYTES = 262_144

        fun escapeXml(s: String): String = buildString(s.length + 8) {
            for (ch in s) when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
