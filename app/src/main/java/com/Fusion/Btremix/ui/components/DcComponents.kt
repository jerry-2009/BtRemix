package com.Fusion.Btremix.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import com.Fusion.Btremix.ui.theme.DcMotion
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import com.Fusion.Btremix.ui.theme.ExpressiveShapeKind
import com.Fusion.Btremix.ui.theme.rememberExpressiveMorphShape
import com.Fusion.Btremix.ui.theme.statusColors
import kotlinx.coroutines.launch

/**
 * Material 3 Expressive card: one large-radius, tonal-filled block with elastic press scale and
 * corner-radius morphing when clickable.
 *
 * The fill is passed to `Surface` itself (never `Color.Transparent`) so `contentColorFor()`
 * resolves a readable foreground color in both light and dark modes.
 */
@Composable
fun DcCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentPadding: PaddingValues = PaddingValues(DcSpacing.md),
    content: @Composable () -> Unit,
) {
    val animatedColor by animateColorAsState(
        targetValue = containerColor,
        animationSpec = DcMotion.colorEffects,
        label = "dc-card-color",
    )
    val body: @Composable () -> Unit = { Box(Modifier.padding(contentPadding)) { content() } }
    if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        val pressed by interactionSource.collectIsPressedAsState()
        val scale = animateFloatAsState(
            targetValue = if (pressed) 0.975f else 1f,
            animationSpec = DcMotion.fastSpatial,
            label = "dc-card-scale",
        )
        val corner by animateDpAsState(
            targetValue = if (pressed) 18.dp else 28.dp,
            animationSpec = DcMotion.fastSpatialDp,
            label = "dc-card-corner",
        )
        Surface(
            onClick = onClick,
            modifier = modifier.graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
            shape = RoundedCornerShape(corner),
            color = animatedColor,
            interactionSource = interactionSource,
        ) { body() }
    } else {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            color = animatedColor,
        ) { body() }
    }
}

/** `titleMedium` heading with optional trailing content; owns the top gap so screens stay tidy. */
@Composable
fun DcSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = DcSpacing.lg, bottom = DcSpacing.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        trailing?.invoke()
    }
}

/**
 * Big number + caption tile used by the Home stats row.
 *
 * Supports optional [icon], [supportingText], animated vertical odometer transitions on [value],
 * and elastic press scale + corner morphing when clickable.
 */
@Composable
fun DcStatTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    icon: ImageVector? = null,
    supportingText: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val animatedContainer by animateColorAsState(
        targetValue = containerColor,
        animationSpec = DcMotion.colorEffects,
        label = "dc-stat-color",
    )
    val onContainer = contentColorFor(containerColor).takeOrElse { MaterialTheme.colorScheme.onSurface }
    val content: @Composable () -> Unit = {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = DcSpacing.md, horizontal = DcSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            if (icon != null) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(onContainer.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = onContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    val enter = slideInVertically(DcMotion.spatialIntOffset) { height -> height / 2 } +
                        fadeIn(DcMotion.defaultEffects)
                    val exit = slideOutVertically(DcMotion.spatialIntOffset) { height -> -height / 2 } +
                        fadeOut(DcMotion.defaultEffects)
                    enter togetherWith exit
                },
                label = "dc-stat-value",
            ) { displayValue ->
                Text(displayValue, style = MaterialTheme.typography.headlineMedium, color = onContainer)
            }
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = onContainer.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (supportingText != null) {
                Text(
                    supportingText,
                    style = MaterialTheme.typography.labelSmall,
                    color = onContainer.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        val pressed by interactionSource.collectIsPressedAsState()
        val scale = animateFloatAsState(
            targetValue = if (pressed) 0.95f else 1f,
            animationSpec = DcMotion.fastSpatial,
            label = "dc-stat-scale",
        )
        val corner by animateDpAsState(
            targetValue = if (pressed) 16.dp else 28.dp,
            animationSpec = DcMotion.fastSpatialDp,
            label = "dc-stat-corner",
        )
        Surface(
            onClick = onClick,
            modifier = modifier.graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
            shape = RoundedCornerShape(corner),
            color = animatedContainer,
            interactionSource = interactionSource,
        ) { content() }
    } else {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            color = animatedContainer,
        ) { content() }
    }
}

