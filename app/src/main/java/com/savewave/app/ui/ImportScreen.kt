package com.savewave.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ImportTab(
    viewModel: SaveWaveViewModel,
    onOpenVkWebView: () -> Unit,
    onOpenYmWebView: () -> Unit
) {
    var linkUrl by remember { mutableStateOf("") }
    var ymToken by remember { mutableStateOf(viewModel.getYmToken()) }
    var manualName by remember { mutableStateOf("Мои треки") }
    var manualText by remember { mutableStateOf("") }
    val sharedUrl by viewModel.sharedUrl.collectAsState()

    LaunchedEffect(sharedUrl) {
        val incoming = sharedUrl
        if (!incoming.isNullOrBlank()) {
            linkUrl = incoming
            viewModel.consumeSharedUrl()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth(), highlight = true) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Перенос из Яндекс Музыки и ВКонтакте", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Войдите в свой аккаунт внутри TuneArk — все ваши «Мне нравится», приватные плейлисты и аудиозаписи перенесутся в один клик, без ручного копирования ссылок и токенов.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onOpenYmWebView,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Войти в ЯМ") }
                    Button(
                        onClick = onOpenVkWebView,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Войти в ВК") }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Импорт по ссылке из любой площадки", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Вставьте ссылку на плейлист, альбом или трек (или «Поделиться» -> TuneArk):\n" +
                        "ВК • ЯМ • Spotify • YouTube • SoundCloud • Deezer • Apple Music • Bandcamp • Звук • PromoDJ • t.me • TikTok • .m3u/.cue/audio",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = linkUrl,
                    onValueChange = { linkUrl = it },
                    label = { Text("Ссылка на плейлист / альбом или likes") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = ymToken,
                    onValueChange = { ymToken = it },
                    label = { Text("OAuth-токен ЯМ (для FLAC/320k и likes)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { viewModel.importAnyLink(linkUrl, ymToken) },
                    enabled = linkUrl.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Импортировать по ссылке") }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Список текстом или M3U", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = manualName,
                    onValueChange = { manualName = it },
                    label = { Text("Название плейлиста") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = manualText,
                    onValueChange = { manualText = it },
                    label = { Text("Исполнитель - Название (по строке на трек)") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { viewModel.importM3uOrText(manualName, manualText) },
                    enabled = manualText.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Импортировать список") }
            }
        }
    }
}
