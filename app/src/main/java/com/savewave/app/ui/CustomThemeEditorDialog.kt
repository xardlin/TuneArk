package com.savewave.app.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.CustomThemeBase
import com.savewave.app.model.CustomThemeConfig

private val CURATED_PICK_COLORS = listOf(
    0xFF0A1024.toInt(),
    0xFF160B1E.toInt(),
    0xFF061A14.toInt(),
    0xFF67E8F9.toInt(),
    0xFF60A5FA.toInt(),
    0xFFA78BFA.toInt(),
    0xFFF472B6.toInt(),
    0xFF4ADE80.toInt(),
    0xFFFDBA74.toInt(),
    0xFFF87171.toInt(),
    0xFFFACC15.toInt(),
    0xFFEBF2FF.toInt()
)

@Composable
fun CustomThemeEditorDialog(
    initial: CustomThemeConfig,
    onDismiss: () -> Unit,
    onApply: (CustomThemeConfig) -> Unit
) {
    var cfg by remember(initial) { mutableStateOf(initial.sanitized()) }
    var targetSlot by remember { mutableIntStateOf(1) } // 0 = bg, 1 = primary, 2 = secondary/glow

    val activeArgb = when (targetSlot) {
        0 -> cfg.backgroundArgb
        1 -> cfg.primaryArgb
        else -> cfg.glowArgb
    }
    val updateSlotColor: (Int) -> Unit = { newArgb ->
        cfg = when (targetSlot) {
            0 -> cfg.copy(backgroundArgb = newArgb)
            1 -> cfg.copy(primaryArgb = newArgb)
            else -> cfg.copy(glowArgb = newArgb, secondaryArgb = newArgb)
        }.sanitized()
    }
    val hsv = remember(activeArgb) {
        FloatArray(3).also { AndroidColor.colorToHSV(activeArgb, it) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Конструктор своей темы") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CustomThemeBase.entries.forEach { b ->
                        CompactGlassChip(
                            label = b.label,
                            selected = cfg.base == b,
                            onClick = { cfg = cfg.copy(base = b) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Фон", "Акцент", "Свечение").forEachIndexed { idx, label ->
                        CompactGlassChip(
                            label = label,
                            selected = targetSlot == idx,
                            onClick = { targetSlot = idx },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CURATED_PICK_COLORS.forEach { swatchArgb ->
                        val isSel = (activeArgb and 0x00FFFFFF) == (swatchArgb and 0x00FFFFFF)
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(swatchArgb))
                                .border(
                                    width = if (isSel) 2.5.dp else 1.dp,
                                    color = if (isSel) Color.White else Color.White.copy(alpha = 0.35f),
                                    shape = CircleShape
                                )
                                .clickable { updateSlotColor(swatchArgb) }
                        )
                    }
                }

                Text("Оттенок", style = MaterialTheme.typography.labelSmall)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Red, Color.Yellow, Color.Green,
                                    Color.Cyan, Color.Blue, Color.Magenta, Color.Red
                                )
                            )
                        )
                )
                Slider(
                    value = hsv[0].coerceIn(0f, 360f),
                    onValueChange = { hue ->
                        updateSlotColor(AndroidColor.HSVToColor(floatArrayOf(hue, hsv[1].coerceAtLeast(0.25f), hsv[2].coerceAtLeast(0.15f))))
                    },
                    valueRange = 0f..360f
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Насыщенность ${(hsv[1] * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = hsv[1].coerceIn(0f, 1f),
                            onValueChange = { sat ->
                                updateSlotColor(AndroidColor.HSVToColor(floatArrayOf(hsv[0], sat, hsv[2])))
                            },
                            valueRange = 0f..1f
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Яркость ${(hsv[2] * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = hsv[2].coerceIn(0.04f, 1f),
                            onValueChange = { v ->
                                updateSlotColor(AndroidColor.HSVToColor(floatArrayOf(hsv[0], hsv[1], v)))
                            },
                            valueRange = 0.04f..1f
                        )
                    }
                }
                Text("Прозрачность стекла: ${(cfg.cardOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = cfg.cardOpacity,
                    onValueChange = { op -> cfg = cfg.copy(cardOpacity = op).sanitized() },
                    valueRange = 0.15f..0.92f
                )
                Text("Яркость свечения: ${(cfg.glowIntensity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = cfg.glowIntensity,
                    onValueChange = { gl -> cfg = cfg.copy(glowIntensity = gl).sanitized() },
                    valueRange = 0f..1.5f
                )
                Text("Предпросмотр", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LiquidGlassTheme(themeId = AppThemeId.CUSTOM, customTheme = cfg) {
                    val pal = LocalLiquidPalette.current
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Brush.verticalGradient(pal.backdrop))
                            .border(1.dp, Brush.linearGradient(pal.cardBorder), RoundedCornerShape(16.dp))
                            .padding(10.dp)
                    ) {
                        GlassCard(cornerRadius = 14.dp, highlight = true, contentPadding = 10.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = pal.accent)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Плейлист дня", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                    Text("Wildways — Мрак", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(Icons.Default.Favorite, contentDescription = null, tint = pal.accent, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onApply(cfg.sanitized()) }) {
                Text("Применить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