/** 8dp status dot with optional concentric breathing halo ring for live/active states. */
@Composable
fun DcStatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    label: String? = null,
    labelStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelMedium,
    pulsing: Boolean = false,
) {
    val animatedColor by animateColorAsState(color, DcMotion.colorEffects, label = "status-dot")
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
    ) {
        Box(
            modifier = Modifier.size(if (pulsing) 16.dp else 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (pulsing) {
                val pulse = rememberInfiniteTransition(label = "dc-status-pulse")
                val haloScale = pulse.animateFloat(
                    initialValue = 0.65f,
                    targetValue = 1.9f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1400, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                    label = "dc-status-pulse-scale",
                )
                val haloAlpha = pulse.animateFloat(
                    initialValue = 0.5f,
                    targetValue = 0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1400, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                    label = "dc-status-pulse-alpha",
                )
                Box(
                    Modifier
                        .size(8.dp)
                        .graphicsLayer {
                            scaleX = haloScale.value
                            scaleY = haloScale.value
                            alpha = haloAlpha.value
                        }
                        .clip(CircleShape)
                        .background(animatedColor),
                )
            }
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(animatedColor),
            )
        }
        if (label != null) Text(label, style = labelStyle, color = animatedColor)
    }
}

/** Small stadium pill with a tinted fill; used for secondary device statuses. */
@Composable
fun DcStatusChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = DcShapes.pill,
        color = color.copy(alpha = 0.14f),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

/** Battery icon + percentage; low charge switches to the warning color. */
@Composable
fun DcBatteryBadge(percent: Int?, charging: Boolean = false, modifier: Modifier = Modifier) {
    val warning = MaterialTheme.statusColors.warning
    val idle = MaterialTheme.statusColors.idle
    val color = when {
        percent == null -> idle
        percent < 20 && !charging -> warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val icon = when {
        charging -> Icons.Rounded.BatteryChargingFull
        percent == null -> Icons.Rounded.BatteryAlert
        percent < 20 -> Icons.Rounded.BatteryAlert
        else -> Icons.Rounded.BatteryFull
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(percent?.let { "$it%" } ?: "—", style = DcType.mono, color = color)
    }
}

/** Material 3 list row: leading icon or slot, headline + optional supporting text, trailing slot. */
@Composable
fun DcListItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    leadingIcon: ImageVector? = null,
    leadingContent: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val resolvedLeading: (@Composable () -> Unit)? = when {
        leadingContent != null -> leadingContent
        leadingIcon != null -> {
            {
                Icon(
                    leadingIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        else -> null
    }
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.bodyLarge) },
        modifier = modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        supportingContent = subtitle?.let { text ->
            {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        leadingContent = resolvedLeading,
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/** Grouped settings container: rounded surface that clips a list of rows. */
@Composable
fun DcListGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
    ) {
        Column { content() }
    }
}

/** Scrollable filter chips; [options] are shown in order with subtle spring scale on selection. */
@Composable
fun DcFilterChips(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = DcSpacing.screenPadding),
        horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val chipScale by animateFloatAsState(
                targetValue = if (isSelected) 1.03f else 1f,
                animationSpec = DcMotion.fastSpatial,
                label = "dc-chip-scale",
            )
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option) },
                label = { Text(option) },
                shape = DcShapes.pill,
                modifier = Modifier.graphicsLayer {
                    scaleX = chipScale
                    scaleY = chipScale
                },
            )
        }
    }
}

