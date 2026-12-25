<div align="center">
  <img src="docs/assets/tuneark-avatar.png" alt="TuneArk" width="112" height="112" />
  <h1>TuneArk</h1>
  <p><strong>Один плеер — все ваши музыкальные сервисы.</strong><br/>
  Единый бесплатный плеер (Compose + libmpv, без рекламы, подписок и рекламных/аналитических SDK по статическому анализу кода) для <b>Android, Android TV, Windows, macOS и iPhone (PWA)</b>.</p>
  <p>
    <a href="https://github.com/xardlin/TuneArk/releases/latest"><img alt="Latest Release" src="https://img.shields.io/github/v/release/xardlin/TuneArk?color=22d3ee&label=Release" /></a>
    <img alt="Platforms" src="https://img.shields.io/badge/Platforms-Android%20%7C%20TV%20%7C%20Win%20%7C%20macOS%20%7C%20iOS%20PWA-0f172a" />
    <a href="https://t.me/tuneark"><img alt="Telegram" src="https://img.shields.io/badge/Telegram-%40tuneark-26A5E4?logo=telegram" /></a>
    <a href="https://t.me/+LpprjTt1bf84MDgy"><img alt="Community" src="https://img.shields.io/badge/Telegram-%D0%A1%D0%BE%D0%BE%D0%B1%D1%89%D0%B5%D1%81%D1%82%D0%B2%D0%BE-0284c7?logo=telegram" /></a>
  </p>
  <p>
    <a href="https://github.com/xardlin/TuneArk/releases/latest"><strong>Скачать v2.2.17</strong></a> ·
    <a href="#возможности">Возможности</a> ·
    <a href="#источники-и-домашние-серверы">Источники</a> ·
    <a href="#безопасность-и-приватность">Безопасность</a> ·
    <a href="https://xardlin.github.io/TuneArk/pwa/">Веб-плеер iPhone (PWA)</a>
  </p>
</div>

---

## За 5 секунд о TuneArk

- **Один плеер — все ваши источники:** локальные файлы (`FLAC`, `MP3`, `M4A`, `Opus`), домашние серверы (**WebDAV E2EE, Navidrome / OpenSubsonic, Music Assistant**) и подключаемые пользователем плейлисты (**VK, Яндекс Музыка, YouTube, SoundCloud, Звук, Spotify, Deezer, Apple Music, Bandcamp**). *(Сам TuneArk бесплатный; сторонние сервисы используют ваши собственные аккаунты.)*
- **Честный офлайн + восстановление плейлистов (Audio Healer):** обычные аудиофайлы с тегами, обложками и синхронными `.lrc`-текстами. Audio Healer помогает находить замену недостающим или пропавшим трекам с проверкой длительности.
- **Бесплатно и на всех устройствах:** Android, отдельное приложение Android TV, Windows, macOS (Apple Silicon), iPhone (PWA), сверхлёгкий **TuneArk Player (~3.5 МБ)**, 10-полосный PEQ/AutoEQ, 13 тем и трансляция на Яндекс Станцию (Glagol), Google Cast и DLNA.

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

