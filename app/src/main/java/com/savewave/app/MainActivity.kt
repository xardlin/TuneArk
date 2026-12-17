package com.savewave.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.savewave.app.station.StationConnStatus
import com.savewave.app.ui.CarModeScreen
import com.savewave.app.ui.CrossSearchTab
import com.savewave.app.ui.ExportCloudTab
import com.savewave.app.ui.ImportTab
import com.savewave.app.ui.LiquidGlassBackdrop
import com.savewave.app.ui.PlayerTab
import com.savewave.app.ui.PlaylistsTab
import com.savewave.app.ui.SaveWaveViewModel
import com.savewave.app.ui.VkWebViewImportDialog
import com.savewave.app.ui.YmWebViewImportDialog
import com.savewave.app.ui.liquidGlassColorScheme
import com.savewave.app.widget.SaveWaveWidgetProvider

class MainActivity : ComponentActivity() {
    private var incomingShareUrl by androidx.compose.runtime.mutableStateOf<String?>(null)
    private var openPlayerSignal by androidx.compose.runtime.mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        incomingShareUrl = extractSharedUrl(intent)
        if (intent?.getBooleanExtra(SaveWaveWidgetProvider.EXTRA_OPEN_PLAYER, false) == true) {
            openPlayerSignal++
        }
        setContent {
            val vm: SaveWaveViewModel = viewModel()
            val db by vm.dbState.collectAsState()
            MaterialTheme(colorScheme = liquidGlassColorScheme(db.amoledTheme)) {
                val shareUrl = incomingShareUrl
                LaunchedEffect(shareUrl) {
                    if (!shareUrl.isNullOrBlank()) {
                        vm.setSharedUrl(shareUrl)
                        incomingShareUrl = null
                    }
                }
                LiquidGlassBackdrop(amoled = db.amoledTheme) {
                    SaveWaveRoot(vm, openPlayerSignal = openPlayerSignal)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedUrl(intent)?.let { incomingShareUrl = it }
        if (intent.getBooleanExtra(SaveWaveWidgetProvider.EXTRA_OPEN_PLAYER, false)) {
            openPlayerSignal++
        }
    }

    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            val host = uri.host?.lowercase().orEmpty()
            val allowed = setOf(
                "vk.com", "m.vk.com", "music.yandex.ru", "music.yandex.com",
                "open.spotify.com", "spotify.link", "soundcloud.com", "m.soundcloud.com",
                "deezer.com", "www.deezer.com", "music.apple.com",
                "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"
            )
            return if (host in allowed) uri.toString() else null
        }
        if (intent.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        return Regex("""https://\S+""").find(text)?.value?.trimEnd('.', ',', ';', ')', ']') ?: text.trim()
    }
}

@Composable
private fun SaveWaveRoot(vm: SaveWaveViewModel = viewModel(), openPlayerSignal: Int = 0) {
    val ctx = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showVkWebView by rememberSaveable { mutableStateOf(false) }
    var showYmWebView by rememberSaveable { mutableStateOf(false) }
    val banner by vm.bannerMessage.collectAsState()
    val busy by vm.busyMessage.collectAsState()
    val player by vm.playerState.collectAsState()
    val showCarMode by vm.showCarMode.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(openPlayerSignal) {
        if (openPlayerSignal > 0) tabIndex = 3
    }

    LaunchedEffect(banner) {
        val msg = banner
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    if (showVkWebView) {
        VkWebViewImportDialog(
            onDismiss = { showVkWebView = false },
            onExtractedJson = { json, cookie -> vm.importVkFromWebViewJson(json, cookie) }
        )
        return
    }

    if (showYmWebView) {
        YmWebViewImportDialog(
            onDismiss = { showYmWebView = false },
            onExtractedJson = { json, cookie -> vm.importYmFromWebViewJson(json, cookie) }
        )
        return
    }

    val scopeCarMode = showCarMode
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (player.currentTrackId != null && tabIndex != 3) {
                    val miniShape = RoundedCornerShape(20.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(miniShape)
                            .background(Brush.horizontalGradient(listOf(Color(0x8A1A264A), Color(0x7A102138))))
                            .border(
                                1.dp,
                                Brush.linearGradient(listOf(Color.White.copy(0.46f), Color(0xFF67E8F9).copy(0.30f))),
                                miniShape
                            )
                            .clickable { tabIndex = 3 }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(player.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(
                            onClick = { vm.togglePlayPause() },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                        ) {
                            Icon(
                                if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Пауза/Играть"
                            )
                        }
                    }
                }
                val navShape = RoundedCornerShape(26.dp)
                val navItems = listOf(
                    Triple(0, "Поиск", Icons.Default.Search),
                    Triple(1, "Импорт", Icons.Default.CloudDownload),
                    Triple(2, "Треки", Icons.Default.LibraryMusic),
                    Triple(3, "Плеер", Icons.Default.PlayArrow),
                    Triple(4, "Экспорт", Icons.Default.CloudUpload)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(navShape)
                        .background(Brush.verticalGradient(listOf(Color(0x8F1D2748), Color(0x8A0D1326))))
                        .border(
                            1.dp,
                            Brush.linearGradient(listOf(Color.White.copy(0.44f), Color(0xFF67E8F9).copy(0.28f), Color.White.copy(0.14f))),
                            navShape
                        )
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    navItems.forEach { (idx, label, icon) ->
                        val selected = tabIndex == idx
                        val pillMod = if (selected) {
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Brush.horizontalGradient(listOf(Color(0x4067E8F9), Color(0x3D7C3AED))))
                                .border(1.dp, Color(0x6667E8F9), RoundedCornerShape(20.dp))
                        } else {
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                        }
                        Column(
                            modifier = pillMod
                                .clickable { tabIndex = idx }
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                icon,
                                contentDescription = label,
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.size(2.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (busy != null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = busy!!,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    when (tabIndex.coerceIn(0, 4)) {
                        0 -> CrossSearchTab(vm)
                        1 -> ImportTab(
                            vm,
                            onOpenVkWebView = { showVkWebView = true },
                            onOpenYmWebView = { showYmWebView = true }
                        )
                        2 -> PlaylistsTab(vm)
                        3 -> PlayerTab(vm)
                        else -> ExportCloudTab(vm)
                    }
                }
            }
        }
    }
    if (scopeCarMode) {
        val stopAfterCurrent by vm.stopAfterCurrent.collectAsState()
        val stationCast by vm.stationCastState.collectAsState()
        val isStationConnected = stationCast.status == StationConnStatus.CONNECTED
        val castActiveTrack = stationCast.activeQueue.getOrNull(stationCast.activeIndex)
        val effectivePlayer = if (isStationConnected) {
            player.copy(
                isPlaying = stationCast.playerState.status == "playing",
                title = castActiveTrack?.title ?: stationCast.playerState.title.ifBlank { player.title },
                artist = castActiveTrack?.artist ?: stationCast.playerState.artist.ifBlank { player.artist },
                positionMs = (stationCast.playerState.progressSec * 1000.0).toLong().coerceAtLeast(0L),
                durationMs = (stationCast.playerState.durationSec * 1000.0).toLong().coerceAtLeast((castActiveTrack?.durationSec ?: 0L) * 1000L)
            )
        } else player
        BackHandler { vm.setCarModeVisible(false) }
        CarModeScreen(
            player = effectivePlayer,
            stopAfterCurrent = stopAfterCurrent,
            onTogglePlayPause = { vm.togglePlayPause() },
            onPrev = { vm.skipPrev() },
            onNext = { vm.skipNext() },
            onSeekRelative = { vm.seekRelative(it) },
            onToggleStopAfterCurrent = { vm.toggleStopAfterCurrent() },
            onDismiss = { vm.setCarModeVisible(false) }
        )
    }
    }
}
