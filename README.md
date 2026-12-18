# TuneArk — твоя музыка, которую никто не отнимет

**Достала цензура и «серые» треки в плейлистах?**
**Надоела реклама, бесконечные подписки и плееры, которые замолкают, стоит заблокировать экран?**
**Устал от региональных блокировок, исчезающих альбомов и «офлайн-кеша», который протухает в самолёте или метро?**

**TuneArk** — бесплатный кроссплатформенный музыкальный плеер и восстановитель медиатеки для **Android, Android TV, Windows, macOS и Linux**. Перенеси свои плейлисты из **Яндекс Музыки, ВКонтакте, Spotify, YouTube, SoundCloud, Apple Music, Deezer** — и сохрани музыку у себя навсегда, полностью офлайн, с обложками, тегами и синхронными текстами.

> **Почему TuneArk вместо официальных стримингов?**
> - **Никакой цензуры и исчезнувших треков** — встроенный **Audio Healer** находит и восстанавливает заблокированные и удалённые студийные версии с фильтрацией каверов и ремиксов.
> - **Ноль рекламы и подписок** — фоновое воспроизведение при заблокированном экране, перемотка и высокое качество (`FLAC` / `320k` / `Opus`) работают без ограничений.
> - **Честный офлайн навсегда** — треки хранятся как обычные аудиофайлы с ID3/MP4/FLAC-тегами, обложками и LRC-текстами. Они не пропадут без интернета, не «протухнут» через месяц и всегда принадлежат только тебе.
> - **Перенос из ЯМ и ВК за 1 минуту** — на Android достаточно нажать **«Войти в ЯМ»** или **«Войти в ВК»** прямо на главном экране, а на ПК — вставить ссылку / токен ЯМ, перетащить папки мышкой или забрать медиатеку с телефона по Wi-Fi.
> - **Без слежки и привязки к облаку** — данные хранятся локально; синхронизация между телефоном и ПК работает напрямую по Wi-Fi (**LAN Sync**) или через **Zero-Knowledge E2EE** (Яндекс.Диск WebDAV, свой Docker-сервер или бесплатный Cloudflare Worker).

---

## Скачать готовую версию

