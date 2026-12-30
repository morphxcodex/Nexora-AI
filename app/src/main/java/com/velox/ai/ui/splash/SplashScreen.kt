package com.velox.ai.ui.splash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velox.ai.R
import com.velox.ai.ui.theme.VeloxTheme
import kotlinx.coroutines.delay

/**
 * Minimalist animated logo reveal on the ambient brand background: the particle orb scales in,
 * the gradient wordmark cascades letter by letter, the tagline fades, then hands over to the
 * Home dashboard (~2.9 s).
 */
@Composable
fun SplashScreen(onFinished: () -> Unit) {
    val ext = VeloxTheme.extended
    val base = MaterialTheme.colorScheme.background
    var logoIn by remember { mutableStateOf(false) }
    var taglineIn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(80)
        logoIn = true
        delay(1500)
        taglineIn = true
        delay(1100)
        onFinished()
    }
    val logoScale by animateFloatAsState(
        if (logoIn) 1f else 0.4f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "logoScale",
    )
    val logoAlpha by animateFloatAsState(if (logoIn) 1f else 0f, tween(900), label = "logoAlpha")

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(ext.glowA.copy(alpha = if (ext.dark) 0.35f else 0.85f), base),
                    radius = 1100f,
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(id = R.drawable.nexora_ai_logo),
                contentDescription = "NEXORA AI logo",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(280.dp)
                    .graphicsLayer { scaleX = logoScale; scaleY = logoScale; alpha = logoAlpha },
            )
            AnimatedVisibility(visible = taglineIn, enter = fadeIn(tween(600)) + expandVertically(tween(600))) {
                Text(
                    "Autonomous · Private · Yours",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun SplashLetter(ch: Char, delayMs: Long, style: TextStyle) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(delayMs); visible = true }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(420), label = "letterAlpha")
    val ty by animateDpAsState(if (visible) 0.dp else 16.dp, spring(dampingRatio = 0.75f), label = "letterTy")
    Text(
        ch.toString(),
        style = style,
        modifier = Modifier.graphicsLayer { this.alpha = alpha; translationY = ty.toPx() },
    )
}
