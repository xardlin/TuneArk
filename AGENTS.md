# TuneArk — Standalone Android Project Guide

TuneArk — автономное Android-приложение (Kotlin, Jetpack Compose, Material 3, Media3) для офлайн-музыки, импорта и восстановления треков и трансляции на Яндекс Станцию по локальному протоколу Glagol.

## Сборка и проверка

Требуется **JDK 17** (`JAVA_HOME`) и Android SDK (`compileSdk 35`, `minSdk 26`).

```powershell
# Пример для Windows-машины (укажите путь к вашему JDK 17):
$env:JAVA_HOME = 'H:\Android\jdk-17'
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
```

После прогона тестов проверяйте `app/build/test-results/testDebugUnitTest/TEST-com.savewave.app.SaveWaveCoreTest.xml` (должно быть 0 failures, 0 errors, 0 skipped).

## Жёсткие инварианты

- **Не менять `applicationId`** (`com.savewave.app`) — иначе сломается обновление поверх установленной версии и потеряется медиатека на устройствах пользователей.
- **Секреты и бинарные локальные файлы только вне Git:** `local.properties`, `keystore.properties`, `*.jks`, `*.keystore`, `app/libs/*.aar`, `app/src/main/assets/vpn_seed.json`. Перед каждым коммитом проверять `git grep` на утечки URL подписок/ключей.
- **Релизы:** увеличивать `versionCode` и `versionName` в `app/build.gradle.kts`, сохранять совместимость подписи APK и прикладывать `.apk` в GitHub Release.
