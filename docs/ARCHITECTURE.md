# Архитектура TuneArk

## Структура модулей

### `:core` (`core/src/main/kotlin/com/savewave/app`) — чистый Kotlin/JVM модуль
Платформонезависимое ядро без зависимостей от `android.*`/`androidx.*`, используемое Android (`:app`) и будущим Desktop-клиентом (`:desktop`):
- `model/TrackModels.kt` — модели треков, плейлистов, профилей EQ, настроек прокси и DTO резервного копирования.
- `audio/ReplayGainDsp.kt` — peak-aware ReplayGain DSP (PCM 16-bit / Float32, плавный ramp ~10 мс, soft-clipping).
- `crypto/BackupCrypto.kt` — опциональное шифрование бэкапов AES-256-GCM (PBKDF2-HMAC-SHA256, метаданные в AAD, лимит 20 МБ).
- `sync/` (`LanSyncCrypto`, `LanSyncProtocol`, `LanSyncServer`, `LanSyncClient`, `LanDiscovery`, `CloudSyncVault`, `CloudSyncClient`, `LibraryMergeEngine`) — зашифрованный LAN Wi-Fi Sync (ECDH P-256 + HKDF-SHA256 + PIN-HMAC + AES-256-GCM) и zero-knowledge E2EE синхронизация аккаунта (TuneArk Sync API + WebDAV E2EE + tombstones + `If-Match` CAS).
- `cast/` (`LanMediaStreamServer`, `DlnaCastClient`, `GoogleCastV2Client`) — универсальная LAN-трансляция на ТВ/колонки по DLNA/UPnP и Google Cast v2 (Range-206 HTTP с ротируемым токеном сессии, XXE-защищённый парсер XML, mDNS + TLS:8009 Protobuf).
- `remote/` (`LanWebRemoteServer`, `LanWebRemoteHtml`) — LAN Web Remote / браузерный плеер с PIN, HMAC-кукой и CSRF/DNS-rebinding защитой (также покрывает AirPlay через Safari на iPhone/Mac).
- `subsonic/OpenSubsonicClient.kt` — клиент OpenSubsonic / Navidrome (API v1.16.1, token-auth).
- `player/PlaybackEngine.kt` & `time/Clock.kt` — платформонезависимые интерфейсы плеера и часов.
- `network/` (`UrlSafety`, `SafeHttpTransfer`, `ScrobbleManager`, `OkHttpDownloader`, `DiagnosticsManager`, `DesktopUpdateChecker`) — проверки безопасности URL, скроблинг и семантический проверщик обновлений GitHub Releases.
- `importer/`, `healer/TrackMatcher.kt`, `mix/`, `station/StationProtocol.kt`, `vpn/XrayConfigSanitizer.kt`, `data/AtomicFiles.kt`.

### `:desktop` (`desktop/src/main/kotlin/com/savewave/desktop`) — Compose Multiplatform Desktop
- `DesktopTrackStore.kt` — единая JSON-схема медиатеки в каталоге ОС, сканер папок (`jaudiotagger` + ReplayGain), редактор плейлистов с tombstones (`deletedPlaylistIds`, `deletedTrackIds`) и настройки темы.
- `audio/LibMpvNative.kt` & `LibMpvPlaybackEngine.kt` — обвязка `libmpv` через JNA (`compose.application.resources.dir` + `SetDllDirectoryW` + системный fallback, gapless, speed, ReplayGain, `lavfi` EQ).
- `media/` (`DesktopArtworkAndLyrics.kt`, `SystemMediaBridge.kt`) — декодирование обложек с защитой от pixel-bomb/OOM, LRC-тексты (`LrcParser` + `lrclib.net`), глобальные медиа-клавиши Windows (`RegisterHotKey`), шорткаты и упаковка `.msi`/`.dmg`/`.deb` с автопубликацией в GitHub Release.
- `importer/DesktopPlaylistImporter.kt` — импорт плейлистов по ссылкам (`LinkResolver`, `YandexMusicImporter`, `VkPlaylistImporter`, `MultiPlatformImporter`) и `.m3u/.m3u8/.cue`.
- `ui/` (`DesktopLiquidBackdrop.kt`, `DesktopApp.kt`, `DesktopPlayerPane.kt`, `DesktopLibraryAndInsightsTabs.kt`, `DesktopSyncAndBackupTabs.kt`) — темы Liquid Glass UI с динамическим тонированием под обложку, обложкой/LRC-текстом в плеере, редактором плейлистов, E2EE-синком и DLNA/Cast.

