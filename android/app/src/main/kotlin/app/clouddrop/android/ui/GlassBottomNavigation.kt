package app.clouddrop.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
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
    var settling by remember { mutableStateOf(false) }
    var dragStretch by remember { mutableFloatStateOf(0f) }
    var dragPosition by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    val displayedIndex = if (dragging || settling) dragPosition else position.value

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
            pointerDown -> 0.78f
            else -> 0f
        },
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "liquid-dock-press",
    )

    val dockShape = remember { Capsule() }
    val indicatorShape = remember { Capsule() }
    val tabsBackdrop = rememberLayerBackdrop()
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)
    val isDark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme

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
                        vibrancy()
                        blur(with(density) { 14.dp.toPx() })
                        lens(
                            refractionHeight = with(density) { 13.dp.toPx() },
                            refractionAmount = with(density) { 23.dp.toPx() },
                            depthEffect = true,
                            chromaticAberration = false,
                        )
                    },
                    highlight = {
                        Highlight.Default.copy(alpha = if (isDark) 0.62f else 0.88f)
                    },
                    shadow = { Shadow(alpha = if (isDark) 0.18f else 0.10f) },
                    onDrawSurface = {
                        drawRect(
                            if (isDark) Color(0xFF35404D).copy(alpha = 0.23f)
                            else Color.White.copy(alpha = 0.48f)
                        )
                    },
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
                            vibrancy()
                            blur(with(density) { 8.dp.toPx() })
                            lens(
                                refractionHeight = with(density) { 10.dp.toPx() } * pressProgress,
                                refractionAmount = with(density) { 15.dp.toPx() } * pressProgress,
                                depthEffect = true,
                            )
                        },
                        highlight = {
                            Highlight.Default.copy(alpha = pressProgress * 0.62f)
                        },
                        onDrawSurface = {
                            drawRect(
                                if (isDark) Color(0xFF35404D).copy(alpha = 0.18f)
                                else Color.White.copy(alpha = 0.34f)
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
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = item.label,
                                color = scheme.onSurface.copy(alpha = 0.84f),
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
                        scaleX = 1f + pressProgress * 0.055f + stretch * 0.070f
                        scaleY = 1f + pressProgress * 0.035f - stretch * 0.014f
                        translationY = -with(density) { 2.dp.toPx() } * pressProgress
                    }
                    .clip(indicatorShape)
                    .drawBackdrop(
                        backdrop = combinedBackdrop,
                        shape = { indicatorShape },
                        effects = {
                            val lensProgress = pressProgress.coerceIn(0f, 1f)
                            vibrancy()
                            blur(with(density) { (5.dp + 3.dp * lensProgress).toPx() })
                            lens(
                                refractionHeight = with(density) { (3.dp + 10.dp * lensProgress).toPx() },
                                refractionAmount = with(density) { (5.dp + 18.dp * lensProgress).toPx() },
                                depthEffect = true,
                                chromaticAberration = lensProgress > 0.40f,
                            )
                        },
                        highlight = {
                            Highlight.Default.copy(alpha = 0.28f + 0.68f * pressProgress)
                        },
                        shadow = {
                            Shadow(alpha = 0.12f + 0.18f * pressProgress)
                        },
                        innerShadow = {
                            InnerShadow(
                                radius = 5.dp * pressProgress,
                                alpha = 0.18f * pressProgress,
                            )
                        },
                        onDrawSurface = {
                            // Resting selection is a restrained blue glass tint.
                            // Press/drag clears the tint so the live refracted source reads.
                            val tintAlpha = 0.19f - 0.14f * pressProgress
                            drawRect(
                                (if (isDark) Color(0xFF2E83E8) else Color(0xFF2779D8))
                                    .copy(alpha = tintAlpha)
                            )
                            drawRect(Color.White.copy(alpha = 0.025f + 0.045f * pressProgress))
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
                                        settling = true
                                        dragStretch = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val releasePosition = dragPosition
                                        scope.launch {
                                            // Snap the animation value to the finger's final
                                            // position before handing selection back to NavHost.
                                            // This prevents the indicator jumping to the old tab.
                                            position.snapTo(releasePosition)
                                            settling = false
                                            currentOnSelect(items[target].route)
                                            if (target == selectedIndex) {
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
                                settling = true
                                dragStretch = 0f
                                val releasePosition = dragPosition
                                scope.launch {
                                    position.snapTo(releasePosition)
                                    settling = false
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
                        targetValue = if (focus > 0.72f) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.92f),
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
