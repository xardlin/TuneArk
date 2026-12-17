package com.savewave.app.data

import com.savewave.app.media.ArtworkAndLyricsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

data class StorageBreakdown(
    val audioTracksBytes: Long = 0L,
    val orphanAudioBytes: Long = 0L,
    val orphanAudioCount: Int = 0,
    val mixCacheBytes: Long = 0L,
    val coversCacheBytes: Long = 0L,
    val lyricsCacheBytes: Long = 0L,
    val updatesCacheBytes: Long = 0L,
    val backupsBytes: Long = 0L
) {
    val totalCacheBytes: Long
        get() = mixCacheBytes + coversCacheBytes + updatesCacheBytes

    val totalAllBytes: Long
        get() = audioTracksBytes + orphanAudioBytes + mixCacheBytes + coversCacheBytes +
            lyricsCacheBytes + updatesCacheBytes + backupsBytes
}

/** Measures app storage usage and safely clears temporary caches / orphaned audio files. */
object StorageInspector {

    suspend fun inspect(
        store: TrackStore,
        cacheDir: File,
        filesDir: File,
        excludedPaths: Set<String> = emptySet()
    ): StorageBreakdown = withContext(Dispatchers.IO) {
        val activeSet = buildActivePathSet(store, excludedPaths)
        val audioDirFiles = listRegularFiles(store.audioDir)
        var trackedAudio = 0L
        var orphanAudio = 0L
        var orphanCount = 0
        for (f in audioDirFiles) {
            val len = f.length().coerceAtLeast(0L)
            if (isPathInSet(f, activeSet)) trackedAudio += len
            else {
                orphanAudio += len
                orphanCount++
            }
        }
        val (mixBytes, _) = dirSizeAndCount(store.mixCacheDir)
        val (coversBytes, _) = dirSizeAndCount(File(filesDir, "covers"))
        val (lyricsBytes, _) = dirSizeAndCount(File(filesDir, "lyrics"))
        val (updatesBytes, _) = dirSizeAndCount(File(cacheDir, "updates"))
        val (backupsBytes, _) = dirSizeAndCount(File(filesDir, "backups"))
        StorageBreakdown(
            audioTracksBytes = trackedAudio,
            orphanAudioBytes = orphanAudio,
            orphanAudioCount = orphanCount,
            mixCacheBytes = mixBytes,
            coversCacheBytes = coversBytes,
            lyricsCacheBytes = lyricsBytes,
            updatesCacheBytes = updatesBytes,
            backupsBytes = backupsBytes
        )
    }

    suspend fun clearCaches(
        store: TrackStore,
        cacheDir: File,
        filesDir: File,
        artworkRepo: ArtworkAndLyricsRepository?,
        excludedPaths: Set<String> = emptySet()
    ): Long = withContext(Dispatchers.IO) {
        var freed = 0L
        val activeNow = buildActivePathSet(store, excludedPaths)
        for (f in listRegularFiles(store.mixCacheDir)) {
            if (!isPathInSet(f, activeNow)) {
                val len = f.length().coerceAtLeast(0L)
                if (runCatching { f.delete() }.getOrDefault(false)) freed += len
            }
        }
        for (dir in listOf(File(filesDir, "covers"), File(cacheDir, "updates"))) {
            for (f in listRegularFiles(dir)) {
                val len = f.length().coerceAtLeast(0L)
                if (runCatching { f.delete() }.getOrDefault(false)) freed += len
            }
        }
        artworkRepo?.clearMemCache()
        freed
    }

    suspend fun pruneOrphanAudio(
        store: TrackStore,
        excludedPaths: Set<String> = emptySet()
    ): Int = withContext(Dispatchers.IO) {
        val candidates = listRegularFiles(store.audioDir)
        var removed = 0
        for (f in candidates) {
            val activeNow = buildActivePathSet(store, excludedPaths)
            if (!isPathInSet(f, activeNow)) {
                val existed = f.isFile
                store.deleteAppOwnedAudioFile(f.absolutePath)
                if (existed && !f.exists()) removed++
            }
        }
        removed
    }

    private fun buildActivePathSet(store: TrackStore, extra: Set<String>): HashSet<String> {
        val set = HashSet<String>()
        val tracks = store.state.value.tracks
        for (t in tracks) {
            t.localPath?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { p ->
                set += p
                runCatching { File(p).canonicalPath }.getOrNull()?.let { set += it }
            }
        }
        for (p in extra) {
            if (p.isNotBlank() && !p.startsWith("content://")) {
                set += p
                runCatching { File(p).canonicalPath }.getOrNull()?.let { set += it }
            }
        }
        return set
    }

    private fun isPathInSet(f: File, set: Set<String>): Boolean {
        if (f.absolutePath in set) return true
        val canon = runCatching { f.canonicalPath }.getOrNull()
        return canon != null && canon in set
    }

    private fun listRegularFiles(dir: File): List<File> {
        if (!dir.isDirectory) return emptyList()
        val out = mutableListOf<File>()
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val children = cur.listFiles() ?: continue
            for (c in children) {
                if (runCatching { Files.isSymbolicLink(c.toPath()) }.getOrDefault(false)) continue
                if (c.isDirectory) stack.addLast(c)
                else if (c.isFile) out += c
            }
        }
        return out
    }

    private fun dirSizeAndCount(dir: File): Pair<Long, Int> {
        var bytes = 0L
        var count = 0
        for (f in listRegularFiles(dir)) {
            bytes += f.length().coerceAtLeast(0L)
            count++
        }
        return bytes to count
    }
}
