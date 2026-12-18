package com.savewave.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.sync.LanPeerInfo
import com.savewave.app.sync.LanServerStatus
import com.savewave.desktop.media.SystemMediaBridge
import java.io.File
import javax.swing.JFileChooser

@Composable
fun DesktopLanSyncTab(
    serverStatus: LanServerStatus,
    localIp: String?,
    peers: List<LanPeerInfo>,
    isSyncing: Boolean,
    onStartHost: () -> Unit,
    onStopHost: () -> Unit,
    onRotatePin: () -> Unit,
    onSyncPeer: (String, Int, String) -> Unit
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
    }
}

@Composable
fun DesktopBackupAndSettingsTab(
    db: AppDatabaseState,
    mpvAvailable: Boolean,
    mpvStatus: String,
    dataDir: File,
    onToggleReplayGain: (Boolean) -> Unit,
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
