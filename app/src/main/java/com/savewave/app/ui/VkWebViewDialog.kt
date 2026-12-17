package com.savewave.app.ui

import androidx.compose.runtime.Composable
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter

@Composable
fun VkWebViewImportDialog(
    onDismiss: () -> Unit,
    onExtractedJson: (String, String) -> Unit
) {
    AuthWebViewImportDialog(
        hintLoggedOut = "Войдите в ВК и нажмите «Забрать треки»",
        hintLoggedIn = "Авторизован в ВК — нажмите «Забрать треки»",
        libraryButtonLabel = "Музыка",
        extractingText = "Собираем треки ВК (с обложками и API)…",
        loginEntryUrl = VkPlaylistImporter.LOGIN_ENTRY_URL,
        libraryUrl = VkPlaylistImporter.AUDIO_LIBRARY_URL,
        cookieHosts = listOf("https://vk.com", "https://m.vk.com", "https://id.vk.com", "https://vk.ru", "https://m.vk.ru"),
        hasAuthCookie = VkPlaylistImporter::hasVkAuthCookie,
        isAllowedHost = VkPlaylistImporter::isAllowedVkHost,
        blockedSchemeHint = "Вход через приложение ВК заблокирован — введите телефон или пароль здесь.",
        onPageFinishedJs = { url, _ ->
            if (url?.contains("id.vk.", ignoreCase = true) == true) VkPlaylistImporter.WEBVIEW_DISMISS_ONETAP_JS else null
        },
        startExtractJs = VkPlaylistImporter.WEBVIEW_START_EXTRACT_JS,
        pollExtractJs = VkPlaylistImporter.WEBVIEW_POLL_EXTRACT_JS,
        onDismiss = onDismiss,
        onExtractedJson = { raw -> onExtractedJson(raw, "") },
        onExtractedWithCookie = onExtractedJson
    )
}

@Composable
fun YmWebViewImportDialog(
    onDismiss: () -> Unit,
    onExtractedJson: (String, String) -> Unit
) {
    AuthWebViewImportDialog(
        hintLoggedOut = "Войдите в Яндекс и откройте «Коллекция» или плейлист",
        hintLoggedIn = "Авторизован в ЯМ — откройте «Коллекция»/плейлист и нажмите «Забрать треки»",
        libraryButtonLabel = "Коллекция",
        extractingText = "Собираем треки Яндекс Музыки (с обложками и ID)…",
        loginEntryUrl = YandexMusicImporter.LOGIN_ENTRY_URL,
        libraryUrl = YandexMusicImporter.LIBRARY_URL,
        cookieHosts = YandexMusicImporter.YM_COOKIE_HOSTS,
        hasAuthCookie = YandexMusicImporter::hasYmAuthCookie,
        isAllowedHost = YandexMusicImporter::isAllowedYmHost,
        blockedSchemeHint = null,
        onPageFinishedJs = { url, loggedIn ->
            if (loggedIn && url?.contains("music.yandex.", ignoreCase = true) == true) {
                YandexMusicImporter.WEBVIEW_YM_HOOK_JS
            } else null
        },
        startExtractJs = YandexMusicImporter.WEBVIEW_YM_EXTRACT_JS,
        pollExtractJs = YandexMusicImporter.WEBVIEW_YM_POLL_JS,
        onDismiss = onDismiss,
        onExtractedJson = { raw -> onExtractedJson(raw, "") },
        onExtractedWithCookie = onExtractedJson
    )
}
