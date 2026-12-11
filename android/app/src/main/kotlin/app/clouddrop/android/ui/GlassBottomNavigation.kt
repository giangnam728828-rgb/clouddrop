package app.clouddrop.android.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class GlassNavItem(val route: String, val label: String, val icon: ImageVector)

/**
 * Liquid Glass navigation with a persistent rounded selection tile. The tile gains
 * its refracting/expanding glass treatment as soon as a normal drag crosses touch slop;
 * there is no long-press timeout. Pointer motion is applied through draw layers.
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

    // Slightly squarer silhouettes make the dock and its selected tile feel more
    // intentional while keeping the soft iOS-like corners.
    val dockShape = remember { RoundedCornerShape(29.dp) }
    val tabShape = remember { RoundedCornerShape(20.dp) }
    val tabsBackdrop = rememberLayerBackdrop()
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp)
            .padding(bottom = 8.dp)
            .height(70.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .shadow(
                    elevation = 12.dp,
                    shape = dockShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.22f else 0.08f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.15f else 0.06f),
                )
                .clip(dockShape)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { dockShape },
                    effects = {
                        // Keep the page legible through the glass: only a hint of blur,
                        // with the backdrop's original detail and color doing the work.
                        blur(2.5.dp.toPx())
                        lens(17.dp.toPx(), 20.dp.toPx())
                    },
                    highlight = { Highlight.Default.copy(alpha = if (isDark) 0.64f else 0.82f) },
                    shadow = { Shadow(alpha = if (isDark) 0.17f else 0.08f) },
                    layerBlock = {
                        val press = pressProgress.value
                        val scale = 1f + 16.dp.toPx() / size.width.coerceAtLeast(1f) * press
                        scaleX = scale
                        scaleY = scale
                    },
                    onDrawSurface = {
                        drawRect(
                            if (isDark) Color(0xFF101B20).copy(alpha = 0.17f)
                            else Color(0xFFF3FAF8).copy(alpha = 0.12f)
                        )
                    },
                )
                .border(
                    width = 0.8.dp,
                    color = if (isDark) Color.White.copy(alpha = 0.25f)
                    else scheme.outlineVariant.copy(alpha = 0.82f),
                    shape = dockShape,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            val slotWidth = (maxWidth - 8.dp) / items.size
            val slotWidthPx = with(density) { slotWidth.toPx() }

            // Always-visible rounded selection tile; the glass lens layers above it
            // only while the user is dragging.
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 3.dp, vertical = 4.dp)
                    .graphicsLayer {
                        translationX = 4.dp.toPx() + sliderPosition.value * slotWidthPx
                    }
                    .clip(tabShape)
                    .background(
                        if (isDark) Color.White.copy(alpha = 0.10f)
                        else scheme.onSurface.copy(alpha = 0.075f)
                            .compositeOver(scheme.primary.copy(alpha = 0.035f))
                    )
                    .border(
                        width = 0.65.dp,
                        color = if (isDark) Color.White.copy(alpha = 0.09f)
                        else scheme.primary.copy(alpha = 0.10f),
                        shape = tabShape,
                    ),
            )

            if (pressProgress.value > 0.01f) {
                // This sampling layer exists only while the user is dragging the dock.
                // It is not composited or sampled during ordinary navigation.
                Row(
                    modifier = Modifier
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .fillMaxSize()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.forEach { item ->
                        Box(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = scheme.onSurface.copy(alpha = 0.84f),
                                    modifier = Modifier.width(23.dp).height(23.dp),
                                )
                                Text(
                                    text = item.label,
                                    color = scheme.onSurface.copy(alpha = 0.84f),
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                )
                            }
                        }
                    }
                }

                // The lens appears as soon as a normal drag starts and follows the finger.
                Box(
                    modifier = Modifier
                        .width(slotWidth)
                        .fillMaxHeight()
                        .padding(horizontal = 3.dp, vertical = 4.dp)
                        .alpha(pressProgress.value)
                        .drawBackdrop(
                            backdrop = combinedBackdrop,
                            shape = { tabShape },
                            effects = {
                                val p = pressProgress.value
                                lens(
                                    14.dp.toPx() * p,
                                    23.dp.toPx() * p,
                                    chromaticAberration = true,
                                )
                            },
                            highlight = {
                                Highlight.Default.copy(alpha = 0.58f + 0.34f * pressProgress.value)
                            },
                            shadow = { Shadow(alpha = 0.18f + 0.24f * pressProgress.value) },
                            innerShadow = {
                                InnerShadow(
                                    radius = 6.dp + 2.dp * pressProgress.value,
                                    alpha = 0.24f + 0.25f * pressProgress.value,
                                )
                            },
                            layerBlock = {
                                translationX = 4.dp.toPx() + sliderPosition.value * slotWidthPx
                                // A pronounced press magnification, inspired by KernelSU's
                                // 78/56 pressed-to-idle indicator ratio.
                                scaleX = 1f + 0.24f * pressProgress.value
                                scaleY = 1f + 0.18f * pressProgress.value
                            },
                            onDrawSurface = {
                                drawRect(
                                    if (isDark) Color.White.copy(alpha = 0.11f)
                                    else Color.White.copy(alpha = 0.14f)
                                )
                            },
                        ),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp)
                    .pointerInput(items.size) {
                        val velocityTracker = VelocityTracker()

                        // Mirror KernelSU's immediate press tracking: react on pointer-down,
                        // not after a long-press timer or a separate drag-start timeout.
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            pointerDown = true
                            var fingerX = down.position.x.coerceIn(0f, size.width.toFloat())
                            var dragValue = latestSelectedIndex.toFloat()
                            var lastHapticIndex = latestSelectedIndex
                            var movedHorizontally = false

                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(
                                down.uptimeMillis,
                                Offset(fingerX, 0f),
                            )
                            sliderPosition.stop()

                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.changedToUpIgnoreConsumed()) break

                                    val delta = change.positionChangeIgnoreConsumed()
                                    if (delta != Offset.Zero) {
                                        change.consume()
                                        fingerX = (fingerX + delta.x)
                                            .coerceIn(0f, size.width.toFloat())
                                        val next = (
                                            fingerX / size.width.coerceAtLeast(1) * items.size - 0.5f
                                        ).coerceIn(0f, items.lastIndex.toFloat())
                                        dragValue = next
                                        dragUpdates.trySend(next)
                                        velocityTracker.addPosition(
                                            change.uptimeMillis,
                                            Offset(fingerX, 0f),
                                        )

                                        if (kotlin.math.abs(delta.x) > 0.5f) {
                                            movedHorizontally = true
                                        }
                                        val crossed = next.roundToInt()
                                        if (crossed != lastHapticIndex) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            lastHapticIndex = crossed
                                        }
                                    }
                                }
                            } finally {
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
                                // A tap remains a normal tab click; let the child clickable
                                // own navigation and restore the indicator to the current tab.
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
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier
                                    .width(23.dp)
                                    .height(23.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            Text(
                                text = item.label,
                                color = tint,
                                fontSize = 11.sp,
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
