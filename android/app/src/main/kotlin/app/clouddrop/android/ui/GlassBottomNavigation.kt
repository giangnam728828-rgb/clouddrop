package app.clouddrop.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import kotlin.math.abs
import kotlin.math.roundToInt

data class GlassNavItem(val route: String, val label: String, val icon: ImageVector)

/**
 * Floating liquid-glass dock.
 *
 * Backdrop supplies the live page capture. The selection indicator uses a continuous
 * tab coordinate, velocity projection and asymmetric spring deformation rather than
 * scaling a circular loupe. The source and this dock must remain sibling layers.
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
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentOnSelect by rememberUpdatedState(onSelect)

    val position = remember(items.size) { Animatable(selectedIndex.toFloat()) }
    var pointerDown by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragStretch by remember { mutableFloatStateOf(0f) }
    var dragPosition by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    val displayedIndex = if (dragging) dragPosition else position.value

    LaunchedEffect(selectedIndex) {
        if (!dragging) {
            position.animateTo(
                selectedIndex.toFloat(),
                spring(dampingRatio = 0.78f, stiffness = 390f),
            )
        }
    }

    val pressProgress by animateFloatAsState(
        targetValue = when {
            dragging -> 1f
            pointerDown -> 0.22f
            else -> 0f
        },
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "liquid-dock-press",
    )

    val dockShape = RoundedCornerShape(36.dp)
    val indicatorShape = RoundedCornerShape(31.dp)
    val tabsBackdrop = rememberLayerBackdrop()
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp)
            .padding(bottom = 8.dp)
            .height(74.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .shadow(
                    elevation = 16.dp,
                    shape = dockShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.22f),
                    spotColor = Color(0xFF85BFFF).copy(alpha = 0.10f),
                )
                .clip(dockShape)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { dockShape },
                    effects = {
                        // The dock is wide: a softer frost and a larger lens read as glass,
                        // while the content behind it remains recognisable.
                        blur(22f)
                        lens(
                            refractionHeight = 29f,
                            refractionAmount = 32f,
                            depthEffect = true,
                            chromaticAberration = false,
                        )
                    },
                    highlight = { Highlight(width = 1.15.dp, alpha = 0.92f) },
                    onDrawSurface = {
                        drawRect(Color(0xFF1D2A3D).copy(alpha = 0.24f))
                    },
                )
                .border(
                    width = 0.8.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.48f),
                            Color(0xFFB8D8FF).copy(alpha = 0.18f),
                            Color.White.copy(alpha = 0.07f),
                        ),
                    ),
                    shape = dockShape,
                ),
        ) {
            val slotWidth = (maxWidth - 8.dp) / items.size
            val indicatorOffset = 4.dp + slotWidth * displayedIndex
            val stretch = dragStretch.coerceIn(0f, 1f)

            // An invisible twin of the tab row records the dock and its glyphs.
            // The moving capsule samples this layer together with the live page source,
            // so it refracts the actual dock contents instead of acting like a loupe over
            // the raw screen background.
            Row(
                modifier = Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { dockShape },
                        effects = {
                            blur(8f)
                            lens(20f, 24f)
                        },
                        onDrawSurface = {
                            drawRect(Color(0xFF1D2A3D).copy(alpha = 0.24f))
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
                                tint = Color(0xFFE0E7F1).copy(alpha = 0.86f),
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = item.label,
                                color = Color(0xFFE0E7F1).copy(alpha = 0.86f),
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }
            }

            // The selected capsule remains horizontal. During a drag it becomes clearer,
            // gains a little surface tension and refracts the recorded dock plus live page.
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(slotWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 3.dp, vertical = 5.dp)
                    .graphicsLayer {
                        scaleX = 1f + pressProgress * 0.035f + stretch * 0.075f
                        scaleY = 1f + pressProgress * 0.025f - stretch * 0.012f
                        translationY = -with(density) { 1.5.dp.toPx() } * pressProgress
                    }
                    .clip(indicatorShape)
                    .drawBackdrop(
                        backdrop = combinedBackdrop,
                        shape = { indicatorShape },
                        effects = {
                            val lensProgress = pressProgress.coerceIn(0f, 1f)
                            blur(5.5f + 2.5f * lensProgress)
                            lens(
                                refractionHeight = 12f + 12f * lensProgress,
                                refractionAmount = 15f + 15f * lensProgress,
                                depthEffect = true,
                                chromaticAberration = lensProgress > 0.18f,
                            )
                        },
                        highlight = {
                            Highlight(
                                width = 1.0.dp,
                                alpha = 0.34f + 0.58f * pressProgress,
                            )
                        },
                        onDrawSurface = {
                            // At rest this reads as the deep-blue selected material.
                            // While grabbed, the tint becomes lighter so the refracted
                            // background is visible through the same capsule.
                            drawRect(Color(0xFF14549A).copy(alpha = 0.47f - 0.22f * pressProgress))
                            drawRect(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.12f + 0.13f * pressProgress),
                                        Color(0xFF4A9DFF).copy(alpha = 0.03f),
                                        Color(0xFF061A35).copy(alpha = 0.10f),
                                    ),
                                ),
                            )
                        },
                    ),
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp)
                    .pointerInput(items.size, selectedIndex) {
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            val velocityTracker = VelocityTracker()
                            velocityTracker.addPosition(down.uptimeMillis, down.position)

                            var lastPosition = down.position
                            var didDrag = false
                            var lastHapticIndex = position.value.roundToInt()

                            pointerDown = true

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                if (!change.pressed) {
                                    if (didDrag) {
                                        val slotPx = size.width.toFloat() / items.size.coerceAtLeast(1)
                                        val velocityIndex = if (slotPx > 0f) {
                                            velocityTracker.calculateVelocity().x / slotPx
                                        } else 0f
                                        // A short velocity projection gives a quick flick
                                        // enough momentum to settle on the next destination.
                                        val projected = dragPosition + velocityIndex * 0.14f
                                        val target = projected.roundToInt().coerceIn(items.indices)

                                        dragging = false
                                        pointerDown = false
                                        dragStretch = 0f
                                        currentOnSelect(items[target].route)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (target == selectedIndex) {
                                            scope.launch {
                                                position.animateTo(
                                                    target.toFloat(),
                                                    spring(dampingRatio = 0.72f, stiffness = 420f),
                                                )
                                            }
                                        }
                                    } else {
                                        pointerDown = false
                                    }
                                    break
                                }

                                // This is an observe-only gesture. Child clickables keep
                                // ownership of taps; the dock only takes over horizontal drags.
                                if (change.isConsumed) break

                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val totalDelta = change.position - down.position
                                if (
                                    !didDrag &&
                                    abs(totalDelta.x) > viewConfiguration.touchSlop &&
                                    abs(totalDelta.x) > abs(totalDelta.y) * 1.12f
                                ) {
                                    didDrag = true
                                    dragging = true
                                }

                                if (didDrag) {
                                    val fraction = (change.position.x / size.width.toFloat())
                                    val nextIndex = (fraction * items.size - 0.5f)
                                        .coerceIn(0f, items.lastIndex.toFloat())
                                    dragPosition = nextIndex

                                    val slotPx = size.width.toFloat() / items.size.coerceAtLeast(1)
                                    dragStretch = if (slotPx > 0f) {
                                        (abs(change.position.x - lastPosition.x) / slotPx).coerceIn(0f, 1f)
                                    } else 0f

                                    val crossedIndex = nextIndex.roundToInt()
                                    if (crossedIndex != lastHapticIndex) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        lastHapticIndex = crossedIndex
                                    }
                                }

                                lastPosition = change.position
                            }

                            pointerDown = false
                            if (didDrag && dragging) {
                                dragging = false
                                pointerDown = false
                                dragStretch = 0f
                                scope.launch {
                                    position.animateTo(
                                        selectedIndex.toFloat(),
                                        spring(dampingRatio = 0.78f, stiffness = 390f),
                                    )
                                }
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val distance = abs(displayedIndex - index).coerceIn(0f, 1f)
                    val focus = 1f - distance
                    val scale by animateFloatAsState(
                        targetValue = 1f + focus * 0.035f + pressProgress * focus * 0.025f,
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 480f),
                        label = "nav-icon-scale-$index",
                    )
                    val tint by animateColorAsState(
                        targetValue = if (focus > 0.72f) Color(0xFFBFE2FF) else Color(0xFFE0E7F1).copy(alpha = 0.82f),
                        animationSpec = spring(dampingRatio = 0.9f, stiffness = 600f),
                        label = "nav-icon-tint-$index",
                    )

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
                                onSelect(item.route)
                            }
                            .semantics { selected = index == selectedIndex },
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
                                    .size(22.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    },
                            )
                            Text(
                                text = item.label,
                                color = tint,
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                letterSpacing = 0.16.sp,
                                fontWeight = if (focus > 0.72f) androidx.compose.ui.text.font.FontWeight.SemiBold
                                else androidx.compose.ui.text.font.FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
