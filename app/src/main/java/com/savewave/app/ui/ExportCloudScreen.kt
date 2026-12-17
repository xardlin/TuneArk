package com.savewave.app.ui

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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.ExportFolderTemplate
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.WebDavConfig
import com.savewave.app.vpn.VpnStatus

@Composable
fun ExportCloudTab(viewModel: SaveWaveViewModel) {
    val db by viewModel.dbState.collectAsState()
    val vpn by viewModel.vpnState.collectAsState()
    val selectedId by viewModel.selectedPlaylistId.collectAsState()

    val (davUrl, setDavUrl) = rememberSaveable(db.webDav.baseUrl) { mutableStateOf(db.webDav.baseUrl) }
    val (davUser, setDavUser) = rememberSaveable(db.webDav.username) { mutableStateOf(db.webDav.username) }
    val (davPass, setDavPass) = rememberSaveable { mutableStateOf("") }
    val (davFolder, setDavFolder) = rememberSaveable(db.webDav.remoteFolder) { mutableStateOf(db.webDav.remoteFolder) }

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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("AMOLED-чёрный фон", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = db.amoledTheme, onCheckedChange = { viewModel.updateAmoledTheme(it) })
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
                Text("Экспорт на телефон", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Копирует треки в Music/TuneArk/ для внешних плееров (AIMP, Poweramp, Samsung Music) и автомагнитол.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ExportFolderTemplate.entries.forEach { tpl ->
                    FilterChip(
                        selected = db.exportTemplate == tpl,
                        onClick = { viewModel.updateExportTemplate(tpl) },
                        label = { Text(tpl.label) }
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.exportToPhone(selectedId) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Сохранить в Music/TuneArk") }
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
                    onValueChange = setDavPass,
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
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Загрузить выбранный плейлист в облако") }
            }
        }
    }
}
