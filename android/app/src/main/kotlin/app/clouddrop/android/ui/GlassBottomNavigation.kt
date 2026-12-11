package app.clouddrop.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class GlassNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector? = null,
)

/**
 * KernelSU-inspired floating pill navigation. Normal drags move the filled indicator
 * immediately; magnifying refraction is reserved for a deliberate long press.
 */
@Composable
fun GlassBottomNavigation(
    items: List<GlassNavItem>,
    selectedRoute: String,
    backdrop: LayerBackdrop,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val selectedIndex = items.indexOfFirst { it.route == selectedRoute }.coerceAtLeast(0)
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scheme = MaterialTheme.colorScheme
    val isDark = isSystemInDarkTheme()

    val sliderPosition = remember(items.size) { Animatable(selectedIndex.toFloat()) }
    val dragUpdates = remember { Channel<Float>(capacity = Channel.CONFLATED) }
    var pointerDown by remember { mutableStateOf(false) }
    // A quick spring gives immediate tactile feedback once the finger starts moving.
    val pressProgress = animateFloatAsState(
        targetValue = if (pointerDown) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 920f),
        label = "liquid-dock-press",
    )

    LaunchedEffect(dragUpdates) {
        for (value in dragUpdates) {
            sliderPosition.snapTo(value)
        }
    }
    LaunchedEffect(selectedIndex) {
        sliderPosition.animateTo(
            selectedIndex.toFloat(),
            spring(dampingRatio = 0.82f, stiffness = 390f),
        )
    }

    // KernelSU-style floating pill silhouette for both dock and active indicator.
    val dockShape = remember { CircleShape }
    val tabShape = remember { CircleShape }
    val tabsBackdrop = rememberLayerBackdrop()
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 8.dp)
            .height(68.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .shadow(
                    elevation = 14.dp,
                    shape = dockShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.24f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.18f else 0.08f),
                )
                .clip(dockShape)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { dockShape },
                    effects = {
                        // A crisp floating-glass surface: visible depth, but enough
                        // live backdrop detail remains visible through the dock.
                        vibrancy()
                        blur(4.dp.toPx())
                        lens(24.dp.toPx(), 24.dp.toPx())
                    },
                    highlight = { Highlight.Default.copy(alpha = if (isDark) 0.76f else 0.92f) },
                    shadow = { Shadow(alpha = if (isDark) 0.20f else 0.11f) },
                    layerBlock = {
                        val press = pressProgress.value
                        val scale = 1f + 16.dp.toPx() / size.width.coerceAtLeast(1f) * press
                        scaleX = scale
                        scaleY = scale
                    },
                    onDrawSurface = {
                        drawRect(
                            if (isDark) Color(0xFF101B20).copy(alpha = 0.17f)
                            else Color(0xFFEFF6F4).copy(alpha = 0.25f)
                        )
                    },
                )
                .border(
                    width = 0.9.dp,
                    color = if (isDark) Color.White.copy(alpha = 0.30f)
                    else scheme.outlineVariant.copy(alpha = 0.94f),
                    shape = dockShape,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            val slotWidth = (maxWidth - 8.dp) / items.size
            val slotWidthPx = with(density) { slotWidth.toPx() }

            if (pressProgress.value > 0.01f) {
                // Hidden source row records one clean copy of each tab item for the lens.
                // It is only composed during a deliberate long press.
                Row(
                    modifier = Modifier
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .fillMaxSize()
                        .padding(horizontal = 4.dp)
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { dockShape },
                            effects = {
                                vibrancy()
                                blur(4.dp.toPx())
                                lens(24.dp.toPx(), 24.dp.toPx())
                            },
                            onDrawSurface = {
                                drawRect(
                                    if (isDark) Color(0xFF101B20).copy(alpha = 0.17f)
                                    else Color(0xFFF3FAF8).copy(alpha = 0.18f)
                                )
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val focusIndex = sliderPosition.value.roundToInt().coerceIn(items.indices)
                    items.forEachIndexed { index, item ->
                        val focused = index == focusIndex
                        Box(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                modifier = Modifier.graphicsLayer {
                                    val scale = if (focused) 1f + 0.18f * pressProgress.value else 1f
                                    scaleX = scale
                                    scaleY = scale
                                },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    imageVector = if (focused) item.selectedIcon ?: item.icon else item.icon,
                                    contentDescription = null,
                                    tint = if (focused) scheme.primary else scheme.onSurfaceVariant,
                                    modifier = Modifier.width(24.dp).height(24.dp),
                                )
                                Text(
                                    text = item.label,
                                    color = if (focused) scheme.primary else scheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            // One pill surface changes material instead of stacking a transparent
            // magnifier over a permanent grey tile.
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 3.dp, vertical = 4.dp)
                    .drawBackdrop(
                        backdrop = combinedBackdrop,
                        shape = { tabShape },
                        effects = {
                            val p = pressProgress.value
                            lens(
                                10.dp.toPx() * p,
                                14.dp.toPx() * p,
                                depthEffect = true,
                                chromaticAberration = true,
                            )
                        },
                        highlight = {
                            Highlight.Default.copy(alpha = 0.42f + 0.42f * pressProgress.value)
                        },
                        shadow = { Shadow(alpha = 0.12f + 0.25f * pressProgress.value) },
                        innerShadow = {
                            InnerShadow(
                                radius = 8.dp * pressProgress.value,
                                alpha = 0.32f * pressProgress.value,
                            )
                        },
                        layerBlock = {
                            translationX = 4.dp.toPx() + sliderPosition.value * slotWidthPx
                            scaleX = 1f + 0.39f * pressProgress.value
                            scaleY = 1f + 0.39f * pressProgress.value
                        },
                        onDrawSurface = {
                            val p = pressProgress.value
                            val idleTint = if (isDark) {
                                Color.White.copy(alpha = 0.14f)
                            } else {
                                scheme.onSurface.copy(alpha = 0.085f)
                                    .compositeOver(scheme.primary.copy(alpha = 0.055f))
                            }
                            // Opaque enough to read as a grey-teal selection in idle state;
                            // it fades only while the long-press focus lens is active.
                            drawRect(idleTint, alpha = 1f - p)
                            drawRect(
                                color = if (isDark) Color.White else Color.Black,
                                alpha = 0.025f * p,
                            )
                        },
                    ),
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp)
                    .pointerInput(items.size) {
                        val velocityTracker = VelocityTracker()
                        val longPressTimeoutMs = 320L
                        val touchSlopPx = with(density) { 3.dp.toPx() }

                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            var fingerX = down.position.x.coerceIn(0f, size.width.toFloat())
                            val downX = fingerX
                            var dragValue = latestSelectedIndex.toFloat()
                            var lastHapticIndex = latestSelectedIndex
                            var movedHorizontally = false
                            var longPressActivated = false
                            var pointerHeld = true

                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(down.uptimeMillis, Offset(fingerX, 0f))
                            scope.launch { sliderPosition.stop() }

                            // Tracking starts immediately. Only a stationary hold activates
                            // the magnifying glass, so quick taps/swipes never turn transparent.
                            val focusJob: Job = scope.launch {
                                delay(longPressTimeoutMs)
                                if (pointerHeld && !movedHorizontally) {
                                    longPressActivated = true
                                    pointerDown = true
                                    dragValue = (
                                        fingerX / size.width.coerceAtLeast(1) * items.size - 0.5f
                                    ).coerceIn(0f, items.lastIndex.toFloat())
                                    dragUpdates.trySend(dragValue)
                                }
                            }

                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.changedToUpIgnoreConsumed()) {
                                        if (longPressActivated) change.consume()
                                        break
                                    }

                                    val delta = change.positionChangeIgnoreConsumed()
                                    if (kotlin.math.abs(delta.x) > 0.25f) {
                                        fingerX = (fingerX + delta.x)
                                            .coerceIn(0f, size.width.toFloat())
                                        val next = (
                                            fingerX / size.width.coerceAtLeast(1) * items.size - 0.5f
                                        ).coerceIn(0f, items.lastIndex.toFloat())
                                        dragValue = next
                                        // Keep the indicator visually in sync even before the
                                        // system tap/slop threshold; consume only a real drag.
                                        dragUpdates.trySend(next)
                                        velocityTracker.addPosition(
                                            change.uptimeMillis,
                                            Offset(fingerX, 0f),
                                        )

                                        if (!movedHorizontally &&
                                            kotlin.math.abs(fingerX - downX) > touchSlopPx
                                        ) {
                                            movedHorizontally = true
                                            if (!longPressActivated) focusJob.cancel()
                                        }
                                        if (movedHorizontally || longPressActivated) {
                                            change.consume()
                                        }

                                        val crossed = next.roundToInt()
                                        if (crossed != lastHapticIndex) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            lastHapticIndex = crossed
                                        }
                                    }
                                }
                            } finally {
                                pointerHeld = false
                                focusJob.cancel()
                                pointerDown = false
                            }

                            if (movedHorizontally) {
                                val slotPx = size.width.toFloat() / items.size.coerceAtLeast(1)
                                val velocityInTabs = if (slotPx > 0f) {
                                    velocityTracker.calculateVelocity().x / slotPx
                                } else 0f
                                val target = (dragValue + velocityInTabs * 0.10f)
                                    .roundToInt()
                                    .coerceIn(items.indices)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch {
                                    sliderPosition.animateTo(
                                        target.toFloat(),
                                        spring(dampingRatio = 0.82f, stiffness = 560f),
                                    )
                                    currentOnSelect(items[target].route)
                                }
                            } else {
                                // A quick tap remains a normal click. A held focus press
                                // does not accidentally activate the tab on release.
                                dragUpdates.trySend(latestSelectedIndex.toFloat())
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val selected = index == selectedIndex
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.13f else 1f,
                        animationSpec = spring(dampingRatio = 0.66f, stiffness = 520f),
                        label = "nav-icon-scale-$index",
                    )
                    val tint = if (selected) scheme.primary else scheme.onSurfaceVariant
                    val focusIndex = sliderPosition.value.roundToInt().coerceIn(items.indices)
                    val lensFocused = pressProgress.value > 0.01f && index == focusIndex

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSelect(item.route)
                            }
                            .semantics { this.selected = selected },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.graphicsLayer {
                                // The focused icon is supplied by the refracting source
                                // layer above, so hide this ordinary copy to avoid ghosting.
                                alpha = if (lensFocused) 0f else 1f
                            },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = if (selected) item.selectedIcon ?: item.icon else item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier
                                    .width(24.dp)
                                    .height(24.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            Text(
                                text = item.label,
                                color = tint,
                                fontSize = 12.sp,
                                lineHeight = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
