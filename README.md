<div align="center">
  <img src="docs/assets/tuneark-avatar.png" alt="TuneArk" width="112" height="112" />
  <h1>TuneArk</h1>
  <p><strong>Твоя музыка, которую никто не отнимет.</strong><br/>
  Импорт плейлистов и музыки из <b>VK, Яндекс Музыки, YouTube, SoundCloud, Звук, Spotify, Deezer и Apple Music</b> в единую офлайн-медиатеку для <b>Android, Android TV, Windows, macOS, Linux и iPhone (PWA)</b>.</p>
  <p>
    <a href="https://github.com/xardlin/TuneArk/releases/latest"><img alt="Latest Release" src="https://img.shields.io/github/v/release/xardlin/TuneArk?color=22d3ee&label=Release" /></a>
    <img alt="Platforms" src="https://img.shields.io/badge/Platforms-Android%20%7C%20TV%20%7C%20Win%20%7C%20macOS%20%7C%20Linux%20%7C%20iOS%20PWA-0f172a" />
    <a href="https://t.me/tuneark"><img alt="Telegram" src="https://img.shields.io/badge/Telegram-%40tuneark-26A5E4?logo=telegram" /></a>
    <a href="https://t.me/+LpprjTt1bf84MDgy"><img alt="Community" src="https://img.shields.io/badge/Telegram-%D0%A1%D0%BE%D0%BE%D0%B1%D1%89%D0%B5%D1%81%D1%82%D0%B2%D0%BE-0284c7?logo=telegram" /></a>
  </p>
  <p>
    <a href="https://github.com/xardlin/TuneArk/releases/latest"><strong>Скачать релиз</strong></a> ·
    <a href="#возможности">Возможности</a> ·
    <a href="#источники-и-импорт">Источники</a> ·
    <a href="#безопасность-и-приватность">Безопасность</a> ·
    <a href="https://xardlin.github.io/TuneArk/pwa/">Веб-плеер iPhone (PWA)</a>
  </p>
</div>

---

## Зачем TuneArk

- **Честный офлайн навсегда** — треки хранятся как обычные аудиофайлы (`FLAC`, `MP3`, `M4A`, `Opus`) с тегами, обложками и синхронными `.lrc`-текстами. Они не пропадут в самолёте, метро или при смене региона.
- **Аудио-подбор (Audio Healer)** — помогает находить замену недостающим или недоступным трекам в плейлистах с проверкой длительности, отсевом ремиксов/лайвов/каверов и аккуратным сохранением метаданных.
- **Полностью бесплатно** — фоновое воспроизведение, эквалайзер, ReplayGain, кастомизация, синхронизация и трансляция работают без рекламы и подписок.
- **Личный контроль над данными** — медиатека, токены и настройки хранятся локально на ваших устройствах; опциональная облачная синхронизация использует сквозное шифрование (zero-knowledge E2EE).

---

## Скриншоты

<p align="center">
  <img src="docs/assets/screenshots/phone-home.png" alt="TuneArk Главная" width="190" />
  <img src="docs/assets/screenshots/phone-player.png" alt="TuneArk Плеер" width="190" />
  <img src="docs/assets/screenshots/phone-library.png" alt="TuneArk Плейлисты" width="190" />
  <img src="docs/assets/screenshots/phone-settings.png" alt="TuneArk Настройки" width="190" />
</p>
<p align="center">
  <img src="docs/assets/screenshots/desktop-library.png" alt="TuneArk Desktop" width="780" />
</p>

---

## Скачать готовую версию (v2.2.17)

