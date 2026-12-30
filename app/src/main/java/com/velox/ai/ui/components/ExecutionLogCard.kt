package com.velox.ai.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.velox.ai.service.StepStatus
import com.velox.ai.service.ExecutionStep
import com.velox.ai.ui.theme.VeloxTheme

/**
 * Step-by-step agent execution log ("Opening Messenger → Searching Arafat → Sending").
 * Live-updating: a thin gradient progress bar fills as steps complete, running steps show a
 * spinner, finished ones a check that pops in with a spring, failures a red mark. New steps
 * slide in from below.
 */
@Composable
fun ExecutionLogCard(
    steps: List<ExecutionStep>,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    title: String = "Agent execution",
) {
    val ext = VeloxTheme.extended
    val visible = if (compact) steps.takeLast(4) else steps.takeLast(24)
    val done = steps.count { it.status == StepStatus.DONE }
    val progress by animateFloatAsState(
        targetValue = if (steps.isEmpty()) 0f else done.toFloat() / steps.size,
        animationSpec = tween(450),
        label = "execProgress",
    )
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        glow = false,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(26.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(ext.gradientButtonStart, ext.gradientButtonEnd))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
            Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.weight(1f))
            Text("$done/${steps.size}", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
        // progress bar
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(ext.accentAlt.copy(alpha = if (ext.dark) 0.25f else 0.10f))) {
            Box(
                Modifier
                    .fillMaxWidth(progress)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Brush.horizontalGradient(listOf(ext.gradientButtonStart, ext.gradientButtonEnd))),
            )
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            visible.forEach { step ->
                var appeared by remember(step) { mutableStateOf(false) }
                LaunchedEffect(step) { appeared = true }
                val t by animateFloatAsState(if (appeared) 1f else 0f, tween(320, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "stepIn")
                Box(Modifier.graphicsLayer { alpha = t; translationY = (1f - t) * 10.dp.toPx() }) {
                    StepRow(step)
                }
            }
            if (compact && steps.size > visible.size) {
                Text("+${steps.size - visible.size} earlier steps — see Chat", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
            }
        }
    }
}

@Composable
fun StepRow(step: ExecutionStep, modifier: Modifier = Modifier) {
    val ext = VeloxTheme.extended
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (step.status) {
                StepStatus.RUNNING -> CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 1.75.dp, color = ext.accent)
                StepStatus.DONE -> PopIn { Icon(Icons.Rounded.CheckCircle, "done", tint = ext.emerald, modifier = Modifier.size(18.dp)) }
                StepStatus.FAILED -> PopIn { Icon(Icons.Rounded.Error, "failed", tint = ext.rose, modifier = Modifier.size(18.dp)) }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(step.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            if (step.detail.isNotBlank()) {
                Text(
                    step.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (step.status == StepStatus.FAILED) ext.rose.copy(alpha = 0.9f) else ext.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Springs its content in from 0 to 1 each time it appears (check / error marks of a finished step). */
@Composable
private fun PopIn(content: @Composable () -> Unit) {
    val scale = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessMediumLow))
    }
    Box(Modifier.graphicsLayer { val k = 0.4f + 0.6f * scale.value; scaleX = k; scaleY = k }) { content() }
}

/** Three dots that pulse while waiting for the model. */
@Composable
fun ThinkingDots(modifier: Modifier = Modifier, color: Color = VeloxTheme.extended.accent) {
    val transition = rememberInfiniteTransition(label = "dots")
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(600, delayMillis = i * 160), RepeatMode.Reverse),
                label = "dot$i",
            )
            Box(Modifier.size(7.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
        }
    }
}
