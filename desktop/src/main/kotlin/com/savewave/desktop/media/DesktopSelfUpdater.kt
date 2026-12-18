package com.savewave.desktop.media

import com.savewave.app.data.AtomicFiles
import com.savewave.app.network.DesktopReleaseAsset
import com.savewave.app.network.DesktopUpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DesktopUpdateDownloadState(
    val isDownloading: Boolean = false,
    val progress01: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val stage: String = ""
)

/**
 * Downloads verified GitHub Release installers inside TuneArk Desktop with live progress
 * and launches the native OS installer directly (Windows Setup.exe/.msi, macOS .dmg, Linux .deb).
 */
class DesktopSelfUpdater(
    private val dataDir: File,
    baseClient: OkHttpClient = defaultClient()
) {
    private val http: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    private val _state = MutableStateFlow(DesktopUpdateDownloadState())
    val state: StateFlow<DesktopUpdateDownloadState> = _state.asStateFlow()

    suspend fun downloadInstaller(asset: DesktopReleaseAsset): Result<File> = withContext(Dispatchers.IO) {
        if (!DesktopUpdateChecker.isAllowedGitHubUrl(asset.downloadUrl)) {
            return@withContext Result.failure(IllegalArgumentException("Недопустимый URL обновления"))
        }
        val safeName = sanitizeInstallerFilename(asset.name)
        val updatesDir = File(dataDir, "updates").apply { mkdirs() }
        val targetFile = File(updatesDir, safeName)
        val partFile = File(updatesDir, "$safeName.part")

        _state.value = DesktopUpdateDownloadState(isDownloading = true, stage = "Подключение к GitHub Releases…")
        try {
            var currentUrl = asset.downloadUrl
            var downloaded = false
            for (hop in 0..5) {
                currentCoroutineContext().ensureActive()
                require(DesktopUpdateChecker.isAllowedGitHubUrl(currentUrl)) { "Заблокирован небезопасный редирект" }
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "TuneArk-Desktop-Updater")
                    .build()
                var nextUrl: String? = null
                http.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location") ?: error("Редирект без Location (${resp.code})")
                        nextUrl = resp.request.url.resolve(loc)?.toString() ?: error("Некорректный редирект")
                        return@use
                    }
                    if (!resp.isSuccessful) error("Ошибка загрузки HTTP ${resp.code}")
                    val body = resp.body ?: error("Пустой ответ сервера")
                    val total = body.contentLength()
                    if (total > MAX_INSTALLER_BYTES) error("Файл обновления слишком большой")

                    var written = 0L
                    var lastEmitMs = 0L
                    FileOutputStream(partFile).use { fos ->
                        body.byteStream().use { inp ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = inp.read(buf)
                                if (n < 0) break
                                if (n > 0) {
                                    written += n
                                    if (written > MAX_INSTALLER_BYTES) error("Превышен лимит размера установщика")
                                    fos.write(buf, 0, n)
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmitMs >= 120L) {
                                        lastEmitMs = now
                                        val frac = if (total > 0L) (written.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                        val mbDone = String.format(Locale.US, "%.1f", written / 1_048_576.0)
                                        val mbTot = if (total > 0L) "/" + String.format(Locale.US, "%.1f", total / 1_048_576.0) else ""
                                        _state.value = DesktopUpdateDownloadState(
                                            isDownloading = true,
                                            progress01 = frac,
                                            downloadedBytes = written,
                                            totalBytes = total,
                                            stage = "Скачивание ${asset.name}: $mbDone$mbTot МБ"
                                        )
                                    }
                                }
                            }
                        }
                        fos.fd.sync()
                    }
                    require(written >= 1024L * 1024L) { "Загружен неполный файл установщика ($written байт)" }
                    AtomicFiles.moveReplacing(partFile, targetFile)
                    downloaded = true
                }
                if (downloaded) break
                currentUrl = nextUrl ?: error("Прерван редирект загрузки")
            }
            require(downloaded && targetFile.isFile) { "Не удалось скачать файл обновления" }
            _state.value = DesktopUpdateDownloadState(isDownloading = false, progress01 = 1f, stage = "Запуск установщика…")
            Result.success(targetFile)
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            _state.value = DesktopUpdateDownloadState()
            throw ce
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            _state.value = DesktopUpdateDownloadState()
            Result.failure(t)
        }
    }

    fun launchInstaller(
        file: File,
        osName: String = System.getProperty("os.name").orEmpty()
    ): Result<Boolean> = runCatching {
        require(file.isFile) { "Файл установщика не найден" }
        val os = osName.lowercase(Locale.US)
        val ext = file.extension.lowercase(Locale.US)
        when {
            os.contains("win") -> {
                when (ext) {
                    "exe" -> ProcessBuilder(file.absolutePath).start()
                    "msi" -> ProcessBuilder("msiexec.exe", "/i", file.absolutePath).start()
                    else -> error("Неподдерживаемый формат для Windows: .$ext")
                }
                true // caller should exit app so Windows installer replaces cleanly without reboot
            }
            os.contains("mac") -> {
                ProcessBuilder("open", file.absolutePath).start()
                false
            }
            else -> {
                ProcessBuilder("xdg-open", file.absolutePath).start()
                false
            }
        }
    }

    companion object {
        private const val MAX_INSTALLER_BYTES = 350L * 1024L * 1024L

        internal fun sanitizeInstallerFilename(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('.')
            return base.ifBlank { "TuneArk-update.bin" }.take(120)
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder().build()
    }
}
