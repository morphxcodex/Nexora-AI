package com.velox.ai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.velox.ai.ui.theme.VeloxTheme

/**
 * Ambient backdrop shared by every screen.
 *
 * Light ("purple & white") mode: a near-white base that fades to pure white towards the bottom,
 * with two soft lavender glows (top-left and right) and a restrained violet glow bottom-left –
 * enough colour for the frosted cards to blur against, while the page still reads as white.
 * Dark mode: obsidian base with deep violet glows kept subtle.
 *
 * @param intensity multiplier (0..1) to calm the glows on dense screens such as Settings.
 */
@Composable
fun VeloxBackground(modifier: Modifier = Modifier, intensity: Float = 1f) {
    val ext = VeloxTheme.extended
    val base = MaterialTheme.colorScheme.background
    val k = intensity.coerceIn(0f, 1f)
    Box(modifier.fillMaxSize().background(base)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (!ext.dark) {
                // white wash towards the bottom keeps the page airy
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.9f * k)),
                        startY = h * 0.25f, endY = h,
                    ),
                )
            }
            val a = if (ext.dark) 0.30f else 0.80f
            // top-left lavender
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ext.glowA.copy(alpha = a * k), Color.Transparent),
                    center = Offset(w * 0.10f, h * 0.05f),
                    radius = w * 0.95f,
                ),
                radius = w,
                center = Offset(w * 0.10f, h * 0.05f),
            )
            // right-middle lilac
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ext.glowB.copy(alpha = a * 0.9f * k), Color.Transparent),
                    center = Offset(w * 1.02f, h * 0.40f),
                    radius = w * 0.85f,
                ),
                radius = w,
                center = Offset(w * 1.02f, h * 0.40f),
            )
            // bottom violet accent
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ext.accentAlt.copy(alpha = (if (ext.dark) 0.22f else 0.13f) * k), Color.Transparent),
                    center = Offset(w * 0.18f, h * 1.02f),
                    radius = w * 0.9f,
                ),
                radius = w,
                center = Offset(w * 0.18f, h * 1.02f),
            )
        }
    }
}
