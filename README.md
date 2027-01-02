<div align="center">
  <img src="docs/assets/tuneark-avatar.png" alt="TuneArk" width="104" height="104" />
  <h1>TuneArk</h1>
  <p><strong>Ваша музыка с диска и сервера — в одном плеере.</strong><br/>
  Подключите <strong>Navidrome, Jellyfin или WebDAV</strong>, импортируйте плейлисты и слушайте в бесплатном нативном плеере без рекламы и Electron — на <b>Android, Android TV, Windows, macOS, Linux и iPhone (PWA)</b>.</p>
  <p>
    <a href="https://tuneark.app/">
      <img src="docs/assets/demo-tuneark.webp" alt="TuneArk — Android + Desktop: локальная музыка, домашние серверы, PEQ и импорт плейлистов" width="840" />
    </a>
  </p>
  <p>
    <a href="https://github.com/xardlin/TuneArk/releases/latest"><img alt="Latest Release" src="https://img.shields.io/github/v/release/xardlin/TuneArk?color=22d3ee&label=Release" /></a>
    <a href="https://tuneark.en.uptodown.com/android"><img alt="Uptodown" src="https://img.shields.io/badge/Uptodown-Android-00AAD5" /></a>
    <img alt="Platforms" src="https://img.shields.io/badge/Platforms-Android%20%7C%20TV%20%7C%20Win%20%7C%20macOS%20%7C%20Linux%20%7C%20iOS%20PWA-0f172a" />
    <a href="https://t.me/tuneark"><img alt="Telegram" src="https://img.shields.io/badge/Telegram-%40tuneark-26A5E4?logo=telegram" /></a>
    <a href="https://t.me/+LpprjTt1bf84MDgy"><img alt="Community" src="https://img.shields.io/badge/Telegram-%D0%A1%D0%BE%D0%BE%D0%B1%D1%89%D0%B5%D1%81%D1%82%D0%B2%D0%BE-0284c7?logo=telegram" /></a>
  </p>
  <p>
    <a href="https://tuneark.app/">Сайт tuneark.app</a> ·
    <a href="#русский">Русский</a> ·
    <a href="#english">English</a> ·
    <a href="https://tuneark.app/features">Полный обзор функций</a> ·
    <a href="https://tuneark.app/en/features">Features (EN)</a> ·
    <a href="https://tuneark.app/guides/">Гайды</a> ·
    <a href="https://tuneark.app/trust">Проверка и E2EE</a> ·
    <a href="https://tuneark.app/changelog">Changelog</a> ·
    <a href="https://tuneark.app/privacy">Приватность</a> ·
    <a href="https://tuneark.app/pwa/">iPhone PWA</a>
  </p>
</div>

---

## Русский

### За 30 секунд о TuneArk

- **Единая офлайн-медиатека и режимы плеера:** локальные папки (`FLAC`, `MP3`, `M4A`, `Opus`, `.m3u8`, `.cue`), домашние серверы (**Navidrome / OpenSubsonic, Jellyfin, Music Assistant, пресет Bandcamp Subsonic**), **Bandcamp** (с автообновлением истёкших ссылок), импорт плейлистов (VK, Яндекс Музыка, SoundCloud, Звук, Spotify, Deezer, Apple Music, PromoDJ, публичные каналы Telegram и онлайн-ссылки на видео/музыку), а также локальные пресеты **«Полный / Локальный плеер / Строго офлайн»** с раздельным управлением модулями на каждом устройстве.
- **Быстрый старт без перегруза:** при первом запуске — один экран на 30 секунд (выбрать папку / импорт / домашний сервер / пропустить). Продвинутые опции убраны во вкладки настроек.
- **Звук, «Волна дня» и скробблинг:** `Media3 ExoPlayer` (Android) и `libmpv` (Desktop), 10-полосный PEQ/AutoEQ, ReplayGain, кроссфейд, пропуск тишины, тексты `.lrc` (включая LRCLIB v2) и **опциональный перевод (Оригинал / Перевод / Оба)** через офлайн ML Kit (`app.tuneark`), свои ключи BYOK (OpenAI-compat / DeepL / LibreTranslate) или импорт `.lrc`/`.txt`, Audio Healer, локальная **«Волна дня»** и обновлённая подборка **«Другие версии любимого» 2.0** (10 стилей с мультивыбором чипов, мозаикой обложек, кнопкой «Перемешать», сравнением с оригиналом и точечным добором), а на ПК — скробблинг **Last.fm** и **ListenBrainz** с очередью доотправки.
- **На всех устройствах (10 языков):** Android (`app.tuneark`), Android TV (`app.tuneark.tv`), Windows (Setup & Portable, компактный режим `Ctrl+Shift+M` с 8 скинами, **голосовое управление ПК через Яндекс Станцию / Алису и Умный дом**, вывод 5.1/WASAPI Exclusive), macOS (`app.tuneark.desktop` с нативным Now Playing, мини-плеером в строке меню и медиа-клавишами), Linux (`MPRIS2`, трей), iPhone (PWA), **TuneArk Player** (`ru.tuneark.player` для RuStore, ~4.2 МБ), LAN Wi-Fi Sync (`ECDH + AES-256-GCM`), Яндекс Станция (Glagol), Google Cast и DLNA. Интерфейс: `RU, EN, ES, PT-BR, DE, FR, TR, ZH-Hans, JA, KO`. **0 рекламы, 0 подписок, 0 трекеров.**

