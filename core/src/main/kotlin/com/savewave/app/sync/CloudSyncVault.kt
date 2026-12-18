package com.savewave.app.sync

import com.savewave.app.crypto.BackupCrypto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class WrappedKeyBlob(
    val ivB64: String,
    val ciphertextB64: String
)

@Serializable
data class CloudKeyBundle(
    val version: Int = 1,
    val vaultId: String,
    val kdfSaltB64: String,
    val kdfIterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    val passwordWrappedVaultKey: WrappedKeyBlob,
    val recoveryWrappedVaultKey: WrappedKeyBlob
)

@Serializable
data class EncryptedVaultSnapshot(
    val format: String = CloudSyncVault.SNAPSHOT_FORMAT,
    val vaultId: String,
    val schemaVersion: Int = 1,
    val revision: Long,
    val updatedAtMs: Long,
    val compressed: Boolean = true,
    val ivB64: String,
    val ciphertextB64: String
)

data class CreatedVaultProvision(
    val keyBundle: CloudKeyBundle,
    val authSecretB64: String,
    val vaultKey: ByteArray,
    val recoveryKeyFormatted: String
) {
    fun wipeSecrets() {
        vaultKey.fill(0)
    }
}

object CloudSyncVault {
    const val SNAPSHOT_FORMAT = "tuneark-cloud-vault-v1"
    private const val KEY_BYTES = 32
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private val rng = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun generateVaultId(): String {
        val b = ByteArray(16).also { rng.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    fun provisionNewVault(
        password: CharArray,
        vaultId: String = generateVaultId(),
        iterations: Int = BackupCrypto.DEFAULT_ITERATIONS
    ): CreatedVaultProvision {
        require(password.size >= 8) { "Пароль аккаунта должен быть не короче 8 символов" }
        require(iterations in BackupCrypto.MIN_ITERATIONS..BackupCrypto.MAX_ITERATIONS) { "Недопустимые итерации KDF" }
        val vaultKey = ByteArray(KEY_BYTES).also { rng.nextBytes(it) }
        val recRaw = ByteArray(KEY_BYTES).also { rng.nextBytes(it) }
        val recoveryFormatted = formatRecoveryKey(recRaw)
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val authSecret = deriveAuthSecretB64(password, saltB64, iterations)
        val kek = derivePasswordKek(password, saltB64, iterations)
        val recKek = deriveRecoveryKek(recoveryFormatted)
        return try {
            val pwdWrapped = wrapKey(vaultKey, kek, "tuneark-wrap-pwd|v1|$vaultId|$iterations")
            val recWrapped = wrapKey(vaultKey, recKek, "tuneark-wrap-rec|v1|$vaultId")
            CreatedVaultProvision(
                keyBundle = CloudKeyBundle(
                    version = 1,
                    vaultId = vaultId,
                    kdfSaltB64 = saltB64,
                    kdfIterations = iterations,
                    passwordWrappedVaultKey = pwdWrapped,
                    recoveryWrappedVaultKey = recWrapped
                ),
                authSecretB64 = authSecret,
                vaultKey = vaultKey,
                recoveryKeyFormatted = recoveryFormatted
            )
        } catch (t: Throwable) {
            vaultKey.fill(0)
            throw t
        } finally {
            kek.fill(0)
            recKek.fill(0)
            recRaw.fill(0)
        }
    }

    fun deriveAuthSecretB64(password: CharArray, kdfSaltB64: String, iterations: Int): String {
        val raw = pbkdf2(password, "auth|$kdfSaltB64".toByteArray(Charsets.UTF_8), iterations)
        return try {
            val digest = MessageDigest.getInstance("SHA-256").apply {
                update("tuneark-auth-v1|".toByteArray(Charsets.UTF_8))
                update(raw)
            }.digest()
            Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        } finally {
            raw.fill(0)
        }
    }

    fun unwrapWithPassword(bundle: CloudKeyBundle, password: CharArray): ByteArray {
        require(bundle.kdfIterations in BackupCrypto.MIN_ITERATIONS..BackupCrypto.MAX_ITERATIONS) { "Недопустимые итерации KDF" }
        val kek = derivePasswordKek(password, bundle.kdfSaltB64, bundle.kdfIterations)
        return try {
            unwrapKey(bundle.passwordWrappedVaultKey, kek, "tuneark-wrap-pwd|v1|${bundle.vaultId}|${bundle.kdfIterations}")
        } finally {
            kek.fill(0)
        }
    }

    fun unwrapWithRecoveryKey(bundle: CloudKeyBundle, recoveryKeyFormatted: String): ByteArray {
        val recKek = deriveRecoveryKek(recoveryKeyFormatted)
        return try {
            unwrapKey(bundle.recoveryWrappedVaultKey, recKek, "tuneark-wrap-rec|v1|${bundle.vaultId}")
        } finally {
            recKek.fill(0)
        }
    }

    fun rewrapForNewPassword(
        currentBundle: CloudKeyBundle,
        vaultKey: ByteArray,
        newPassword: CharArray,
        iterations: Int = BackupCrypto.DEFAULT_ITERATIONS
    ): Pair<CloudKeyBundle, String> {
        require(newPassword.size >= 8) { "Пароль должен быть не короче 8 символов" }
        require(vaultKey.size == KEY_BYTES) { "Некорректный ключ хранилища" }
        require(iterations in BackupCrypto.MIN_ITERATIONS..BackupCrypto.MAX_ITERATIONS) { "Недопустимые итерации KDF" }
        val newSalt = ByteArray(16).also { rng.nextBytes(it) }
        val saltB64 = Base64.getEncoder().encodeToString(newSalt)
        val authSecret = deriveAuthSecretB64(newPassword, saltB64, iterations)
        val kek = derivePasswordKek(newPassword, saltB64, iterations)
        return try {
            val wrapped = wrapKey(vaultKey, kek, "tuneark-wrap-pwd|v1|${currentBundle.vaultId}|$iterations")
            currentBundle.copy(
                kdfSaltB64 = saltB64,
                kdfIterations = iterations,
                passwordWrappedVaultKey = wrapped
            ) to authSecret
        } finally {
            kek.fill(0)
        }
    }

    fun encryptSnapshot(
        plaintextJson: String,
        vaultKey: ByteArray,
        vaultId: String,
        revision: Long,
        schemaVersion: Int = 1,
        nowMs: Long = System.currentTimeMillis()
    ): EncryptedVaultSnapshot {
        require(vaultKey.size == KEY_BYTES) { "Некорректный ключ хранилища" }
        require(revision >= 1L) { "Revision должен быть >= 1" }
        val plainBytes = plaintextJson.toByteArray(Charsets.UTF_8)
        require(plainBytes.size <= BackupCrypto.MAX_PLAINTEXT_UTF8_BYTES) { "Снимок превышает лимит 20 МБ" }
        val gzBytes = gzipCompress(plainBytes)
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val aad = "tuneark-vault-v1|$vaultId|$schemaVersion|$revision|true|$nowMs".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(vaultKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(gzBytes)
        return EncryptedVaultSnapshot(
            format = SNAPSHOT_FORMAT,
            vaultId = vaultId,
            schemaVersion = schemaVersion,
            revision = revision,
            updatedAtMs = nowMs,
            compressed = true,
            ivB64 = Base64.getEncoder().encodeToString(iv),
            ciphertextB64 = Base64.getEncoder().encodeToString(ct)
        )
    }

    fun decryptSnapshot(
        snapshot: EncryptedVaultSnapshot,
        vaultKey: ByteArray,
        expectedVaultId: String,
        minAcceptedRevision: Long = 0L
    ): String {
        require(vaultKey.size == KEY_BYTES) { "Некорректный ключ хранилища" }
        require(snapshot.format == SNAPSHOT_FORMAT) { "Неподдерживаемый формат облачного снимка" }
        require(snapshot.vaultId == expectedVaultId) { "Идентификатор хранилища не совпадает" }
        require(snapshot.revision >= minAcceptedRevision) {
            "Отклонён устаревший снимок (rev ${snapshot.revision} < $minAcceptedRevision, защита от отката)"
        }
        require(snapshot.ciphertextB64.length in 24..BackupCrypto.MAX_CIPHERTEXT_B64_CHARS) { "Некорректный размер шифротекста" }
        val dec = Base64.getDecoder()
        val iv = dec.decode(snapshot.ivB64)
        val ct = dec.decode(snapshot.ciphertextB64)
        require(iv.size == IV_BYTES && ct.size >= 16) { "Повреждённый криптографический заголовок" }
        val aad = "tuneark-vault-v1|${snapshot.vaultId}|${snapshot.schemaVersion}|${snapshot.revision}|${snapshot.compressed}|${snapshot.updatedAtMs}".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(vaultKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        val plainBytes = cipher.doFinal(ct)
        val raw = if (snapshot.compressed) gzipDecompressBounded(plainBytes) else plainBytes
        return raw.toString(Charsets.UTF_8)
    }

    fun encodeSnapshotJson(snapshot: EncryptedVaultSnapshot): String = json.encodeToString(snapshot)
    fun decodeSnapshotJson(raw: String): EncryptedVaultSnapshot = json.decodeFromString(raw)

    private fun derivePasswordKek(password: CharArray, saltB64: String, iterations: Int): ByteArray =
        pbkdf2(password, "kek|$saltB64".toByteArray(Charsets.UTF_8), iterations)

    private fun deriveRecoveryKek(formatted: String): ByteArray {
        val norm = formatted.replace("-", "").replace(" ", "").uppercase()
        require(norm.length >= 32) { "Некорректный Recovery Key" }
        return MessageDigest.getInstance("SHA-256")
            .digest(("tuneark-recovery-kek-v1|$norm").toByteArray(Charsets.UTF_8))
    }

    private fun pbkdf2(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BYTES * 8)
        return try {
            SecretKeyFactory.getInstance(BackupCrypto.KDF_PBKDF2_SHA256).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun wrapKey(secretKey: ByteArray, kek: ByteArray, aadStr: String): WrappedKeyBlob {
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aadStr.toByteArray(Charsets.UTF_8))
        val ct = c.doFinal(secretKey)
        return WrappedKeyBlob(Base64.getEncoder().encodeToString(iv), Base64.getEncoder().encodeToString(ct))
    }

    private fun unwrapKey(blob: WrappedKeyBlob, kek: ByteArray, aadStr: String): ByteArray {
        val dec = Base64.getDecoder()
        val iv = dec.decode(blob.ivB64)
        val ct = dec.decode(blob.ciphertextB64)
        require(iv.size == IV_BYTES && ct.size >= 16) { "Повреждённый обёрнутый ключ" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aadStr.toByteArray(Charsets.UTF_8))
        return c.doFinal(ct)
    }

    private fun formatRecoveryKey(bytes: ByteArray): String {
        val hex = bytes.joinToString("") { "%02X".format(it) }
        return hex.chunked(8).joinToString("-")
    }

    private fun gzipCompress(data: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(data.size / 2 + 64)
        GZIPOutputStream(baos).use { it.write(data) }
        return baos.toByteArray()
    }

    private fun gzipDecompressBounded(gz: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        GZIPInputStream(ByteArrayInputStream(gz)).use { gin ->
            while (true) {
                val n = gin.read(buf)
                if (n <= 0) break
                if (out.size() + n > BackupCrypto.MAX_PLAINTEXT_UTF8_BYTES) {
                    error("Распакованный снимок превышает 20 МБ")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }
}
