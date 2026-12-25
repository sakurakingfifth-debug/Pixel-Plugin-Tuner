package com.panl.hook.pixel.plugin.tuner.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.SystemController
import kotlinx.coroutines.launch
import kotlin.math.min

private val StyleCardShape = RoundedCornerShape(28.dp)

/**
 * Material 3 Expressive recent-tasks style page.
 *
 * One shared [layoutProgress] value (0 = stacked, 1 = tiled) drives every
 * rounded rectangle inside the Canvas hero. [animateFloatAsState] springs that
 * value with the Expressive spatial spring, so the task cards travel, resize
 * and fade between the two arrangements instead of swapping illustrations.
 */
@Composable
internal fun RecentsStyleScreen(
    initialStacked: Boolean,
    initialFeedDisabled: Boolean = false,
    onBack: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val saveFailedMessage = stringResource(R.string.recents_style_save_failed)

    var stacked by rememberSaveable { mutableStateOf(initialStacked) }
    var busy by remember { mutableStateOf(false) }
    var feedDisabled by rememberSaveable { mutableStateOf(initialFeedDisabled) }
    var feedBusy by remember { mutableStateOf(false) }

    fun chooseFeed(disable: Boolean) {
        if (feedBusy || disable == feedDisabled) return
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        feedBusy = true
        feedDisabled = disable
        scope.launch {
            val result = SystemController.setGoogleFeedDisabled(context, disable)
            if (result.isFailure) {
                feedDisabled = !disable
                snackbarHostState.showSnackbar(saveFailedMessage)
            }
            feedBusy = false
        }
    }
    val layoutProgress by animateFloatAsState(
        targetValue = if (stacked) 0f else 1f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "recentsLayoutProgress",
    )

    fun choose(targetStacked: Boolean) {
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        if (busy || targetStacked == stacked) return
        busy = true
        stacked = targetStacked
        scope.launch {
            val result = SystemController.setRecentsStackedStyle(context, targetStacked)
            if (result.isFailure) {
                stacked = !targetStacked
                busy = false
                snackbarHostState.showSnackbar(saveFailedMessage)
            } else {
                busy = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 19.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 5.dp)
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(
                    onClick = onBack,
                    modifier = Modifier.size(40.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = scheme.secondaryContainer,
                        contentColor = scheme.onSecondaryContainer,
                    ),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = stringResource(R.string.recents_style_back),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.recents_style_title),
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = 28.sp,
                        lineHeight = 35.sp,
                    ),
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 1,
                )
            }

            Spacer(Modifier.height(10.dp))
            RecentsStyleHero(
                layoutProgress = layoutProgress,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(228.dp),
            )
            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RecentsStyleOption(
                    selected = stacked,
                    title = stringResource(R.string.recents_style_stacked_title),
                    description = stringResource(R.string.recents_style_stacked_summary),
                    badgeText = stringResource(R.string.recents_style_stacked_badge),
                    iconRes = R.drawable.ic_layers,
                    enabled = !busy,
                    onClick = { choose(true) },
                )
                RecentsStyleOption(
                    selected = !stacked,
                    title = stringResource(R.string.recents_style_tiled_title),
                    description = stringResource(R.string.recents_style_tiled_summary),
                    iconRes = R.drawable.ic_split_panel,
                    enabled = !busy,
                    onClick = { choose(false) },
                )
            }

            Spacer(Modifier.height(18.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = StyleCardShape,
                color = scheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_desktop_windows),
                        contentDescription = null,
                        tint = scheme.onSecondaryContainer,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "关闭 Google Feed",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "关闭后，系统桌面最右侧的 Google 资讯页将不再显示。切换后请重启桌面或手机使布局刷新。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    SettingSwitch(
                        checked = feedDisabled,
                        enabled = !feedBusy,
                        busy = feedBusy,
                        onCheckedChange = { chooseFeed(it) },
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }
}

