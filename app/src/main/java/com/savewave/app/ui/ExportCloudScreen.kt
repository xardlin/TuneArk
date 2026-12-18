package com.savewave.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.savewave.app.BuildConfig
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.CloudSyncTransportMode
import com.savewave.app.model.ExportFolderTemplate
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.WebDavConfig
import com.savewave.app.network.AppUpdater
import com.savewave.app.vpn.VpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
fun ExportCloudTab(viewModel: SaveWaveViewModel) {
    val db by viewModel.dbState.collectAsState()
    val vpn by viewModel.vpnState.collectAsState()
    val selectedId by viewModel.selectedPlaylistId.collectAsState()
    val diagReport by viewModel.diagnosticsReport.collectAsState()
    val diagLogs by viewModel.diagnosticsLogs.collectAsState()
    val updateInfo by viewModel.updateInfo.collectAsState()
    val storage by viewModel.storageBreakdown.collectAsState()
    val lanSync by viewModel.lanSyncState.collectAsState()
    val webRemote by viewModel.webRemoteStatus.collectAsState()
    val cloudBusy by viewModel.cloudSyncBusy.collectAsState()
    val recoveryKeyToShow by viewModel.cloudRecoveryKeyToDisplay.collectAsState()
    LaunchedEffect(Unit) {
        viewModel.refreshStorageBreakdown()
        viewModel.startLanDiscovery()
    }

    val ctx = LocalContext.current
    val ioScope = rememberCoroutineScope()
    val btPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.updateBehavior(autoResumeBluetooth = true)
    }
    val needsDecryptPrompt by viewModel.needsEncryptedBackupPassphrase.collectAsState()
    var pendingBackupPlaylistId by remember { mutableStateOf<String?>(null) }
    var pendingBackupEncryptPassphrase by remember { mutableStateOf<String?>(null) }
    var showExportEncryptDialog by remember { mutableStateOf(false) }
    var exportTargetWebDav by remember { mutableStateOf(false) }
    var exportTargetPlaylistId by remember { mutableStateOf<String?>(null) }
    val createBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val pass = pendingBackupEncryptPassphrase
        val targetPid = pendingBackupPlaylistId
        pendingBackupEncryptPassphrase = null
        pendingBackupPlaylistId = null
        if (uri != null) {
            ioScope.launch {
                val res = withContext(Dispatchers.Default) {
                    runCatching {
                        val payload = viewModel.buildBackupJson(targetPid, pass).toByteArray(Charsets.UTF_8)
                        withContext(Dispatchers.IO) {
                            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(payload)
                            } ?: error("Не удалось открыть файл для записи")
                        }
                    }
                }
                res.onSuccess {
                    val encNote = if (!pass.isNullOrEmpty()) " (AES-GCM)" else ""
                    viewModel.showBanner(
                        (if (targetPid == null) "Резервная копия сохранена" else "Плейлист сохранён в JSON") + encNote
                    )
                }.onFailure { viewModel.showBanner("Ошибка сохранения бэкапа: ${it.message}") }
            }
        }
    }
    var mergeBackupOnRestore by rememberSaveable { mutableStateOf(true) }
    var lbEnabled by rememberSaveable(db.scrobble.listenBrainzEnabled) { mutableStateOf(db.scrobble.listenBrainzEnabled) }
    var lbToken by remember { mutableStateOf("") }
    var lfmEnabled by rememberSaveable(db.scrobble.lastFmEnabled) { mutableStateOf(db.scrobble.lastFmEnabled) }
    var lfmUser by rememberSaveable(db.scrobble.lastFmUsername) { mutableStateOf(db.scrobble.lastFmUsername) }
    var lfmKey by remember { mutableStateOf("") }
    var lfmSecret by remember { mutableStateOf("") }
    var lfmSession by remember { mutableStateOf("") }

    val openBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            ioScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val maxBytes = 20 * 1024 * 1024
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            val buf = ByteArray(8192)
                            val baos = ByteArrayOutputStream()
                            var total = 0
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                total += r
                                if (total > maxBytes) error("Файл бэкапа больше 20 МБ")
                                baos.write(buf, 0, r)
                            }
                            baos.toString(Charsets.UTF_8.name())
                        } ?: error("Не удалось открыть файл")
                    }
                }
                res.onSuccess { raw -> viewModel.restoreBackupJson(raw, mergeOnly = mergeBackupOnRestore) }
                    .onFailure { err -> viewModel.showBanner("Ошибка чтения бэкапа: ${err.message}") }
            }
        }
    }

    val (davUrl, setDavUrl) = rememberSaveable(db.webDav.baseUrl) { mutableStateOf(db.webDav.baseUrl) }
    val (davUser, setDavUser) = rememberSaveable(db.webDav.username) { mutableStateOf(db.webDav.username) }
    var davPass by remember { mutableStateOf("") }
    val (davFolder, setDavFolder) = rememberSaveable(db.webDav.remoteFolder) { mutableStateOf(db.webDav.remoteFolder) }

    val (subUrl, setSubUrl) = rememberSaveable(db.openSubsonic.serverUrl) { mutableStateOf(db.openSubsonic.serverUrl) }
    val (subUser, setSubUser) = rememberSaveable(db.openSubsonic.username) { mutableStateOf(db.openSubsonic.username) }
    var subPass by remember { mutableStateOf("") }

    val (proxyHost, setProxyHost) = rememberSaveable(db.proxy.host) { mutableStateOf(db.proxy.host) }
    val (proxyPortText, setProxyPortText) = rememberSaveable(db.proxy.port) { mutableStateOf(db.proxy.port.toString()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Встроенный VPN и обход блокировок", style = MaterialTheme.typography.titleMedium)
                val statusText = when (vpn.status) {
                    VpnStatus.CONNECTED -> "Активен: ${vpn.activeNodeName}"
                    VpnStatus.CONNECTING -> "Подключение: ${vpn.activeNodeName}…"
                    VpnStatus.FAILED -> "Ошибка VPN: ${vpn.lastError ?: "недоступен"}"
                    VpnStatus.IDLE -> if (db.proxy.mode == ProxyMode.BUILTIN_AUTO) {
                        "Готов — подключится сам, если YouTube / SoundCloud не отвечают"
                    } else if (db.proxy.mode == ProxyMode.BUILTIN_ALWAYS) {
                        "Включён — ожидание подключения"
                    } else {
                        "Встроенный VPN в режиме ожидания"
                    }
                }
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = db.proxy.mode == ProxyMode.BUILTIN_AUTO,
                        onClick = { viewModel.updateProxyConfig(db.proxy.copy(mode = ProxyMode.BUILTIN_AUTO)) },
                        label = { Text("Авто (при сбое)") }
                    )
                    FilterChip(
                        selected = db.proxy.mode == ProxyMode.BUILTIN_ALWAYS,
                        onClick = { viewModel.updateProxyConfig(db.proxy.copy(mode = ProxyMode.BUILTIN_ALWAYS)) },
                        label = { Text("Всегда вкл") }
                    )
                    FilterChip(
                        selected = db.proxy.mode == ProxyMode.OFF,
                        onClick = { viewModel.updateProxyConfig(db.proxy.copy(mode = ProxyMode.OFF)) },
                        label = { Text("Выкл") }
                    )
                    FilterChip(
                        selected = db.proxy.mode == ProxyMode.SOCKS5 && db.proxy.port == 10808,
                        onClick = {
                            setProxyHost("127.0.0.1")
                            setProxyPortText("10808")
                            viewModel.updateProxyConfig(db.proxy.copy(mode = ProxyMode.SOCKS5, host = "127.0.0.1", port = 10808))
                        },
                        label = { Text("Happ (:10808)") }
                    )
                    FilterChip(
                        selected = db.proxy.mode == ProxyMode.SOCKS5 && db.proxy.port == 1080,
                        onClick = {
                            setProxyHost("127.0.0.1")
                            setProxyPortText("1080")
                            viewModel.updateProxyConfig(db.proxy.copy(mode = ProxyMode.SOCKS5, host = "127.0.0.1", port = 1080))
                        },
                        label = { Text("ByeByeDPI (:1080)") }
                    )
                    FilterChip(
                        selected = db.proxy.mode == ProxyMode.HTTP,
                        onClick = {
                            val p = proxyPortText.toIntOrNull() ?: 10809
                            viewModel.updateProxyConfig(db.proxy.copy(mode = ProxyMode.HTTP, host = proxyHost, port = p))
                        },
                        label = { Text("HTTP") }
                    )
                }
                if (db.proxy.mode == ProxyMode.BUILTIN_AUTO || db.proxy.mode == ProxyMode.BUILTIN_ALWAYS) {
                    if (vpn.nodes.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            vpn.nodes.take(10).forEachIndexed { idx, label ->
                                FilterChip(
                                    selected = db.proxy.selectedNodeIndex == idx,
                                    onClick = { viewModel.selectVpnNode(idx) },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                if (vpn.status == VpnStatus.CONNECTED) viewModel.disconnectBuiltInVpn()
                                else viewModel.connectBuiltInVpn()
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (vpn.status == VpnStatus.CONNECTED) "Отключить VPN" else "Подключить сейчас") }
                        OutlinedButton(
                            onClick = { viewModel.refreshVpnSubscription() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Обновить узлы") }
                    }
                }
                if (db.proxy.mode == ProxyMode.SOCKS5 || db.proxy.mode == ProxyMode.HTTP) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = proxyHost,
                            onValueChange = setProxyHost,
                            label = { Text("Хост") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = proxyPortText,
                            onValueChange = setProxyPortText,
                            label = { Text("Порт") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                val p = proxyPortText.toIntOrNull()?.coerceIn(1, 65535) ?: 10808
                                viewModel.updateProxyConfig(db.proxy.copy(host = proxyHost.trim(), port = p))
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Применить") }
                        OutlinedButton(
                            onClick = {
                                val p = proxyPortText.toIntOrNull() ?: 0
                                viewModel.testProxyConnection(proxyHost, p)
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Проверить") }
                    }
                }
                if (db.proxy.mode != ProxyMode.OFF) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("ВК и ЯМ напрямую (без VPN)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = db.proxy.foreignOnly,
                            onCheckedChange = { viewModel.updateProxyConfig(db.proxy.copy(foreignOnly = it)) }
                        )
                    }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Качество звука и тема", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Обложки, ID3/MP4-теги и тексты автоматически вшиваются в скачанные MP3, M4A и FLAC.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AudioQualityMode.entries.forEach { mode ->
                    FilterChip(
                        selected = db.qualityMode == mode,
                        onClick = { viewModel.updateQualityMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
                var showCustomEditor by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Тема оформления", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    TextButton(onClick = { showCustomEditor = true }) {
                        Text("Настроить цвета")
                    }
                }
                ThemeSwatchRow(
                    selected = db.effectiveTheme,
                    customTheme = db.customTheme,
                    onSelect = { viewModel.updateTheme(it) },
                    onOpenCustomEditor = { showCustomEditor = true }
                )
                if (showCustomEditor) {
                    CustomThemeEditorDialog(
                        initial = db.customTheme,
                        onDismiss = { showCustomEditor = false },
                        onApply = { cfg ->
                            showCustomEditor = false
                            viewModel.saveCustomTheme(cfg, activate = true)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Пропускать тишину", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = db.skipSilence, onCheckedChange = { viewModel.updateAudioDsp(skipSilence = it) })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Выравнивание громкости (ReplayGain)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = db.replayGainEnabled, onCheckedChange = { viewModel.updateAudioDsp(replayGainEnabled = it) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Кроссфейд:", style = MaterialTheme.typography.bodySmall)
                    listOf(0 to "Выкл", 2 to "2с", 4 to "4с").forEach { (sec, label) ->
                        FilterChip(
                            selected = db.crossfadeSec == sec,
                            onClick = { viewModel.updateAudioDsp(crossfadeSec = sec) },
                            label = { Text(label) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Автостарт по Bluetooth (в машине)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = db.autoResumeBluetooth,
                        onCheckedChange = { on ->
                            if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                            ) {
                                btPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else {
                                viewModel.updateBehavior(autoResumeBluetooth = on)
                            }
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Скачивать только по Wi-Fi", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = db.wifiOnlyDownloads, onCheckedChange = { viewModel.updateBehavior(wifiOnlyDownloads = it) })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Строгий оффлайн-режим", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = db.offlineOnly, onCheckedChange = { viewModel.updateBehavior(offlineOnly = it) })
                }
            }
        }

        if (db.playlists.isNotEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Что выгружать", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedId == null,
                            onClick = { viewModel.selectPlaylist(null) },
                            label = { Text("Все (${db.tracks.count { it.isPlayableOffline }})") }
                        )
                        db.playlists.forEach { pl ->
                            FilterChip(
                                selected = selectedId == pl.id,
                                onClick = { viewModel.selectPlaylist(pl.id) },
                                label = { Text(pl.name) }
                            )
                        }
                    }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Папка с музыкой и экспорт", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Офлайн-библиотека хранится во внутреннем хранилище TuneArk (для стабильного воспроизведения и тегов). Публичная папка для других плееров: Music/TuneArk/.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Автосохранять скачанные треки в Music/TuneArk",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = db.autoExportToPhoneMusic,
                        onCheckedChange = { viewModel.updateAutoExportToPhoneMusic(it) }
                    )
                }
                ExportFolderTemplate.entries.forEach { tpl ->
                    FilterChip(
                        selected = db.exportTemplate == tpl,
                        onClick = { viewModel.updateExportTemplate(tpl) },
                        label = { Text(tpl.label) }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { viewModel.exportToPhone(selectedId) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Экспорт в Music/TuneArk") }
                    OutlinedButton(
                        onClick = { openPhoneMusicFolder(ctx, viewModel) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Открыть папку") }
                }
                OutlinedButton(
                    onClick = { viewModel.exportM3u8(selectedId) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Сохранить список плейлиста (.m3u8)") }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Выгрузка в своё облако (WebDAV)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Яндекс Диск (https://webdav.yandex.ru + пароль приложения), Nextcloud, ownCloud и NAS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(value = davUrl, onValueChange = setDavUrl, label = { Text("URL WebDAV") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = davUser, onValueChange = setDavUser, label = { Text("Логин") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = davPass,
                    onValueChange = { davPass = it },
                    label = { Text("Пароль приложения (пусто — сохранённый)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(value = davFolder, onValueChange = setDavFolder, label = { Text("Папка в облаке") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                Button(
                    onClick = {
                        viewModel.saveAndUploadWebDav(
                            WebDavConfig(baseUrl = davUrl, username = davUser, remoteFolder = davFolder),
                            davPass,
                            selectedId
                        )
                        davPass = ""
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Загрузить выбранный плейлист в облако") }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Резервная копия библиотеки", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Сохраняет плейлисты, статусы замен, сдвиги текстов и настройки в JSON без паролей и VPN-ключей.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Слить при восстановлении (не сбрасывать настройки)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = mergeBackupOnRestore, onCheckedChange = { mergeBackupOnRestore = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            exportTargetWebDav = false
                            exportTargetPlaylistId = null
                            showExportEncryptDialog = true
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Бэкап в файл") }
                    OutlinedButton(
                        onClick = { openBackupLauncher.launch(arrayOf("application/json", "text/plain")) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Из файла") }
                }
                if (selectedId != null) {
                    OutlinedButton(
                        onClick = {
                            exportTargetWebDav = false
                            exportTargetPlaylistId = selectedId
                            showExportEncryptDialog = true
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Экспорт выбранного плейлиста (.json)") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            exportTargetWebDav = true
                            exportTargetPlaylistId = null
                            showExportEncryptDialog = true
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Бэкап в WebDAV") }
                    OutlinedButton(
                        onClick = { viewModel.restoreBackupFromWebDav(mergeOnly = mergeBackupOnRestore) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Из WebDAV") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Автобэкап раз в ${db.autoBackup.intervalDays} дн.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(
                        checked = db.autoBackup.enabled,
                        onCheckedChange = { en -> viewModel.updateAutoBackup(en, db.autoBackup.intervalDays, db.autoBackup.uploadToWebDav) }
                    )
                }
                if (db.autoBackup.enabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Авто-выгрузка в WebDAV (только Wi-Fi)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = db.autoBackup.uploadToWebDav,
                            onCheckedChange = { wd -> viewModel.updateAutoBackup(true, db.autoBackup.intervalDays, wd) }
                        )
                    }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Автосинхронизация плейлистов (ЯМ / ВК / Spotify)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Раз в сутки проверяет новые добавленные треки в подключённых плейлистах и догружает их в медиатеку без дублей.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Проверять новые песни раз в сутки", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = db.playlistAutoSync.enabled,
                        onCheckedChange = { en ->
                            viewModel.updatePlaylistAutoSync(en, db.playlistAutoSync.autoDownloadWifiOnly, db.playlistAutoSync.intervalHours)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Автоскачивать новинки по Wi-Fi", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(
                        checked = db.playlistAutoSync.autoDownloadWifiOnly,
                        onCheckedChange = { wifi ->
                            viewModel.updatePlaylistAutoSync(db.playlistAutoSync.enabled, wifi, db.playlistAutoSync.intervalHours)
                        }
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.runPlaylistAutoSyncNow() },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Проверить новые песни сейчас") }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Скробблинг (ListenBrainz / Last.fm)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Оффлайн-очередь в ожидании: ${db.pendingScrobbles.size}. Токены хранятся только в зашифрованном хранилище устройства.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("ListenBrainz", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = lbEnabled, onCheckedChange = { lbEnabled = it })
                }
                if (lbEnabled) {
                    OutlinedTextField(
                        value = lbToken,
                        onValueChange = { lbToken = it },
                        label = { Text("ListenBrainz User Token (пусто — сохранённый)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Last.fm", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = lfmEnabled, onCheckedChange = { lfmEnabled = it })
                }
                if (lfmEnabled) {
                    OutlinedTextField(value = lfmUser, onValueChange = { lfmUser = it }, label = { Text("Last.fm логин") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = lfmKey, onValueChange = { lfmKey = it }, label = { Text("API Key (пусто — сохранённый)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = lfmSecret, onValueChange = { lfmSecret = it }, label = { Text("API Secret") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = lfmSession, onValueChange = { lfmSession = it }, label = { Text("Session Key (sk)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            viewModel.updateScrobbleSettings(lbEnabled, lbToken, lfmEnabled, lfmUser, lfmKey, lfmSecret, lfmSession)
                            lbToken = ""
                            lfmKey = ""
                            lfmSecret = ""
                            lfmSession = ""
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Сохранить") }
                    OutlinedButton(
                        onClick = { viewModel.flushScrobblesNow() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Отправить (${db.pendingScrobbles.size})") }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Обновления, батарея и диагностика", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Текущая версия: v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { viewModel.checkAppUpdate() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Проверить обновление") }
                    OutlinedButton(
                        onClick = {
                            val pm = ctx.getSystemService(PowerManager::class.java)
                            if (pm != null && !pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                                runCatching {
                                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                                }.onFailure {
                                    runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Фон без сна") }
                }
                updateInfo?.takeIf { it.isNewer && !it.apkUrl.isNullOrBlank() }?.let { rel ->
                    Button(
                        onClick = { installOrRequestAppUpdate(ctx, viewModel) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Установить TuneArk v${rel.version}") }
                    rel.releaseNotes.takeIf { it.isNotBlank() }?.let { notes ->
                        Text(
                            text = notes.take(500),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { viewModel.runNetworkDiagnostics() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Проверить сеть и IP") }
                    if (diagLogs.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { viewModel.clearDiagnosticsLogs() },
                            shape = RoundedCornerShape(14.dp)
                        ) { Text("Очистить лог") }
                    }
                }
                Text(
                    "Отчёт об ошибке (токены, куки, пароли и VPN-ссылки вырезаются автоматически):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            viewModel.exportDiagnosticsZip { zipFile ->
                                runCatching {
                                    val uri = androidx.core.content.FileProvider.getUriForFile(
                                        ctx,
                                        "${ctx.packageName}.fileprovider",
                                        zipFile
                                    )
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, "TuneArk diagnostics v${BuildConfig.VERSION_NAME}")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    ctx.startActivity(Intent.createChooser(shareIntent, "Отправить логи TuneArk"))
                                }.onFailure { err ->
                                    viewModel.showBanner("Не удалось поделиться архивом: ${err.message}")
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Отправить логи (.zip)") }
                    OutlinedButton(
                        onClick = {
                            val summary = viewModel.buildDiagnosticsSummary()
                            val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("TuneArk Diagnostics", summary))
                            viewModel.showBanner("Краткий отчёт скопирован в буфер обмена")
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Скопировать отчёт") }
                }
                OutlinedButton(
                    onClick = {
                        val url = viewModel.buildGitHubIssueUrl()
                        runCatching {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.onFailure {
                            viewModel.showBanner("Не удалось открыть браузер для GitHub Issue")
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Создать отчёт на GitHub") }
                diagReport?.let { rep ->
                    Text(
                        "Внешний IP: ${rep.exitIp ?: "не определён"} • VPN порт: ${vpn.activePort}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    rep.probes.forEach { p ->
                        Text(
                            "• ${p.name}: ${p.detail} (${p.latencyMs} мс)",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (p.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (diagLogs.isNotEmpty()) {
                    diagLogs.take(6).forEach { line ->
                        Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            val cloudCfg = db.cloudAccount
            var cloudMode by rememberSaveable(cloudCfg.transportMode) { mutableStateOf(cloudCfg.transportMode) }
            var cloudUrl by rememberSaveable(cloudCfg.serverUrl) {
                mutableStateOf(
                    cloudCfg.serverUrl.ifBlank {
                        if (cloudCfg.transportMode == CloudSyncTransportMode.WEBDAV_E2EE) "https://webdav.yandex.ru" else ""
                    }
                )
            }
            var cloudUser by rememberSaveable(cloudCfg.username) { mutableStateOf(cloudCfg.username) }
            var cloudPass by remember { mutableStateOf("") }
            var cloudFolder by rememberSaveable(cloudCfg.remoteFolder) { mutableStateOf(cloudCfg.remoteFolder) }
            var davCredPass by remember { mutableStateOf("") }
            var recoveryInput by remember { mutableStateOf("") }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Облачный аккаунт (E2EE синхронизация)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Синхронизация плейлистов, лайков, статистики и удалений между телефоном и ПК. Списки шифруются на устройстве (AES-256-GCM), сервер ключей не знает.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (cloudCfg.enabled && cloudCfg.vaultId.isNotBlank()) {
                    Text(
                        "Аккаунт: ${cloudCfg.username} (${cloudCfg.transportMode.label}) • rev ${cloudCfg.highestAcceptedRevision}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Авто-синхронизация (каждые ~6 ч) только по Wi-Fi", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = cloudCfg.autoSyncOnWifi,
                            onCheckedChange = { viewModel.updateCloudAutoSyncWifi(it) }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            enabled = !cloudBusy,
                            onClick = { viewModel.syncCloudNow() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (cloudBusy) "Синк…" else "Синхронизировать") }
                        OutlinedButton(
                            onClick = { viewModel.logoutCloudAccount() },
                            shape = RoundedCornerShape(14.dp)
                        ) { Text("Выйти") }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        CloudSyncTransportMode.entries.forEach { m ->
                            FilterChip(
                                selected = cloudMode == m,
                                onClick = {
                                    cloudMode = m
                                    if (m == CloudSyncTransportMode.WEBDAV_E2EE && cloudUrl.isBlank()) {
                                        cloudUrl = "https://webdav.yandex.ru"
                                    }
                                },
                                label = { Text(if (m == CloudSyncTransportMode.REST_SERVER) "Sync API" else "Яндекс.Диск E2EE") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = cloudUrl,
                        onValueChange = { cloudUrl = it },
                        label = { Text(if (cloudMode == CloudSyncTransportMode.REST_SERVER) "URL сервера (https://...)" else "WebDAV URL (https://webdav.yandex.ru)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = cloudUser,
                            onValueChange = { cloudUser = it },
                            label = { Text("Логин") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = cloudPass,
                            onValueChange = { cloudPass = it },
                            label = { Text("Пароль E2EE (≥8 симв.)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (cloudMode == CloudSyncTransportMode.WEBDAV_E2EE) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = davCredPass,
                                onValueChange = { davCredPass = it },
                                label = { Text("Пароль приложения WebDAV") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = cloudFolder,
                                onValueChange = { cloudFolder = it },
                                label = { Text("Папка") },
                                singleLine = true,
                                modifier = Modifier.weight(0.7f)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = recoveryInput,
                        onValueChange = { recoveryInput = it },
                        label = { Text("Recovery Key (только при восстановлении)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (cloudMode == CloudSyncTransportMode.REST_SERVER) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                enabled = !cloudBusy && cloudUrl.isNotBlank() && cloudUser.isNotBlank() && cloudPass.length >= 8,
                                onClick = { viewModel.registerCloudAccount(cloudUrl, cloudUser, cloudPass) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Регистрация") }
                            OutlinedButton(
                                enabled = !cloudBusy && cloudUrl.isNotBlank() && cloudUser.isNotBlank() && (cloudPass.isNotEmpty() || recoveryInput.isNotBlank()),
                                onClick = { viewModel.loginCloudAccount(cloudUrl, cloudUser, cloudPass, recoveryInput) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Войти") }
                        }
                    } else {
                        Button(
                            enabled = !cloudBusy && cloudUrl.isNotBlank() && cloudUser.isNotBlank() && cloudPass.length >= 8,
                            onClick = { viewModel.setupWebDavE2eeSync(cloudUrl, cloudUser, davCredPass, cloudFolder, cloudPass, recoveryInput) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (cloudBusy) "Подключение…" else "Подключить и синхронизировать WebDAV E2EE") }
                    }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            var manualHost by rememberSaveable { mutableStateOf("") }
            var manualPort by rememberSaveable { mutableStateOf("") }
            var syncPin by remember { mutableStateOf("") }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("LAN Wi-Fi Sync (ECDH + AES-GCM)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Локальная передача медиатеки и треков между телефоном, ТВ и ПК по Wi-Fi без интернета и облака.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (lanSync.serverRunning) {
                    val addrText = if (lanSync.localIp != null) "${lanSync.localIp}:${lanSync.port}" else "порт ${lanSync.port}"
                    Text(
                        "Раздача активна: $addrText • PIN: ${lanSync.pin}" +
                            if (lanSync.lockedOut) " (заблокировано после 5 ошибок)" else "",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { viewModel.rotateLanSyncPin() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Сменить PIN") }
                        OutlinedButton(
                            onClick = { viewModel.stopLanSyncHost() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Остановить") }
                    }
                } else {
                    Button(
                        onClick = { viewModel.startLanSyncHost() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Раздавать библиотеку в LAN") }
                }

                if (lanSync.peers.isNotEmpty()) {
                    Text("Найдены устройства в сети:", style = MaterialTheme.typography.labelMedium)
                    lanSync.peers.forEach { peer ->
                        OutlinedButton(
                            onClick = {
                                manualHost = peer.host
                                manualPort = peer.port.toString()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("${peer.deviceName} • ${peer.host}:${peer.port} (${peer.trackCount} тр.)")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = manualHost,
                        onValueChange = { manualHost = it },
                        label = { Text("IP устройства") },
                        placeholder = { Text("192.168.1.50") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = manualPort,
                        onValueChange = { manualPort = it.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text("Порт") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.8f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = syncPin,
                        onValueChange = { syncPin = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text("6-значный PIN") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = !lanSync.isSyncing && manualHost.isNotBlank() && (manualPort.toIntOrNull() ?: 0) in 1..65535 && syncPin.length == 6,
                        onClick = { viewModel.syncFromLanPeer(manualHost, manualPort.toInt(), syncPin) },
                        shape = RoundedCornerShape(14.dp)
                    ) { Text(if (lanSync.isSyncing) "Синк…" else "Принять") }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Web Remote (браузер / iPhone)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Откройте плеер в любом браузере в локальной Wi-Fi сети для управления воспроизведением или прослушивания треков.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (webRemote.running) {
                    Text(
                        "Открыт: ${webRemote.url} • PIN: ${webRemote.pin}" +
                            if (webRemote.lockedOut) " (заблокирован)" else "",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedButton(
                        onClick = { viewModel.stopWebRemote() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Остановить Web Remote") }
                } else {
                    Button(
                        onClick = { viewModel.startWebRemote() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Запустить Web Remote") }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("OpenSubsonic / Navidrome", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Подключите свой сервер Navidrome / Airsonic / Jellyfin-Subsonic (рекомендуется HTTPS; для LAN HTTP используйте reverse-proxy или локальный IP).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = subUrl,
                    onValueChange = setSubUrl,
                    label = { Text("URL сервера (https://music.example.com)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = subUser,
                        onValueChange = setSubUser,
                        label = { Text("Логин") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = subPass,
                        onValueChange = { subPass = it },
                        label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = subUrl.isNotBlank() && subUser.isNotBlank(),
                        onClick = { viewModel.testOpenSubsonic(subUrl, subUser, subPass) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Проверить") }
                    Button(
                        enabled = subUrl.isNotBlank() && subUser.isNotBlank(),
                        onClick = { viewModel.importOpenSubsonicPlaylists(subUrl, subUser, subPass) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Импорт плейлистов") }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            val fmtMb: (Long) -> String = { bytes ->
                String.format(java.util.Locale.US, "%.1f МБ", bytes / (1024.0 * 1024.0))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Память и кэш", style = MaterialTheme.typography.titleMedium)
                if (storage == null) {
                    Text("Подсчёт места…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    val s = storage!!
                    Text(
                        "Всего в приложении: ${fmtMb(s.totalAllBytes)} • Треки: ${fmtMb(s.audioTracksBytes)} • Тексты/бэкапы: ${fmtMb(s.lyricsCacheBytes + s.backupsBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Кэш (обложки, микс дня, APK): ${fmtMb(s.totalCacheBytes)} • Лишние аудиофайлы: ${s.orphanAudioCount} (${fmtMb(s.orphanAudioBytes)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { viewModel.clearAppCaches() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Очистить кэш") }
                    OutlinedButton(
                        onClick = { viewModel.pruneOrphanAudioFiles() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Убрать лишнее") }
                }
            }
        }
    }

    if (showExportEncryptDialog) {
        var encPass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showExportEncryptDialog = false },
            title = { Text("Шифрование бэкапа (AES-256-GCM)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Задайте пароль, чтобы зашифровать резервную копию, или сохраните как обычный JSON.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = encPass,
                        onValueChange = { encPass = it },
                        label = { Text("Пароль шифрования") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = encPass.isNotEmpty(),
                    onClick = {
                        val p = encPass
                        showExportEncryptDialog = false
                        if (exportTargetWebDav) {
                            viewModel.uploadBackupToWebDav(p)
                        } else {
                            pendingBackupPlaylistId = exportTargetPlaylistId
                            pendingBackupEncryptPassphrase = p
                            val fname = if (exportTargetPlaylistId == null) "tuneark_backup.json" else "tuneark_playlist.json"
                            createBackupLauncher.launch(fname)
                        }
                    }
                ) { Text("Зашифровать") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { showExportEncryptDialog = false }) { Text("Отмена") }
                    TextButton(onClick = {
                        showExportEncryptDialog = false
                        if (exportTargetWebDav) {
                            viewModel.uploadBackupToWebDav(null)
                        } else {
                            pendingBackupPlaylistId = exportTargetPlaylistId
                            pendingBackupEncryptPassphrase = null
                            val fname = if (exportTargetPlaylistId == null) "tuneark_backup.json" else "tuneark_playlist.json"
                            createBackupLauncher.launch(fname)
                        }
                    }) { Text("Обычный JSON") }
                }
            }
        )
    }

    if (needsDecryptPrompt) {
        var decPass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { viewModel.dismissEncryptedBackupPrompt() },
            title = { Text("Зашифрованная резервная копия") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Резервная копия защищена AES-256-GCM. Введите пароль для восстановления.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = decPass,
                        onValueChange = { decPass = it },
                        label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = decPass.isNotEmpty(),
                    onClick = { viewModel.unlockEncryptedBackup(decPass) }
                ) { Text("Расшифровать") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissEncryptedBackupPrompt() }) { Text("Отмена") }
            }
        )
    }

    recoveryKeyToShow?.let { recKey ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissRecoveryKeyDialog() },
            title = { Text("Сохраните Recovery Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Этот ключ позволяет восстановить зашифрованную библиотеку при утере пароля. Запишите или сохраните его в менеджере паролей — мы больше не сможем его показать.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        recKey,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.dismissRecoveryKeyDialog() }) { Text("Я сохранил ключ") }
            }
        )
    }
}

internal fun installOrRequestAppUpdate(ctx: android.content.Context, viewModel: SaveWaveViewModel) {
    val appCtx = ctx.applicationContext
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
        appCtx.startActivity(
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appCtx.packageName}")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        )
        return
    }
    viewModel.downloadAndInstallUpdate { apkFile ->
        appCtx.startActivity(AppUpdater.buildInstallIntent(appCtx, apkFile))
    }
}

private fun openPhoneMusicFolder(ctx: android.content.Context, viewModel: SaveWaveViewModel) {
    val candidates = listOf(
        Intent(Intent.ACTION_VIEW).apply {
            val uri = android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Music/TuneArk"
            )
            setDataAndType(uri, "vnd.android.document/directory")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        Intent(Intent.ACTION_VIEW).apply {
            val uri = android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Music"
            )
            setDataAndType(uri, "vnd.android.document/directory")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    )
    for (intent in candidates) {
        val launched = runCatching {
            ctx.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launched) return
    }
    viewModel.showBanner("Папка с экспортированной музыкой: Внутренняя память → Music/TuneArk")
}
