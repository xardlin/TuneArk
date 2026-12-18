package com.savewave.app.network

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.savewave.app.BuildConfig
import com.savewave.app.MainActivity
import com.savewave.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ReleaseUpdateInfo(
    val version: String,
    val isNewer: Boolean,
    val releaseNotes: String,
    val apkUrl: String?,
    val expectedSha256: String?
)

data class ApkDownloadProgress(
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val stage: String = ""
)

object AppUpdater {
    const val EXTRA_OPEN_UPDATES = "extra_open_updates"
    private const val UPDATE_CHANNEL_ID = "tuneark_updates"
    private const val UPDATE_NOTIFICATION_ID = 4401
    private val json = Json { ignoreUnknownKeys = true }
    private const val LATEST_URL = "https://api.github.com/repos/xardlin/TuneArk/releases/latest"
    private val ALLOWED_HOSTS = setOf("api.github.com", "github.com")

    private fun isAllowedGitHubUrl(raw: String): Boolean {
        val url = raw.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.port != 443) return false
        val host = url.host.lowercase()
        return host in ALLOWED_HOSTS || host.endsWith(".githubusercontent.com")
    }

    suspend fun checkLatestRelease(client: OkHttpClient): Result<ReleaseUpdateInfo> = withContext(Dispatchers.IO) {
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
                .header("User-Agent", "TuneArk/${BuildConfig.VERSION_NAME}")
                .build()
            checkClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return@withContext Result.success(
                        ReleaseUpdateInfo(
                            version = BuildConfig.VERSION_NAME,
                            isNewer = false,
                            releaseNotes = "На GitHub ещё нет опубликованных релизов",
                            apkUrl = null,
                            expectedSha256 = null
                        )
                    )
                }
                if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}")
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val bodyText = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val assets = obj["assets"]?.jsonArray.orEmpty()
                var apkUrl: String? = null
                var sha256: String? = null
                for (el in assets) {
                    val a = runCatching { el.jsonObject }.getOrNull() ?: continue
                    val name = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val dlUrl = a["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.endsWith(".apk", ignoreCase = true) && isAllowedGitHubUrl(dlUrl)) {
                        apkUrl = dlUrl
                        val rawDigest = a["digest"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                            sha256 = rawDigest.substring(7).lowercase().trim()
                        }
                        break
                    }
                }
                val cleanTag = tag.removePrefix("v").removePrefix("V")
                val newer = cleanTag.isNotBlank() && isVersionNewer(cleanTag, BuildConfig.VERSION_NAME)
                Result.success(
                    ReleaseUpdateInfo(
                        version = cleanTag.ifBlank { tag },
                        isNewer = newer && apkUrl != null,
                        releaseNotes = bodyText,
                        apkUrl = apkUrl,
                        expectedSha256 = sha256
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        client: OkHttpClient,
        apkUrl: String,
        expectedSha256: String?,
        onProgress: (ApkDownloadProgress) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            if (!isAllowedGitHubUrl(apkUrl)) return@withContext Result.failure(SecurityException("Недопустимый хост обновления"))
            val dlClient = client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(600, TimeUnit.SECONDS)
                .build()

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File.createTempFile("tuneark-", ".apk", updatesDir)

            var current = apkUrl
            var downloaded = false
            var keepFile = false
            try {
                onProgress(ApkDownloadProgress(0L, -1L, "Подключение к серверу…"))
                for (hop in 0..5) {
                    currentCoroutineContext().ensureActive()
                    if (!isAllowedGitHubUrl(current)) {
                        return@withContext Result.failure(SecurityException("Небезопасный редирект обновления"))
                    }
                    val req = Request.Builder()
                        .url(current)
                        .header("User-Agent", "TuneArk/${BuildConfig.VERSION_NAME}")
                        .build()
                    var nextRedirect: String? = null
                    coroutineScope {
                        val call = dlClient.newCall(req)
                        val cancelWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                            try {
                                awaitCancellation()
                            } finally {
                                runCatching { call.cancel() }
                            }
                        }
                        try {
                            call.execute().use { resp ->
                                if (resp.code in 300..399) {
                                    val loc = resp.header("Location") ?: error("Пустой редирект")
                                    nextRedirect = resp.request.url.resolve(loc)?.toString() ?: error("Неверный URL редиректа")
                                    return@use
                                }
                                if (!resp.isSuccessful) error("Ошибка загрузки APK: HTTP ${resp.code}")
                                val body = resp.body ?: error("Пустой ответ")
                                val contentLen = body.contentLength()
                                if (contentLen > 250L * 1024L * 1024L) error("Файл обновления слишком большой")
                                val digest = MessageDigest.getInstance("SHA-256")
                                var written = 0L
                                var lastEmitMs = 0L
                                onProgress(ApkDownloadProgress(0L, contentLen, "Скачиваем обновление…"))
                                FileOutputStream(outFile).use { fos ->
                                    body.byteStream().use { inp ->
                                        val buf = ByteArray(32 * 1024)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val r = inp.read(buf)
                                            if (r < 0) break
                                            if (r == 0) continue
                                            written += r
                                            if (written > 250L * 1024L * 1024L) {
                                                error("Превышен допустимый размер APK")
                                            }
                                            digest.update(buf, 0, r)
                                            fos.write(buf, 0, r)
                                            val now = System.currentTimeMillis()
                                            if (now - lastEmitMs >= 200L) {
                                                lastEmitMs = now
                                                onProgress(ApkDownloadProgress(written, contentLen, "Скачиваем обновление…"))
                                            }
                                        }
                                    }
                                    fos.fd.sync()
                                }
                                onProgress(ApkDownloadProgress(written, if (contentLen > 0L) contentLen else written, "Проверяем подпись и целостность…"))
                                if (!expectedSha256.isNullOrBlank()) {
                                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                                    if (!actual.equals(expectedSha256, ignoreCase = true)) {
                                        throw SecurityException("Несовпадение SHA-256 контрольной суммы APK")
                                    }
                                }
                                if (!verifySameAppSignature(context, outFile)) {
                                    throw SecurityException("Подпись APK не совпадает с установленным приложением")
                                }
                                downloaded = true
                            }
                        } finally {
                            cancelWatcher.cancel()
                        }
                    }
                    if (downloaded) break
                    current = nextRedirect ?: error("Неожиданный обрыв редиректа")
                }
                if (!downloaded || !outFile.isFile || outFile.length() < 100_000L) {
                    return@withContext Result.failure(IllegalStateException("Не удалось скачать корректный APK"))
                }
                keepFile = true
                // Prune older APKs only AFTER the new APK is verified
                updatesDir.listFiles()?.forEach { old ->
                    if (old.isFile && old.name != outFile.name && old.name.endsWith(".apk", ignoreCase = true)) {
                        runCatching { old.delete() }
                    }
                }
                return@withContext Result.success(outFile)
            } finally {
                if (!keepFile && outFile.exists()) {
                    runCatching { outFile.delete() }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagnosticsLog.record("UPDATER", t.message ?: "update error")
            Result.failure(t)
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    @Suppress("DEPRECATION")
    private fun verifySameAppSignature(context: Context, apkFile: File): Boolean {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
            val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
            installed.isNotEmpty() && installed == archive
        } else {
            val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                .signatures?.map { it.toCharsString() }?.toSet().orEmpty()
            val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                ?.signatures?.map { it.toCharsString() }?.toSet().orEmpty()
            installed.isNotEmpty() && installed == archive
        }
    }

    fun isVersionNewer(candidate: String, current: String): Boolean {
        val cParts = candidate.split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        val curParts = current.split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        val maxLen = maxOf(cParts.size, curParts.size)
        for (i in 0 until maxLen) {
            val a = cParts.getOrElse(i) { 0 }
            val b = curParts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    fun postUpdateNotification(context: Context, info: ReleaseUpdateInfo) {
        if (!info.isNewer || info.apkUrl.isNullOrBlank()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val prefs = context.getSharedPreferences("tuneark_updater_prefs", Context.MODE_PRIVATE)
        if (prefs.getString("last_notified_ver", null) == info.version) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(NotificationManager::class.java)
            if (mgr != null && mgr.getNotificationChannel(UPDATE_CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(UPDATE_CHANNEL_ID, "Обновления TuneArk", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_UPDATES, true)
        }
        val pending = PendingIntent.getActivity(
            context,
            UPDATE_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val preview = info.releaseNotes.lineSequence().firstOrNull { it.isNotBlank() }?.take(120)
            ?: "Нажмите, чтобы скачать и установить обновление"
        val notif = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tuneark)
            .setContentTitle("Вышел новый TuneArk v${info.version}")
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(info.releaseNotes.ifBlank { preview }.take(400)))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(UPDATE_NOTIFICATION_ID, notif) }
            .onSuccess { prefs.edit().putString("last_notified_ver", info.version).apply() }
    }
}
