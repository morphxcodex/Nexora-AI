package com.velox.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import com.velox.ai.ui.theme.Obsidian
import com.velox.ai.ui.theme.VeloxTheme

/**
 * Liquid-glass card.
 *
 * Light theme: translucent white that thins towards the bottom, a white rim with a faint violet
 * tint, a bright specular highlight along the top edge, a soft lavender "refraction" blob in the
 * top-left corner and a violet-tinted shadow. Dark theme: translucent obsidian with a violet rim
 * and the same highlight cues at lower intensity.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    glow: Boolean = true,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(cornerRadius)

    val fill = if (ext.dark) {
        Brush.horizontalGradient(listOf(ext.glass.copy(alpha = 0.94f), ext.glassAlt.copy(alpha = 0.94f)))
    } else {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.94f),
                ext.glassAlt.copy(alpha = 0.78f),
                Color.White.copy(alpha = 0.72f),
            ),
        )
    }
    val border = if (ext.dark) {
        Brush.linearGradient(listOf(ext.accent.copy(alpha = 0.55f), ext.accentAlt.copy(alpha = 0.35f), scheme.outline.copy(alpha = 0.3f)))
    } else {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.98f), ext.accentAlt.copy(alpha = 0.16f), Color.White.copy(alpha = 0.70f)))
    }
    val highlightAlpha = if (ext.dark) 0.10f else 0.95f
    val elevation = if (ext.dark) (if (glow) 14.dp else 4.dp) else (if (glow) 22.dp else 10.dp)
    val ambient = if (ext.dark) ext.accent.copy(alpha = 0.22f) else ext.glowA.copy(alpha = 0.55f)
    val spot = if (ext.dark) ext.accentAlt.copy(alpha = 0.35f) else ext.accentAlt.copy(alpha = 0.12f)

    Column(
        modifier = modifier
            .shadow(elevation, shape = shape, ambientColor = ambient, spotColor = spot)
            .clip(shape)
            .background(fill)
            .drawBehind {
                val r = cornerRadius.toPx()
                // soft lavender refraction blob (top-left) – gives the surface a "liquid" depth
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(ext.glowA.copy(alpha = if (ext.dark) 0.10f else 0.55f), Color.Transparent),
                        center = Offset(size.width * 0.12f, size.height * 0.05f),
                        radius = size.width * 0.75f,
                    ),
                    radius = size.width,
                    center = Offset(size.width * 0.12f, size.height * 0.05f),
                )
                // gradient rim
                drawRoundRect(brush = border, cornerRadius = CornerRadius(r), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
                // specular highlight along the top edge (the "glass" cue)
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = highlightAlpha), Color.Transparent),
                        startX = r, endX = size.width - r,
                    ),
                    start = Offset(r, 0.75.dp.toPx()),
                    end = Offset(size.width - r, 0.75.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                )
                // second, thinner highlight slightly lower – reads as a bevel
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = highlightAlpha * 0.35f), Color.Transparent),
                        startX = r * 1.5f, endX = size.width - r * 1.5f,
                    ),
                    start = Offset(r * 1.5f, 2.5.dp.toPx()),
                    end = Offset(size.width - r * 1.5f, 2.5.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )
            }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Primary call-to-action: brand gradient pill with spring press feedback.
 */
