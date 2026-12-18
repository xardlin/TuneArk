package com.savewave.app.crypto

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class EncryptedBackupEnvelope(
    val format: String = BackupCrypto.FORMAT_V1,
    val kdf: String = BackupCrypto.KDF_PBKDF2_SHA256,
    val iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    val saltB64: String,
    val ivB64: String,
    val ciphertextB64: String
)

/**
 * Optional AES-256-GCM passphrase encryption for TuneArk JSON backups.
 * Binds envelope metadata (format, kdf, iterations, salt) into GCM AAD to prevent downgrade tampering.
 */
object BackupCrypto {
    const val FORMAT_V1 = "tuneark-encrypted-v1"
    const val KDF_PBKDF2_SHA256 = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS = 210_000
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 1_000_000
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val KEY_BITS = 256
    const val GCM_TAG_BITS = 128
    const val MAX_PLAINTEXT_UTF8_BYTES = 20_000_000
    const val MAX_CIPHERTEXT_B64_CHARS = 28_000_000

    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun isEncryptedEnvelope(raw: String): Boolean {
        val trimmed = raw.trimStart()
        if (!trimmed.startsWith("{")) return false
        val head = trimmed.take(512)
        if (!head.contains(FORMAT_V1)) return false
        return runCatching {
            val env = json.decodeFromString<EncryptedBackupEnvelope>(trimmed)
            env.format == FORMAT_V1 &&
                env.kdf == KDF_PBKDF2_SHA256 &&
                env.iterations in MIN_ITERATIONS..MAX_ITERATIONS &&
                env.saltB64.isNotBlank() &&
                env.ivB64.isNotBlank() &&
                env.ciphertextB64.length >= 24
        }.getOrDefault(false)
    }

    fun encrypt(
        plaintextJson: String,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS
    ): String {
        require(passphrase.isNotEmpty()) { "Пароль не должен быть пустым" }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Недопустимое число итераций KDF" }
        val plainBytes = plaintextJson.toByteArray(Charsets.UTF_8)
        require(plainBytes.size <= MAX_PLAINTEXT_UTF8_BYTES) {
            "Размер бэкапа превышает допустимый лимит (${MAX_PLAINTEXT_UTF8_BYTES / 1_000_000} МБ)"
        }

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val ivB64 = Base64.getEncoder().encodeToString(iv)
        val aad = buildAad(FORMAT_V1, KDF_PBKDF2_SHA256, iterations, saltB64)

        val keyBytes = deriveKey(passphrase, salt, iterations)
        try {
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plainBytes)
            val ctB64 = Base64.getEncoder().encodeToString(ct)
            require(ctB64.length <= MAX_CIPHERTEXT_B64_CHARS) { "Размер шифротекста превышает допустимый лимит" }
            val env = EncryptedBackupEnvelope(
                format = FORMAT_V1,
                kdf = KDF_PBKDF2_SHA256,
                iterations = iterations,
                saltB64 = saltB64,
                ivB64 = ivB64,
                ciphertextB64 = ctB64
            )
            return json.encodeToString(env)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decrypt(rawEnvelope: String, passphrase: CharArray): String {
        require(passphrase.isNotEmpty()) { "Введите пароль для расшифровки" }
        require(rawEnvelope.length <= MAX_CIPHERTEXT_B64_CHARS + 2048) { "Зашифрованный бэкап слишком велик" }

        val env = json.decodeFromString<EncryptedBackupEnvelope>(rawEnvelope.trim())
        require(env.format == FORMAT_V1) { "Неподдерживаемый формат шифрования: ${env.format}" }
        require(env.kdf == KDF_PBKDF2_SHA256) { "Неподдерживаемый KDF: ${env.kdf}" }
        require(env.iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Недопустимые параметры KDF" }
        require(env.ciphertextB64.length in 24..MAX_CIPHERTEXT_B64_CHARS) { "Некорректный размер шифротекста" }

        val decoder = Base64.getDecoder()
        val salt = decoder.decode(env.saltB64)
        val iv = decoder.decode(env.ivB64)
        val ct = decoder.decode(env.ciphertextB64)
        require(salt.size == SALT_BYTES) { "Некорректный salt" }
        require(iv.size == IV_BYTES) { "Некорректный IV" }
        require(ct.size >= 16) { "Повреждённый шифротекст" }

        val aad = buildAad(env.format, env.kdf, env.iterations, env.saltB64)
        val keyBytes = deriveKey(passphrase, salt, env.iterations)
        try {
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(ct)
            return plain.toString(Charsets.UTF_8)
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val factory = SecretKeyFactory.getInstance(KDF_PBKDF2_SHA256)
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun buildAad(format: String, kdf: String, iterations: Int, saltB64: String): ByteArray =
        "$format|$kdf|$iterations|$saltB64".toByteArray(Charsets.UTF_8)
}
