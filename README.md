# TuneArk

Android-клиент для офлайн-музыки без рекламы, с восстановлением заблокированных/удалённых треков, кросс-поиском, встроенным Shazam-распознаванием, загрузкой аудио/видео с YouTube и опциональным встроенным Xray-прокси.

> Дизайн: **Liquid Glass** (Jetpack Compose Material 3, полупрозрачные стеклянные карточки, AMOLED-режим, фоновый `Media3` плеер с обложками, синхронными текстами и виджетами).

---

## Возможности

- **Импорт плейлистов и медиатеки:**
  - **ВКонтакте** — публичные плейлисты и встроенный WebView-экстрактор (`web.api.vk.ru` + `al_audio.php` + скроллер).
  - **Яндекс Музыка** — публичные ссылки, токены OAuth (`FLAC` / `320k`), а также WebView-экстрактор с пакетной гидратацией `POST /tracks`.
  - **Spotify, Apple Music, SoundCloud, YouTube / YT Music, Deezer, Bandcamp**, текстовые списки (`Исполнитель - Трек`) и `.m3u` / `.m3u8`.
- **Умный поиск + качество + Shazam:**
  - Одновременный поиск по **ВК**, **Яндекс Музыке**, **SoundCloud**, **Deezer** и **YouTube** с отображением качества (`MP3 ~320k`, `Opus / M4A`, `Превью 30с` и др.) и статуса скачивания.
  - **Распознавание музыки (Shazam-совместимый отпечаток)** прямо в поиске (`AudioRecord` + `songprint` без сторонних ключей).
  - **YouTube аудио и видео:** вставка ссылки на YouTube открывает выбор качества аудио (`M4A`, `WebM Opus`) или видео (`MP4 360p..1080p`) со склейкой `H.264 + AAC` через системный `MediaExtractor` + `MediaMuxer` и сохранением видео в `Movies/TuneArk/`.
- **Восстановление и теги:**
  - Автопоиск студийных версий в SoundCloud/YouTube с фильтрацией каверов/ремиксов ([TrackMatcher.kt](app/src/main/java/com/savewave/app/healer/TrackMatcher.kt)).
  - Вшивание обложек, ID3/MP4/FLAC-тегов и LRC-текстов (`lrclib.net`) через `jaudiotagger`.
  - Два режима удаления: удалить только скачанный файл (вернуть в «Не скачаны») или удалить трек из списка.
- **Трансляция на Яндекс Станцию (без взлома и без Home Assistant):**
  - Поиск колонок по mDNS (`_yandexio._tcp` + `quasar.yandex.net/glagol/device_list`), локальное управление по **Glagol WSS (`:1961`)** с per-device SPKI pinning, встроенный HTTP/1.1 + `Range`-сервер внутри приложения для `MP3`/`M4A`/`FLAC`, и переключение Станции в Bluetooth A2DP одним тапом.
- **Плеер и виджеты:**
  - Фоновое воспроизведение (`Media3 ExoPlayer` + `MediaLibraryService`), **Android Auto** и режим **«В авто»** с автостартом по Bluetooth, 5-полосный эквалайзер + BassBoost, **ReplayGain**, пропуск тишины, кроссфейд, скорость `0.75x–1.5x`, таймер сна с плавным затуханием, «Стоп после трека», синхронные тексты с подстройкой `±0.5с` и 2 виджета рабочего стола.
- **Локальная медиатека, синхронизация и бэкапы:**
  - Импорт локальных MP3/M4A/FLAC с телефона, инкрементальное обновление плейлистов, удаление дублей, ручной редактор треков/тегов/ссылок, переносимый JSON-бэкап библиотеки (без секретов) локально и в WebDAV, строгий оффлайн-режим и загрузка только по Wi-Fi.
- **Экспорт, диагностика и обход блокировок:**
  - Экспорт в `Music/TuneArk/` + `.m3u8` + `.lrc`, загрузка в облако по **WebDAV**, встроенная диагностика сети/IP и проверка обновлений через GitHub Releases.
  - **Встроенный Xray SOCKS5 (`tunFd = 0`)** или внешний локальный прокси (`Happ / v2rayNG :10808`, `ByeByeDPI :1080`, `NekoBox :2080`) с автоподключением при недоступности площадок и прямым роутингом ВК/ЯМ.

---

## Быстрая сборка

### Требования
- JDK 17 (`H:\Android\jdk-17` или системный `JAVA_HOME`)
- Android SDK (`compileSdk 35`, `targetSdk 35`, `minSdk 26`)
- Gradle `8.10.2` (или локальный Gradle Wrapper)

### Подготовка библиотек и локальной конфигурации

1. Скачайте `libv2ray.aar` (`2dust/AndroidLibXrayLite`) в `app/libs/libv2ray.aar`:
   ```bash
   curl -L https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.12.11/libv2ray.aar -o app/libs/libv2ray.aar
   ```
   *(Неиспользуемые `*.dat` базы `geoip.dat`/`geosite.dat` автоматически исключаются при сборке в `app/build.gradle.kts`.)*

2. При необходимости укажите собственный JSON-источник Xray-подписки в `local.properties` (файл игнорируется Git):
   ```properties
   sdk.dir=C:\\Android\\Sdk
   vpn.subscriptionUrl=https://example.com/your-xray-json-sub
   vpn.fallbackUrl=
   ```
   Либо поместите начальный список профилей в `app/src/main/assets/vpn_seed.json` (образец: `vpn_seed.example.json`). Без этих файлов приложение собирается и работает с внешним прокси (`Happ` / `v2rayNG` / `ByeByeDPI`) или напрямую.

### Команды сборки и тестов

```powershell
$env:JAVA_HOME = 'H:\Android\jdk-17'
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
```

Готовый APK появится в `app/build/outputs/apk/debug/app-debug.apk`. Подробнее об устройстве модулей см. [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Сторонние компоненты и лицензии

- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (`GPL-3.0`)
- [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) / Xray-core (`MPL-2.0`)
- [songprint](https://github.com/hitenpatel/songprint) (`MIT`)
- [jaudiotagger](https://github.com/Adonai/jaudiotagger) (`LGPL-2.1`)
- AndroidX Media3, Compose, WorkManager, Security Crypto, OkHttp, Kotlinx Serialization