@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    height: Dp = 56.dp,
    destructive: Boolean = false,
) {
    val ext = VeloxTheme.extended
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.97f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "pressScale",
    )
    val brush = if (destructive) {
        Brush.linearGradient(listOf(ext.rose, Color(0xFFFF7A90)))
    } else {
        Brush.linearGradient(listOf(ext.gradientButtonStart, ext.gradientButtonEnd))
    }
    val foreground = if (destructive) Color.White else if (ext.dark) Obsidian else Color.White
    val shape = RoundedCornerShape(height / 2)
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(height)
            .shadow(if (ext.dark) 18.dp else 12.dp, shape, spotColor = ext.accent.copy(alpha = if (ext.dark) 0.55f else 0.25f), ambientColor = ext.accentAlt.copy(alpha = 0.30f))
            .clip(shape)
            .background(brush)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled && !loading, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                loading -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = foreground)
                icon != null -> Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(20.dp))
            }
            Text(text, color = foreground, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Glass icon button – rounded square by default (header buttons), circle when asked. */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    shape: Shape = RoundedCornerShape(16.dp),
    active: Boolean = false,
    activeTint: Color = VeloxTheme.extended.accent,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.93f else 1f, spring(dampingRatio = 0.6f), label = "iconPress")
    val fill = if (active) {
        Brush.linearGradient(listOf(activeTint.copy(alpha = 0.32f), ext.accentAlt.copy(alpha = 0.32f)))
    } else if (ext.dark) {
        Brush.linearGradient(listOf(ext.glass.copy(alpha = 0.95f), ext.glassAlt.copy(alpha = 0.95f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.92f), ext.glassAlt.copy(alpha = 0.75f)))
    }
    val rim = if (active) activeTint.copy(alpha = 0.7f) else if (ext.dark) ext.accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.9f)
    // Computed outside drawBehind: inside it `size` resolves to DrawScope.size, not the Dp parameter.
    val rimCornerRadius = size * 0.3f
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(if (ext.dark) (if (active) 16.dp else 6.dp) else (if (active) 14.dp else 8.dp), shape, spotColor = activeTint.copy(alpha = if (ext.dark) 0.6f else 0.0f), ambientColor = ext.glowA.copy(alpha = if (ext.dark) 0f else 0.5f))
            .clip(shape)
            .background(fill)
            .drawBehind {
                drawRoundRect(color = rim, cornerRadius = CornerRadius(rimCornerRadius.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
            }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = if (active) activeTint else scheme.onSurfaceVariant, modifier = Modifier.size(size * 0.42f))
    }
}

/** Granted (emerald) / Required (amber) badge used across the permission dashboard. */
@Composable
fun StatusBadge(granted: Boolean, grantedText: String = "Granted", requiredText: String = "Required") {
    val ext = VeloxTheme.extended
    val color = if (granted) ext.emerald else ext.amber
    Surface(
        color = color.copy(alpha = 0.14f),
        contentColor = color,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f)),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(7.dp)) { drawCircle(color) }
            Spacer(Modifier.width(6.dp))
            Text(if (granted) grantedText else requiredText, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Small pill used for quick actions / routines / selectable chips. */
@Composable
fun GlassChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, selected: Boolean = false) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        if (selected) ext.accentAlt.copy(alpha = 0.18f) else if (ext.dark) scheme.surface.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.85f),
        label = "chipBg",
    )
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = bg,
        border = BorderStroke(1.dp, if (selected) ext.accentAlt.copy(alpha = 0.7f) else if (ext.dark) ext.accent.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.9f)),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selected) Icon(Icons.Rounded.Check, null, tint = ext.accentAlt, modifier = Modifier.size(14.dp))
            icon?.let { Icon(it, null, tint = ext.accent, modifier = Modifier.size(14.dp)) }
            Text(text, style = MaterialTheme.typography.labelMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Material switch with brand colours. */
@Composable
fun VeloxSwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onCheckedChange: (Boolean) -> Unit) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = ext.accentAlt.copy(alpha = 0.9f),
            checkedThumbColor = if (ext.dark) Obsidian else Color.White,
            checkedBorderColor = Color.Transparent,
            uncheckedTrackColor = scheme.outline,
            uncheckedThumbColor = scheme.onSurfaceVariant,
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

/** Material slider with brand colours. */
@Composable
fun VeloxSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = SliderDefaults.colors(
            thumbColor = ext.accentAlt,
            activeTrackColor = ext.accentAlt,
            inactiveTrackColor = scheme.outline,
        ),
    )
}

