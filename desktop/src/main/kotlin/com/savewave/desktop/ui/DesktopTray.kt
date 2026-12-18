package com.savewave.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import java.awt.EventQueue
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Composable
fun DesktopSystemTrayBridge(
    onToggleShow: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onExitApp: () -> Unit
) {
    val showLatest = rememberUpdatedState(onToggleShow)
    val playLatest = rememberUpdatedState(onTogglePlayPause)
    val nextLatest = rememberUpdatedState(onNext)
    val exitLatest = rememberUpdatedState(onExitApp)

    DisposableEffect(Unit) {
        val disposed = AtomicBoolean(false)
        val installedTray = AtomicReference<TrayIcon?>(null)
        val imgRef = AtomicReference<java.awt.Image?>(null)
        if (runCatching { SystemTray.isSupported() }.getOrDefault(false)) {
            EventQueue.invokeLater {
                if (disposed.get()) return@invokeLater
                runCatching {
                    val tray = SystemTray.getSystemTray()
                    val popup = PopupMenu().apply {
                        add(MenuItem("Показать / Скрыть окно").apply { addActionListener { showLatest.value() } })
                        addSeparator()
                        add(MenuItem("Пауза / Воспроизвести").apply { addActionListener { playLatest.value() } })
                        add(MenuItem("Следующий трек").apply { addActionListener { nextLatest.value() } })
                        addSeparator()
                        add(MenuItem("Выход из TuneArk").apply { addActionListener { exitLatest.value() } })
                    }
                    val iconImg = DesktopWindowChrome.createBrandIconBufferedImage(32)
                    if (disposed.get()) {
                        runCatching { iconImg.flush() }
                        return@invokeLater
                    }
                    val trayIcon = TrayIcon(iconImg, "TuneArk", popup).apply {
                        isImageAutoSize = true
                        addMouseListener(object : MouseAdapter() {
                            override fun mouseClicked(e: MouseEvent?) {
                                if (e?.button == MouseEvent.BUTTON1 && e.clickCount >= 2) {
                                    showLatest.value()
                                }
                            }
                        })
                    }
                    tray.add(trayIcon)
                    if (disposed.get()) {
                        runCatching { tray.remove(trayIcon) }
                        runCatching { iconImg.flush() }
                    } else {
                        imgRef.set(iconImg)
                        installedTray.set(trayIcon)
                    }
                }
            }
        }
        onDispose {
            disposed.set(true)
            EventQueue.invokeLater {
                installedTray.getAndSet(null)?.let { ti -> runCatching { SystemTray.getSystemTray().remove(ti) } }
                imgRef.getAndSet(null)?.let { im -> runCatching { im.flush() } }
            }
        }
    }
}
