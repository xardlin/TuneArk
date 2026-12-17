package com.savewave.app.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.model.ExportFolderTemplate
import com.savewave.app.model.TrackItem
import com.savewave.app.model.WebDavConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

class ExportManager(
    private val context: Context,
    private val client: OkHttpClient
) {

    suspend fun exportToPhoneMusic(
        tracks: List<TrackItem>,
        folderName: String,
        template: ExportFolderTemplate = ExportFolderTemplate.BY_PLAYLIST
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val ready = tracks.filter { !it.localPath.isNullOrBlank() && File(it.localPath!!).isFile }
            require(ready.isNotEmpty()) { "Нет скачанных треков для экспорта." }
            val safeFolder = sanitizeSegment(folderName).ifBlank { "TuneArk" }
            var exported = 0

            val seenTargets = mutableSetOf<String>()
            for (track in ready) {
                val src = File(track.localPath!!)
                val ext = extractTrackExt(track, src)
                val (relSubPath, fileName) = resolveExportTarget(track, ext, safeFolder, template, seenTargets)
                val mime = mimeForExt(ext)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Audio.Media.TITLE, track.title)
                        put(MediaStore.Audio.Media.ARTIST, track.artist)
                        track.albumName?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.ALBUM, it) }
                        put(MediaStore.Audio.Media.MIME_TYPE, mime)
                        put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        put(MediaStore.Audio.Media.RELATIVE_PATH, relSubPath)
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                        ?: continue
                    try {
                        val out = context.contentResolver.openOutputStream(uri)
                        if (out == null) {
                            context.contentResolver.delete(uri, null, null)
                            continue
                        }
                        out.use { o -> src.inputStream().use { inp -> inp.copyTo(o) } }
                        values.clear()
                        values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                        context.contentResolver.update(uri, values, null, null)
                        writeLrcSidecarLegacyOrDocuments(src, fileName)
                        exported++
                    } catch (_: Exception) {
                        runCatching { context.contentResolver.delete(uri, null, null) }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                    val sub = relSubPath.removePrefix("${Environment.DIRECTORY_MUSIC}/")
                    val destDir = File(root, sub).apply { mkdirs() }
                    var destFile = File(destDir, fileName)
                    if (destFile.exists() && destFile.length() != src.length()) {
                        val dot = fileName.lastIndexOf('.')
                        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
                        val suffix = if (dot > 0) fileName.substring(dot) else ""
                        var n = 2
                        while (destFile.exists() && destFile.length() != src.length()) {
                            destFile = File(destDir, "$stem ($n)$suffix")
                            n++
                        }
                    }
                    src.copyTo(destFile, overwrite = true)
                    MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mime), null)
                    writeLrcSidecarLegacyOrDocuments(src, fileName, legacyDir = destDir)
                    exported++
                }
            }
            exported
        }
    }

    suspend fun exportM3u8Playlist(
        tracks: List<TrackItem>,
        playlistName: String,
        template: ExportFolderTemplate = ExportFolderTemplate.BY_PLAYLIST
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = sanitizeSegment(playlistName).ifBlank { "TuneArk" }
            val seenTargets = mutableSetOf<String>()
            val sourceTracks = tracks.filter { !it.localPath.isNullOrBlank() }.ifEmpty { tracks }
            val lines = buildString {
                appendLine("#EXTM3U")
                for (t in sourceTracks) {
                    val dur = t.durationSec.coerceAtLeast(0L)
                    appendLine("#EXTINF:$dur,${t.artist} - ${t.title}")
                    val ext = extractTrackExt(t, t.localPath?.let { File(it) })
                    val (relSubPath, fileName) = resolveExportTarget(t, ext, safeName, template, seenTargets)
                    appendLine("../../$relSubPath/$fileName")
                }
            }
            val fileName = "$safeName.m3u8"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "audio/x-mpegurl")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TuneArk")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Не удалось создать файл M3U8 в Загрузках")
                try {
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: error("Не удалось открыть поток записи M3U8")
                    out.use { it.write(lines.toByteArray(Charsets.UTF_8)) }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                    throw t
                }
                "Download/TuneArk/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TuneArk").apply { mkdirs() }
                val f = File(dir, fileName)
                f.writeText(lines, Charsets.UTF_8)
                f.absolutePath
            }
        }
    }

    private fun resolveExportTarget(
        track: TrackItem,
        ext: String,
        safeFolder: String,
        template: ExportFolderTemplate,
        seenTargets: MutableSet<String>
    ): Pair<String, String> {
        val safeArtist = sanitizeSegment(track.artist).ifBlank { "Unknown" }
        val safeTitle = sanitizeSegment(track.title).ifBlank { "Track" }
        val (relSubPath, baseStem) = when (template) {
            ExportFolderTemplate.BY_PLAYLIST -> "${Environment.DIRECTORY_MUSIC}/TuneArk/$safeFolder" to "$safeArtist - $safeTitle"
            ExportFolderTemplate.BY_ARTIST -> "${Environment.DIRECTORY_MUSIC}/TuneArk/$safeArtist" to safeTitle
            ExportFolderTemplate.FLAT -> "${Environment.DIRECTORY_MUSIC}/TuneArk" to "$safeArtist - $safeTitle"
        }
        var candidate = "$baseStem.$ext"
        var index = 2
        while (!seenTargets.add("$relSubPath/$candidate".lowercase())) {
            candidate = "$baseStem ($index).$ext"
            index++
        }
        return relSubPath to candidate
    }

    private fun extractTrackExt(track: TrackItem, file: File?): String =
        track.localExt?.takeIf { it.isNotBlank() }
            ?: file?.extension?.takeIf { it.isNotBlank() }
            ?: "m4a"

    suspend fun uploadToWebDav(
        tracks: List<TrackItem>,
        config: WebDavConfig,
        password: String,
        playlistName: String,
        onUploaded: (TrackItem, String) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val base = config.baseUrl.trim().trimEnd('/')
            require(base.startsWith("https://")) {
                "Для безопасности WebDAV должен использовать HTTPS (например https://webdav.yandex.ru)."
            }
            require(config.username.isNotBlank() && password.isNotBlank()) {
                "Укажите логин и пароль (пароль приложения) WebDAV."
            }
            val ready = tracks.filter { !it.localPath.isNullOrBlank() && File(it.localPath!!).isFile }
            require(ready.isNotEmpty()) { "Нет оффлайн-треков для загрузки в облако." }

            val authHeader = Credentials.basic(config.username.trim(), password)
            val rootSeg = sanitizeSegment(config.remoteFolder).ifBlank { "SaveWave" }
            val plSeg = sanitizeSegment(playlistName).ifBlank { "Playlist" }

            ensureMkcol("$base/$rootSeg", authHeader)
            ensureMkcol("$base/$rootSeg/$plSeg", authHeader)

            var uploaded = 0
            for (track in ready) {
                val src = File(track.localPath!!)
                val ext = track.localExt?.ifBlank { "m4a" } ?: src.extension.ifBlank { "m4a" }
                val fileName = "${sanitizeSegment(track.artist)} - ${sanitizeSegment(track.title)}.$ext"
                val remotePath = "$rootSeg/$plSeg/$fileName"
                if (track.cloudUploadedPath == remotePath) {
                    uploaded++
                    continue
                }
                val req = Request.Builder()
                    .url("$base/$rootSeg/$plSeg/${java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")}")
                    .header("Authorization", authHeader)
                    .put(src.asRequestBody(mimeForExt(ext).toMediaType()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful || resp.code == 201 || resp.code == 204) {
                        onUploaded(track, remotePath)
                        uploaded++
                    }
                }
            }
            uploaded
        }
    }

    suspend fun uploadBackupJsonToWebDav(
        backupJson: String,
        config: WebDavConfig,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = config.baseUrl.trim().trimEnd('/')
            require(base.startsWith("https://")) { "WebDAV должен использовать HTTPS." }
            require(config.username.isNotBlank() && password.isNotBlank()) { "Укажите логин и пароль WebDAV." }
            val authHeader = Credentials.basic(config.username.trim(), password)
            val rootSeg = sanitizeSegment(config.remoteFolder).ifBlank { "TuneArk" }
            ensureMkcol("$base/$rootSeg", authHeader)
            val remotePath = "$rootSeg/tuneark_backup.json"
            val req = Request.Builder()
                .url("$base/$remotePath")
                .header("Authorization", authHeader)
                .put(backupJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 201 && resp.code != 204) {
                    error("Ошибка WebDAV HTTP ${resp.code}")
                }
            }
            remotePath
        }
    }

    suspend fun downloadBackupJsonFromWebDav(
        config: WebDavConfig,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = config.baseUrl.trim().trimEnd('/')
            require(base.startsWith("https://")) { "WebDAV должен использовать HTTPS." }
            require(config.username.isNotBlank() && password.isNotBlank()) { "Укажите логин и пароль WebDAV." }
            val authHeader = Credentials.basic(config.username.trim(), password)
            val rootSeg = sanitizeSegment(config.remoteFolder).ifBlank { "TuneArk" }
            val req = Request.Builder()
                .url("$base/$rootSeg/tuneark_backup.json")
                .header("Authorization", authHeader)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Бэкап не найден на WebDAV (HTTP ${resp.code})")
                resp.body?.string()?.takeIf { it.isNotBlank() } ?: error("Пустой файл бэкапа")
            }
        }
    }

    private fun writeLrcSidecarLegacyOrDocuments(srcAudio: File, audioFileName: String, legacyDir: File? = null) {
        val lrc = AudioTagWriter.readEmbeddedLyrics(srcAudio)
            ?.takeIf { it.contains('[') && it.contains(':') }
            ?: return
        val lrcName = audioFileName.substringBeforeLast('.') + ".lrc"
        if (legacyDir != null) {
            runCatching { File(legacyDir, lrcName).writeText(lrc, Charsets.UTF_8) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, lrcName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TuneArk/Lyrics")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching
                context.contentResolver.openOutputStream(uri)?.use { it.write(lrc.toByteArray(Charsets.UTF_8)) }
            }
        }
    }

    private fun ensureMkcol(url: String, authHeader: String) {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .method("MKCOL", null)
            .build()
        runCatching { client.newCall(req).execute().close() }
    }

    private fun mimeForExt(ext: String): String = when (ext.lowercase()) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "webm" -> "audio/webm"
        else -> "audio/mp4"
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(80)
}