Все сборки и `SHA256SUMS.txt` публикуются в **[GitHub Releases](https://github.com/xardlin/TuneArk/releases/tag/v2.2.17)** и в официальном канале **[@tuneark](https://t.me/tuneark)**. Публичные релизы выходят планово (по вехам); вне плана — только критические исправления.

| Платформа | Файл | Ключевые особенности |
| :--- | :--- | :--- |
| **Android (8.0+, полная)** | `TuneArk-v2.2.17-Android.apk` | Улучшенная «Волна дня» (точный подбор артистов, отсев караоке/трибьютов/8D/sped-up и `[Unknown Artist]`, быстрое скрытие дизлайков), автосинк ★ из OpenSubsonic/Vavio/Feishin в Music Assistant и `Bot Inbox` |
| **TuneArk Player (RuStore Lite, ~3.5 МБ)** | `TuneArk-Player-RuStore-Lite-v2.2.17.apk` | Локальная музыка + Navidrome/OpenSubsonic + LAN Sync; без лишних разрешений, холодный старт ~250 мс |
| **Android TV (отдельное приложение)** | `TuneArk-v2.2.17-AndroidTV.apk` | Единая облачная очередь, переключение потоков, скрытие устаревшей обложки при загрузке и вкладка «Текст» без обрезки |
| **Windows (x64)** | `TuneArk-v2.2.17-Windows-x64-Portable.zip` | `libmpv`, качество/битрейт/формат/частота и быстрые действия в панели «Сейчас играет», сортировка и быстрый алфавитный скролл в медиатеке |
| **macOS (Apple Silicon M1–M4+)** | `TuneArk-v2.2.17-macOS-AppleSilicon-arm64.dmg` | Нативный Compose Desktop, `libmpv`, качество/битрейт/формат в инспекторе, сортировка и быстрый алфавитный скролл |
| **Linux (Ubuntu / Debian x64)** | *актуальная сборка: `v2.2.8`* | `libmpv`, MPRIS2 D-Bus, системный трей (обновление `.deb` — в следующем плановом релизе) |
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
- **Подключаемые плейлисты и списки:** Яндекс Музыка, ВКонтакте, Звук, Spotify, Deezer, Apple Music, SoundCloud, Bandcamp, PromoDJ, текстовые списки, `.m3u` / `.csv` и публичные каналы Telegram.
- **Радио и подкасты:** каталог Radio Browser с обложками станций и RSS-подкасты с запоминанием позиции.

### Студия стиля и кастомизация
- **13 полноценных тем дизайна:** Aurora, AMOLED, Midnight, Emerald, Sunset, Daylight, **Nothing OS**, **Vinyl Hi-Fi**, **Editorial Paper**, **Cyber Terminal**, **Neo Brutal**, **Walkman Retro** и собственная HSV-палитра со своими обоями.
- **6 стилей шкалы перемотки** и **5 анимаций свайпа обложки** в полноэкранном плеере.
- **Виджеты и шторка:** 6+ форматов виджетов (включая **1-тап виджет Shazam**), плитки в шторке быстрых настроек (`Плеер` и `Распознать трек`) и авто-синхронизация с внешним Shazam → `Bot Inbox`.

### Синхронизация и трансляция
- **LAN Wi-Fi Sync:** прямое зашифрованное (`ECDH P-256 + AES-256-GCM`) копирование треков, плейлистов и `.lrc` между телефоном, ПК и TV.
- **E2EE-облако:** сквозная синхронизация через WebDAV (Яндекс.Диск) или совместимый self-hosted сервер.
- **«Где играет» (объединённые карточки):** одна карточка на колонку/ТВ с выбором протокола (**Glagol / Google Cast / DLNA**) без дублей.
- **Визуальный Shuffle:** при включении перемешивания список треков отображается в точном порядке очереди, не изменяя исходный порядок плейлиста.

---

## Безопасность и приватность

- **Исходный код не публикуется** — этот репозиторий используется для релизов, документации и трекера ошибок.
- **Без рекламных и аналитических SDK** (по статическому анализу исходного кода: 0 совпадений по Firebase, Crashlytics, AppMetrica, Яндекс.Метрике, Amplitude, Mixpanel, Sentry, Bugsnag). Токены и настройки хранятся локально; облачная синхронизация E2EE отправляет на сервер только шифртекст.
- **Проверка подлинности:** сверяйте контрольные суммы каждого релиза по файлу `SHA256SUMS.txt` (а при обновлении через зеркало используется подписанный манифест `latest.json.sig`, `ECDSA P-256`; для релизов `v2.2.9–v2.2.17` файл `release-manifest.json.sig` отдельно в GitHub не прикладывался).
- **Обратная связь и уязвимости:** см. [SECURITY.md](SECURITY.md), баг-репорты и обсуждения — в [сообществе Telegram](https://t.me/+LpprjTt1bf84MDgy), [GitHub Issues](https://github.com/xardlin/TuneArk/issues) или [@tunearkbot](https://t.me/tunearkbot).

---

## Обновление через Obtainium

Импортируйте конфигурацию [`docs/obtainium-tuneark.json`](docs/obtainium-tuneark.json) в Obtainium — фильтр настроен строго на телефонный APK (`^TuneArk-v[0-9]+\.[0-9]+\.[0-9]+-Android\.apk$`), без конфликтов с TV и Lite версиями.
