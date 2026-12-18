package com.savewave.desktop.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.savewave.app.cast.LanCastDevice
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.CloudAccountConfig
import com.savewave.app.model.CloudSyncTransportMode
import com.savewave.app.network.DesktopReleaseCheckResult
import com.savewave.app.remote.LanWebRemoteStatus
import com.savewave.app.sync.LanPeerInfo
import com.savewave.app.sync.LanServerStatus
import com.savewave.desktop.media.DesktopUpdateDownloadState
import com.savewave.desktop.media.SystemMediaBridge
import java.io.File
import javax.swing.JFileChooser

@Composable
fun DesktopLanSyncTab(
    serverStatus: LanServerStatus,
    webRemoteStatus: LanWebRemoteStatus,
    localIp: String?,
    peers: List<LanPeerInfo>,
    isSyncing: Boolean,
    cloudAccount: CloudAccountConfig,
    cloudBusy: Boolean,
    castDevices: List<LanCastDevice>,
    activeCastDevice: LanCastDevice?,
    onStartHost: () -> Unit,
    onStopHost: () -> Unit,
    onRotatePin: () -> Unit,
    onStartWebRemote: () -> Unit,
    onStopWebRemote: () -> Unit,
    onSyncPeer: (String, Int, String) -> Unit,
    onRegisterCloud: (String, String, String) -> Unit,
    onLoginCloud: (String, String, String) -> Unit,
    onSetupWebDavCloud: (String, String, String, String, String) -> Unit,
    onSyncCloudNow: () -> Unit,
    onLogoutCloud: () -> Unit,
    onDiscoverCast: () -> Unit,
    onPlayOnCast: (LanCastDevice) -> Unit,
    onStopCast: () -> Unit
) {
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf("") }
    var syncPin by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("LAN Wi-Fi Sync (ECDH P-256 + AES-256-GCM)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Безопасная локальная синхронизация треков и плейлистов между ПК, телефоном и Android TV.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (serverStatus.running) {
                    val addr = if (localIp != null) "$localIp:${serverStatus.port}" else "порт ${serverStatus.port}"
                    Text(
                        "Раздача активна: $addr • PIN: ${serverStatus.pin}" +
                            if (serverStatus.lockedOut) " (блокировка после 5 ошибок)" else "",
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onRotatePin, shape = RoundedCornerShape(14.dp)) { Text("Сменить PIN") }
                        OutlinedButton(onClick = onStopHost, shape = RoundedCornerShape(14.dp)) { Text("Остановить") }
                    }
                } else {
                    Button(onClick = onStartHost, shape = RoundedCornerShape(14.dp)) {
                        Text("Раздавать библиотеку в LAN")
                    }
                }
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Подключиться к устройству", style = MaterialTheme.typography.titleMedium)
                if (peers.isNotEmpty()) {
                    Text("Найдены в сети:", style = MaterialTheme.typography.labelMedium)
                    peers.forEach { p ->
                        OutlinedButton(
                            onClick = {
                                manualHost = p.host
                                manualPort = p.port.toString()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("${p.deviceName} • ${p.host}:${p.port} (${p.trackCount} тр.)")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = manualHost,
                        onValueChange = { manualHost = it },
                        label = { Text("IP адрес") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = manualPort,
                        onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                        label = { Text("Порт") },
                        singleLine = true,
                        modifier = Modifier.weight(0.8f)
                    )
                    OutlinedTextField(
                        value = syncPin,
                        onValueChange = { syncPin = it.filter(Char::isDigit).take(6) },
                        label = { Text("PIN (6 цифр)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    enabled = !isSyncing && manualHost.isNotBlank() && (manualPort.toIntOrNull() ?: 0) in 1..65535 && syncPin.length == 6,
                    onClick = { onSyncPeer(manualHost.trim(), manualPort.toInt(), syncPin) },
                    shape = RoundedCornerShape(14.dp)
                ) { Text(if (isSyncing) "Синхронизация…" else "Принять библиотеку") }
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Web Remote (браузер / iPhone)", style = MaterialTheme.typography.titleMedium)
                if (webRemoteStatus.running) {
                    Text(
                        "Открыт: ${webRemoteStatus.url} • PIN: ${webRemoteStatus.pin}",
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedButton(onClick = onStopWebRemote, shape = RoundedCornerShape(14.dp)) {
                        Text("Остановить Web Remote")
                    }
                } else {
                    Button(onClick = onStartWebRemote, shape = RoundedCornerShape(14.dp)) {
                        Text("Запустить Web Remote")
                    }
                }
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("DLNA / Google Cast (трансляция в Wi-Fi)", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDiscoverCast, shape = RoundedCornerShape(14.dp)) { Text("Найти ТВ / колонки") }
                    if (activeCastDevice != null) {
                        OutlinedButton(onClick = onStopCast, shape = RoundedCornerShape(14.dp)) {
                            Text("Стоп (${activeCastDevice.name})")
                        }
                    }
                }
                castDevices.forEach { dev ->
                    OutlinedButton(
                        onClick = { onPlayOnCast(dev) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Играть текущий трек на: ${dev.name} (${dev.protocol.label})") }
                }
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            var mode by remember(cloudAccount.transportMode) { mutableStateOf(cloudAccount.transportMode) }
            var cUrl by remember(cloudAccount.serverUrl) {
                mutableStateOf(cloudAccount.serverUrl.ifBlank { if (mode == CloudSyncTransportMode.WEBDAV_E2EE) "https://webdav.yandex.ru" else "" })
            }
            var cUser by remember(cloudAccount.username) { mutableStateOf(cloudAccount.username) }
            var cPass by remember { mutableStateOf("") }
            var davPass by remember { mutableStateOf("") }
            var cFolder by remember(cloudAccount.remoteFolder) { mutableStateOf(cloudAccount.remoteFolder) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Облачный аккаунт (E2EE синхронизация)", style = MaterialTheme.typography.titleMedium)
                if (cloudAccount.enabled && cloudAccount.vaultId.isNotBlank()) {
                    Text(
                        "Подключён: ${cloudAccount.username} • rev ${cloudAccount.highestAcceptedRevision}",
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !cloudBusy, onClick = onSyncCloudNow, shape = RoundedCornerShape(14.dp)) {
                            Text(if (cloudBusy) "Синк…" else "Синхронизировать")
                        }
                        OutlinedButton(onClick = onLogoutCloud, shape = RoundedCornerShape(14.dp)) { Text("Выйти") }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CloudSyncTransportMode.entries.forEach { m ->
                            FilterChip(
                                selected = mode == m,
                                onClick = {
                                    mode = m
                                    if (m == CloudSyncTransportMode.WEBDAV_E2EE && cUrl.isBlank()) cUrl = "https://webdav.yandex.ru"
                                },
                                label = { Text(m.label) }
                            )
                        }
                    }
                    OutlinedTextField(value = cUrl, onValueChange = { cUrl = it }, label = { Text("URL сервера / WebDAV") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(value = cUser, onValueChange = { cUser = it }, label = { Text("Логин") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = cPass, onValueChange = { cPass = it }, label = { Text("Пароль E2EE (≥8)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.weight(1f))
                    }
                    if (mode == CloudSyncTransportMode.WEBDAV_E2EE) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(value = davPass, onValueChange = { davPass = it }, label = { Text("Пароль приложения WebDAV") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(value = cFolder, onValueChange = { cFolder = it }, label = { Text("Папка") }, singleLine = true, modifier = Modifier.weight(0.7f))
                        }
                        Button(
                            enabled = !cloudBusy && cUrl.isNotBlank() && cUser.isNotBlank() && cPass.length >= 8,
                            onClick = { onSetupWebDavCloud(cUrl, cUser, davPass, cFolder, cPass) },
                            shape = RoundedCornerShape(14.dp)
                        ) { Text("Подключить WebDAV E2EE") }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !cloudBusy && cUrl.isNotBlank() && cUser.isNotBlank() && cPass.length >= 8,
                                onClick = { onRegisterCloud(cUrl, cUser, cPass) },
                                shape = RoundedCornerShape(14.dp)
                            ) { Text("Регистрация") }
                            OutlinedButton(
                                enabled = !cloudBusy && cUrl.isNotBlank() && cUser.isNotBlank() && cPass.isNotEmpty(),
                                onClick = { onLoginCloud(cUrl, cUser, cPass) },
                                shape = RoundedCornerShape(14.dp)
                            ) { Text("Войти") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopBackupAndSettingsTab(
    db: AppDatabaseState,
    mpvAvailable: Boolean,
    mpvStatus: String,
    dataDir: File,
    currentAppVersion: String,
    updateInfo: DesktopReleaseCheckResult?,
    updateDownloadState: DesktopUpdateDownloadState,
    isCheckingUpdate: Boolean,
    onCheckUpdates: () -> Unit,
    onInstallUpdateInApp: () -> Unit,
    onOpenUpdateUrl: (String) -> Unit,
    onToggleReplayGain: (Boolean) -> Unit,
    onChangeCrossfadeSec: (Int) -> Unit = {},
    onUpdateTheme: (AppThemeId?, Float?, Float?, Boolean?) -> Unit,
    onExportBackup: (File, String?) -> Unit,
    onImportBackup: (File, String?) -> Unit
) {
    var passphrase by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Аудиодвижок и система", style = MaterialTheme.typography.titleMedium)
                Text(
                    "libmpv: ${if (mpvAvailable) "активен" else "не найден"} — $mpvStatus",
                    color = if (mpvAvailable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    SystemMediaBridge.osIntegrationSummary(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Папка данных: ${dataDir.absolutePath}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ReplayGain (выравнивание громкости)")
                    Switch(checked = db.replayGainEnabled, onCheckedChange = onToggleReplayGain)
                }
                var cfSlider by remember(db.crossfadeSec) { mutableStateOf(db.crossfadeSec.toFloat()) }
                val cfSec = kotlin.math.round(cfSlider).toInt().coerceIn(0, 8)
                Text(
                    if (cfSec == 0) "Кроссфейд (плавные переходы): Выкл (Gapless)"
                    else "Кроссфейд (плавные переходы): $cfSec с",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = cfSlider,
                    onValueChange = { cfSlider = it },
                    onValueChangeFinished = { onChangeCrossfadeSec(kotlin.math.round(cfSlider).toInt().coerceIn(0, 8)) },
                    valueRange = 0f..8f,
                    steps = 7
                )
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            var sliderSpeed by remember(db.effectiveFogSpeed) { mutableStateOf(db.effectiveFogSpeed) }
            var sliderIntensity by remember(db.effectiveFogIntensity) { mutableStateOf(db.effectiveFogIntensity) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Внешний вид и туман (Liquid Glass)", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AppThemeId.entries.filter { it != AppThemeId.CUSTOM }.forEach { tid ->
                        FilterChip(
                            selected = db.effectiveTheme == tid,
                            onClick = { onUpdateTheme(tid, null, null, null) },
                            label = { Text(tid.label) }
                        )
                    }
                }
                Text("Скорость тумана (${(sliderSpeed * 100).toInt()}%)", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = sliderSpeed,
                    onValueChange = { sliderSpeed = it },
                    onValueChangeFinished = { onUpdateTheme(null, sliderSpeed, null, null) },
                    valueRange = 0f..1.5f
                )
                Text("Яркость свечения (${(sliderIntensity * 100).toInt()}%)", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = sliderIntensity,
                    onValueChange = { sliderIntensity = it },
                    onValueChangeFinished = { onUpdateTheme(null, null, sliderIntensity, null) },
                    valueRange = 0f..1.4f
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Подсветка тумана в тон обложки", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = db.dynamicCoverFog,
                        onCheckedChange = { onUpdateTheme(null, null, null, it) }
                    )
                }
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Обновления (GitHub Releases)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Текущая версия: v$currentAppVersion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (updateDownloadState.isDownloading) {
                    Text(
                        updateDownloadState.stage.ifBlank { "Загрузка обновления…" },
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    LinearProgressIndicator(
                        progress = { updateDownloadState.progress01.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (updateInfo != null && updateInfo.isNewer) {
                    Text(
                        "Доступна новая версия: v${updateInfo.latestVersion}" +
                            (updateInfo.matchingAsset?.let { " (${it.name})" } ?: ""),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onInstallUpdateInApp, shape = RoundedCornerShape(14.dp)) {
                            Text("Обновить сейчас")
                        }
                        OutlinedButton(onClick = { onOpenUpdateUrl(updateInfo.releasePageUrl) }, shape = RoundedCornerShape(14.dp)) {
                            Text("Страница релиза")
                        }
                    }
                } else {
                    OutlinedButton(
                        enabled = !isCheckingUpdate,
                        onClick = onCheckUpdates,
                        shape = RoundedCornerShape(14.dp)
                    ) { Text(if (isCheckingUpdate) "Проверяем…" else "Проверить обновления") }
                }
            }
        }

        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Резервные копии (JSON / AES-256-GCM)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Пароль (пусто = обычный JSON)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val chooser = JFileChooser().apply {
                                selectedFile = File("tuneark_backup.json")
                            }
                            if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                                chooser.selectedFile?.let { f -> onExportBackup(f, passphrase.takeIf { it.isNotEmpty() }) }
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("Экспорт бэкапа") }
                    OutlinedButton(
                        onClick = {
                            val chooser = JFileChooser()
                            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                chooser.selectedFile?.let { f -> onImportBackup(f, passphrase.takeIf { it.isNotEmpty() }) }
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("Импорт бэкапа") }
                }
            }
        }
    }
}