@Composable
private fun RecentsStyleHero(
    layoutProgress: Float,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val previewDescription = stringResource(R.string.recents_style_preview_description)
    Surface(
        modifier = modifier
            .clip(StyleCardShape)
            .semantics { contentDescription = previewDescription },
        shape = StyleCardShape,
        color = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRecentsHero(layoutProgress = layoutProgress, scheme = scheme)
        }
    }
}

@Composable
private fun RecentsStyleOption(
    selected: Boolean,
    title: String,
    description: String,
    badgeText: String? = null,
    iconRes: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "optionPressScale",
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) scheme.secondaryContainer else scheme.surfaceContainer,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "optionContainerColor",
    )
    val badgeColor by animateColorAsState(
        targetValue = if (selected) scheme.tertiaryContainer else scheme.primaryContainer,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "optionBadgeColor",
    )
    val badgeContentColor by animateColorAsState(
        targetValue = if (selected) scheme.onTertiaryContainer else scheme.onPrimaryContainer,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "optionBadgeContentColor",
    )
    val badgeCorner by animateDpAsState(
        targetValue = if (selected) 11.dp else 19.dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "optionBadgeCorner",
    )
    val titleColor by animateColorAsState(
        targetValue = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        label = "optionTitleColor",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(StyleCardShape)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        shape = StyleCardShape,
        color = containerColor,
        contentColor = titleColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(badgeCorner))
                    .background(badgeColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = badgeContentColor,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 19.sp,
                            lineHeight = 25.sp,
                        ),
                        fontWeight = FontWeight.Bold,
                        color = titleColor,
                    )
                    if (badgeText != null) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = scheme.errorContainer,
                            contentColor = scheme.onErrorContainer,
                        ) {
                            Text(
                                text = badgeText,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                ),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    ),
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The RadioButton is the only selection control and is not itself
            // clickable: the whole card is the selectable target.
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
                modifier = Modifier.graphicsLayer {
                    scaleX = 0.864f
                    scaleY = 0.864f
                },
                colors = RadioButtonDefaults.colors(
                    selectedColor = scheme.primary,
                    unselectedColor = scheme.onSurfaceVariant,
                    disabledSelectedColor = scheme.onSurface.copy(alpha = 0.38f),
                    disabledUnselectedColor = scheme.onSurface.copy(alpha = 0.38f),
                ),
            )
        }
    }
}

