package com.savewave.desktop.audio

import com.savewave.app.network.DiagnosticsLog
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

    internal fun buildCandidatePaths(
        osName: String = System.getProperty("os.name").orEmpty(),
        explicitProp: String? = System.getProperty("tuneark.mpv.path"),
        explicitEnv: String? = System.getenv("TUNEARK_MPV_PATH"),
        resourceDirPath: String? = System.getProperty("compose.application.resources.dir"),
        appDir: File? = runCatching {
            File(LibMpvLocator::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        }.getOrNull(),
        userDir: String = System.getProperty("user.dir").orEmpty(),
        fileExists: (File) -> Boolean = { it.isFile }
    ): List<String> {
        val os = osName.lowercase(Locale.US)
        val isWin = os.contains("win")
        val isMac = os.contains("mac")
        val candidates = LinkedHashSet<String>()

        explicitProp?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
            candidates += if (isMac) File(raw).absolutePath else raw
        }
        explicitEnv?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
            candidates += if (isMac) File(raw).absolutePath else raw
        }

        val resourceDir = resourceDirPath?.trim()?.takeIf { it.isNotBlank() }?.let { File(it) }
        val devSubDir = when {
            isWin -> "windows"
            isMac -> "macos"
            else -> "linux"
        }
        // Only probe dev CWD appResources when running unpackaged (resourceDir == null) to prevent CWD library hijacking.
        val devDirs = if (resourceDir == null && userDir.isNotBlank()) {
            listOf(
                File(userDir, "desktop/appResources/$devSubDir"),
                File(userDir, "appResources/$devSubDir")
            )
        } else emptyList()
        val macBundleDirs = if (isMac && appDir != null) {
            listOf(
                File(appDir, "resources"),
                File(appDir.parentFile, "Resources"),
                File(appDir.parentFile, "app/resources")
            )
        } else emptyList()

        val libNames = when {
            isWin -> listOf("mpv-2.dll", "libmpv-2.dll", "mpv-1.dll")
            isMac -> listOf("libmpv.2.dylib", "libmpv.dylib")
            else -> listOf("libmpv.so.2", "libmpv.so.1", "libmpv.so")
        }

        val trustedProbeDirs = (listOfNotNull(resourceDir) + macBundleDirs + listOfNotNull(appDir)).distinct()
        for (dir in trustedProbeDirs) {
            for (name in libNames) {
                File(dir, "mpv/$name").takeIf(fileExists)?.let { candidates += it.absolutePath }
                File(dir, name).takeIf(fileExists)?.let { candidates += it.absolutePath }
            }
        }

        if (isMac) {
            listOf(
                "/opt/homebrew/lib/libmpv.2.dylib",
                "/opt/homebrew/lib/libmpv.dylib",
                "/usr/local/lib/libmpv.2.dylib",
                "/usr/local/lib/libmpv.dylib"
            ).forEach { p ->
                if (fileExists(File(p))) candidates += p
            }
            for (dir in devDirs) {
                for (name in libNames) {
                    File(dir, "mpv/$name").takeIf(fileExists)?.let { candidates += it.absolutePath }
                    File(dir, name).takeIf(fileExists)?.let { candidates += it.absolutePath }
                }
            }
            // Note: do NOT append relative bare dylib names on macOS — hardened runtime rejects relative dlopen
            // and JNA produces a 40-line classpath dump.
        } else if (!isWin) {
            listOf(
                "/usr/lib/x86_64-linux-gnu/libmpv.so.2",
                "/usr/lib/aarch64-linux-gnu/libmpv.so.2",
                "/usr/lib/x86_64-linux-gnu/libmpv.so.1",
                "/usr/lib/aarch64-linux-gnu/libmpv.so.1",
                "/usr/lib64/libmpv.so.2",
                "/usr/lib64/libmpv.so.1",
                "/usr/lib/libmpv.so.2",
                "/usr/lib/libmpv.so.1",
                "/usr/lib/libmpv.so"
            ).forEach { p ->
                if (fileExists(File(p))) candidates += p
            }
            for (dir in devDirs) {
                for (name in libNames) {
                    File(dir, "mpv/$name").takeIf(fileExists)?.let { candidates += it.absolutePath }
                    File(dir, name).takeIf(fileExists)?.let { candidates += it.absolutePath }
                }
            }
            candidates += listOf("libmpv.so.2", "libmpv.so.1", "mpv")
        } else {
            for (dir in devDirs) {
                for (name in libNames) {
                    File(dir, "mpv/$name").takeIf(fileExists)?.let { candidates += it.absolutePath }
                    File(dir, name).takeIf(fileExists)?.let { candidates += it.absolutePath }
                }
            }
            candidates += listOf("mpv-2", "mpv")
        }

        return candidates.toList()
    }

    fun tryLoad(): Pair<LoadedMpv?, String> {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        val candidates = buildCandidatePaths(osName = os)
        val errors = mutableListOf<String>()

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
                }.onFailure { err ->
                    val firstLine = err.message?.lineSequence()?.firstOrNull()?.take(160) ?: err.javaClass.simpleName
                    errors += "$c -> $firstLine"
                }.getOrNull()
            } finally {
                if (setDir) runCatching { kernel32?.SetDllDirectoryW(null) }
            }
            if (loaded != null) {
                val shortSrc = File(c).name.ifBlank { c }
                DiagnosticsLog.record("MPV", "Loaded libmpv from $c")
                return loaded to "подключён ($shortSrc)"
            }
        }

        DiagnosticsLog.record(
            "MPV",
            "libmpv unavailable (tried ${candidates.size}): ${errors.take(4).joinToString(" ; ").ifBlank { "no library files found" }}"
        )
        val shortHint = when {
            os.contains("win") -> "Переустановите TuneArk или положите mpv-2.dll рядом с приложением."
            os.contains("mac") -> "Встроенный libmpv не найден. Обновите TuneArk или выполните: brew install mpv"
            else -> "Установите системный пакет libmpv: sudo apt install libmpv2 (или mpv)"
        }
        return null to shortHint
    }
}

@Suppress("FunctionName")
private interface Kernel32DllDir : StdCallLibrary {
    fun SetDllDirectoryW(lpPathName: WString?): Boolean
}
