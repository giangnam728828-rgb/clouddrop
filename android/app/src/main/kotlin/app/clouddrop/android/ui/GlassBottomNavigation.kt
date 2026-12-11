package app.clouddrop.android.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
import com.kyant.shapes.Capsule
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

data class GlassNavItem(val route: String, val label: String, val icon: ImageVector)

/**
 * Liquid Glass navigation based on Kyant's official LiquidBottomTabs composition:
 * live page backdrop + tab-row backdrop + a refracting moving capsule.
 *
 * Pointer motion is consumed through a conflated channel. The animated position is
 * read only from graphicsLayer, so finger movement does not force the page tree to
 * recompose or relayout on every pointer event.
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
    val pressProgress = animateFloatAsState(
        targetValue = if (pointerDown) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 540f),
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

    val dockShape = remember { Capsule() }
    val tabShape = remember { Capsule() }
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
                    elevation = 18.dp,
                    shape = dockShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.23f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.16f else 0.07f),
                )
                .clip(dockShape)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { dockShape },
                    effects = {
                        vibrancy()
                        blur(8.dp.toPx())
                        lens(24.dp.toPx(), 24.dp.toPx())
                    },
                    highlight = { Highlight.Default.copy(alpha = if (isDark) 0.76f else 0.94f) },
                    shadow = { Shadow(alpha = if (isDark) 0.22f else 0.12f) },
                    layerBlock = {
                        val p = pressProgress.value
                        val scale = 1f + (16.dp.toPx() / size.width.coerceAtLeast(1f)) * p
                        scaleX = scale
                        scaleY = scale
                    },
                    onDrawSurface = {
                        drawRect(
                            if (isDark) Color(0xFF202A2C).copy(alpha = 0.30f)
                            else Color.White.copy(alpha = 0.34f)
                        )
                    },
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            val slotWidth = (maxWidth - 8.dp) / items.size
            val slotWidthPx = with(density) { slotWidth.toPx() }
            val stretch = pressProgress.value

            // Source layer: records the actual icons and labels so the active lens
            // refracts both the screen behind the dock and the content inside it.
            Row(
                modifier = Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { dockShape },
                        effects = {
                            vibrancy()
                            blur(7.dp.toPx())
                            lens(22.dp.toPx() * (0.82f + 0.18f * stretch), 22.dp.toPx() * (0.82f + 0.18f * stretch))
                        },
                        highlight = { Highlight.Default.copy(alpha = stretch) },
                        onDrawSurface = {
                            drawRect(
                                if (isDark) Color(0xFF202A2C).copy(alpha = 0.24f)
                                else Color.White.copy(alpha = 0.30f)
                            )
                        },
                    )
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

            // Refracting selection capsule. Translation and deformation are applied
            // in drawing layers, not via Modifier.offset/layout.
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
                                11.dp.toPx() + 5.dp.toPx() * p,
                                15.dp.toPx() + 5.dp.toPx() * p,
                                chromaticAberration = true,
                            )
                        },
                        highlight = {
                            Highlight.Default.copy(alpha = 0.68f + 0.28f * pressProgress.value)
                        },
                        shadow = { Shadow(alpha = 0.20f + 0.24f * pressProgress.value) },
                        innerShadow = {
                            InnerShadow(
                                radius = 7.dp + 3.dp * pressProgress.value,
                                alpha = 0.30f + 0.38f * pressProgress.value,
                            )
                        },
                        layerBlock = {
                            val p = pressProgress.value
                            // Translate the lens in the same layer that samples its backdrop.
                            translationX = 4.dp.toPx() + sliderPosition.value * slotWidthPx
                            scaleX = 1f + 0.12f * p
                            scaleY = 1f + 0.055f * p
                        },
                        onDrawSurface = {
                            val p = pressProgress.value
                            drawRect(
                                if (isDark) Color.White.copy(alpha = 0.16f + 0.07f * p)
                                else Color.White.copy(alpha = 0.29f + 0.08f * p)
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
                        var fingerX = 0f
                        var dragValue = latestSelectedIndex.toFloat()
                        var lastHapticIndex = latestSelectedIndex

                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                pointerDown = true
                                fingerX = offset.x.coerceIn(0f, size.width.toFloat())
                                dragValue = latestSelectedIndex.toFloat()
                                lastHapticIndex = latestSelectedIndex
                                velocityTracker.resetTracking()
                                velocityTracker.addPosition(
                                    SystemClock.uptimeMillis(),
                                    Offset(fingerX, 0f),
                                )
                                scope.launch { sliderPosition.stop() }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                fingerX = (fingerX + dragAmount).coerceIn(0f, size.width.toFloat())
                                val next = (
                                    fingerX / size.width.coerceAtLeast(1) * items.size - 0.5f
                                ).coerceIn(0f, items.lastIndex.toFloat())
                                dragValue = next
                                dragUpdates.trySend(next)
                                velocityTracker.addPosition(
                                    change.uptimeMillis,
                                    Offset(fingerX, 0f),
                                )
                                val crossed = next.roundToInt()
                                if (crossed != lastHapticIndex) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    lastHapticIndex = crossed
                                }
                            },
                            onDragEnd = {
                                val slotPx = size.width.toFloat() / items.size.coerceAtLeast(1)
                                val velocityInTabs = if (slotPx > 0f) {
                                    velocityTracker.calculateVelocity().x / slotPx
                                } else 0f
                                val target = (dragValue + velocityInTabs * 0.10f)
                                    .roundToInt()
                                    .coerceIn(items.indices)
                                pointerDown = false
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch {
                                    // Settle the capsule first; navigation then follows the
                                    // same endpoint without ever snapping back through layout.
                                    sliderPosition.animateTo(
                                        target.toFloat(),
                                        spring(dampingRatio = 0.78f, stiffness = 520f),
                                    )
                                    currentOnSelect(items[target].route)
                                }
                            },
                            onDragCancel = {
                                pointerDown = false
                                dragUpdates.trySend(latestSelectedIndex.toFloat())
                            },
                        )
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
