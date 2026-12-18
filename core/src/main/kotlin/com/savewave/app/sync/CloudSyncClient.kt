package com.savewave.app.sync

import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.CloudAccountConfig
import com.savewave.app.model.CloudSyncTransportMode
import com.savewave.app.model.SyncResult
import com.savewave.app.model.TuneArkBackupDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
data class CloudKdfParamsResponse(
    val vaultId: String = "",
    val kdfSaltB64: String,
    val kdfIterations: Int
)

@Serializable
data class CloudRegisterRequest(
    val username: String,
    val authSecretB64: String,
    val keyBundle: CloudKeyBundle
)

@Serializable
data class CloudLoginRequest(
    val username: String,
    val authSecretB64: String
)

@Serializable
data class CloudAuthResponse(
    val token: String,
    val vaultId: String,
    val keyBundle: CloudKeyBundle? = null
)

@Serializable
data class CloudUpdateKeysRequest(
    val authSecretB64: String,
    val keyBundle: CloudKeyBundle
)

data class CloudRegisterResult(
    val config: CloudAccountConfig,
    val authToken: String,
    val vaultKeyB64: String,
    val recoveryKey: String
)

data class CloudLoginResult(
    val config: CloudAccountConfig,
    val authToken: String,
    val vaultKeyB64: String
)

data class CloudSyncOutcome(
    val mergedState: AppDatabaseState,
    val updatedConfig: CloudAccountConfig,
    val syncResult: SyncResult,
    val revision: Long
)

data class RemoteSnapshotFetch(
    val snapshot: EncryptedVaultSnapshot?,
    val etag: String
)

sealed class PushSnapshotResult {
    data class Accepted(val etag: String) : PushSnapshotResult()
    data object Conflict : PushSnapshotResult()
}

