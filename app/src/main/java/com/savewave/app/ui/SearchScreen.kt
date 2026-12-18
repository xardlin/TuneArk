package com.savewave.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.savewave.app.healer.YoutubeMediaDownloader
import com.savewave.app.healer.YoutubeMediaOptions
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.model.TrackStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CrossSearchTab(
    viewModel: SaveWaveViewModel,
    pendingShazamTrigger: Boolean = false,
    onConsumeShazamTrigger: () -> Unit = {},
    onOpenVkWebView: () -> Unit = {},
    onOpenYmWebView: () -> Unit = {},
    onOpenImportTab: () -> Unit = {}
) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    val results by viewModel.crossSearchResults.collectAsState()
    val isSearching by viewModel.isSearchingCross.collectAsState()
    val db by viewModel.dbState.collectAsState()
    val activeTransfer by viewModel.activeTransfer.collectAsState()
    val shazam by viewModel.shazamState.collectAsState()
    val ytOptions by viewModel.youtubeOptions.collectAsState()
    val savedVideo by viewModel.lastSavedVideo.collectAsState()

    val trackById = remember(db.tracks) { db.tracks.associateBy { it.id } }

    DisposableEffect(Unit) {
        onDispose {
            if (shazam.stage == ShazamUiStage.LISTENING) {
                viewModel.cancelShazamRecognition()
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startShazamRecognition { recognized -> query = recognized }
        }
    }

    LaunchedEffect(pendingShazamTrigger) {
        if (pendingShazamTrigger) {
            onConsumeShazamTrigger()
            if (shazam.stage == ShazamUiStage.IDLE) {
                val ok = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (ok) viewModel.startShazamRecognition { recognized -> query = recognized }
                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    ytOptions?.let { opts ->
        YoutubeFormatDialog(
            options = opts,
            onDismiss = { viewModel.dismissYoutubeOptions() },
            onSelect = { opt -> viewModel.downloadYoutubeOption(opts, opt) }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Поиск, Shazam и YouTube", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        GlassCard(cornerRadius = 22.dp, contentPadding = 12.dp) {
            Text(
                "Введите трек, нажмите микрофон для распознавания музыки (Shazam) или вставьте ссылку YouTube для выбора аудио/видео.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Трек или ссылка YouTube") },
                    placeholder = { Text("Артист - трек или https://youtu.be/...") },
                    singleLine = true,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Очистить")
                            }
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.searchAcrossPlatforms(query) }),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        if (shazam.stage == ShazamUiStage.LISTENING) {
                            viewModel.cancelShazamRecognition()
                        } else {
                            val ok = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            if (ok) viewModel.startShazamRecognition { recognized -> query = recognized }
                            else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (shazam.stage == ShazamUiStage.LISTENING) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                            else Color.White.copy(alpha = 0.10f)
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                ) {
                    Icon(
                        if (shazam.stage == ShazamUiStage.LISTENING) Icons.Default.GraphicEq else Icons.Default.Mic,
                        contentDescription = "Зашазамить",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Button(
                    enabled = query.isNotBlank() && !isSearching,
                    shape = RoundedCornerShape(14.dp),
                    onClick = { viewModel.searchAcrossPlatforms(query) }
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Искать")
                }
            }
            if (YoutubeMediaDownloader.isYoutubeVideoUrl(query)) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.inspectYoutubeLink(query) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.VideoFile, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Выбрать качество видео / аудио YouTube")
                }
            }
        }

        if (shazam.stage != ShazamUiStage.IDLE) {
            GlassCard(cornerRadius = 18.dp, highlight = true, contentPadding = 12.dp) {
                when (shazam.stage) {
                    ShazamUiStage.LISTENING -> {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Слушаю музыку вокруг…", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            TextButton(onClick = { viewModel.cancelShazamRecognition() }) { Text("Стоп") }
                        }
                        LinearProgressIndicator(progress = { shazam.micProgress }, modifier = Modifier.fillMaxWidth())
                    }
                    ShazamUiStage.RECOGNIZING -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Распознаём отпечаток…", fontWeight = FontWeight.Medium)
                        }
                    }
                    ShazamUiStage.MATCHED -> {
                        val m = shazam.match
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Распознано (Shazam)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text("${m?.artist.orEmpty()} — ${m?.title.orEmpty()}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { viewModel.clearShazamMatch() }) {
                                Icon(Icons.Default.Close, contentDescription = "Закрыть")
                            }
                        }
                    }
                    ShazamUiStage.IDLE -> Unit
                }
            }
        }

        activeTransfer?.let { tr ->
            GlassCard(cornerRadius = 18.dp, highlight = true, contentPadding = 12.dp) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr.label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val bytesNote = if (tr.totalBytes > 0L) {
                            val pct = ((tr.bytesRead * 100L) / tr.totalBytes).coerceIn(0L, 100L)
                            " • $pct% (${"%.1f".format(tr.bytesRead / 1048576.0)}/${"%.1f".format(tr.totalBytes / 1048576.0)} МБ)"
                        } else if (tr.bytesRead > 0L) {
                            " • ${"%.1f".format(tr.bytesRead / 1048576.0)} МБ"
                        } else ""
                        Text("${tr.stage}$bytesNote", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    TextButton(onClick = { viewModel.cancelActiveTransfer() }) {
                        Text("Отмена", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (tr.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { (tr.bytesRead.toFloat() / tr.totalBytes.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
        }

        savedVideo?.let { (uri, name) ->
            GlassCard(cornerRadius = 18.dp, highlight = true, contentPadding = 12.dp) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Видео сохранено (Фильмы/TuneArk)", style = MaterialTheme.typography.labelSmall, color = Color(0xFF34D399))
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    }
                    OutlinedButton(onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(intent)
                        }
                    }) { Text("Открыть") }
                    IconButton(onClick = { viewModel.clearLastSavedVideo() }) {
                        Icon(Icons.Default.Close, contentDescription = "Скрыть")
                    }
                }
            }
        }

        if (isSearching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (results.isEmpty() && !isSearching) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassCard(cornerRadius = 20.dp, highlight = true, contentPadding = 16.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Перенести медиатеку из ЯМ и ВК",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Войдите в свой аккаунт прямо в TuneArk — приложение само перенесёт ваши плейлисты, «Мне нравится» и аудиозаписи, а заблокированные треки восстановит офлайн.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = onOpenYmWebView,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Войти в ЯМ", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            Button(
                                onClick = onOpenVkWebView,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Войти в ВК", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        OutlinedButton(
                            onClick = onOpenImportTab,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Импорт по ссылке (Spotify, YouTube, SoundCloud, M3U)") }
                    }
                }
                GlassCard(cornerRadius = 20.dp, contentPadding = 16.dp) {
                    Text(
                        "Подсказка: поиск сразу ищет в ВК Музыке, ЯМ, SoundCloud, Deezer и YouTube с показом качества. " +
                            "Кнопка микрофона распознает играющую вокруг музыку (Shazam), а ссылка на YouTube откроет выбор качества видео/аудио.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    results,
                    key = { "${it.source}_${it.url}_${it.directStreamUrl.orEmpty()}_${it.title}_${it.artist}" }
                ) { item ->
                    val badgeColor = when (item.source) {
                        "ВК" -> Color(0xFF3B82F6)
                        "Яндекс" -> Color(0xFFF59E0B)
                        "SoundCloud" -> Color(0xFFFF6B35)
                        "Deezer" -> Color(0xFFA855F7)
                        else -> Color(0xFFEF4444)
                    }
                    val trackId = remember(item) {
                        PlaylistParsers.stableTrackId("search_tuneark", item.artist, item.title, item.url.hashCode())
                    }
                    val existing = trackById[trackId]
                    val isTransferring = activeTransfer?.key == trackId || existing?.status == TrackStatus.HEALING
                    val isOffline = existing?.isPlayableOffline == true

                    GlassCard(
                        cornerRadius = 18.dp,
                        contentPadding = 12.dp,
                        onClick = { viewModel.downloadOrPlayCrossResult(item, playImmediately = true) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(top = 6.dp)
                                ) {
                                    GlassChipBadge(item.source, badgeColor)
                                    item.qualityBadge?.let { q -> GlassChipBadge(q, Color(0xFF38BDF8)) }
                                    if (item.durationSec > 0L) {
                                        Text(
                                            "%d:%02d".format(item.durationSec / 60L, item.durationSec % 60L),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    when {
                                        isTransferring -> GlassChipBadge("Качается…", MaterialTheme.colorScheme.primary)
                                        isOffline -> GlassChipBadge("✓ Оффлайн (${existing?.healedSource ?: "готов"})", Color(0xFF34D399))
                                        existing?.status == TrackStatus.UNRESOLVED -> GlassChipBadge("Ошибка", MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                            if (isTransferring) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            } else {
                                if (isOffline) {
                                    existing?.let { readyTrack ->
                                        IconButton(onClick = { viewModel.playNextTrack(readyTrack) }) {
                                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Играть следующим", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                IconButton(onClick = { viewModel.downloadOrPlayCrossResult(item, playImmediately = true) }) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Слушать", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            OutlinedButton(
                                shape = RoundedCornerShape(14.dp),
                                enabled = !isTransferring,
                                onClick = {
                                    if (isOffline) viewModel.downloadOrPlayCrossResult(item, playImmediately = true)
                                    else viewModel.downloadOrPlayCrossResult(item, playImmediately = false)
                                }
                            ) {
                                if (!isOffline) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(if (isOffline) "Играть" else "Скачать")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassChipBadge(text: String, tint: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tint,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.16f))
            .border(1.dp, tint.copy(alpha = 0.34f), RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

@Composable
private fun YoutubeFormatDialog(
    options: YoutubeMediaOptions,
    onDismiss: () -> Unit,
    onSelect: (com.savewave.app.healer.YoutubeFormatOption) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Скачать с YouTube", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(options.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${options.author} • %d:%02d".format(options.durationSec / 60L, options.durationSec % 60L),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (options.audioOptions.isNotEmpty()) {
                    Text("Аудио (в плеер и Music)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    options.audioOptions.forEach { opt ->
                        OutlinedButton(
                            onClick = { onSelect(opt) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(opt.title, fontWeight = FontWeight.Medium)
                                Text(opt.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (options.videoOptions.isNotEmpty()) {
                    Text("Видео (в Фильмы / TuneArk)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                    options.videoOptions.forEach { opt ->
                        OutlinedButton(
                            onClick = { onSelect(opt) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(opt.title, fontWeight = FontWeight.Medium)
                                Text(opt.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}