Установщики и APK публикуются в разделе **[GitHub Releases](https://github.com/xardlin/TuneArk/releases/latest)**:

| Устройство / ОС | Какой файл скачать | Особенности |
| :--- | :--- | :--- |
| **Windows (ПК 64-bit)** | `TuneArk-vX.Y.Z-Windows-x64.msi` | Встроенный `libmpv`, системный виджет **Windows SMTC** и экран блокировки, тёмный titlebar, трей, Drag-and-Drop |
| **macOS (Apple Silicon M1–M4)** | `TuneArk-vX.Y.Z-macOS-AppleSilicon-arm64.dmg` | Нативный интерфейс Liquid Glass, горячие клавиши, LAN Sync и E2EE-облако |
| **Linux (Ubuntu / Debian 64-bit)** | `TuneArk-vX.Y.Z-Linux-Ubuntu-Debian-amd64.deb` | Интеграция **MPRIS2 D-Bus** (системный виджет рабочего стола), `libmpv`, Drag-and-Drop |
| **Android (телефон / планшет / TV)** | `TuneArk-vX.Y.Z-Android.apk` | Встроенный вход в ЯМ и ВК, Shazam, YouTube аудио/видео, Яндекс Станция, Android Auto, виджеты |

---

## Все возможности

### 1. Импорт и восстановление медиатеки (Android + Desktop)
- **ВКонтакте** — публичные плейлисты и встроенный вход в аккаунт на Android (`web.api.vk.ru` + `al_audio.php` + автоскроллер).
- **Яндекс Музыка** — публичные ссылки, встроенный вход на Android, OAuth-токен (`FLAC` / `320k` и загрузка **«Мне нравится»** на Android и ПК).
- **Spotify, Apple Music, SoundCloud, YouTube / YT Music, Deezer, Bandcamp**, текстовые списки (`Исполнитель - Трек`) и файлы `.m3u` / `.m3u8` / `.cue`.
- **Audio Healer на ПК и Android** — пакетное и поштучное восстановление недостающих/заблокированных треков с очередью загрузок, проверкой целостности аудио и атомарной записью тегов, обложек и LRC-текстов (`lrclib.net`) через `jaudiotagger`.
- **Drag-and-Drop на ПК** — перетащите аудиофайлы, целые папки с музыкой или `.m3u`/`.cue` прямо в окно TuneArk, быстрый поиск по библиотеке по `Ctrl+F`.

### 2. Плеер, звук и системная интеграция
- **Дизайн Liquid Glass** — полупрозрачные стеклянные панели с живым градиентным туманом в тон обложки, несколько тем (Aurora, AMOLED, Midnight, Emerald, Sunset, Daylight).
- **Desktop (`:desktop`)** — аудиодвижок `libmpv`, 5-полосный эквалайзер, **ReplayGain**, скорость `0.85x–1.25x`, сворачиваемый инспектор «Обложка | Текст | Звук», системный трей, **Windows SMTC** и **Linux MPRIS2 D-Bus**.
- **Android (`:app`)** — фоновый `Media3 ExoPlayer`, **Android Auto** и режим **«В авто»** с автостартом по Bluetooth, 5-полосный эквалайзер + BassBoost, ReplayGain, пропуск тишины, кроссфейд, таймер сна с плавным затуханием, синхронные тексты с подстройкой `±0.5с`, 2 виджета рабочего стола.
- **Умный поиск + Shazam + YouTube (Android)** — кросс-поиск по ВК, ЯМ, SoundCloud, Deezer и YouTube, встроенное распознавание музыки (Shazam-отпечаток через `songprint`), скачивание YouTube-аудио и видео (`MP4 360p–1080p`).

### 3. Синхронизация и трансляция
- **LAN Wi-Fi Sync** — зашифрованная (`ECDH P-256 + AES-256-GCM`) прямая передача треков и плейлистов между телефоном, ПК и Android TV в локальной сети.
- **Облачная E2EE-синхронизация** — сквозная синхронизация плейлистов и лайков через **WebDAV / Яндекс.Диск (работает в РФ без VPN)** или собственный zero-knowledge сервер ([cloud/tuneark-sync-server](cloud/tuneark-sync-server/README.md): Docker + Caddy или бесплатный Cloudflare Worker с Durable Objects).
- **Трансляция на устройства** — **Яндекс Станция** по локальному протоколу Glagol WSS (без Home Assistant и взлома), **DLNA / Google Cast**, а также **Web Remote** для управления с браузера или iPhone.
- **Обход сетевых ограничений (Android)** — встроенный опциональный Xray SOCKS5 или работа через внешний прокси (`Happ` / `v2rayNG` / `ByeByeDPI`).

---

## Сборка из исходников

### Требования
- **JDK 17** (`JAVA_HOME`)
- Android SDK (`compileSdk 35`, `targetSdk 35`, `minSdk 26`)

### Подготовка (для Android-модуля)
1. Скачайте `libv2ray.aar` (`2dust/AndroidLibXrayLite`) в `app/libs/libv2ray.aar`.
2. При необходимости добавьте `sdk.dir` и опциональные параметры прокси в `local.properties` (файл игнорируется Git).

### Команды сборки и тестов
```powershell
$env:JAVA_HOME = 'H:\Android\jdk-17'
.\gradlew.bat :core:test :desktop:test :desktop:createDistributable :app:lintDebug :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

Подробнее об архитектуре модулей (`:core`, `:app`, `:desktop`) см. [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Сторонние компоненты и лицензии

- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (`GPL-3.0`)
- [libmpv](https://mpv.io/) (`LGPL-2.1` / `GPL-2.0`)
- [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) / Xray-core (`MPL-2.0`)
- [dbus-java](https://github.com/hypfvieh/dbus-java) (`MIT`)
- [songprint](https://github.com/hitenpatel/songprint) (`MIT`)
- [jaudiotagger](https://github.com/Adonai/jaudiotagger) (`LGPL-2.1`)
- Compose Multiplatform, AndroidX Media3, Material 3, WorkManager, Security Crypto, OkHttp, JNA, Kotlinx Serialization
