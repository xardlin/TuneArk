# Архитектура TuneArk

## Структура проекта (`app/src/main/java/com/savewave/app`)

| Пакет / файл | Назначение |
| :--- | :--- |
| `SaveWaveApp.kt` | Инициализация `TrackStore`, `BuiltInVpnManager`, `OkHttpClient` с `smartProxySelector` (прямой маршрут для ВК/ЯМ и локальных хостов; fail-closed для `BUILTIN_ALWAYS`) и `NewPipeDownloader`. |
| `MainActivity.kt` | Единый Compose UI (`LiquidGlassBackdrop`, мини-плеер, нижняя навигация, share-intent перехватчик ссылок). |
| `model/TrackModels.kt` | Модели `TrackItem`, `PlaylistEntry`, `ProxyMode` / `ProxyConfig`, `AudioQualityMode`, `AppDatabaseState`. |
| `data/TrackStore.kt` | Атомарное сохранение JSON-состояния (`savewave_state.json` + `.bak`), миграции и `EncryptedSharedPreferences` для токенов/cookie/WebDAV. |
| `importer/` | `LinkResolver`, `VkPlaylistImporter`, `YandexMusicImporter`, `MultiPlatformImporter`, `PlaylistParsers` — разбор ссылок и WebView API-экстракция. |
| `healer/` | `AudioHealer` (кросс-поиск и подбор студийных замен, HLS/HTTPS загрузка с SSRF-защитой), `TrackMatcher`, `HealWorker` (WorkManager фоновая очередь с прогрессом), `YoutubeMediaDownloader` (выбор форматов и `MediaMuxer` склейка MP4). |
| `recognize/ShazamRecognizer.kt` | Неблокирующий захват PCM (`AudioRecord.READ_NON_BLOCKING`), генерация отпечатка (`songprint`) и запрос распознавания через общий `OkHttpClient` с авто-VPN фолбэком. |
| `vpn/` | `BuiltInVpnManager` (потокобезопасный `CoreController` на отдельном `xrayDispatcher`, автоподключение и перебор узлов) и `XrayConfigSanitizer` (очистка `geosite:`/`geoip:`, loopback/RFC1918 SSRF-блокировка, динамический SOCKS5 порт). |
| `media/` | `ArtworkAndLyricsRepository` (`lrclib.net` / iTunes / embedded cover) и `AudioTagWriter` (`jaudiotagger`). |
| `player/` & `widget/` | `SaveWaveMediaService` (Media3 фоновый сервис, 5-полосный EQ, BassBoost, таймер сна) и `SaveWaveWidgetProvider`. |
| `export/ExportManager.kt` | Экспорт в `Music/TuneArk/`, `.m3u8` и WebDAV. |
| `ui/` | Экраны Compose в стиле Liquid Glass (`LiquidGlassTheme.kt`, `SearchScreen.kt`, `ImportScreen.kt`, `PlaylistScreen.kt`, `PlayerScreen.kt`, `ExportCloudScreen.kt`, `AuthWebViewDialog.kt`, `VkWebViewDialog.kt`). |

---

## Безопасность и приватность

1. **Без системного `VpnService`:** встроенный Xray запускается с `tunFd = 0` только для локального `127.0.0.1:<free_port>` SOCKS5 внутри процесса TuneArk. Разрешение Android на общесистемный VPN не запрашивается, системный трафик других приложений не затрагивается.
2. **SSRF-защита:**
   - `AudioHealer.isSafePublicHttpsUrl` разрешает только `https://` на порт `443` без IP-литералов и редиректов на приватные адреса (`publicOnlyDns` проверяет `InetAddress` для прямых подключений).
   - При проксировании через встроенный Xray `XrayConfigSanitizer` вставляет первоочередное `blackhole`-правило для `0.0.0.0/8`, `100.64.0.0/10`, `127.0.0.0/8`, `::1/128`, RFC1918, link-local и ULA диапазонов.
3. **Изоляция секретов для GitHub:**
   - Подписки (`vpn.subscriptionUrl`), локальный `vpn_seed.json`, ключи подписи `.jks`/`.keystore` и `local.properties` исключены через `.gitignore`.
   - Пользовательские токены/cookie ВК, ЯМ и пароль WebDAV хранятся в `EncryptedSharedPreferences` (`AES256_GCM` / `AES256_SIV`).
