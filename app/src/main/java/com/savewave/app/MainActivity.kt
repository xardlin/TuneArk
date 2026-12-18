package com.savewave.app

import android.Manifest
import android.app.SearchManager
import android.app.UiModeManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.savewave.app.importer.LinkResolver
import com.savewave.app.network.AppUpdater
import com.savewave.app.network.ReleaseUpdateInfo
import com.savewave.app.station.StationConnStatus
import com.savewave.app.ui.CarModeScreen
import com.savewave.app.ui.CrossSearchTab
import com.savewave.app.ui.ExportCloudTab
import com.savewave.app.ui.ImportTab
import com.savewave.app.ui.LiquidGlassBackdrop
import com.savewave.app.ui.LiquidGlassTheme
import com.savewave.app.ui.LocalLiquidPalette
import com.savewave.app.ui.livingIridescentSheen
import com.savewave.app.ui.PlayerTab
import com.savewave.app.ui.PlaylistsTab
import com.savewave.app.ui.installOrRequestAppUpdate
import com.savewave.app.ui.SaveWaveViewModel
import com.savewave.app.ui.TuneArkNavigationRail
import com.savewave.app.ui.VkWebViewImportDialog
import com.savewave.app.ui.YmWebViewImportDialog
import com.savewave.app.widget.SaveWaveWidgetProvider
import com.savewave.app.widget.TuneArkQuickWidgetProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

private data class IncomingShareAction(
    val url: String? = null,
    val uris: List<Uri> = emptyList(),
    val autoPlay: Boolean = false,
    val voiceQuery: String? = null
)

class MainActivity : ComponentActivity() {
    private var incomingShareAction by androidx.compose.runtime.mutableStateOf<IncomingShareAction?>(null)
    private var incomingShareSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var openPlayerSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var openImportSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var openUpdateSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var widgetQuickActionSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var widgetQuickAction by androidx.compose.runtime.mutableStateOf<String?>(null)
    private var isTvDevice: Boolean = false

