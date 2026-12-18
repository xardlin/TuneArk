package com.savewave.app.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.InputStream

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
            val ready = tracks.filter { isReadyLocalSource(it.localPath) }
                .distinctBy { if (it.isVirtualClip) it.localPath else it.id }
            require(ready.isNotEmpty()) { "Нет скачанных треков для экспорта." }
            val safeFolder = sanitizeSegment(folderName).ifBlank { "TuneArk" }
            var exported = 0

            val seenTargets = mutableSetOf<String>()
            for (track in ready) {
                val srcPath = track.localPath!!
                val srcFile = if (srcPath.startsWith("content://")) null else File(srcPath)
                val ext = extractTrackExt(track, srcFile)
                val (relSubPath, fileName) = resolveExportTarget(track, ext, safeFolder, template, seenTargets)
                val mime = mimeForExt(ext)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    if (mediaStoreEntryExists(fileName, relSubPath)) {
                        exported++
                        continue
                    }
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
                        val inp = openLocalSourceStream(srcPath)
                        if (out == null || inp == null) {
                            runCatching { out?.close() }
                            runCatching { inp?.close() }
                            context.contentResolver.delete(uri, null, null)
                            continue
                        }
                        out.use { o -> inp.use { i -> i.copyTo(o) } }
                        values.clear()
                        values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                        context.contentResolver.update(uri, values, null, null)
                        if (srcFile != null) writeLrcSidecarLegacyOrDocuments(srcFile, fileName)
                        exported++
                    } catch (_: Exception) {
                        runCatching { context.contentResolver.delete(uri, null, null) }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                    val sub = relSubPath.removePrefix("${Environment.DIRECTORY_MUSIC}/")
                    val destDir = File(root, sub).apply { mkdirs() }
                    val srcLen = localSourceLength(srcPath)
                    var destFile = File(destDir, fileName)
                    if (destFile.exists() && srcLen > 0L && destFile.length() != srcLen) {
                        val dot = fileName.lastIndexOf('.')
                        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
                        val suffix = if (dot > 0) fileName.substring(dot) else ""
                        var n = 2
                        while (destFile.exists() && destFile.length() != srcLen) {
                            destFile = File(destDir, "$stem ($n)$suffix")
                            n++
                        }
                    }
                    val inp = openLocalSourceStream(srcPath) ?: continue
                    inp.use { i -> destFile.outputStream().use { o -> i.copyTo(o) } }
                    MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mime), null)
                    if (srcFile != null) writeLrcSidecarLegacyOrDocuments(srcFile, fileName, legacyDir = destDir)
                    exported++
                }
            }
            exported
        }
    }

    private fun mediaStoreEntryExists(displayName: String, relativePath: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val normalizedRel = if (relativePath.endsWith("/")) relativePath else "$relativePath/"
        val sel = "${MediaStore.Audio.Media.DISPLAY_NAME}=? AND (${MediaStore.Audio.Media.RELATIVE_PATH}=? OR ${MediaStore.Audio.Media.RELATIVE_PATH}=?)"
        val args = arrayOf(displayName, normalizedRel, normalizedRel.removeSuffix("/"))
        return runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID),
                sel,
                args,
                null
            )?.use { c -> c.moveToFirst() } ?: false
        }.getOrDefault(false)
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
                    val localFile = t.localPath?.takeIf { !it.startsWith("content://") }?.let { File(it) }
                    val ext = extractTrackExt(t, localFile)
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

    internal fun resolveExportTarget(
        track: TrackItem,
        ext: String,
        safeFolder: String,
        template: ExportFolderTemplate,
        seenTargets: MutableSet<String>
    ): Pair<String, String> = Companion.resolveExportTarget(track, ext, safeFolder, template, seenTargets)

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
            val baseHttpUrl = config.baseUrl.trim().toHttpUrlOrNull()
                ?: error("Укажите корректный HTTPS URL WebDAV.")
            require(baseHttpUrl.isHttps) {
                "Для безопасности WebDAV должен использовать HTTPS (например https://webdav.yandex.ru)."
            }
            require(config.username.isNotBlank() && password.isNotBlank()) {
                "Укажите логин и пароль (пароль приложения) WebDAV."
            }
            val ready = tracks.filter { isReadyLocalSource(it.localPath) }
                .distinctBy { if (it.isVirtualClip) it.localPath else it.id }
            require(ready.isNotEmpty()) { "Нет оффлайн-треков для загрузки в облако." }

            val authHeader = Credentials.basic(config.username.trim(), password)
            val rootSeg = sanitizeSegment(config.remoteFolder).ifBlank { "TuneArk" }
            val plSeg = sanitizeSegment(playlistName).ifBlank { "Playlist" }

            val rootUrl = baseHttpUrl.newBuilder().addPathSegment(rootSeg).build()
            val plUrl = rootUrl.newBuilder().addPathSegment(plSeg).build()
            ensureMkcol(rootUrl.toString(), authHeader)
            ensureMkcol(plUrl.toString(), authHeader)

            var uploaded = 0
            var lastHttpErr: String? = null
            for (track in ready) {
                val srcPath = track.localPath!!
                val srcFile = if (srcPath.startsWith("content://")) null else File(srcPath)
                val ext = extractTrackExt(track, srcFile)
                val fileName = "${sanitizeSegment(track.artist)} - ${sanitizeSegment(track.title)}.$ext"
                val remotePath = "$rootSeg/$plSeg/$fileName"
                if (track.cloudUploadedPath == remotePath) {
                    uploaded++
                    continue
                }
                val body = buildRequestBody(srcPath, mimeForExt(ext).toMediaType()) ?: continue
                val fileUrl = plUrl.newBuilder().addPathSegment(fileName).build()
                val req = Request.Builder()
                    .url(fileUrl)
                    .header("Authorization", authHeader)
                    .put(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 401 || resp.code == 403) {
                        error("Ошибка авторизации WebDAV (HTTP ${resp.code})")
                    }
                    if (resp.isSuccessful || resp.code == 201 || resp.code == 204) {
                        onUploaded(track, remotePath)
                        uploaded++
                    } else {
                        lastHttpErr = "Ошибка WebDAV HTTP ${resp.code}"
                    }
                }
            }
            if (uploaded == 0 && lastHttpErr != null) error(lastHttpErr!!)
            uploaded
        }
    }

    suspend fun uploadBackupJsonToWebDav(
        backupJson: String,
        config: WebDavConfig,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val baseHttpUrl = config.baseUrl.trim().toHttpUrlOrNull()
                ?: error("Укажите корректный HTTPS URL WebDAV.")
            require(baseHttpUrl.isHttps) { "WebDAV должен использовать HTTPS." }
            require(config.username.isNotBlank() && password.isNotBlank()) { "Укажите логин и пароль WebDAV." }
            val authHeader = Credentials.basic(config.username.trim(), password)
            val rootSeg = sanitizeSegment(config.remoteFolder).ifBlank { "TuneArk" }
            val rootUrl = baseHttpUrl.newBuilder().addPathSegment(rootSeg).build()
            ensureMkcol(rootUrl.toString(), authHeader)
            val remotePath = "$rootSeg/tuneark_backup.json"
            val req = Request.Builder()
                .url(rootUrl.newBuilder().addPathSegment("tuneark_backup.json").build())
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
            val baseHttpUrl = config.baseUrl.trim().toHttpUrlOrNull()
                ?: error("Укажите корректный HTTPS URL WebDAV.")
            require(baseHttpUrl.isHttps) { "WebDAV должен использовать HTTPS." }
            require(config.username.isNotBlank() && password.isNotBlank()) { "Укажите логин и пароль WebDAV." }
            val authHeader = Credentials.basic(config.username.trim(), password)
            val rootSeg = sanitizeSegment(config.remoteFolder).ifBlank { "TuneArk" }
            val fileUrl = baseHttpUrl.newBuilder()
                .addPathSegment(rootSeg)
                .addPathSegment("tuneark_backup.json")
                .build()
            val req = Request.Builder()
                .url(fileUrl)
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

    private fun isReadyLocalSource(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        if (!path.startsWith("content://")) return File(path).isFile
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    private fun openLocalSourceStream(path: String): InputStream? = runCatching {
        if (path.startsWith("content://")) context.contentResolver.openInputStream(Uri.parse(path))
        else File(path).takeIf { it.isFile }?.inputStream()
    }.getOrNull()

    private fun localSourceLength(path: String): Long = runCatching {
        if (path.startsWith("content://")) {
            context.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")?.use { it.length } ?: -1L
        } else {
            File(path).takeIf { it.isFile }?.length() ?: -1L
        }
    }.getOrDefault(-1L)

    private fun buildRequestBody(path: String, mediaType: MediaType): RequestBody? {
        if (!path.startsWith("content://")) {
            val f = File(path)
            return if (f.isFile) f.asRequestBody(mediaType) else null
        }
        val uri = Uri.parse(path)
        val len = localSourceLength(path)
        return object : RequestBody() {
            override fun contentType(): MediaType = mediaType
            override fun contentLength(): Long = len
            override fun writeTo(sink: BufferedSink) {
                val inp = context.contentResolver.openInputStream(uri)
                    ?: error("Не удалось открыть локальный трек для загрузки")
                inp.use { stream -> stream.source().use { src -> sink.writeAll(src) } }
            }
        }
    }

    internal fun sanitizeSegment(raw: String): String = Companion.sanitizeSegment(raw)

    companion object {
        private val INVALID_SEGMENT_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
        private val WHITESPACE_RUN = Regex("""\s+""")

        internal fun sanitizeSegment(raw: String): String {
            val cleaned = raw.replace(INVALID_SEGMENT_CHARS, " ")
                .replace(WHITESPACE_RUN, " ")
                .trim()
                .trim('.')
                .trim()
                .take(80)
            return if (cleaned == "." || cleaned == "..") "" else cleaned
        }

        internal fun resolveExportTarget(
            track: TrackItem,
            ext: String,
            safeFolder: String,
            template: ExportFolderTemplate,
            seenTargets: MutableSet<String>
        ): Pair<String, String> {
            val musicRoot = Environment.DIRECTORY_MUSIC ?: "Music"
            val safeArtist = sanitizeSegment(track.artist).ifBlank { "Unknown" }
            val safeTitle = sanitizeSegment(track.title).ifBlank { "Track" }
            val cleanExt = sanitizeSegment(ext).ifBlank { "m4a" }
            val (relSubPath, baseStem) = when (template) {
                ExportFolderTemplate.BY_PLAYLIST -> "$musicRoot/TuneArk/$safeFolder" to "$safeArtist - $safeTitle"
                ExportFolderTemplate.BY_ARTIST -> "$musicRoot/TuneArk/$safeArtist" to safeTitle
                ExportFolderTemplate.FLAT -> "$musicRoot/TuneArk" to "$safeArtist - $safeTitle"
            }
            var candidate = "$baseStem.$cleanExt"
            var index = 2
            while (!seenTargets.add("$relSubPath/$candidate".lowercase())) {
                candidate = "$baseStem ($index).$cleanExt"
                index++
            }
            return relSubPath to candidate
        }
    }
}
