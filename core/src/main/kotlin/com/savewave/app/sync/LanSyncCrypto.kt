package com.savewave.app.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class DerivedSessionKeys(
    val c2sKey: SecretKeySpec,
    val s2cKey: SecretKeySpec,
    val authKey: ByteArray,
    val c2sIvPrefix: ByteArray,
    val s2cIvPrefix: ByteArray
)

/**
 * Ephemeral ECDH (secp256r1) + HKDF-SHA256 + PIN-authenticated transcript HMAC
 * + AES-256-GCM framed channel for LAN Wi-Fi Sync.
 */
internal object LanSyncCrypto {
    const val NONCE_BYTES = 16
    const val PROOF_BYTES = 32
    const val MAX_FRAME_BYTES = 128 * 1024
    private const val GCM_TAG_BITS = 128
    private val secureRandom = SecureRandom()

    fun randomBytes(len: Int): ByteArray = ByteArray(len).also { secureRandom.nextBytes(it) }

    fun generatePin6(): String = "%06d".format(secureRandom.nextInt(1_000_000))

    fun generateEphemeralEcKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        return kpg.generateKeyPair()
    }

    fun decodeEcPublicKey(encoded: ByteArray): PublicKey {
        require(encoded.size in 32..256) { "Invalid EC public key length" }
        val kf = KeyFactory.getInstance("EC")
        return kf.generatePublic(X509EncodedKeySpec(encoded))
    }

    fun deriveSessionKeys(
        privateKey: PrivateKey,
        peerPublicKey: PublicKey,
        clientNonce: ByteArray,
        serverNonce: ByteArray
    ): DerivedSessionKeys {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(peerPublicKey, true)
        val shared = ka.generateSecret()
        try {
            val salt = clientNonce + serverNonce
            val prk = hkdfExtract(salt, shared)
            try {
                return DerivedSessionKeys(
                    c2sKey = SecretKeySpec(hkdfExpand(prk, "tuneark-lan-c2s".toByteArray(), 32), "AES"),
                    s2cKey = SecretKeySpec(hkdfExpand(prk, "tuneark-lan-s2c".toByteArray(), 32), "AES"),
                    authKey = hkdfExpand(prk, "tuneark-lan-auth".toByteArray(), 32),
                    c2sIvPrefix = hkdfExpand(prk, "tuneark-lan-iv-c2s".toByteArray(), 4),
                    s2cIvPrefix = hkdfExpand(prk, "tuneark-lan-iv-s2c".toByteArray(), 4)
                )
            } finally {
                prk.fill(0)
            }
        } finally {
            shared.fill(0)
        }
    }

    fun computeProof(
        authKey: ByteArray,
        roleLabel: String,
        pin: String,
        transcript: ByteArray
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(authKey, "HmacSHA256"))
        mac.update("$roleLabel|${pin.trim()}|".toByteArray(Charsets.UTF_8))
        mac.update(transcript)
        return mac.doFinal()
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        return mac.doFinal(ikm)
    }

    private fun hkdfExpand(prk: ByteArray, info: ByteArray, outLen: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(outLen)
        var prev = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < outLen) {
            mac.reset()
            mac.update(prev)
            mac.update(info)
            mac.update(counter.toByte())
            prev = mac.doFinal()
            val copy = minOf(prev.size, outLen - offset)
            System.arraycopy(prev, 0, out, offset, copy)
            offset += copy
            counter++
        }
        return out
    }

    class EncryptedFrameChannel(
        private val inp: DataInputStream,
        private val out: DataOutputStream,
        private val sendKey: SecretKeySpec,
        private val sendIvPrefix: ByteArray,
        private val recvKey: SecretKeySpec,
        private val recvIvPrefix: ByteArray
    ) {
        private var sendCounter = 0L
        private var recvCounter = 0L

        fun sendFrame(plaintext: ByteArray) {
            require(plaintext.size <= MAX_FRAME_BYTES) { "Frame too large: ${plaintext.size}" }
            check(sendCounter < Long.MAX_VALUE) { "Counter exhausted" }
            val iv = buildIv(sendIvPrefix, sendCounter++)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val ct = cipher.doFinal(plaintext)
            out.writeInt(ct.size)
            out.write(ct)
            out.flush()
        }

        fun readFrame(): ByteArray {
            val len = try {
                inp.readInt()
            } catch (e: EOFException) {
                throw e
            }
            require(len in 16..(MAX_FRAME_BYTES + 32)) { "Invalid encrypted frame length: $len" }
            val ct = ByteArray(len)
            inp.readFully(ct)
            check(recvCounter < Long.MAX_VALUE) { "Counter exhausted" }
            val iv = buildIv(recvIvPrefix, recvCounter++)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, recvKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ct)
        }

        private fun buildIv(prefix: ByteArray, counter: Long): ByteArray =
            ByteBuffer.allocate(12).put(prefix, 0, 4).putLong(counter).array()
    }
}