/** Empty state: gently breathing organic clover emblem + copy + optional primary action. */
@Composable
fun DcEmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Inbox,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val cloverShape = rememberExpressiveMorphShape(ExpressiveShapeKind.CLOVER)
    val breath = rememberInfiniteTransition(label = "dc-empty-breath")
    val scale by breath.animateFloat(
        initialValue = 0.97f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dc-empty-scale",
    )
    Column(
        modifier = modifier.fillMaxWidth().padding(DcSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
    ) {
        Box(
            Modifier
                .size(96.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(cloverShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Spacer(Modifier.height(DcSpacing.xs))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(DcSpacing.xs))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/** Error state: human reason + retry + jump to logs (§8). */
@Composable
fun DcErrorState(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onViewLogs: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            Modifier.padding(DcSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Column(Modifier.weight(1f)) {
                Text("出错了", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            if (onRetry != null) {
                Button(onClick = onRetry) { Text("重试") }
            }
            if (onViewLogs != null) {
                Button(onClick = onViewLogs) { Text("查看日志") }
            }
        }
    }
}

/** Shimmering skeleton block; the Loading rule forbids a full-screen spinner (§8). */
@Composable
fun DcSkeletonBlock(modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 16.dp) {
    val transition = rememberInfiniteTransition(label = "dc-skeleton")
    val alphaState = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.75f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "dc-skeleton-alpha",
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(DcShapes.pill)
            .graphicsLayer { alpha = alphaState.value }
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

/** Skeleton screen for a list of cards. */
@Composable
fun DcLoadingState(modifier: Modifier = Modifier, rows: Int = 3) {
    val transition = rememberInfiniteTransition(label = "dc-loading-skeleton")
    val shimmerAlpha = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.75f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "dc-loading-alpha",
    )
    val barColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = DcSpacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        repeat(rows) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.padding(DcSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(20.dp)
                            .clip(DcShapes.pill)
                            .graphicsLayer { alpha = shimmerAlpha.value }
                            .background(barColor),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(DcShapes.pill)
                            .graphicsLayer { alpha = shimmerAlpha.value }
                            .background(barColor),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth(0.6f)
                            .height(14.dp)
                            .clip(DcShapes.pill)
                            .graphicsLayer { alpha = shimmerAlpha.value }
                            .background(barColor),
                    )
                }
            }
        }
    }
}

/**
 * Page top bar. First-level pages get the expressive large title treatment (`headlineSmall`) so the
 * four tabs read like full-bleed expressive headers; detail pages keep the compact 56dp bar with a
 * back affordance. [subtitle] is only used by the large variant and mirrors the dashboard hero
 * (title + one supporting line).
 */
@Composable
fun DcTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: @Composable () -> Unit = {},
) {
    val large = onBack == null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (large) 72.dp else 56.dp)
            .padding(
                horizontal = if (large) DcSpacing.screenPadding else DcSpacing.sm,
                vertical = if (large && subtitle != null) DcSpacing.sm else 0.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
        }
        Column(Modifier.weight(1f).padding(start = if (large) 0.dp else DcSpacing.sm)) {
            Text(
                title,
                style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (large && subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

/** Refresh icon button with a crisp 360-degree spring spin on every tap. */
@Composable
fun DcRefreshButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val rotation = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    IconButton(
        onClick = {
            scope.launch {
                rotation.animateTo(
                    targetValue = rotation.value + 360f,
                    animationSpec = DcMotion.defaultSpatial,
                )
            }
            onClick()
        },
        enabled = enabled,
        modifier = modifier,
    ) {
        Icon(
            Icons.Rounded.Refresh,
            contentDescription = "刷新",
            modifier = Modifier.graphicsLayer { rotationZ = rotation.value },
        )
    }
}

/** Monospaced inline value with a muted label, used for MAC/UUID/version rows. */
@Composable
fun DcMonoRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = DcSpacing.md, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = DcType.mono)
    }
}

/** Material 3 horizontal divider that matches the group separators. */
@Composable
fun DcDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

/** Spacer that leaves room for the floating bottom bar. */
@Composable
fun DcBottomContentInset() {
    Spacer(Modifier.height(DcSpacing.contentBottomInset))
}

/** Convenience: width-only spacer. */
@Composable
fun DcHGap(width: androidx.compose.ui.unit.Dp = DcSpacing.sm) {
    Spacer(Modifier.width(width))
}

/**
 * Material 3 Expressive style determinate wavy linear progress indicator.
 *
 * Draws a continuously flowing sine wave for the active segment that smoothly flattens at 0% and
 * 100%, followed by a gapped straight track and stop indicator dot.
 */