<p align="center">
  <img src="docs/assets/screenshots/phone-home.png" alt="TuneArk Главная" width="185" />
  <img src="docs/assets/screenshots/phone-player.png" alt="TuneArk Плеер" width="185" />
  <img src="docs/assets/screenshots/phone-library.png" alt="TuneArk Плейлисты" width="185" />
  <img src="docs/assets/screenshots/phone-settings.png" alt="TuneArk Настройки" width="185" />
</p>

### Скачать релиз (v2.7.0)

Все сборки с контрольными суммами `SHA256SUMS.txt` (Android/TV/RuStore подписаны релизными ключами; Windows пока без EV-подписи) доступны на **[tuneark.app](https://tuneark.app/)**, в **[GitHub Releases](https://github.com/xardlin/TuneArk/releases/latest)**, на **[Uptodown](https://tuneark.en.uptodown.com/android)** и канале **[@tuneark](https://t.me/tuneark)**.

> **Разовый переход с `<= v2.2.18` (Android / TV):** начиная с `v2.3.0` используется постоянный ключ подписи и пакеты `app.tuneark` / `app.tuneark.tv`. Сделайте бэкап (E2EE или JSON) → удалите старую версию → установите `v2.7.0` → восстановите копию.
>
> **Подсказка Windows SmartScreen:** сборки пока не имеют EV-сертификата Microsoft. Сверьте хеш по `SHA256SUMS.txt`, затем нажмите **«Подробнее → Выполнить в любом случае»** (*More info → Run anyway*).

| Платформа | Файл | Примечание |
| :--- | :--- | :--- |
| **Android (8.0+, полная)** | `TuneArk-v2.7.0-Android.apk` | `app.tuneark` — память скролла плейлистов, компактные плитки Cast, холодный старт быстрее до 65%, Audio Offload, режимы/модули плеера, перевод текстов (ML Kit / BYOK), Jellyfin, Navidrome, Shazam |
| **Android TV** | `TuneArk-v2.7.0-AndroidTV.apk` | `app.tuneark.tv` — отдельное Leanback-приложение под пульт, ускоренный старт и облачная очередь |
| **TuneArk Player (~4.2 МБ)** | `TuneArk-v2.7.0-RuStore-Lite.apk` | `ru.tuneark.player` — виртуальные CUE-треки, скан ReplayGain, умные плейлисты, офлайн-теги, локальная статистика, редактор очереди, 10-пол. PEQ/AutoEQ, Jellyfin, Navidrome, LAN Sync (`.aab` строго локально для RuStore Console) |
| **Windows x64 (Setup)** | `TuneArk-v2.7.0-Windows-x64-Setup.exe` | Установщик Inno Setup, данные в `%APPDATA%\TuneArk` — **голосовое управление ПК через Яндекс Станцию (Алису)**, единый центр входа Яндекс, 7 разделов настроек, честный вывод 5.1/WASAPI Exclusive |
| **Windows x64 (Portable)** | `TuneArk-v2.7.0-Windows-x64-Portable.zip` | Портативный архив с `portable.flag` → данные хранятся рядом в `./data/` |
| **macOS (Apple Silicon)** | `TuneArk-v2.7.0-macOS-AppleSilicon-arm64.dmg` | `app.tuneark.desktop` — нативный Compose Desktop + `libmpv`, системный Now Playing, мини-плеер в строке меню и медиа-клавиши (F7–F9 / AirPods) |
| **Linux (Ubuntu / Debian x64)** | `TuneArk-v2.7.0-Linux-Ubuntu-Debian-amd64.deb` | `libmpv`, MPRIS2 D-Bus, системный трей, Drag-and-Drop |
| **iPhone (iOS 17+)** | [Веб-плеер PWA](https://tuneark.app/pwa/) | Safari → «Поделиться» → «На экран „Домой“». Локальные файлы + OpenSubsonic / Navidrome |

### Приватность и безопасность

- **Работает без аккаунта, облака, резервного канала и Telegram.** Все токены (включая Jellyfin и скробблинг) хранятся локально в защищённом хранилище.
- **Опциональный E2EE-синк** шифрует данные на устройстве (`PBKDF2-SHA256 210k + AES-256-GCM`, zero-knowledge; независимый аудит пока не проводился), поддерживается `SOCKS5`/`HTTP`-прокси.
- Сверяйте контрольные суммы по `SHA256SUMS.txt`. Подробная страница проверки (VirusTotal, модель угроз E2EE, замер сети): **[tuneark.app/trust](https://tuneark.app/trust)** · [SECURITY.md](SECURITY.md). Для ручного импорта в Obtainium: `docs/obtainium-tuneark.json`.
- *Этот публичный репозиторий — витрина документации и релизных бинарников; полный исходный код приложения сейчас ведётся приватно (компоненты Trust Core экспортируются под GPLv3).*
- **Обратная связь и контакты:** [сайт tuneark.app](https://tuneark.app/) · [Telegram-канал @tuneark](https://t.me/tuneark) · [Чат сообщества](https://t.me/+LpprjTt1bf84MDgy) · [бот @tunearkbot](https://t.me/tunearkbot) · [VK @tuneark_player](https://vk.ru/tuneark_player) · [GitHub Issues](https://github.com/xardlin/TuneArk/issues) · [`xardlin@gmail.com`](mailto:xardlin@gmail.com). Если TuneArk оказался полезен, звезда (★) на GitHub поможет другим его найти.

---

——————

---

## English

### TuneArk in 30 seconds

- **One offline library & player modes:** local folders (`FLAC`, `MP3`, `M4A`, `Opus`, `.m3u8`, `.cue`), home servers (**Navidrome / OpenSubsonic, Jellyfin, Music Assistant, Bandcamp Subsonic preset**), **Bandcamp** (lazy stream URL re-resolve), playlist imports (Spotify, Apple Music, Deezer, SoundCloud, PromoDJ, VK, Yandex Music, Zvuk, public Telegram channels, and online video/music links), plus per-device **Full / Clean local / Strict offline** player presets and module switches.
- **Zero-bloat 30-second onboarding:** first launch shows one clean screen (pick a local folder / 1-tap import / home server / skip). Advanced tools stay tucked inside settings tabs.
- **Audio, Daily Wave & scrobbling:** `Media3 ExoPlayer` (Android) and `libmpv` (Desktop), 10-band PEQ/AutoEQ, ReplayGain, crossfade, silence skip, synced `.lrc` lyrics (including LRCLIB v2) and **opt-in translation (Original / Translation / Both)** via on-device ML Kit (`app.tuneark`), BYOK (OpenAI-compat / DeepL / LibreTranslate), or manual `.lrc`/`.txt` import, Audio Healer, on-device **Daily Wave** & **Alternate Versions 2.0** discovery (10 styles with multi-select chips, cover mosaic, Shuffle button, original comparison, and targeted top-up), plus **Last.fm** and **ListenBrainz** scrobbling on Desktop with an offline retry queue.
- **Every device (10 languages):** Android, Android TV, Windows (Compact Mode `Ctrl+Shift+M` with 8 skins, **hands-free PC voice control via Yandex Station / Alice & Smart Home**, 5.1/WASAPI Exclusive readout), macOS (native Now Playing, menu-bar mini-player & media keys), Linux (`MPRIS2`, tray), iPhone (PWA), TuneArk Player (`ru.tuneark.player`, ~4.2 MB), Google Cast, DLNA, LAN Wi-Fi Sync (`ECDH + AES-256-GCM`), and Yandex Station (Glagol). UI: `RU, EN, ES, PT-BR, DE, FR, TR, ZH-Hans, JA, KO`. **Zero ads, zero subscriptions, zero trackers.**

### Download (v2.7.0)

All releases and `SHA256SUMS.txt` (Android/TV/RuStore APKs are release-signed; Windows binaries are currently unsigned) are published on **[tuneark.app](https://tuneark.app/)**, **[GitHub Releases](https://github.com/xardlin/TuneArk/releases/latest)**, **[Uptodown](https://tuneark.en.uptodown.com/android)**, and **[@tuneark](https://t.me/tuneark)**.

> **One-time upgrade from `<= v2.2.18` (Android / TV):** starting in `v2.3.0`, builds use a permanent signing key and package IDs `app.tuneark` / `app.tuneark.tv`. Back up (E2EE or JSON) → uninstall the old build → install `v2.7.0` → restore.
>
> **Windows SmartScreen tip:** builds are currently unsigned (no EV certificate). Verify the hash against `SHA256SUMS.txt` (or check [tuneark.app/trust](https://tuneark.app/trust)), then click **"More info → Run anyway"**.

| Platform | File | Notes |
| :--- | :--- | :--- |
| **Android (8.0+, full)** | `TuneArk-v2.7.0-Android.apk` | `app.tuneark` — playlist scroll memory, compact Cast tiles, up to 65% faster cold start, Audio Offload, player mode presets, opt-in lyrics translation (ML Kit / BYOK), Jellyfin, Navidrome, Shazam |
| **Android TV** | `TuneArk-v2.7.0-AndroidTV.apk` | `app.tuneark.tv` — standalone Leanback app, faster startup, instant cloud-queue streaming |
| **TuneArk Player (~4.2 MB)** | `TuneArk-v2.7.0-RuStore-Lite.apk` | `ru.tuneark.player` — virtual CUE tracks, ReplayGain scan, smart playlists, offline tags, local stats, queue editor, 10-band PEQ/AutoEQ, Jellyfin, Navidrome, LAN Sync (`.aab` is strictly RuStore Console internal only) |
| **Windows x64 (Setup)** | `TuneArk-v2.7.0-Windows-x64-Setup.exe` | Inno Setup installer (`%APPDATA%\TuneArk`) — **PC voice control via Yandex Station (Alice)**, unified Yandex Auth Hub, 7-section adaptive Settings, 5.1/WASAPI Exclusive output readout |
| **Windows x64 (Portable)** | `TuneArk-v2.7.0-Windows-x64-Portable.zip` | Portable archive with `portable.flag` → stores data next to app in `./data/` |
| **macOS (Apple Silicon)** | `TuneArk-v2.7.0-macOS-AppleSilicon-arm64.dmg` | `app.tuneark.desktop` — native Compose Desktop + `libmpv`, Control Center Now Playing, menu-bar mini-player & media keys (F7–F9 / AirPods) |
| **Linux (Ubuntu / Debian x64)** | `TuneArk-v2.7.0-Linux-Ubuntu-Debian-amd64.deb` | `libmpv`, MPRIS2 D-Bus, system tray, Drag-and-Drop |
| **iPhone (iOS 17+)** | [Web App (PWA)](https://tuneark.app/pwa/) | Safari → Share → Add to Home Screen. Local files + OpenSubsonic / Navidrome |

### Privacy, Transparency & Support

- **No account, cloud, tunnel, or Telegram required.** All service, Jellyfin, and scrobbling tokens stay encrypted locally on your device.
- **Optional zero-knowledge E2EE sync** encrypts data on-device before upload (`PBKDF2-SHA256 210k + AES-256-GCM`); custom `SOCKS5`/`HTTP` proxies are supported. Not yet independently audited.
- **Verification & repo scope:** this public repo hosts documentation, showcase assets, and release binaries (full app source is currently private; Trust Core components are exported under GPLv3). Always verify downloads with `SHA256SUMS.txt` and VirusTotal links on **[tuneark.app/trust](https://tuneark.app/trust)**.
- **Links & Contacts:** [tuneark.app](https://tuneark.app/en/) · [Features (EN)](https://tuneark.app/en/features) · [Features (RU)](https://tuneark.app/features) · [Guides](https://tuneark.app/guides/) · [Trust & E2EE](https://tuneark.app/trust) · [Privacy](https://tuneark.app/privacy) · [SECURITY.md](SECURITY.md) · [GitHub Issues](https://github.com/xardlin/TuneArk/issues) · [Telegram @tuneark](https://t.me/tuneark) · [Community Chat](https://t.me/+LpprjTt1bf84MDgy) · [@tunearkbot](https://t.me/tunearkbot) · [xardlin@gmail.com](mailto:xardlin@gmail.com).
- Feedback or bug reports are always welcome in [GitHub Issues](https://github.com/xardlin/TuneArk/issues), [Community Chat](https://t.me/+LpprjTt1bf84MDgy), [@tunearkbot](https://t.me/tunearkbot), or by email at [`xardlin@gmail.com`](mailto:xardlin@gmail.com) — and if TuneArk is useful to you, a GitHub Star (★) helps others discover it.
