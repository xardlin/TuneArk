package com.savewave.app.vpn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class VpnProfileEntry(
    val index: Int,
    val remarks: String,
    val template: JsonObject
)

object XrayConfigSanitizer {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val privateIpCidrs = listOf(
        "0.0.0.0/8", "100.64.0.0/10",
        "127.0.0.0/8", "::/128", "::1/128", "::ffff:0:0/96",
        "10.0.0.0/8", "172.16.0.0/12",
        "192.168.0.0/16", "169.254.0.0/16", "fc00::/7", "fe80::/10"
    )

    fun parseSubscriptionProfiles(rawJson: String): List<VpnProfileEntry> {
        val trimmed = rawJson.trim()
        if (trimmed.isBlank()) return emptyList()
        val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return emptyList()
        val array = when (parsed) {
            is JsonArray -> parsed
            is JsonObject -> buildJsonArray { add(parsed) }
            else -> return emptyList()
        }
        val out = mutableListOf<VpnProfileEntry>()
        for (elem in array) {
            val wrapperObj = elem as? JsonObject ?: continue
            val wrappedConfig = wrapperObj["config"] as? JsonObject
            val obj = wrappedConfig ?: wrapperObj
            val outbounds = obj["outbounds"] as? JsonArray ?: continue
            val hasProxyOutbound = outbounds.any { ob ->
                val proto = (ob as? JsonObject)?.get("protocol")?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                proto.isNotBlank() && proto != "freedom" && proto != "blackhole" && proto != "dns"
            }
            if (!hasProxyOutbound) continue
            val idx = out.size
            val remarks = wrapperObj["remarks"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { obj["remarks"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }
                .ifBlank { "Сервер #${idx + 1}" }
            out += VpnProfileEntry(index = idx, remarks = remarks, template = sanitizeProfileObject(obj))
        }
        return out
    }

    fun serializeCache(profiles: List<VpnProfileEntry>): String {
        val arr = buildJsonArray {
            profiles.forEach { entry ->
                add(buildJsonObject {
                    put("remarks", entry.remarks)
                    put("config", entry.template)
                })
            }
        }
        return arr.toString()
    }

    fun renderConfigForPort(profile: VpnProfileEntry, socksPort: Int): String {
        val rendered = buildJsonObject {
            profile.template.forEach { (k, v) ->
                if (k != "inbounds") put(k, v)
            }
            put("inbounds", buildJsonArray {
                add(buildJsonObject {
                    put("tag", "socks")
                    put("port", socksPort)
                    put("listen", "127.0.0.1")
                    put("protocol", "socks")
                    put("settings", buildJsonObject {
                        put("udp", true)
                        put("auth", "noauth")
                    })
                    put("sniffing", buildJsonObject {
                        put("enabled", true)
                        put("routeOnly", false)
                        put("destOverride", buildJsonArray { add(JsonPrimitive("http")); add(JsonPrimitive("tls")); add(JsonPrimitive("quic")) })
                    })
                })
            })
        }
        return rendered.toString()
    }

    private fun sanitizeProfileObject(obj: JsonObject): JsonObject {
        val outbounds = sanitizeOutbounds(obj["outbounds"]!!.jsonArray)
        val routing = sanitizeRouting(obj["routing"] as? JsonObject, outbounds)
        val dns = sanitizeDns(obj["dns"] as? JsonObject)
        return buildJsonObject {
            put("log", buildJsonObject { put("loglevel", "warning"); put("access", ""); put("error", "") })
            put("dns", dns)
            put("outbounds", outbounds)
            put("routing", routing)
            obj["burstObservatory"]?.let { put("burstObservatory", it) }
            obj["observatory"]?.let { put("observatory", it) }
        }
    }

    private fun sanitizeOutbounds(raw: JsonArray): JsonArray {
        val filtered = raw.filterNot {
            (it as? JsonObject)?.get("tag")?.jsonPrimitive?.contentOrNull == "block"
        }
        val tags = filtered.mapNotNull { (it as? JsonObject)?.get("tag")?.jsonPrimitive?.contentOrNull }.toSet()
        return buildJsonArray {
            filtered.forEach { add(it) }
            add(buildJsonObject { put("tag", "block"); put("protocol", "blackhole"); put("settings", buildJsonObject {}) })
            if ("direct" !in tags) add(buildJsonObject { put("tag", "direct"); put("protocol", "freedom"); put("settings", buildJsonObject {}) })
        }
    }

    private fun sanitizeDns(raw: JsonObject?): JsonObject {
        val cleanServers = (raw?.get("servers") as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.takeUnless { hasGeoOrLocalRef(it) }?.let { JsonPrimitive(it) }
                is JsonObject -> {
                    val addr = el["address"]?.jsonPrimitive?.contentOrNull
                    val text = el.toString()
                    if ((addr != null && hasGeoOrLocalRef(addr)) || hasGeoOrLocalRef(text)) null else el
                }
                else -> null
            }
        }.orEmpty().ifEmpty { listOf(JsonPrimitive("1.1.1.1"), JsonPrimitive("8.8.8.8")) }
        return buildJsonObject {
            put("servers", buildJsonArray { cleanServers.forEach { add(it) } })
            put("queryStrategy", "UseIPv4")
        }
    }

    private fun sanitizeRouting(raw: JsonObject?, outbounds: JsonArray): JsonObject {
        val balancers = raw?.get("balancers") as? JsonArray
        val ssrfRule = buildJsonObject {
            put("type", "field")
            put("ip", buildJsonArray { privateIpCidrs.forEach { add(JsonPrimitive(it)) } })
            put("outboundTag", "block")
        }
        val keptRules = (raw?.get("rules") as? JsonArray)?.mapNotNull { el ->
            val r = el as? JsonObject ?: return@mapNotNull null
            val rawRuleText = r.toString()
            if (rawRuleText.contains("geosite:", true) || rawRuleText.contains("geoip:", true) || rawRuleText.contains("ext:", true)) null else r
        }.orEmpty()
        val hasCatchAll = keptRules.any { r ->
            r["domain"] == null && r["ip"] == null && r["port"] == null &&
                r["protocol"] == null && r["network"] == null &&
                (r["outboundTag"] != null || r["balancerTag"] != null)
        }
        val firstBalancerTag = (balancers?.firstOrNull() as? JsonObject)?.get("tag")?.jsonPrimitive?.contentOrNull
        val firstProxyTag = outbounds.mapNotNull { it as? JsonObject }.firstOrNull {
            val proto = it["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            proto != "freedom" && proto != "blackhole" && proto != "dns"
        }?.get("tag")?.jsonPrimitive?.contentOrNull ?: "proxy"

        return buildJsonObject {
            put("domainStrategy", "IPOnDemand")
            if (balancers != null && balancers.isNotEmpty()) put("balancers", balancers)
            put("rules", buildJsonArray {
                add(ssrfRule)
                keptRules.forEach { add(it) }
                if (!hasCatchAll) {
                    add(buildJsonObject {
                        put("type", "field")
                        put("port", "0-65535")
                        if (!firstBalancerTag.isNullOrBlank()) put("balancerTag", firstBalancerTag) else put("outboundTag", firstProxyTag)
                    })
                }
            })
        }
    }

    private fun hasGeoOrLocalRef(s: String): Boolean {
        val low = s.trim().lowercase()
        if (low.contains("geosite:") || low.contains("geoip:") || low.contains("ext:") ||
            low == "localhost" || low == "0.0.0.0" || low == "::1" ||
            low == "127.0.0.1" || low.startsWith("127.") ||
            low.startsWith("10.") || low.startsWith("192.168.") ||
            low.startsWith("169.254.") || low.startsWith("fe80:") ||
            low.startsWith("fc") || low.startsWith("fd")
        ) return true
        if (low.startsWith("172.")) {
            val second = low.removePrefix("172.").substringBefore('.').toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        return false
    }
}
