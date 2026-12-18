package com.savewave.desktop.audio

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import java.util.Locale

@Suppress("FunctionName")
interface MpvLibrary : Library {
    fun mpv_client_api_version(): Long
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer?)
    fun mpv_command(ctx: Pointer, args: StringArray): Int
    fun mpv_terminate_destroy(ctx: Pointer)
}

data class LoadedMpv(
    val lib: MpvLibrary,
    val source: String
)

object LibMpvLocator {
    fun tryLoad(): Pair<LoadedMpv?, String> {
        val os = System.getProperty("os.name").lowercase(Locale.US)
        val candidates = LinkedHashSet<String>()

        System.getProperty("tuneark.mpv.path")?.trim()?.takeIf { it.isNotBlank() }?.let { candidates += it }
        System.getenv("TUNEARK_MPV_PATH")?.trim()?.takeIf { it.isNotBlank() }?.let { candidates += it }

        val appDir = runCatching {
            File(LibMpvLocator::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        }.getOrNull()

        val resourceDir = System.getProperty("compose.application.resources.dir")
            ?.trim()?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isDirectory }
        val devResourcesWin = File(System.getProperty("user.dir"), "desktop/appResources/windows")
            .takeIf { os.contains("win") && it.isDirectory }
            ?: File(System.getProperty("user.dir"), "appResources/windows").takeIf { os.contains("win") && it.isDirectory }

        val libNames = when {
            os.contains("win") -> listOf("mpv-2.dll", "libmpv-2.dll", "mpv-1.dll", "mpv-2", "mpv")
            os.contains("mac") -> listOf("libmpv.2.dylib", "libmpv.dylib", "mpv")
            else -> listOf("libmpv.so.2", "libmpv.so", "mpv")
        }

        val probeDirs = listOfNotNull(resourceDir, devResourcesWin, appDir).distinct()
        for (dir in probeDirs) {
            for (name in libNames) {
                File(dir, name).takeIf { it.isFile }?.let { candidates += it.absolutePath }
                File(dir, "mpv/$name").takeIf { it.isFile }?.let { candidates += it.absolutePath }
            }
        }
        if (os.contains("mac")) {
            listOf("/opt/homebrew/lib/libmpv.dylib", "/usr/local/lib/libmpv.dylib").forEach { p ->
                if (File(p).isFile) candidates += p
            }
        } else if (!os.contains("win")) {
            listOf(
                "/usr/lib/x86_64-linux-gnu/libmpv.so.2",
                "/usr/lib/aarch64-linux-gnu/libmpv.so.2",
                "/usr/lib/libmpv.so.2",
                "/usr/lib/libmpv.so"
            ).forEach { p ->
                if (File(p).isFile) candidates += p
            }
        }
        candidates += libNames

        var lastErr = "libmpv не найден"
        val kernel32 = if (os.contains("win")) {
            runCatching { Native.load("kernel32", Kernel32DllDir::class.java) }.getOrNull()
        } else null
        for (c in candidates) {
            val f = File(c)
            val setDir = if (kernel32 != null && f.isAbsolute && f.parentFile?.isDirectory == true) {
                runCatching { kernel32.SetDllDirectoryW(WString(f.parentFile.absolutePath)) }.getOrDefault(false)
            } else false
            val loaded = try {
                runCatching {
                    val lib = Native.load(c, MpvLibrary::class.java)
                    LoadedMpv(lib, c)
                }.onFailure { lastErr = it.message ?: it.javaClass.simpleName }.getOrNull()
            } finally {
                if (setDir) runCatching { kernel32?.SetDllDirectoryW(null) }
            }
            if (loaded != null) {
                return loaded to "libmpv подключён ($c)"
            }
        }
        val hint = when {
            os.contains("win") -> "Положите mpv-2.dll рядом с приложением или задайте TUNEARK_MPV_PATH"
            os.contains("mac") -> "Установите: brew install mpv"
            else -> "Установите пакет libmpv2 / mpv"
        }
        return null to "$hint ($lastErr)"
    }
}

@Suppress("FunctionName")
private interface Kernel32DllDir : StdCallLibrary {
    fun SetDllDirectoryW(lpPathName: WString?): Boolean
}