### `:app` (`app/src/main/java/com/savewave/app`) — Android и Android TV

| Пакет / файл | Назначение |
| :--- | :--- |
| `SaveWaveApp.kt` | Инициализация `ProxyConfig`, `TrackStore`, `BuiltInVpnManager`, `OkHttpClient` с `smartProxySelector` и `NewPipeDownloader`. |
| `MainActivity.kt` & `ui/AdaptiveTvComponents.kt` | Адаптивный Compose UI (телефон, планшетный NavigationRail и двухпанельный режим, Android TV с `LEANBACK_LAUNCHER` и D-pad фокусом). |
| `data/TrackStore.kt` | Атомарное сохранение JSON-состояния (`savewave_state.json` + `.bak`), реализация `ScrobbleStore` и `EncryptedSharedPreferences`. |
| `sync/CloudSyncWorker.kt` & `healer/` | Фоновая E2EE-синхронизация (WorkManager раз в ~6 ч, общий `cloudSyncMutex`), `AudioHealer`, `HealWorker`, `YoutubeMediaDownloader`. |
| `recognize/ShazamRecognizer.kt` | Неблокирующий захват PCM (`AudioRecord.READ_NON_BLOCKING`), генерация отпечатка (`songprint`) и запрос распознавания. |
| `vpn/` | `BuiltInVpnManager` (потокобезопасный `CoreController` на отдельном `xrayDispatcher`, автоподключение и перебор узлов). |
| `media/` | `ArtworkAndLyricsRepository` (`lrclib.net` / iTunes / embedded cover) и `AudioTagWriter` (`jaudiotagger`, в т.ч. `REPLAYGAIN_TRACK_GAIN`/`PEAK`/`R128`). |
| `player/` & `widget/` | `SaveWaveMediaService` (Media3 фоновый сервис, `ReplayGainAudioProcessor` в `DefaultAudioSink`, gapless, 5-полосный EQ, BassBoost) и виджеты. |
| `export/ExportManager.kt` | Экспорт в `Music/TuneArk/`, `.m3u8` и WebDAV. |
| `ui/` | Экраны Compose в стиле Liquid Glass (`LiquidGlassTheme.kt`, `SearchScreen.kt`, `ImportScreen.kt`, `PlaylistScreen.kt`, `PlayerScreen.kt`, `ExportCloudScreen.kt`). |

---

## Безопасность и приватность

1. **Без системного `VpnService`:** встроенный Xray запускается с `tunFd = 0` только для локального `127.0.0.1:<free_port>` SOCKS5 внутри процесса TuneArk. Разрешение Android на общесистемный VPN не запрашивается, системный трафик других приложений не затрагивается.
2. **SSRF-защита:**
   - `AudioHealer.isSafePublicHttpsUrl` разрешает только `https://` на порт `443` без IP-литералов и редиректов на приватные адреса (`publicOnlyDns` проверяет `InetAddress` для прямых подключений).
   - При проксировании через встроенный Xray `XrayConfigSanitizer` вставляет первоочередное `blackhole`-правило для `0.0.0.0/8`, `100.64.0.0/10`, `127.0.0.0/8`, `::1/128`, RFC1918, link-local и ULA диапазонов.
3. **Изоляция секретов для GitHub:**
   - Подписки (`vpn.subscriptionUrl`), локальный `vpn_seed.json`, ключи подписи `.jks`/`.keystore` и `local.properties` исключены через `.gitignore`.
   - Пользовательские токены/cookie ВК, ЯМ, OpenSubsonic, облачный `vaultKey` и пароль WebDAV хранятся в `EncryptedSharedPreferences` (`AES256_GCM` / `AES256_SIV`), а шаблон self-hosted sync-бэкенда вынесен в `cloud/tuneark-sync-server/`.
