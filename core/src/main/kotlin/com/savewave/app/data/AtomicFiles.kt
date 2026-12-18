package com.savewave.app.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Atomic file-write helpers using write-to-temp, optional fd.sync(), and POSIX atomic/replace move. */
object AtomicFiles {

    fun writeBytesAtomic(target: File, bytes: ByteArray, sync: Boolean = true) {
        val parent = target.parentFile ?: error("Target file has no parent: $target")
        parent.mkdirs()
        val tmp = File.createTempFile("${target.name}.", ".tmp", parent)
        var moved = false
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                if (sync) fos.fd.sync()
            }
            moveReplacing(tmp, target)
            moved = true
        } finally {
            if (!moved && tmp.exists()) runCatching { tmp.delete() }
        }
    }

    fun writeTextAtomic(target: File, text: String, sync: Boolean = true) {
        writeBytesAtomic(target, text.toByteArray(Charsets.UTF_8), sync = sync)
    }

    fun copyAtomic(source: File, target: File, sync: Boolean = false): Boolean {
        if (!source.isFile) return false
        val parent = target.parentFile ?: error("Target file has no parent: $target")
        parent.mkdirs()
        val tmp = File.createTempFile("${target.name}.", ".bak.tmp", parent)
        var moved = false
        try {
            source.inputStream().use { inp ->
                FileOutputStream(tmp).use { fos ->
                    inp.copyTo(fos, 16 * 1024)
                    if (sync) fos.fd.sync()
                }
            }
            moveReplacing(tmp, target)
            moved = true
            return true
        } finally {
            if (!moved && tmp.exists()) runCatching { tmp.delete() }
        }
    }

    fun moveReplacing(source: File, target: File) {
        runCatching {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        }.getOrElse {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}