    private fun applyIncomingIntent(intent: Intent?) {
        if (intent == null) return
        extractIncomingShare(intent)?.let {
            incomingShareAction = it
            incomingShareSignal++
        }
        intent.getStringExtra(SaveWaveWidgetProvider.EXTRA_WIDGET_ACTION)?.let {
            widgetQuickAction = it
            widgetQuickActionSignal++
            intent.removeExtra(SaveWaveWidgetProvider.EXTRA_WIDGET_ACTION)
        }
        if (intent.getBooleanExtra(SaveWaveWidgetProvider.EXTRA_OPEN_PLAYER, false)) {
            openPlayerSignal++
            intent.removeExtra(SaveWaveWidgetProvider.EXTRA_OPEN_PLAYER)
        }
        if (intent.getBooleanExtra(AppUpdater.EXTRA_OPEN_UPDATES, false)) {
            openUpdateSignal++
            intent.removeExtra(AppUpdater.EXTRA_OPEN_UPDATES)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uiMode = (getSystemService(UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
        isTvDevice = uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            applyIncomingIntent(intent)
        }
        setContent {
            val vm: SaveWaveViewModel = viewModel()
            val db by vm.dbState.collectAsState()
            val themeId = db.effectiveTheme
            LiquidGlassTheme(
                themeId = themeId,
                customTheme = db.customTheme,
                fogSpeed = db.effectiveFogSpeed,
                fogIntensity = db.effectiveFogIntensity,
                subtleAnimations = db.subtleAnimations
            ) {
                val isLight = LocalLiquidPalette.current.isLight
                LaunchedEffect(isLight) {
                    val style = if (isLight) {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
                val pendingShare = incomingShareAction
                LaunchedEffect(incomingShareSignal) {
                    if (pendingShare != null) {
                        when {
                            pendingShare.voiceQuery != null -> {
                                vm.playFromVoiceSearch(pendingShare.voiceQuery)
                                openPlayerSignal++
                            }
                            !pendingShare.url.isNullOrBlank() -> {
                                vm.setSharedUrl(pendingShare.url)
                                openImportSignal++
                            }
                            pendingShare.uris.isNotEmpty() -> {
                                vm.importSharedUris(pendingShare.uris, autoPlayFirst = pendingShare.autoPlay)
                            }
                        }
                        incomingShareAction = null
                    }
                }
                val dynamicGlow by vm.coverGlowTint.collectAsState()
                LiquidGlassBackdrop(
                    customBgPath = db.customBgPath,
                    customBgDim = db.effectiveCustomBgDim,
                    customBgBlurDp = db.effectiveCustomBgBlurDp,
                    customBgFogOverlay = db.customBgFogOverlay,
                    dynamicGlowTint = if (db.dynamicCoverFog) dynamicGlow else null
                ) {
                    SaveWaveRoot(
                        vm = vm,
                        isTvDevice = isTvDevice,
                        openPlayerSignal = openPlayerSignal,
                        openImportSignal = openImportSignal,
                        openUpdateSignal = openUpdateSignal,
                        widgetQuickActionSignal = widgetQuickActionSignal,
                        widgetQuickAction = widgetQuickAction,
                        onConsumeWidgetQuickAction = { widgetQuickAction = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingIntent(intent)
    }

    private fun isSafeExternalFileUri(uri: Uri): Boolean {
        val rawPath = uri.path ?: return false
        val canonical = runCatching { File(rawPath).canonicalPath }.getOrNull() ?: return false
        val appDataCanonical = runCatching { filesDir.parentFile?.canonicalPath }.getOrNull()
        val blocked = canonical.startsWith("/data/data/") ||
            canonical.startsWith("/data/user/") ||
            (appDataCanonical != null && canonical.startsWith(appDataCanonical))
        return !blocked
    }

    private fun extractIncomingShare(intent: Intent?): IncomingShareAction? {
        if (intent == null) return null
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return null
                return when {
                    uri.scheme.equals("https", ignoreCase = true) -> {
                        if (LinkResolver.isSupportedWebHost(uri.host)) IncomingShareAction(url = uri.toString()) else null
                    }
                    uri.scheme.equals("content", ignoreCase = true) -> {
                        IncomingShareAction(uris = listOf(uri), autoPlay = true)
                    }
                    uri.scheme.equals("file", ignoreCase = true) -> {
                        if (isSafeExternalFileUri(uri)) IncomingShareAction(uris = listOf(uri), autoPlay = true) else null
                    }
                    else -> null
                }
            }
            Intent.ACTION_SEND -> {
                if (intent.type == "text/plain") {
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    if (!text.isNullOrBlank()) {
                        val extracted = Regex("""https://\S+""").find(text)?.value?.trimEnd('.', ',', ';', ')', ']') ?: text.trim()
                        return IncomingShareAction(url = extracted)
                    }
                }
                val uris = collectStreamUris(intent)
                return if (uris.isNotEmpty()) IncomingShareAction(uris = uris, autoPlay = false) else null
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = collectStreamUris(intent)
                return if (uris.isNotEmpty()) IncomingShareAction(uris = uris, autoPlay = false) else null
            }
            MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> {
                val q = intent.getStringExtra(SearchManager.QUERY).orEmpty()
                return IncomingShareAction(voiceQuery = q)
            }
            else -> return null
        }
    }

    private fun collectStreamUris(intent: Intent): List<Uri> {
        val out = linkedSetOf<Uri>()
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { out += it }
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { out += it }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { out += it }
            }
        }
        return out.toList()
    }
}

@Composable
private fun SaveWaveRoot(
    vm: SaveWaveViewModel = viewModel(),
    isTvDevice: Boolean = false,
    openPlayerSignal: Int = 0,
    openImportSignal: Int = 0,
    openUpdateSignal: Int = 0,
    widgetQuickActionSignal: Int = 0,
    widgetQuickAction: String? = null,
    onConsumeWidgetQuickAction: () -> Unit = {}
) {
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
    var pendingShazamTrigger by rememberSaveable { mutableStateOf(false) }
    var showVkWebView by rememberSaveable { mutableStateOf(false) }
    var showYmWebView by rememberSaveable { mutableStateOf(false) }
    val banner by vm.bannerMessage.collectAsState()
    val busy by vm.busyMessage.collectAsState()
    val player by vm.playerState.collectAsState()
    val showCarMode by vm.showCarMode.collectAsState()
    val updateInfo by vm.updateInfo.collectAsState()
    val updateProgress by vm.updateProgress.collectAsState()
    val dismissedUpdate by vm.dismissedUpdateVersion.collectAsState()
    val pendingUndoTracks by vm.pendingUndoTracks.collectAsState()
    var showUpdateDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(openUpdateSignal) {
        if (openUpdateSignal > 0) showUpdateDialog = true
    }

    LaunchedEffect(openPlayerSignal) {
        if (openPlayerSignal > 0) tabIndex = 3
    }

    LaunchedEffect(openImportSignal) {
        if (openImportSignal > 0) tabIndex = 1
    }

    LaunchedEffect(widgetQuickActionSignal) {
        val act = widgetQuickAction ?: return@LaunchedEffect
        when (act) {
            TuneArkQuickWidgetProvider.ACTION_RESUME -> {
                tabIndex = 3
                if (!vm.playerState.value.isPlaying) vm.togglePlayPause()
            }
            TuneArkQuickWidgetProvider.ACTION_DAILY_MIX -> {
                tabIndex = 2
                vm.setLibraryGrouping(com.savewave.app.model.LibraryGrouping.PLAYLISTS)
                vm.ensureDailyMix(force = false)
                withTimeoutOrNull(15_000L) {
                    vm.isGeneratingMix.first { !it }
                }
                if (vm.dbState.value.dailyMix.items.isNotEmpty()) {
                    vm.playAllDailyMix()
                }
            }
            TuneArkQuickWidgetProvider.ACTION_SHAZAM -> {
                tabIndex = 0
                pendingShazamTrigger = true
            }
            TuneArkQuickWidgetProvider.ACTION_LIKED -> {
                tabIndex = 2
                val st = vm.dbState.value
                val likedId = st.likedPlaylistId ?: com.savewave.app.mix.DailyMixEngine.LIKED_PLAYLIST_ID
                vm.selectPlaylist(likedId)
                val likedTracks = st.tracks.filter { t ->
                    t.isPlayableOffline && (
                        t.playlistId == likedId ||
                            com.savewave.app.mix.DailyMixEngine.trackKey(t.artist, t.title) in st.likedTrackKeys
                        )
                }
                if (likedTracks.isNotEmpty()) vm.playTracks(likedTracks)
            }
        }
        onConsumeWidgetQuickAction()
    }

    LaunchedEffect(banner) {
        val msg = banner
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    LaunchedEffect(pendingUndoTracks) {
        if (pendingUndoTracks.isNotEmpty()) {
            val res = snackbarHostState.showSnackbar(
                message = "Удалено треков: ${pendingUndoTracks.size}",
                actionLabel = "Отменить",
                duration = androidx.compose.material3.SnackbarDuration.Short
            )
            if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                vm.undoLastDelete()
            } else {
                vm.dismissUndoDelete()
            }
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

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val useRail = isTvDevice || screenWidthDp >= 600
    val useTwoPane = isTvDevice || screenWidthDp >= 840
    val navItems = remember {
        listOf(
            Triple(0, "Поиск", Icons.Default.Search),
            Triple(1, "Импорт", Icons.Default.CloudDownload),
            Triple(2, "Треки", Icons.Default.LibraryMusic),
            Triple(3, "Плеер", Icons.Default.PlayArrow),
            Triple(4, "Экспорт", Icons.Default.CloudUpload)
        )
    }

    val scopeCarMode = showCarMode
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!useRail) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (player.currentTrackId != null && tabIndex != 3) {
                    val pal = LocalLiquidPalette.current
                    val miniShape = RoundedCornerShape(20.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(miniShape)
                            .background(Brush.horizontalGradient(pal.navFill))
                            .livingIridescentSheen(strength = 0.85f)
                            .border(0.7.dp, Brush.linearGradient(pal.navBorder), miniShape)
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
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                        ) {
                            Icon(
                                if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Пауза/Играть"
                            )
                        }
                    }
                }
                val pal = LocalLiquidPalette.current
                val navShape = RoundedCornerShape(26.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(navShape)
                        .background(Brush.verticalGradient(pal.navFill))
                        .livingIridescentSheen(strength = 0.55f)
                        .border(0.7.dp, Brush.linearGradient(pal.navBorder), navShape)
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
                                .background(Brush.horizontalGradient(pal.pillSelectedFill))
                                .livingIridescentSheen(strength = 1.0f)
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
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            }
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (useRail) {
                TuneArkNavigationRail(
                    navItems = navItems,
                    selectedIndex = tabIndex,
                    onSelect = { tabIndex = it },
                    isTvDevice = isTvDevice,
                    pal = LocalLiquidPalette.current
                )
            }
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val availUpdate = updateInfo?.takeIf {
                    it.isNewer && !it.apkUrl.isNullOrBlank() && dismissedUpdate != it.version
                }
                val activeUpdProg = updateProgress
                if (activeUpdProg != null) {
                    val p = LocalLiquidPalette.current
                    val shape = RoundedCornerShape(14.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .clip(shape)
                            .background(Brush.horizontalGradient(p.navFill))
                            .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), shape)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val mbDone = "%.1f".format(activeUpdProg.downloadedBytes / 1_048_576.0)
                        val progLabel = if (activeUpdProg.totalBytes > 0L) {
                            val pct = ((activeUpdProg.downloadedBytes * 100L) / activeUpdProg.totalBytes).coerceIn(0L, 100L)
                            val mbTot = "%.1f".format(activeUpdProg.totalBytes / 1_048_576.0)
                            "${activeUpdProg.stage} $mbDone / $mbTot МБ ($pct%)"
                        } else if (activeUpdProg.downloadedBytes > 0L) {
                            "${activeUpdProg.stage} $mbDone МБ"
                        } else {
                            activeUpdProg.stage
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                progLabel,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                val fallbackUrl = "https://github.com/xardlin/TuneArk/releases/latest"
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl))) }
                            }) { Text("Браузер", style = MaterialTheme.typography.labelSmall) }
                            TextButton(onClick = { vm.cancelUpdateDownload() }) {
                                Text("Отмена", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (activeUpdProg.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { (activeUpdProg.downloadedBytes.toFloat() / activeUpdProg.totalBytes.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                } else if (availUpdate != null) {
                    UpdateAvailableStrip(
                        info = availUpdate,
                        onDetails = { showUpdateDialog = true },
                        onInstall = { installOrRequestAppUpdate(ctx, vm) },
                        onDismiss = { vm.dismissUpdateBanner(availUpdate.version) }
                    )
                }
                if (busy != null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = busy!!,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
                if (useTwoPane && tabIndex != 3) {
                    val pal = LocalLiquidPalette.current
                    val paneShape = RoundedCornerShape(22.dp)
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1.15f)
                                .fillMaxHeight()
                                .focusGroup()
                        ) {
                            when (tabIndex.coerceIn(0, 4)) {
                                0 -> CrossSearchTab(
                                    vm,
                                    pendingShazamTrigger = pendingShazamTrigger,
                                    onConsumeShazamTrigger = { pendingShazamTrigger = false },
                                    onOpenVkWebView = { showVkWebView = true },
                                    onOpenYmWebView = { showYmWebView = true },
                                    onOpenImportTab = { tabIndex = 1 }
                                )
                                1 -> ImportTab(
                                    vm,
                                    onOpenVkWebView = { showVkWebView = true },
                                    onOpenYmWebView = { showYmWebView = true }
                                )
                                2 -> PlaylistsTab(vm)
                                else -> ExportCloudTab(vm)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(0.85f)
                                .fillMaxHeight()
                                .padding(end = 10.dp, top = 6.dp, bottom = 10.dp)
                                .clip(paneShape)
                                .background(Brush.verticalGradient(pal.navFill))
                                .border(0.7.dp, Brush.linearGradient(pal.navBorder), paneShape)
                                .focusGroup()
                        ) {
                            PlayerTab(vm)
                        }
                    }
                } else {
                    Box(modifier = Modifier.weight(1f).focusGroup()) {
                        when (tabIndex.coerceIn(0, 4)) {
                            0 -> CrossSearchTab(
                                vm,
                                pendingShazamTrigger = pendingShazamTrigger,
                                onConsumeShazamTrigger = { pendingShazamTrigger = false },
                                onOpenVkWebView = { showVkWebView = true },
                                onOpenYmWebView = { showYmWebView = true },
                                onOpenImportTab = { tabIndex = 1 }
                            )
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
                    if (useRail && player.currentTrackId != null && tabIndex != 3) {
                        val pal = LocalLiquidPalette.current
                        val miniShape = RoundedCornerShape(18.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .clip(miniShape)
                                .background(Brush.horizontalGradient(pal.navFill))
                                .border(0.7.dp, Brush.linearGradient(pal.navBorder), miniShape)
                                .clickable { tabIndex = 3 }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(player.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { vm.togglePlayPause() }) {
                                Icon(
                                    if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Пауза/Играть"
                                )
                            }
                        }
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
    if (showUpdateDialog) {
        AppUpdateDialog(
            info = updateInfo,
            onDismiss = { showUpdateDialog = false },
            onInstall = {
                showUpdateDialog = false
                installOrRequestAppUpdate(ctx, vm)
            },
            onRecheck = { vm.checkAppUpdate() }
        )
    }
    }
}

@Composable
private fun UpdateAvailableStrip(
    info: ReleaseUpdateInfo,
    onDetails: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalLiquidPalette.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(shape)
            .background(Brush.horizontalGradient(p.cardHighlightFill))
            .border(1.dp, p.accent.copy(alpha = 0.55f), shape)
            .clickable(onClick = onDetails)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            Icons.Default.SystemUpdate,
            contentDescription = null,
            tint = p.accent,
            modifier = Modifier.size(18.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Доступен TuneArk v${info.version}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = p.scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Нажмите для списка изменений",
                style = MaterialTheme.typography.labelSmall,
                color = p.scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Button(
            onClick = onInstall,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.scheme.onPrimary)
        ) {
            Text("Обновить", maxLines = 1)
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
            Icon(
                Icons.Default.Close,
                contentDescription = "Скрыть",
                tint = p.scheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun AppUpdateDialog(
    info: ReleaseUpdateInfo?,
    onDismiss: () -> Unit,
    onInstall: () -> Unit,
    onRecheck: () -> Unit
) {
    val p = LocalLiquidPalette.current
    val hasUpdate = info != null && info.isNewer && !info.apkUrl.isNullOrBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.scheme.surface,
        titleContentColor = p.scheme.onSurface,
        textContentColor = p.scheme.onSurfaceVariant,
        title = {
            Text(
                if (hasUpdate) "Вышел TuneArk v${info!!.version}" else "Обновление TuneArk",
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            if (hasUpdate) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Текущая версия: v${com.savewave.app.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.scheme.onSurfaceVariant
                    )
                    Text(
                        text = info!!.releaseNotes.ifBlank { "Исправления ошибок и новые улучшения." }.take(1200),
                        style = MaterialTheme.typography.bodySmall,
                        color = p.scheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    "Установлена версия v${com.savewave.app.BuildConfig.VERSION_NAME}. Вы можете проверить наличие нового релиза на GitHub.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            if (hasUpdate) {
                Button(
                    onClick = onInstall,
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.scheme.onPrimary)
                ) {
                    Text("Скачать и установить")
                }
            } else {
                Button(
                    onClick = onRecheck,
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.scheme.onPrimary)
                ) {
                    Text("Проверить снова")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (hasUpdate) "Позже" else "Закрыть", color = p.scheme.onSurfaceVariant)
            }
        }
    )
}