private fun DrawScope.drawRecentsHero(
    layoutProgress: Float,
    scheme: ColorScheme,
) {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return

    val phoneW = min(width * 0.40f, height * 0.53f)
    val phoneH = phoneW * 2.08f
    val phoneLeft = (width - phoneW) / 2f
    val phoneTop = height * 0.075f
    val phoneRadius = phoneW * 0.205f
    val phoneTopLeft = Offset(phoneLeft, phoneTop)
    val phoneSize = Size(phoneW, phoneH)
    val phoneCorner = CornerRadius(phoneRadius)
    val phonePath = Path().apply {
        addRoundRect(
            RoundRect(
                left = phoneLeft,
                top = phoneTop,
                right = phoneLeft + phoneW,
                bottom = phoneTop + phoneH,
                cornerRadius = phoneCorner,
            ),
        )
    }

    // The phone is intentionally taller than the hero card. Clipping to its
    // rounded screen keeps every task card inside the handset; clipping by the
    // hero card's 32dp shape crops the lower part of the device.
    clipPath(phonePath) {
        drawRect(color = scheme.primaryContainer, size = size)
        drawRecentsTaskCards(
            layoutProgress = layoutProgress,
            phoneLeft = phoneLeft,
            phoneTop = phoneTop,
            phoneW = phoneW,
            phoneH = phoneH,
            scheme = scheme,
        )
    }

    // Thick outline in the dynamic outline role.
    drawRoundRect(
        color = scheme.outline,
        topLeft = phoneTopLeft,
        size = phoneSize,
        cornerRadius = phoneCorner,
        style = Stroke(
            width = 3.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )

    // Small power and volume protrusions on the right edge.
    val protrusion = 3.36.dp.toPx()
    val overlap = 1.08.dp.toPx()
    val buttonRadius = CornerRadius(protrusion / 2f)
    drawRoundRect(
        color = scheme.outline,
        topLeft = Offset(phoneLeft + phoneW - overlap, phoneTop + phoneH * 0.265f),
        size = Size(protrusion + overlap, phoneW * 0.155f),
        cornerRadius = buttonRadius,
    )
    drawRoundRect(
        color = scheme.outline,
        topLeft = Offset(phoneLeft + phoneW - overlap, phoneTop + phoneH * 0.365f),
        size = Size(protrusion + overlap, phoneW * 0.245f),
        cornerRadius = buttonRadius,
    )
}

private data class TaskCardLerp(
    val stackedLeft: Float,
    val stackedTop: Float,
    val stackedWidth: Float,
    val stackedHeight: Float,
    val stackedAlpha: Float,
    val tiledLeft: Float,
    val tiledTop: Float,
    val tiledWidth: Float,
    val tiledHeight: Float,
    val tiledAlpha: Float,
)

private val taskCardLerps = listOf(
    // Oldest card: almost hidden behind the left edge in stacked; fades out
    // as the row spreads into tiled cards.
    TaskCardLerp(
        stackedLeft = 0.060f, stackedTop = 0.200f,
        stackedWidth = 0.350f, stackedHeight = 0.400f, stackedAlpha = 0.16f,
        tiledLeft = 0.055f, tiledTop = 0.155f,
        tiledWidth = 0.345f, tiledHeight = 0.470f, tiledAlpha = 0f,
    ),
    // Second oldest, left-middle layer.
    TaskCardLerp(
        stackedLeft = 0.145f, stackedTop = 0.163f,
        stackedWidth = 0.390f, stackedHeight = 0.455f, stackedAlpha = 0.32f,
        tiledLeft = 0.055f, tiledTop = 0.155f,
        tiledWidth = 0.345f, tiledHeight = 0.470f, tiledAlpha = 0.74f,
    ),
    // Third layer.
    TaskCardLerp(
        stackedLeft = 0.245f, stackedTop = 0.123f,
        stackedWidth = 0.440f, stackedHeight = 0.510f, stackedAlpha = 0.55f,
        tiledLeft = 0.450f, tiledTop = 0.155f,
        tiledWidth = 0.345f, tiledHeight = 0.470f, tiledAlpha = 0.74f,
    ),
    // Newest, rightmost and topmost card. It is the largest and darkest card
    // when stacked, with a soft shadow. In tiled it becomes the third
    // equal-width, equally spaced card and is cropped by the screen edge.
    TaskCardLerp(
        stackedLeft = 0.360f, stackedTop = 0.085f,
        stackedWidth = 0.500f, stackedHeight = 0.580f, stackedAlpha = 0.94f,
        tiledLeft = 0.845f, tiledTop = 0.155f,
        tiledWidth = 0.345f, tiledHeight = 0.470f, tiledAlpha = 0.74f,
    ),
)

private fun DrawScope.drawRecentsTaskCards(
    layoutProgress: Float,
    phoneLeft: Float,
    phoneTop: Float,
    phoneW: Float,
    phoneH: Float,
    scheme: ColorScheme,
) {
    val t = layoutProgress
    fun mix(a: Float, b: Float): Float = a + (b - a) * t

    // Fixed left-to-right draw order guarantees that in stacked every card
    // to the right sits on top of the one before it.
    taskCardLerps.forEachIndexed { index, spec ->
        val left = phoneLeft + mix(spec.stackedLeft, spec.tiledLeft) * phoneW
        val top = phoneTop + mix(spec.stackedTop, spec.tiledTop) * phoneH
        val cardW = mix(spec.stackedWidth, spec.tiledWidth) * phoneW
        val cardH = mix(spec.stackedHeight, spec.tiledHeight) * phoneH
        val alpha = mix(spec.stackedAlpha, spec.tiledAlpha).coerceIn(0f, 1f)
        if (alpha <= 0.001f) return@forEachIndexed

        val radius = CornerRadius(min(cardW, cardH) * 0.16f)
        // Only the rightmost stacked card carries a subtle lift.
        if (index == taskCardLerps.lastIndex) {
            val shadowAlpha = (1f - t).coerceIn(0f, 1f) * 0.10f
            if (shadowAlpha > 0.001f) {
                drawRoundRect(
                    color = scheme.onSurface.copy(alpha = shadowAlpha),
                    topLeft = Offset(left + 0.84.dp.toPx(), top + 2.16.dp.toPx()),
                    size = Size(cardW, cardH),
                    cornerRadius = radius,
                )
            }
        }

        drawRoundRect(
            color = scheme.primary.copy(alpha = alpha),
            topLeft = Offset(left, top),
            size = Size(cardW, cardH),
            cornerRadius = radius,
        )

        val cardPath = Path().apply {
            addRoundRect(
                RoundRect(
                    left = left,
                    top = top,
                    right = left + cardW,
                    bottom = top + cardH,
                    cornerRadius = radius,
                ),
            )
        }
        clipPath(cardPath) {
            drawTaskCardCapsules(
                left = left,
                top = top,
                width = cardW,
                height = cardH,
                cardAlpha = alpha,
                scheme = scheme,
            )
        }
    }
}

/**
 * Capsule / rounded-rect content inside a task card. All three tiled cards
 * receive identical sizes, colours and alphas; older stacked cards simply
 * inherit their lower card alpha so their narrow exposed edges stay quiet.
 */
private fun DrawScope.drawTaskCardCapsules(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    cardAlpha: Float,
    scheme: ColorScheme,
) {
    fun tone(alpha: Float): Color =
        scheme.primaryContainer.copy(alpha = (alpha * cardAlpha).coerceIn(0f, 1f))

    val padX = width * 0.12f
    // Top slider-like capsule.
    val headHeight = height * 0.08f
    val headTop = top + height * 0.075f
    drawRoundRect(
        color = tone(0.92f),
        topLeft = Offset(left + padX, headTop),
        size = Size(width * 0.64f, headHeight),
        cornerRadius = CornerRadius(headHeight / 2f),
    )

    val gap = height * 0.045f
    val rowHeight = height * 0.105f
    val rowOneTop = headTop + headHeight + gap
    // First row: two rounded capsules.
    drawRoundRect(
        color = tone(0.64f),
        topLeft = Offset(left + padX, rowOneTop),
        size = Size(width * 0.43f, rowHeight),
        cornerRadius = CornerRadius(rowHeight / 2f),
    )
    drawRoundRect(
        color = tone(0.48f),
        topLeft = Offset(left + padX + width * 0.49f, rowOneTop),
        size = Size(width * 0.27f, rowHeight),
        cornerRadius = CornerRadius(rowHeight / 2f),
    )

    // Second row: rounded rectangles.
    val rowTwoTop = rowOneTop + rowHeight + gap
    val rectRadius = CornerRadius(rowHeight * 0.32f)
    drawRoundRect(
        color = tone(0.48f),
        topLeft = Offset(left + padX, rowTwoTop),
        size = Size(width * 0.32f, rowHeight),
        cornerRadius = rectRadius,
    )
    drawRoundRect(
        color = tone(0.36f),
        topLeft = Offset(left + padX + width * 0.38f, rowTwoTop),
        size = Size(width * 0.38f, rowHeight),
        cornerRadius = rectRadius,
    )

    // Small rounded-square quick tiles at the bottom.
    val tileGap = width * 0.045f
    val tileSize = width * 0.15f
    val tilesTop = rowTwoTop + rowHeight + gap
    val tileRadius = CornerRadius(tileSize * 0.32f)
    var i = 0
    while (i < 3) {
        val tileLeft = left + padX + i * (tileSize + tileGap)
        drawRoundRect(
            color = tone(if (i == 1) 0.58f else 0.44f),
            topLeft = Offset(tileLeft, tilesTop),
            size = Size(tileSize, tileSize),
            cornerRadius = tileRadius,
        )
        i++
    }
}