Все подписанные сборки и `SHA256SUMS.txt` публикуются в **[GitHub Releases](https://github.com/xardlin/TuneArk/releases/latest)** и в официальном Telegram-канале **[@tuneark](https://t.me/tuneark)**.

| Платформа | Файл | Ключевые особенности |
| :--- | :--- | :--- |
| **Android (8.0+, полная)** | `TuneArk-v2.2.17-Android.apk` | Улучшенная «Волна дня» (точный подбор артистов, отсев караоке/трибьютов/8D/sped-up и `[Unknown Artist]`, быстрое скрытие дизлайков), автосинк ★ из OpenSubsonic/Vavio/Feishin в Music Assistant и `Bot Inbox` |
| **TuneArk Player (RuStore Lite, ~3.5 МБ)** | `TuneArk-Player-RuStore-Lite-v2.2.17.apk` | **0 рекламы, 0 подписок, 0 трекеров**, холодный старт ~250 мс; стабильный виджет и `MediaController` |
| **Android TV (отдельное приложение)** | `TuneArk-v2.2.17-AndroidTV.apk` | Единая облачная очередь, переключение потоков, скрытие устаревшей обложки при загрузке и вкладка «Текст» без обрезки |
| **Windows (x64)** | `TuneArk-v2.2.17-Windows-x64-Portable.zip` | `libmpv`, качество/битрейт/формат/частота и быстрые действия в панели «Сейчас играет», сортировка и быстрый алфавитный скролл в медиатеке, автосинк ★ из Vavio/Feishin в MA и `Bot Inbox` |
| **macOS (Apple Silicon M1–M4+)** | `TuneArk-v2.2.17-macOS-AppleSilicon-arm64.dmg` | Нативный Compose Desktop, `libmpv`, качество/битрейт/формат в инспекторе, сортировка и быстрый алфавитный скролл, автосинк ★ из Vavio/Feishin в MA и `Bot Inbox` |
| **Linux (Ubuntu / Debian x64)** | `TuneArk-vX.Y.Z-Linux-Ubuntu-Debian-amd64.deb` | `libmpv`, MPRIS2 D-Bus, системный трей, Drag-and-Drop |
| **iPhone (iOS 17+ / 18+)** | [Веб-приложение PWA](https://xardlin.github.io/TuneArk/pwa/) | Без App Store и переподписания: Safari → «Поделиться» → «На экран „Домой“». Локальные файлы + OpenSubsonic / Navidrome |

---

## Возможности

### Звук и плеер
- **Движки:** `Media3 ExoPlayer` (Android) и `libmpv` (Desktop) с плавным кроссфейдом, ReplayGain, пропуском тишины, скоростью/тональностью, A–B петлёй и таймером сна.
- **Эквалайзер и AutoEQ:** 10-полосный параметрический EQ (PEQ), BassBoost, пресеты и каталог профилей наушников AutoEQ.
- **Тексты и караоке:** синхронные `.lrc`-тексты (`lrclib.net`), ручной поиск и закрепление версии, сдвиг `±0.5с`, встроенный перевод и ночная AI-студия караоке на ПК.
- **«Волна дня»:** персональные подборки на основе вашей медиатеки и вкусов.

### Источники и домашние серверы
- **Локальные файлы:** папки с музыкой, `.m3u` / `.m3u8` (с UTF-8 BOM), `.cue` (вкл. Windows-1251), Drag-and-Drop на ПК.
- **Домашние серверы:** поддержка **Navidrome / OpenSubsonic** и **Music Assistant**.
- **Импорт плейлистов и списков:** перенос из популярных стриминговых сервисов (Яндекс Музыка, ВКонтакте, Звук, Spotify, Deezer, Apple Music, SoundCloud, Bandcamp, PromoDJ), текстовых списков, `.m3u` / `.csv` и публичных каналов Telegram.
- **Радио и подкасты:** каталог Radio Browser с обложками станций и RSS-подкасты с запоминанием позиции.

### Студия стиля и кастомизация
- **13 полноценных тем дизайна:** Aurora, AMOLED, Midnight, Emerald, Sunset, Daylight, **Nothing OS**, **Vinyl Hi-Fi**, **Editorial Paper**, **Cyber Terminal**, **Neo Brutal**, **Walkman Retro** и собственная HSV-палитра со своими обоями.
- **6 стилей шкалы перемотки** и **5 анимаций свайпа обложки** в полноэкранном плеере.
- **Виджеты и шторка:** 6+ форматов виджетов (включая **1-тап виджет Shazam**), плитки в шторке быстрых настроек (`Плеер` и `Распознать трек`) и авто-синхронизация с внешним Shazam → `Bot Inbox` (Share Sheet без разрешений + опциональный `NotificationListenerService`).

### Синхронизация и трансляция
- **LAN Wi-Fi Sync:** прямое зашифрованное (`ECDH P-256 + AES-256-GCM`) копирование треков, плейлистов и `.lrc` между телефоном, ПК и TV.
- **E2EE-облако:** сквозная синхронизация через WebDAV (Яндекс.Диск) или совместимый self-hosted сервер.
- **«Где играет» (объединённые карточки):** одна карточка на колонку/ТВ с выбором протокола (**Glagol / Google Cast / DLNA**) без дублей и плавной передачей позиции.
- **Визуальный Shuffle:** при включении перемешивания список треков отображается в точном порядке очереди, не изменяя исходный порядок плейлиста.

---

## Безопасность и приватность

- **Никакой телеметрии и скрытой отправки ключей:** токены и настройки хранятся локально на вашем устройстве; опциональная облачная синхронизация использует сквозное шифрование (на сервер уходит только шифртекст).
- **Свой прокси и системный VPN:** поддерживаются пользовательские `SOCKS5` / `HTTP`-прокси, а при активном системном VPN резервный канал автоматически ставится на паузу.
- **Проверка подлинности:** сверяйте контрольные суммы релизов с `SHA256SUMS.txt` и подписанным манифестом `release-manifest.json.sig`.
- **Обратная связь и уязвимости:** см. [SECURITY.md](SECURITY.md), баг-репорты и обсуждения — в [сообществе Telegram](https://t.me/+LpprjTt1bf84MDgy), [GitHub Issues](https://github.com/xardlin/TuneArk/issues) или [@tunearkbot](https://t.me/tunearkbot).

---

## Обновление через Obtainium

Импортируйте конфигурацию `docs/obtainium-tuneark.json` в Obtainium, чтобы получать уведомления и обновления с GitHub Releases автоматически.
