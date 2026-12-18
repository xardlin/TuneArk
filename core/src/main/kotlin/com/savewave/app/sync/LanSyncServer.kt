package com.savewave.app.sync

import com.savewave.app.time.Clock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class LanServerStatus(
    val running: Boolean = false,
    val port: Int = 0,
    val pin: String = "",
    val lockedOut: Boolean = false,
    val failedAttempts: Int = 0
)

/**
 * Pure-JVM encrypted LAN Sync server (ECDH P-256 + PIN HMAC + AES-256-GCM frames).
 * Track files are resolved strictly by ID via [trackFileProvider], never by client path.
 */
class LanSyncServer(
    private val manifestProvider: () -> LanSyncManifestMeta,
    private val trackFileProvider: (String) -> File?,
    private val clock: Clock = Clock.System,
    private val onStatusChanged: ((LanServerStatus) -> Unit)? = null
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ThreadPoolExecutor? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile
    private var currentPin: String = ""
    @Volatile
    private var pinExpiresAtMs: Long = 0L
    private val failedAttempts = AtomicInteger(0)

    val listeningPort: Int
        get() = serverSocket?.localPort ?: 0

    fun currentStatus(): LanServerStatus {
        val fails = failedAttempts.get()
        return LanServerStatus(
            running = running.get() && listeningPort > 0,
            port = listeningPort,
            pin = currentPin,
            lockedOut = fails >= MAX_FAILED_ATTEMPTS,
            failedAttempts = fails
        )
    }

    fun start(): LanServerStatus = synchronized(lifecycleLock) {
        if (running.get() && listeningPort > 0) return currentStatus()
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", 0))
        }
        val localPool = ThreadPoolExecutor(
            2,
            4,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(8),
            ThreadPoolExecutor.AbortPolicy()
        )
        currentPin = LanSyncCrypto.generatePin6()
        pinExpiresAtMs = clock.nowMs() + PIN_TTL_MS
        failedAttempts.set(0)
        serverSocket = ss
        pool = localPool
        running.set(true)
        acceptThread = Thread({
            while (running.get() && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                if (!running.get() || localPool.isShutdown) {
                    runCatching { client.close() }
                    break
                }
                runCatching { client.soTimeout = 15_000 }
                activeSockets.add(client)
                try {
                    localPool.execute { handleClient(client) }
                } catch (_: RejectedExecutionException) {
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
            }
        }, "TuneArkLanSyncServer").apply {
            isDaemon = true
            start()
        }
        return currentStatus().also { onStatusChanged?.invoke(it) }
    }

    fun rotatePin(): LanServerStatus = synchronized(lifecycleLock) {
        currentPin = LanSyncCrypto.generatePin6()
        pinExpiresAtMs = clock.nowMs() + PIN_TTL_MS
        failedAttempts.set(0)
        return currentStatus().also { onStatusChanged?.invoke(it) }
    }

    fun stop() = synchronized(lifecycleLock) {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        val t = acceptThread
        acceptThread = null
        if (t != null && t != Thread.currentThread()) {
            runCatching { t.join(500L) }
        }
        runCatching { pool?.shutdownNow() }
        pool = null
        activeSockets.toList().forEach { s -> runCatching { s.close() } }
        activeSockets.clear()
        currentPin = ""
        onStatusChanged?.invoke(currentStatus())
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 16 * 1024))
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))

            val pin = currentPin
            if (pin.isBlank() || clock.nowMs() > pinExpiresAtMs || failedAttempts.get() >= MAX_FAILED_ATTEMPTS) {
                out.writeByte(0)
                out.flush()
                return
            }

            val clientNonce = ByteArray(LanSyncCrypto.NONCE_BYTES).also { inp.readFully(it) }
            val cPubLen = inp.readUnsignedShort()
            if (cPubLen !in 32..256) return
            val clientPubBytes = ByteArray(cPubLen).also { inp.readFully(it) }
            val clientPub = LanSyncCrypto.decodeEcPublicKey(clientPubBytes)

            val serverKp = LanSyncCrypto.generateEphemeralEcKeyPair()
            val serverPubBytes = serverKp.public.encoded
            val serverNonce = LanSyncCrypto.randomBytes(LanSyncCrypto.NONCE_BYTES)

            out.writeByte(1)
            out.write(serverNonce)
            out.writeShort(serverPubBytes.size)
            out.write(serverPubBytes)
            out.flush()

            val keys = LanSyncCrypto.deriveSessionKeys(serverKp.private, clientPub, clientNonce, serverNonce)
            try {
                val transcript = clientNonce + serverNonce + clientPubBytes + serverPubBytes
                val clientProof = ByteArray(LanSyncCrypto.PROOF_BYTES).also { inp.readFully(it) }
                val expectedClientProof = LanSyncCrypto.computeProof(keys.authKey, "C", pin, transcript)

                if (!LanSyncCrypto.constantTimeEquals(clientProof, expectedClientProof)) {
                    failedAttempts.incrementAndGet()
                    out.writeByte(0)
                    out.flush()
                    onStatusChanged?.invoke(currentStatus())
                    return
                }

                val serverProof = LanSyncCrypto.computeProof(keys.authKey, "S", pin, transcript)
                out.writeByte(1)
                out.write(serverProof)
                out.flush()
            } finally {
                keys.authKey.fill(0)
            }

            val ch = LanSyncCrypto.EncryptedFrameChannel(
                inp = inp,
                out = out,
                sendKey = keys.s2cKey,
                sendIvPrefix = keys.s2cIvPrefix,
                recvKey = keys.c2sKey,
                recvIvPrefix = keys.c2sIvPrefix
            )

            while (running.get()) {
                val reqFrame = ch.readFrame()
                if (reqFrame.isEmpty()) break
                when (reqFrame[0]) {
                    LanSyncProtocol.REQ_BYE -> return
                    LanSyncProtocol.REQ_MANIFEST -> serveManifest(ch)
                    LanSyncProtocol.REQ_TRACK -> {
                        val trackId = reqFrame.copyOfRange(1, reqFrame.size).toString(Charsets.UTF_8)
                        serveTrack(ch, trackId)
                    }
                    else -> sendErr(ch, "Unknown command")
                }
            }
        } catch (_: Throwable) {
        } finally {
            activeSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun serveManifest(ch: LanSyncCrypto.EncryptedFrameChannel) {
        val meta = manifestProvider()
        val bytes = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
        if (bytes.size > LanSyncProtocol.MAX_MANIFEST_BYTES) {
            sendErr(ch, "Manifest too large")
            return
        }
        val okHdr = ByteBuffer.allocate(9).put(LanSyncProtocol.RESP_OK).putLong(bytes.size.toLong()).array()
        ch.sendFrame(okHdr)
        var off = 0
        while (off < bytes.size) {
            val end = minOf(bytes.size, off + LanSyncProtocol.CHUNK_BYTES)
            val chunk = ByteArray(1 + (end - off))
            chunk[0] = LanSyncProtocol.RESP_CHUNK
            System.arraycopy(bytes, off, chunk, 1, end - off)
            ch.sendFrame(chunk)
            off = end
        }
        ch.sendFrame(byteArrayOf(LanSyncProtocol.RESP_END))
    }

    private fun serveTrack(ch: LanSyncCrypto.EncryptedFrameChannel, trackId: String) {
        val file = trackFileProvider(trackId)
        if (file == null || !file.isFile) {
            sendErr(ch, "Track not found")
            return
        }
        val ext = file.extension.lowercase()
        val len = file.length()
        if (ext !in LanSyncProtocol.ALLOWED_SYNC_EXTS || len <= 0L || len > LanSyncProtocol.MAX_SYNC_TRACK_BYTES) {
            sendErr(ch, "Disallowed file")
            return
        }
        val okHdr = ByteBuffer.allocate(9).put(LanSyncProtocol.RESP_OK).putLong(len).array()
        ch.sendFrame(okHdr)
        val buf = ByteArray(LanSyncProtocol.CHUNK_BYTES)
        FileInputStream(file).use { fis ->
            var sent = 0L
            while (sent < len) {
                val r = fis.read(buf)
                if (r <= 0) break
                val frame = ByteArray(1 + r)
                frame[0] = LanSyncProtocol.RESP_CHUNK
                System.arraycopy(buf, 0, frame, 1, r)
                ch.sendFrame(frame)
                sent += r
            }
        }
        ch.sendFrame(byteArrayOf(LanSyncProtocol.RESP_END))
    }

    private fun sendErr(ch: LanSyncCrypto.EncryptedFrameChannel, msg: String) {
        val msgBytes = msg.toByteArray(Charsets.UTF_8)
        val frame = ByteArray(1 + msgBytes.size)
        frame[0] = LanSyncProtocol.RESP_ERR
        System.arraycopy(msgBytes, 0, frame, 1, msgBytes.size)
        ch.sendFrame(frame)
    }

    companion object {
        const val MAX_FAILED_ATTEMPTS = 5
        private const val PIN_TTL_MS = 5 * 60_000L
    }
}
