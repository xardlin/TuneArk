package com.savewave.app.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DesktopReleaseAsset(
    val name: String,
    val downloadUrl: String
)

data class DesktopReleaseCheckResult(
    val latestVersion: String,
    val isNewer: Boolean,
    val releasePageUrl: String,
    val matchingAsset: DesktopReleaseAsset?,
    val notes: String,
    val rateLimited: Boolean = false
)

/**
 * Pure-JVM update checker for TuneArk Desktop against GitHub Releases.
 * Never executes downloaded binaries; surfaces release page / installer URL to the UI.
 */
object DesktopUpdateChecker {
    private const val LATEST_URL = "https://api.github.com/repos/xardlin/TuneArk/releases/latest"
    private val ALLOWED_HOSTS = setOf("api.github.com", "github.com")
    private val json = Json { ignoreUnknownKeys = true }

    data class SemVer(val major: Int, val minor: Int, val patch: Int, val isPrerelease: Boolean) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            if (isPrerelease == other.isPrerelease) return 0
            return if (isPrerelease) -1 else 1
        }
    }

    fun parseSemVer(raw: String): SemVer? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        if (cleaned.isBlank()) return null
        val dashIdx = cleaned.indexOf('-')
        val core = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val isPre = dashIdx >= 0 && cleaned.substring(dashIdx + 1).isNotBlank()
        val parts = core.split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        val nums = parts.map { p -> p.toIntOrNull() ?: return null }
        return SemVer(nums.getOrElse(0) { 0 }, nums.getOrElse(1) { 0 }, nums.getOrElse(2) { 0 }, isPre)
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val c = parseSemVer(candidate) ?: return false
        val cur = parseSemVer(current) ?: return false
        return c > cur
    }

    fun isAllowedGitHubUrl(raw: String): Boolean {
        val u = raw.trim().toHttpUrlOrNull() ?: return false
        if (!u.isHttps || u.port != 443) return false
        val h = u.host.lowercase(Locale.US)
        return h in ALLOWED_HOSTS || h.endsWith(".githubusercontent.com")
    }

    fun pickAssetForOs(
        assets: List<DesktopReleaseAsset>,
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty()
    ): DesktopReleaseAsset? {
        val os = osName.lowercase(Locale.US)
        val arch = osArch.lowercase(Locale.US)
        val safeAssets = assets.filter { isAllowedGitHubUrl(it.downloadUrl) }
        val candidates = if (os.contains("win")) {
            val exe = safeAssets.filter { it.name.lowercase(Locale.US).endsWith(".exe") }
            exe.ifEmpty { safeAssets.filter { it.name.lowercase(Locale.US).endsWith(".msi") } }
        } else {
            val ext = if (os.contains("mac")) ".dmg" else ".deb"
            safeAssets.filter { it.name.lowercase(Locale.US).endsWith(ext) }
        }
        if (candidates.isEmpty()) return null
        val isArm = arch.contains("aarch64") || arch.contains("arm64")
        val archHint = when {
            os.contains("win") -> if (isArm) listOf("arm64", "aarch64") else listOf("x64", "x86_64", "amd64")
            os.contains("mac") -> if (isArm) listOf("arm64", "aarch64", "applesilicon", "silicon") else listOf("x64", "x86_64", "intel")
            else -> if (isArm) listOf("arm64", "aarch64") else listOf("amd64", "x86_64", "x64")
        }
        val oppositeArchTags = if (isArm) {
            listOf("x64", "x86_64", "amd64", "intel", "x86", "i386", "i686")
        } else {
            listOf("arm64", "aarch64", "applesilicon", "silicon", "x86", "i386", "i686")
        }
        return candidates.firstOrNull { a -> archHint.any { h -> a.name.lowercase(Locale.US).contains(h) } }
            ?: candidates.firstOrNull { a -> oppositeArchTags.none { opp -> a.name.lowercase(Locale.US).contains(opp) } }
    }

    suspend fun checkLatestRelease(
        client: OkHttpClient,
        currentVersion: String,
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty()
    ): Result<DesktopReleaseCheckResult> = withContext(Dispatchers.IO) {
        try {
            val checkClient = client.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
            val req = Request.Builder()
                .url(LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TuneArk-Desktop/$currentVersion")
                .build()
            checkClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return@withContext Result.success(
                        DesktopReleaseCheckResult(currentVersion, false, "https://github.com/xardlin/TuneArk/releases", null, "")
                    )
                }
                if (resp.code == 403 && resp.header("X-RateLimit-Remaining") == "0") {
                    return@withContext Result.success(
                        DesktopReleaseCheckResult(currentVersion, false, "https://github.com/xardlin/TuneArk/releases", null, "", rateLimited = true)
                    )
                }
                if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}")
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.takeIf { isAllowedGitHubUrl(it) }
                    ?: "https://github.com/xardlin/TuneArk/releases"
                val notes = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val assets = obj["assets"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val a = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val name = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val url = a["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.isNotBlank() && isAllowedGitHubUrl(url)) DesktopReleaseAsset(name, url) else null
                }
                val cleanTag = tag.removePrefix("v").removePrefix("V").ifBlank { currentVersion }
                val newer = isNewerVersion(cleanTag, currentVersion)
                Result.success(
                    DesktopReleaseCheckResult(
                        latestVersion = cleanTag,
                        isNewer = newer,
                        releasePageUrl = htmlUrl,
                        matchingAsset = pickAssetForOs(assets, osName, osArch),
                        notes = notes
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
