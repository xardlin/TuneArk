package com.savewave.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.io.File
import java.net.URI
import javax.swing.RootPaneContainer

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DesktopTooltip(
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val pal = LocalDesktopPalette.current
    val shape = RoundedCornerShape(8.dp)
    TooltipArea(
        tooltip = {
            Box(
                modifier = Modifier
                    .shadow(6.dp, shape)
                    .clip(shape)
                    .background(pal.colorScheme.surface.copy(alpha = 0.96f))
                    .border(0.8.dp, pal.cardBorder, shape)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelSmall,
                    color = pal.colorScheme.onSurface
                )
            }
        },
        delayMillis = 320,
        tooltipPlacement = TooltipPlacement.CursorPoint(
            alignment = Alignment.TopCenter,
            offset = DpOffset(0.dp, (-10).dp)
        ),
        modifier = modifier,
        content = content
    )
}

/**
 * Attaches an AWT DropTarget to the Compose Desktop window's contentPane.
 * Extracts File lists strictly on the EDT before dropComplete(true), then invokes [onFilesDropped].
 */
@Composable
fun InstallDesktopFileDropTarget(
    window: Window,
    onDraggingChanged: (Boolean) -> Unit,
    onFilesDropped: (List<File>) -> Unit
) {
    DisposableEffect(window) {
        val targetComponent = (window as? RootPaneContainer)?.contentPane ?: window
        val prevDropTarget = targetComponent.dropTarget
        val uriListFlavor = runCatching { DataFlavor("text/uri-list;class=java.lang.String") }.getOrNull()

        val listener = object : DropTargetAdapter() {
            private fun supportsFiles(flavors: Array<DataFlavor>): Boolean =
                flavors.any { it.isFlavorJavaFileListType || (uriListFlavor != null && it.equals(uriListFlavor)) }

            override fun dragEnter(dtde: DropTargetDragEvent) {
                if (supportsFiles(dtde.currentDataFlavors)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY)
                    onDraggingChanged(true)
                } else {
                    dtde.rejectDrag()
                }
            }

            override fun dragOver(dtde: DropTargetDragEvent) {
                if (supportsFiles(dtde.currentDataFlavors)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY)
                } else {
                    dtde.rejectDrag()
                }
            }

            override fun dragExit(dte: DropTargetEvent) {
                onDraggingChanged(false)
            }

            override fun drop(dtde: DropTargetDropEvent) {
                onDraggingChanged(false)
                val extracted = mutableListOf<File>()
                var accepted = false
                try {
                    val tr = dtde.transferable
                    when {
                        tr.isDataFlavorSupported(DataFlavor.javaFileListFlavor) -> {
                            dtde.acceptDrop(DnDConstants.ACTION_COPY)
                            accepted = true
                            @Suppress("UNCHECKED_CAST")
                            val raw = tr.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>
                            raw?.mapNotNull { it as? File }?.forEach { extracted += it }
                        }
                        uriListFlavor != null && tr.isDataFlavorSupported(uriListFlavor) -> {
                            dtde.acceptDrop(DnDConstants.ACTION_COPY)
                            accepted = true
                            val raw = tr.getTransferData(uriListFlavor) as? String
                            raw?.lines().orEmpty()
                                .map { it.trim() }
                                .filter { it.isNotBlank() && !it.startsWith("#") }
                                .forEach { line ->
                                    runCatching { File(URI(line)) }.getOrNull()?.let { extracted += it }
                                }
                        }
                        else -> dtde.rejectDrop()
                    }
                } catch (_: Throwable) {
                } finally {
                    if (accepted) {
                        runCatching { dtde.dropComplete(extracted.isNotEmpty()) }
                    }
                }
                if (extracted.isNotEmpty()) {
                    onFilesDropped(extracted.toList())
                }
            }
        }

        val dt = DropTarget(targetComponent, DnDConstants.ACTION_COPY, listener, true)
        targetComponent.dropTarget = dt

        onDispose {
            runCatching { dt.removeDropTargetListener(listener) }
            runCatching { targetComponent.dropTarget = prevDropTarget }
            onDraggingChanged(false)
        }
    }
}