class CloudSyncClient(
    private val http: OkHttpClient = defaultClient()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun registerRest(
        serverUrl: String,
        username: String,
        password: CharArray
    ): Result<CloudRegisterResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeApiBaseUrl(serverUrl)
            val cleanUser = username.trim()
            require(cleanUser.length in 3..64) { "Логин должен быть от 3 до 64 символов" }
            val provision = CloudSyncVault.provisionNewVault(password)
            try {
                val reqBody = json.encodeToString(
                    CloudRegisterRequest(cleanUser, provision.authSecretB64, provision.keyBundle)
                ).toRequestBody(JSON_MEDIA)
                val req = Request.Builder().url("$base/v1/auth/register").post(reqBody).build()
                val auth = http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error(extractServerError(raw, resp.code))
                    json.decodeFromString<CloudAuthResponse>(raw)
                }
                CloudRegisterResult(
                    config = CloudAccountConfig(
                        enabled = true,
                        transportMode = CloudSyncTransportMode.REST_SERVER,
                        serverUrl = base,
                        username = cleanUser,
                        vaultId = auth.vaultId,
                        highestAcceptedRevision = 0L,
                        lastSyncAtMs = 0L
                    ),
                    authToken = auth.token,
                    vaultKeyB64 = Base64.getEncoder().encodeToString(provision.vaultKey),
                    recoveryKey = provision.recoveryKeyFormatted
                )
            } finally {
                provision.wipeSecrets()
            }
        }
    }

    suspend fun loginRest(
        serverUrl: String,
        username: String,
        password: CharArray? = null,
        recoveryKey: String? = null
    ): Result<CloudLoginResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeApiBaseUrl(serverUrl)
            val cleanUser = username.trim()
            require(cleanUser.isNotBlank()) { "Укажите логин" }
            val encodedUser = URLEncoder.encode(cleanUser, "UTF-8")
            val kdfReq = Request.Builder().url("$base/v1/auth/kdf?username=$encodedUser").get().build()
            val kdf = http.newCall(kdfReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractServerError(raw, resp.code))
                json.decodeFromString<CloudKdfParamsResponse>(raw)
            }
            val pwd = requireNotNull(password) { "Введите пароль аккаунта" }
            val authSecret = CloudSyncVault.deriveAuthSecretB64(pwd, kdf.kdfSaltB64, kdf.kdfIterations)
            val loginBody = json.encodeToString(CloudLoginRequest(cleanUser, authSecret)).toRequestBody(JSON_MEDIA)
            val loginReq = Request.Builder().url("$base/v1/auth/login").post(loginBody).build()
            val auth = http.newCall(loginReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractServerError(raw, resp.code))
                json.decodeFromString<CloudAuthResponse>(raw)
            }
            val bundle = auth.keyBundle ?: error("Сервер не вернул E2EE-ключ хранилища")
            val vaultKey = if (!recoveryKey.isNullOrBlank()) {
                CloudSyncVault.unwrapWithRecoveryKey(bundle, recoveryKey)
            } else {
                CloudSyncVault.unwrapWithPassword(bundle, pwd)
            }
            try {
                CloudLoginResult(
                    config = CloudAccountConfig(
                        enabled = true,
                        transportMode = CloudSyncTransportMode.REST_SERVER,
                        serverUrl = base,
                        username = cleanUser,
                        vaultId = auth.vaultId,
                        highestAcceptedRevision = 0L
                    ),
                    authToken = auth.token,
                    vaultKeyB64 = Base64.getEncoder().encodeToString(vaultKey)
                )
            } finally {
                vaultKey.fill(0)
            }
        }
    }

    suspend fun setupWebDavE2ee(
        webDavUrl: String,
        username: String,
        webDavPassword: String,
        remoteFolder: String,
        vaultPassphrase: CharArray,
        recoveryKey: String? = null
    ): Result<CloudRegisterResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeWebDavUrl(webDavUrl)
            require(username.isNotBlank() && webDavPassword.isNotBlank()) { "Укажите логин и пароль WebDAV" }
            val authHeader = Credentials.basic(username.trim(), webDavPassword)
            val folder = sanitizeSeg(remoteFolder).ifBlank { "TuneArkVault" }
            ensureWebDavDir(base, folder, authHeader)
            val bundleUrl = "$base/$folder/tuneark_keybundle.json"
            val existingBundle = fetchWebDavBundle(bundleUrl, authHeader)
            if (existingBundle != null) {
                val vk = if (!recoveryKey.isNullOrBlank()) {
                    CloudSyncVault.unwrapWithRecoveryKey(existingBundle, recoveryKey)
                } else {
                    CloudSyncVault.unwrapWithPassword(existingBundle, vaultPassphrase)
                }
                try {
                    CloudRegisterResult(
                        config = CloudAccountConfig(
                            enabled = true,
                            transportMode = CloudSyncTransportMode.WEBDAV_E2EE,
                            serverUrl = base,
                            username = username.trim(),
                            vaultId = existingBundle.vaultId,
                            remoteFolder = folder
                        ),
                        authToken = "",
                        vaultKeyB64 = Base64.getEncoder().encodeToString(vk),
                        recoveryKey = recoveryKey.orEmpty()
                    )
                } finally { vk.fill(0) }
            } else {
                val provision = CloudSyncVault.provisionNewVault(vaultPassphrase)
                try {
                    putWebDavJson(bundleUrl, authHeader, json.encodeToString(provision.keyBundle), ifMatch = null)
                    CloudRegisterResult(
                        config = CloudAccountConfig(
                            enabled = true,
                            transportMode = CloudSyncTransportMode.WEBDAV_E2EE,
                            serverUrl = base,
                            username = username.trim(),
                            vaultId = provision.keyBundle.vaultId,
                            remoteFolder = folder
                        ),
                        authToken = "",
                        vaultKeyB64 = Base64.getEncoder().encodeToString(provision.vaultKey),
                        recoveryKey = provision.recoveryKeyFormatted
                    )
                } finally { provision.wipeSecrets() }
            }
        }
    }

    suspend fun syncNow(
        localState: AppDatabaseState,
        config: CloudAccountConfig,
        authToken: String,
        vaultKeyB64: String,
        webDavPassword: String = "",
        matchLocalFile: (com.savewave.app.model.BackupTrackDto) -> LocalAudioFileMatch? = { null }
    ): Result<CloudSyncOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.enabled && config.vaultId.isNotBlank()) { "Облачная синхронизация не настроена" }
            val vaultKey = Base64.getDecoder().decode(vaultKeyB64)
            require(vaultKey.size == 32) { "Отсутствует E2EE-ключ хранилища — войдите заново" }
            try {
                var attempts = 0
                while (attempts < 3) {
                    attempts++
                    val fetched = fetchRemoteSnapshot(config, authToken, webDavPassword)
                    val remoteDto = fetched.snapshot?.let { snap ->
                        val raw = CloudSyncVault.decryptSnapshot(
                            snapshot = snap,
                            vaultKey = vaultKey,
                            expectedVaultId = config.vaultId,
                            minAcceptedRevision = config.highestAcceptedRevision
                        )
                        json.decodeFromString<TuneArkBackupDto>(raw)
                    }
                    val merged = if (remoteDto != null) {
                        LibraryMergeEngine.merge(localState, remoteDto, mergeOnly = true, matchLocalFile = matchLocalFile)
                    } else {
                        LibraryMergeResult(localState, SyncResult(0, localState.tracks.size))
                    }
                    val baseRev = maxOf(config.highestAcceptedRevision, fetched.snapshot?.revision ?: 0L)
                    val nextRev = baseRev + 1L
                    val mergedDto = LibraryMergeEngine.toBackupDto(merged.nextState)
                    val newSnap = CloudSyncVault.encryptSnapshot(
                        plaintextJson = json.encodeToString(mergedDto),
                        vaultKey = vaultKey,
                        vaultId = config.vaultId,
                        revision = nextRev
                    )
                    when (val push = pushRemoteSnapshot(config, authToken, webDavPassword, newSnap, fetched.etag)) {
                        is PushSnapshotResult.Accepted -> {
                            val updatedCfg = config.copy(
                                highestAcceptedRevision = nextRev,
                                lastSyncAtMs = System.currentTimeMillis(),
                                lastEtag = push.etag
                            )
                            return@runCatching CloudSyncOutcome(merged.nextState, updatedCfg, merged.syncResult, nextRev)
                        }
                        is PushSnapshotResult.Conflict -> continue
                    }
                }
                error("Конфликт версий облака (409) после 3 попыток, повторите синхронизацию")
            } finally {
                vaultKey.fill(0)
            }
        }
    }

    private fun fetchRemoteSnapshot(
        config: CloudAccountConfig,
        authToken: String,
        webDavPassword: String
    ): RemoteSnapshotFetch {
        return when (config.transportMode) {
            CloudSyncTransportMode.REST_SERVER -> {
                require(authToken.isNotBlank()) { "Токен сессии отсутствует — выполните вход" }
                val base = normalizeApiBaseUrl(config.serverUrl)
                val req = Request.Builder()
                    .url("$base/v1/vault")
                    .header("Authorization", "Bearer $authToken")
                    .get().build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code == 404) return RemoteSnapshotFetch(null, "")
                    if (resp.code == 401 || resp.code == 403) error("Сессия истекла — войдите заново (HTTP ${resp.code})")
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error(extractServerError(raw, resp.code))
                    val snap = CloudSyncVault.decodeSnapshotJson(raw)
                    val etag = resp.header("ETag").orEmpty().ifBlank { "rev-${snap.revision}" }
                    RemoteSnapshotFetch(snap, etag)
                }
            }
            CloudSyncTransportMode.WEBDAV_E2EE -> {
                require(config.username.isNotBlank() && webDavPassword.isNotBlank()) { "Укажите пароль WebDAV" }
                val base = normalizeWebDavUrl(config.serverUrl)
                val folder = sanitizeSeg(config.remoteFolder).ifBlank { "TuneArkVault" }
                val authHeader = Credentials.basic(config.username.trim(), webDavPassword)
                val req = Request.Builder()
                    .url("$base/$folder/tuneark_vault.json")
                    .header("Authorization", authHeader)
                    .get().build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code == 404) return RemoteSnapshotFetch(null, "")
                    if (resp.code == 401 || resp.code == 403) error("Ошибка авторизации WebDAV (HTTP ${resp.code})")
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("Ошибка WebDAV HTTP ${resp.code}")
                    val snap = CloudSyncVault.decodeSnapshotJson(raw)
                    val etag = resp.header("ETag").orEmpty()
                    RemoteSnapshotFetch(snap, etag)
                }
            }
        }
    }

    private fun pushRemoteSnapshot(
        config: CloudAccountConfig,
        authToken: String,
        webDavPassword: String,
        snapshot: EncryptedVaultSnapshot,
        expectedEtag: String
    ): PushSnapshotResult {
        val bodyStr = CloudSyncVault.encodeSnapshotJson(snapshot)
        return when (config.transportMode) {
            CloudSyncTransportMode.REST_SERVER -> {
                val base = normalizeApiBaseUrl(config.serverUrl)
                val b = Request.Builder()
                    .url("$base/v1/vault")
                    .header("Authorization", "Bearer $authToken")
                    .put(bodyStr.toRequestBody(JSON_MEDIA))
                if (expectedEtag.isNotBlank()) b.header("If-Match", expectedEtag)
                else b.header("If-None-Match", "*")
                http.newCall(b.build()).execute().use { resp ->
                    if (resp.code == 409 || resp.code == 412) return PushSnapshotResult.Conflict
                    if (resp.code == 401 || resp.code == 403) error("Сессия истекла — войдите заново (HTTP ${resp.code})")
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error(extractServerError(raw, resp.code))
                    val newEtag = resp.header("ETag").orEmpty().ifBlank { "rev-${snapshot.revision}" }
                    PushSnapshotResult.Accepted(newEtag)
                }
            }
            CloudSyncTransportMode.WEBDAV_E2EE -> {
                val base = normalizeWebDavUrl(config.serverUrl)
                val folder = sanitizeSeg(config.remoteFolder).ifBlank { "TuneArkVault" }
                val authHeader = Credentials.basic(config.username.trim(), webDavPassword)
                val ok = putWebDavJson("$base/$folder/tuneark_vault.json", authHeader, bodyStr, expectedEtag.takeIf { it.isNotBlank() })
                if (!ok) PushSnapshotResult.Conflict else PushSnapshotResult.Accepted("rev-${snapshot.revision}")
            }
        }
    }

    private fun fetchWebDavBundle(bundleUrl: String, authHeader: String): CloudKeyBundle? {
        val req = Request.Builder().url(bundleUrl).header("Authorization", authHeader).get().build()
        return http.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (resp.code == 401 || resp.code == 403) error("Ошибка авторизации WebDAV (HTTP ${resp.code})")
            if (!resp.isSuccessful) error("Ошибка чтения keybundle WebDAV (HTTP ${resp.code})")
            val raw = resp.body?.string().orEmpty()
            json.decodeFromString<CloudKeyBundle>(raw)
        }
    }

    private fun putWebDavJson(url: String, authHeader: String, payload: String, ifMatch: String?): Boolean {
        val b = Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .put(payload.toRequestBody(JSON_MEDIA))
        if (!ifMatch.isNullOrBlank()) b.header("If-Match", ifMatch)
        return http.newCall(b.build()).execute().use { resp ->
            if (resp.code == 409 || resp.code == 412) return false
            if (!resp.isSuccessful && resp.code != 201 && resp.code != 204) {
                error("Ошибка записи WebDAV (HTTP ${resp.code})")
            }
            true
        }
    }

    private fun ensureWebDavDir(baseUrl: String, folder: String, authHeader: String) {
        val req = Request.Builder().url("$baseUrl/$folder").header("Authorization", authHeader).method("MKCOL", ByteArray(0).toRequestBody(null)).build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) error("Ошибка авторизации WebDAV (HTTP ${resp.code})")
        }
    }

    private fun normalizeApiBaseUrl(rawUrl: String): String {
        val u = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: error("Укажите корректный URL сервера синхронизации")
        val h = u.host.lowercase()
        val isLanOrLocal = h == "localhost" || h == "127.0.0.1" || h.endsWith(".local") || LanSyncProtocol.isLanIpv4(h)
        require(u.isHttps || isLanOrLocal) { "Для облачного сервера синхронизации требуется HTTPS" }
        return u.toString().trimEnd('/')
    }

    private fun normalizeWebDavUrl(rawUrl: String): String {
        val u = rawUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: error("Укажите корректный HTTPS URL WebDAV")
        require(u.isHttps) { "Для WebDAV E2EE требуется HTTPS (например https://webdav.yandex.ru)" }
        return u.toString().trimEnd('/')
    }

    private fun sanitizeSeg(raw: String): String =
        raw.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().trim('.').take(64)

    private fun extractServerError(body: String, code: Int): String =
        Regex(""""error"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() } ?: "Ошибка сервера HTTP $code"

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