/** Slider with a label and a live value readout; commits only when the drag ends. */
@Composable
fun LabeledSlider(
    label: String,
    initial: Float,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    valueLabel: (Float) -> String = { String.format(java.util.Locale.US, "%.2f", it) },
    onCommit: (Float) -> Unit,
) {
    val ext = VeloxTheme.extended
    var value by remember(initial) { mutableStateOf(initial) }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            Text(valueLabel(value), style = MaterialTheme.typography.labelMedium, color = ext.accentAlt, fontWeight = FontWeight.SemiBold)
        }
        VeloxSlider(value = value, onValueChange = { value = it }, valueRange = range, steps = steps, onValueChangeFinished = { onCommit(value) })
    }
}

/** Outlined text field styled for the glass UI; supports a masked (API key) mode. */
@Composable
fun VeloxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: String? = null,
    isSecret: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        leadingIcon = leadingIcon?.let { { Icon(it, null, tint = ext.accentAlt.copy(alpha = 0.9f)) } },
        trailingIcon = if (isSecret) {
            {
                IconButton(onClick = { visible = !visible }) {
                    Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (visible) "Hide" else "Show")
                }
            }
        } else null,
        visualTransformation = if (isSecret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (isSecret) KeyboardType.Password else keyboardType),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = ext.accentAlt,
            unfocusedBorderColor = scheme.outline,
            focusedLabelColor = ext.accentAlt,
            cursorColor = ext.accentAlt,
            focusedTextColor = scheme.onSurface,
            unfocusedTextColor = scheme.onSurface,
            focusedContainerColor = if (ext.dark) Color.Transparent else Color.White.copy(alpha = 0.55f),
            unfocusedContainerColor = if (ext.dark) Color.Transparent else Color.White.copy(alpha = 0.40f),
            focusedLeadingIconColor = ext.accentAlt,
            focusedTrailingIconColor = scheme.onSurfaceVariant,
        ),
    )
}

/** Segmented control (Dark / Light / System, Bangla / English…). */
@Composable
fun <T> VeloxSegmented(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (ext.dark) ext.glassAlt.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.5f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val bg by animateColorAsState(if (isSelected) ext.accentAlt else Color.Transparent, label = "segmentBg")
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(bg)
                    .clickable { onSelect(value) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) Color.White else scheme.onSurfaceVariant,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Custom dropdown (no experimental Material APIs) with a glass field-like trigger. */
@Composable
fun <T> VeloxDropdown(
    label: String,
    value: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    isSelected: (T) -> Boolean = { optionLabel(it) == value },
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        Box {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (ext.dark) Color.Transparent else Color.White.copy(alpha = 0.55f))
                    .drawBehind {
                        drawRoundRect(
                            color = if (expanded) ext.accentAlt else scheme.outline,
                            cornerRadius = CornerRadius(14.dp.toPx()),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = if (expanded) 2.dp.toPx() else 1.dp.toPx()),
                        )
                    }
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = if (expanded) ext.accentAlt else scheme.onSurfaceVariant)
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(value, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Rounded.ArrowDropDown, null, tint = scheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(optionLabel(option), style = MaterialTheme.typography.bodyMedium) },
                        onClick = { onSelect(option); expanded = false },
                        trailingIcon = if (isSelected(option)) ({ Icon(Icons.Rounded.Check, null, tint = ext.accentAlt) }) else null,
                    )
                }
            }
        }
        if (supportingText != null) {
            Text(supportingText, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 6.dp))
        }
    }
}

/** Section title inside cards. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = VeloxTheme.extended.accentAlt, fontWeight = FontWeight.SemiBold, modifier = modifier)
}

/** Small pulsing "live" dot. */
@Composable
fun PulsingDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    Canvas(modifier.size(size)) { drawCircle(color.copy(alpha = alpha)) }
}

/**
 * Row with a label on the left and a control (switch / value / chip) on the right.
 * the control may take at most 58 % of the row – a wide control (a segmented switch, a long
 * chip row) used to squeeze the title into a one-character-wide column, which broke the page.
 */
@Composable
fun SettingRow(title: String, subtitle: String? = null, modifier: Modifier = Modifier, trailing: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.layout { measurable, constraints ->
                val cap = (constraints.maxWidth * TRAILING_MAX_FRACTION).toInt().coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = cap))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
        ) { trailing() }
    }
}

private const val TRAILING_MAX_FRACTION = 0.58f
