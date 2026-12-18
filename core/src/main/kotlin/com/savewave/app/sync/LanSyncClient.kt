package com.savewave.app.sync

import com.savewave.app.data.AtomicFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.UUID

data class LanSyncPullResult(
    val backupJson: String,
    val downloadedFiles: Map<String, File>
)

/**
 * Pure-JVM encrypted LAN Sync client (ECDH P-256 + PIN HMAC + AES-256-GCM frames).
 * Connects over raw TCP sockets (no HTTP/OkHttp cleartext dependency).
 */
class LanSyncClient {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun syncFromPeer(
        host: String,
        port: Int,
        pin: String,
        destAudioDir: File,
        existingLocalTrackIds: Set<String>,
        maxTracksToPull: Int = 250,
        onProgress: (String) -> Unit = {}
    ): Result<LanSyncPullResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanHost = host.trim()
            val cleanPin = pin.trim()
            require(LanSyncProtocol.isValidHostPort(cleanHost, port)) { "Некорректный адрес LAN: $cleanHost:$port" }
            require(cleanPin.length == 6 && cleanPin.all { it.isDigit() }) { "PIN должен состоять из 6 цифр" }
            destAudioDir.mkdirs()

            Socket().use { socket ->
                socket.connect(InetSocketAddress(cleanHost, port), 10_000)
                socket.soTimeout = 20_000
                val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 16 * 1024))

                val clientKp = LanSyncCrypto.generateEphemeralEcKeyPair()
                val clientPubBytes = clientKp.public.encoded
                val clientNonce = LanSyncCrypto.randomBytes(LanSyncCrypto.NONCE_BYTES)

                out.write(clientNonce)
                out.writeShort(clientPubBytes.size)
                out.write(clientPubBytes)
                out.flush()

                val serverStatus = inp.readUnsignedByte()
                if (serverStatus != 1) {
                    error("Сервер отклонил подключение (PIN истёк или заблокирован)")
                }
                val serverNonce = ByteArray(LanSyncCrypto.NONCE_BYTES).also { inp.readFully(it) }
                val sPubLen = inp.readUnsignedShort()
                require(sPubLen in 32..256) { "Некорректный ключ сервера" }
                val serverPubBytes = ByteArray(sPubLen).also { inp.readFully(it) }
                val serverPub = LanSyncCrypto.decodeEcPublicKey(serverPubBytes)

                val keys = LanSyncCrypto.deriveSessionKeys(clientKp.private, serverPub, clientNonce, serverNonce)
                try {
                    val transcript = clientNonce + serverNonce + clientPubBytes + serverPubBytes
                    val clientProof = LanSyncCrypto.computeProof(keys.authKey, "C", cleanPin, transcript)
                    out.write(clientProof)
                    out.flush()

                    val authOk = inp.readUnsignedByte()
                    if (authOk != 1) {
                        error("Неверный PIN-код или превышено число попыток")
                    }
                    val serverProof = ByteArray(LanSyncCrypto.PROOF_BYTES).also { inp.readFully(it) }
                    val expectedServerProof = LanSyncCrypto.computeProof(keys.authKey, "S", cleanPin, transcript)
                    if (!LanSyncCrypto.constantTimeEquals(serverProof, expectedServerProof)) {
                        error("Ошибка взаимной аутентификации")
                    }
                } finally {
                    keys.authKey.fill(0)
                }

                val ch = LanSyncCrypto.EncryptedFrameChannel(
                    inp = inp,
                    out = out,
                    sendKey = keys.c2sKey,
                    sendIvPrefix = keys.c2sIvPrefix,
                    recvKey = keys.s2cKey,
                    recvIvPrefix = keys.s2cIvPrefix
                )

                onProgress("Загружаем каталог библиотеки…")
                val meta = requestManifest(ch)
                val toPull = meta.availableTrackIds
                    .filter { it !in existingLocalTrackIds }
                    .take(maxTracksToPull)

                val downloaded = LinkedHashMap<String, File>(toPull.size)
                for ((idx, tid) in toPull.withIndex()) {
                    onProgress("Синхронизация трека ${idx + 1}/${toPull.size}…")
                    val ext = meta.trackExts[tid]?.lowercase()?.takeIf { it in LanSyncProtocol.ALLOWED_SYNC_EXTS } ?: "mp3"
                    val file = requestTrack(ch, tid, ext, destAudioDir)
                    if (file != null) {
                        downloaded[tid] = file
                    }
                }
                runCatching { ch.sendFrame(byteArrayOf(LanSyncProtocol.REQ_BYE)) }
                LanSyncPullResult(backupJson = meta.backupJson, downloadedFiles = downloaded)
            }
        }
    }

    private fun requestManifest(ch: LanSyncCrypto.EncryptedFrameChannel): LanSyncManifestMeta {
        ch.sendFrame(byteArrayOf(LanSyncProtocol.REQ_MANIFEST))
        val hdr = ch.readFrame()
        if (hdr.isEmpty() || hdr[0] != LanSyncProtocol.RESP_OK || hdr.size < 9) {
            val err = if (hdr.size > 1) hdr.copyOfRange(1, hdr.size).toString(Charsets.UTF_8) else "Ошибка каталога"
            error(err)
        }
        val declaredLen = ByteBuffer.wrap(hdr, 1, 8).long
        require(declaredLen in 2L..LanSyncProtocol.MAX_MANIFEST_BYTES.toLong()) {
            "Недопустимый размер каталога: $declaredLen"
        }
        val baos = ByteArrayOutputStream(declaredLen.toInt().coerceAtMost(1024 * 1024))
        while (true) {
            val frame = ch.readFrame()
            require(frame.isNotEmpty()) { "Пустой фрейм каталога" }
            when (frame[0]) {
                LanSyncProtocol.RESP_CHUNK -> {
                    val dataLen = frame.size - 1
                    require(dataLen > 0) { "Пустой чанк каталога" }
                    require(baos.size().toLong() + dataLen <= declaredLen) { "Переполнение каталога" }
                    baos.write(frame, 1, dataLen)
                }
                LanSyncProtocol.RESP_END -> break
                LanSyncProtocol.RESP_ERR -> error(frame.copyOfRange(1, frame.size).toString(Charsets.UTF_8))
                else -> error("Неизвестный ответ каталога")
            }
        }
        val raw = baos.toString(Charsets.UTF_8.name())
        return json.decodeFromString<LanSyncManifestMeta>(raw)
    }

    private fun requestTrack(
        ch: LanSyncCrypto.EncryptedFrameChannel,
        trackId: String,
        ext: String,
        destAudioDir: File
    ): File? {
        val idBytes = trackId.toByteArray(Charsets.UTF_8)
        val req = ByteArray(1 + idBytes.size)
        req[0] = LanSyncProtocol.REQ_TRACK
        System.arraycopy(idBytes, 0, req, 1, idBytes.size)
        ch.sendFrame(req)

        val hdr = ch.readFrame()
        if (hdr.isEmpty() || hdr[0] != LanSyncProtocol.RESP_OK || hdr.size < 9) {
            return null
        }
        val declaredLen = ByteBuffer.wrap(hdr, 1, 8).long
        if (declaredLen !in 1L..LanSyncProtocol.MAX_SYNC_TRACK_BYTES) {
            return null
        }
        val safeExt = ext.lowercase().takeIf { it in LanSyncProtocol.ALLOWED_SYNC_EXTS } ?: return null
        val safeBase = trackId.replace(Regex("""[^A-Za-z0-9_\-]"""), "_").take(40).ifBlank { "sync" }
        val tmpFile = File(destAudioDir, ".tmp_${UUID.randomUUID()}.$safeExt")
        val targetFile = File(destAudioDir, "sync_${safeBase}.$safeExt")
        var written = 0L
        try {
            FileOutputStream(tmpFile).use { fos ->
                while (true) {
                    val frame = ch.readFrame()
                    require(frame.isNotEmpty()) { "Пустой аудиофрейм" }
                    when (frame[0]) {
                        LanSyncProtocol.RESP_CHUNK -> {
                            val dataLen = frame.size - 1
                            require(dataLen > 0) { "Пустой аудиочанк" }
                            require(written + dataLen <= declaredLen) { "Переполнение аудиофайла" }
                            fos.write(frame, 1, dataLen)
                            written += dataLen
                        }
                        LanSyncProtocol.RESP_END -> break
                        LanSyncProtocol.RESP_ERR -> error("Ошибка передачи трека")
                        else -> error("Неизвестный аудиофрейм")
                    }
                }
                fos.fd.sync()
            }
            if (written != declaredLen) {
                tmpFile.delete()
                return null
            }
            AtomicFiles.moveReplacing(tmpFile, targetFile)
            return targetFile
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }
}