@Composable
fun DcWavyLinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    wavelength: Dp = 28.dp,
    amplitude: Dp = 3.dp,
    strokeWidth: Dp = 4.dp,
) {
    val fraction = progress().coerceIn(0f, 1f)
    val effectiveAmplitudeScale by animateFloatAsState(
        targetValue = if (fraction <= 0.01f || fraction >= 0.999f) 0f else 1f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "dc-wavy-amplitude",
    )
    val phaseTransition = rememberInfiniteTransition(label = "dc-wavy-phase")
    val phase by phaseTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dc-wavy-phase-angle",
    )
    val minHeight = strokeWidth + amplitude * 2 + 4.dp
    val wavePath = remember { Path() }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(minHeight),
    ) {
        val strokePx = strokeWidth.toPx()
        val capInset = strokePx / 2f
        val usableWidth = (size.width - strokePx).coerceAtLeast(0f)
        val centerY = size.height / 2f
        val wavelengthPx = wavelength.toPx().coerceAtLeast(1f)
        val currentAmplitudePx = amplitude.toPx() * effectiveAmplitudeScale
        val gapPx = 6.dp.toPx()
        val activeEndX = capInset + usableWidth * fraction
        val trackEndX = size.width - capInset

        if (fraction > 0f && usableWidth > 0f) {
            wavePath.reset()
            val stepPx = 3f
            val angularFreq = (2.0 * PI / wavelengthPx).toFloat()
            var x = capInset
            var first = true
            while (x < activeEndX) {
                val y = centerY + sin(x * angularFreq - phase) * currentAmplitudePx
                if (first) {
                    wavePath.moveTo(x, y)
                    first = false
                } else {
                    wavePath.lineTo(x, y)
                }
                x += stepPx
            }
            val endY = centerY + sin(activeEndX * angularFreq - phase) * currentAmplitudePx
            if (first) {
                wavePath.moveTo(capInset, endY)
                wavePath.lineTo(activeEndX, endY)
            } else {
                wavePath.lineTo(activeEndX, endY)
            }
            drawPath(
                path = wavePath,
                color = color,
                style = Stroke(
                    width = strokePx,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }

        val trackStartX = if (fraction > 0f) activeEndX + gapPx else capInset
        if (trackStartX < trackEndX) {
            drawLine(
                color = trackColor,
                start = Offset(trackStartX, centerY),
                end = Offset(trackEndX, centerY),
                strokeWidth = strokePx,
                cap = StrokeCap.Round,
            )
        }

        if (fraction < 0.995f && usableWidth > 0f) {
            drawCircle(
                color = color,
                radius = strokePx / 2f,
                center = Offset(trackEndX, centerY),
            )
        }
    }
}

/**
 * Material 3 Expressive style indeterminate wavy linear progress indicator.
 *
 * Glides a flowing wavy segment smoothly along the track for unknown-length operations.
 */
@Composable
fun DcWavyLinearProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    wavelength: Dp = 28.dp,
    amplitude: Dp = 3.dp,
    strokeWidth: Dp = 4.dp,
) {
    val transition = rememberInfiniteTransition(label = "dc-wavy-indeterminate")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dc-wavy-ind-phase",
    )
    val rawTail by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dc-wavy-ind-tail",
    )
    val rawHead by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, delayMillis = 280, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dc-wavy-ind-head",
    )
    val minHeight = strokeWidth + amplitude * 2 + 4.dp
    val wavePath = remember { Path() }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(minHeight),
    ) {
        val strokePx = strokeWidth.toPx()
        val capInset = strokePx / 2f
        val usableWidth = (size.width - strokePx).coerceAtLeast(0f)
        val centerY = size.height / 2f
        val wavelengthPx = wavelength.toPx().coerceAtLeast(1f)
        val amplitudePx = amplitude.toPx()
        val angularFreq = (2.0 * PI / wavelengthPx).toFloat()

        // Background track across full width.
        drawLine(
            color = trackColor,
            start = Offset(capInset, centerY),
            end = Offset(size.width - capInset, centerY),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )

        val head = rawHead.coerceIn(0f, 1f)
        val tail = rawTail.coerceIn(0f, 1f)
        val segStartFraction = minOf(head, tail)
        val segEndFraction = maxOf(head, tail)
        val minSpan = 0.22f
        val clampedEnd = (segStartFraction + maxOf(segEndFraction - segStartFraction, minSpan)).coerceAtMost(1f)
        val clampedStart = (clampedEnd - maxOf(segEndFraction - segStartFraction, minSpan)).coerceAtLeast(0f)

        val startX = capInset + usableWidth * clampedStart
        val endX = capInset + usableWidth * clampedEnd
        if (endX > startX) {
            wavePath.reset()
            val stepPx = 3f
            var x = startX
            var first = true
            while (x < endX) {
                val y = centerY + sin(x * angularFreq - phase) * amplitudePx
                if (first) {
                    wavePath.moveTo(x, y)
                    first = false
                } else {
                    wavePath.lineTo(x, y)
                }
                x += stepPx
            }
            val endY = centerY + sin(endX * angularFreq - phase) * amplitudePx
            wavePath.lineTo(endX, endY)
            drawPath(
                path = wavePath,
                color = color,
                style = Stroke(
                    width = strokePx,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}
