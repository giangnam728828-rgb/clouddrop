// Adapted directly from KernelSU's FloatingBottomBar.kt.
// Upstream: https://github.com/tiann/KernelSU/blob/main/manager/app/src/main/java/me/weishu/kernelsu/ui/component/FloatingBottomBar.kt
// License: GPL-3.0. Rendering pipeline: Miuix Backdrop + KernelSU's liquid lens/edge-light implementation.

package app.clouddrop.android.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.lerp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.EdgeLightSource
import top.yukonga.miuix.kmp.material.EdgePeak
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.drawEdgeStroke
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.material.sensor.rememberDeviceTilt
import app.clouddrop.android.ui.kernelsu.liquid.InnerShadow
import app.clouddrop.android.ui.kernelsu.liquid.innerShadow
import app.clouddrop.android.ui.kernelsu.liquid.lens
import app.clouddrop.android.ui.kernelsu.liquid.rememberCombinedBackdrop
import app.clouddrop.android.ui.kernelsu.liquid.vibrancy
import app.clouddrop.android.ui.kernelsu.animation.DampedDragAnimation
import app.clouddrop.android.ui.kernelsu.animation.InteractiveHighlight
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

private val iosIndicatorSpecular = EdgeStroke(
    width = 1.dp,
    bevel = 2.dp,
    color = Color.White.copy(alpha = 0.12f),
    primary = EdgeLightSource(0.5f, -0.3f, -0.05f),
    secondary = EdgeLightSource(0.5f, 0.8f, -0.5f, intensity = 0.4f),
    peak = EdgePeak.Dual,
)

private const val LIGHT_REF_X = 0.5f
private const val LIGHT_REF_Y = 0.7f
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f
private const val GRAVITY_ANGLE_STEP_RAD = (3.0 * PI / 180.0).toFloat()

@Composable
private fun rememberQuantizedGravityAngle(): State<Float> {
    val tiltState = rememberDeviceTilt()
    return remember(tiltState) {
        derivedStateOf {
            val tilt = tiltState.value
            val magnitudeSquared = tilt.gravityX * tilt.gravityX + tilt.gravityY * tilt.gravityY
            if (magnitudeSquared > GRAVITY_DIR_THRESHOLD_SQ) {
                (atan2(tilt.gravityY, tilt.gravityX) / GRAVITY_ANGLE_STEP_RAD)
                    .roundToInt() * GRAVITY_ANGLE_STEP_RAD
            } else {
                (-PI / 2).toFloat()
            }
        }
    }
}

@Composable
private fun rememberGravityRotatedHighlight(
    angle: State<Float>,
    base: EdgeStroke,
    extraDegrees: Float,
): State<EdgeStroke> {
    // Both the dock rim and selected pill share one device sensor subscription.
    // Their light directions differ only by a fixed angle, so a second listener
    // would duplicate sensor callbacks without adding any visual information.
    return remember(angle, base, extraDegrees) {
        derivedStateOf {
            val rad = angle.value + (extraDegrees * PI / 180.0).toFloat()
            base.copy(
                primary = base.primary.copy(
                    x = LIGHT_REF_X + cos(rad),
                    y = LIGHT_REF_Y + sin(rad),
                ),
            )
        }
    }
}

data class GlassNavItem(
    val route: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val selectedIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
)

private val LocalFloatingBottomBarTabScale = staticCompositionLocalOf { { 1f } }
private val LocalFloatingBottomBarItemTint = staticCompositionLocalOf { Color.Unspecified }

@Composable
private fun RowScope.FloatingBottomBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scale = LocalFloatingBottomBarTabScale.current
    Column(
        modifier
            .semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.Tab
                onClick {
                    onClick()
                    true
                }
            }
            .onKeyEvent { event ->
                val activationKey = event.key == Key.Enter ||
                    event.key == Key.NumPadEnter || event.key == Key.Spacebar
                if (activationKey) {
                    if (event.type == KeyEventType.KeyUp) onClick()
                    true
                } else {
                    false
                }
            }
            .focusable()
            .fillMaxHeight()
            .weight(1f)
            .graphicsLayer {
                val s = scale()
                scaleX = s
                scaleY = s
            },
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

/**
 * KernelSU FloatingBottomBar interaction and composition, adapted to CloudDrop routes
 * and Material 3 colors. The renderer uses Miuix Backdrop and KernelSU's lens, edge
 * stroke, device-tilt lighting, rubber-band motion and original press/drag springs.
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
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val accentColor = colors.primary
    val tabContentColor = colors.onSurface
    val surfaceContainer = colors.surfaceContainer
    // RuntimeShader availability is a device capability and does not change while
    // this navigation bar is composed. Cache the check instead of repeating it.
    val isBlurEnabled = remember { isRuntimeShaderSupported() }
    val containerColor = if (isBlurEnabled) surfaceContainer.copy(alpha = 0.4f) else surfaceContainer

    val tabsBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()

    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }

    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset = remember(rubberBandPx) {
        androidx.compose.runtime.derivedStateOf {
            if (totalWidthPx == 0f) {
                0f
            } else {
                val fraction = (offsetAnimation.value / totalWidthPx).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    var currentIndex by remember { mutableIntStateOf(selectedIndex) }
    val onSelectedUpdated by rememberUpdatedState(onSelect)

    fun indexAt(positionX: Float): Int {
        if (tabWidthPx == 0f) return currentIndex
        val horizontalPaddingPx = with(density) { 4.dp.toPx() }
        val logicalX = if (isLtr) positionX else totalWidthPx - positionX
        return ((logicalX - horizontalPaddingPx) / tabWidthPx)
            .toInt()
            .coerceIn(0, items.lastIndex)
    }

    val dampedDragAnimation = remember(animationScope, items.size, density, isLtr) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = selectedIndex.toFloat(),
            valueRange = 0f..items.lastIndex.toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.14f,
            canDrag = { offset -> offset.x in 0f..totalWidthPx },
            onDragStarted = { position ->
                updateValue(indexAt(position.x).toFloat())
            },
            onDragStopped = {
                val targetIndex = targetValue.roundToInt().coerceIn(0, items.lastIndex)
                if (currentIndex != targetIndex) {
                    currentIndex = targetIndex
                    onSelectedUpdated(items[targetIndex].route)
                }
                updateValue(targetIndex.toFloat())
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDragCancelled = {
                updateValue(currentIndex.toFloat())
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0f && dragAmount.x != 0f) {
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .coerceIn(0f, items.lastIndex.toFloat()),
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            },
        )
    }

    LaunchedEffect(selectedIndex) {
        if (currentIndex != selectedIndex) {
            currentIndex = selectedIndex
            dampedDragAnimation.animateToValue(selectedIndex.toFloat())
        }
    }

    fun activateTab(index: Int) {
        if (index !in items.indices) return
        if (currentIndex != index) {
            currentIndex = index
            onSelectedUpdated(items[index].route)
        }
        dampedDragAnimation.animateToValue(index.toFloat())
    }

    val interactiveHighlight = remember(animationScope, tabWidthPx, dampedDragAnimation) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, _ ->
                    Offset(
                        if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset.value
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset.value,
                        size.height / 2f,
                    )
                },
            )
        } else {
            null
        }
    }

    // One sensor stream drives both rim lights; avoid registering duplicate
    // SENSOR_DELAY_GAME listeners for the same phone orientation.
    val gravityAngle = rememberQuantizedGravityAngle()
    val baseHighlight = rememberGravityRotatedHighlight(
        gravityAngle,
        iosIndicatorSpecular,
        extraDegrees = -45f,
    )
    val pillHighlight = rememberGravityRotatedHighlight(
        gravityAngle,
        iosIndicatorSpecular,
        extraDegrees = 90f,
    )
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)
    val tabContent: @Composable RowScope.((Int) -> Unit) -> Unit = { activate ->
        items.forEachIndexed { index, item ->
            val selected = currentIndex == index
            val localTint = LocalFloatingBottomBarItemTint.current
            val tint = if (localTint != Color.Unspecified) {
                localTint
            } else if (selected) {
                accentColor
            } else {
                colors.onSurfaceVariant
            }
            FloatingBottomBarItem(
                selected = selected,
                onClick = { activate(index) },
            ) {
                Icon(
                    imageVector = if (selected) item.selectedIcon ?: item.icon else item.icon,
                    contentDescription = item.label,
                    tint = tint,
                    modifier = Modifier
                        .width(23.dp)
                        .height(23.dp),
                )
                Text(
                    text = item.label,
                    color = tint,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }

    val pillShape = CircleShape

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 8.dp)
            .height(64.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { coordinates ->
                    totalWidthPx = coordinates.size.width.toFloat()
                    val contentWidthPx = totalWidthPx - with(density) { 8.dp.toPx() }
                    tabWidthPx = (contentWidthPx / items.size).coerceAtLeast(0f)
                }
                .selectableGroup()
                .graphicsLayer { translationX = panelOffset.value }
                .dropShadow(
                    shape = pillShape,
                    shadow = Shadow(
                        radius = 10.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.2f else 0.1f,
                    ),
                )
                .then(
                    if (isBlurEnabled) {
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                padding = maxOf(padding, 40.dp.toPx())
                                vibrancy()
                                blur(2.5.dp.toPx(), 2.5.dp.toPx())
                                lens(
                                    refractionHeight = 16.dp.toPx(),
                                    refractionAmount = 14.dp.toPx(),
                                )
                            },
                            onDrawFront = { drawEdgeStroke(pillShape, baseHighlight.value, 0.75f) },
                            layerBlock = {
                                val width = size.width.coerceAtLeast(1f)
                                val scale = lerp(1f, 1f + 10.dp.toPx() / width, dampedDragAnimation.pressProgress)
                                scaleX = scale
                                scaleY = scale
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                    } else {
                        Modifier.background(containerColor, pillShape)
                    }
                )
                .then(
                    if (isBlurEnabled && interactiveHighlight != null) {
                        interactiveHighlight.modifier.then(interactiveHighlight.gestureModifier)
                    } else {
                        Modifier
                    },
                )
                .then(dampedDragAnimation.modifier)
                .height(64.dp)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(
                LocalFloatingBottomBarTabScale provides { 1f },
                LocalFloatingBottomBarItemTint provides tabContentColor,
            ) {
                tabContent(::activateTab)
            }
        }

        if (isBlurEnabled) {
        CompositionLocalProvider(
            LocalFloatingBottomBarTabScale provides {
                lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
            },
            LocalFloatingBottomBarItemTint provides accentColor,
        ) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer { translationX = panelOffset.value }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { pillShape },
                        effects = {
                            vibrancy()
                            blur(2.5.dp.toPx(), 2.5.dp.toPx())
                            lens(refractionHeight = 16.dp.toPx(), refractionAmount = 14.dp.toPx())
                        },
                        onDrawSurface = { drawRect(containerColor) },
                    )
                    .then(interactiveHighlight?.modifier ?: Modifier)
                    // The invisible sampling row must occupy the exact same four tab slots
                    // as the visible Row; otherwise the lens samples icons at shifted x positions.
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = { tabContent(::activateTab) },
            )
        }

        }
        if (tabWidthPx > 0f) {
            val tabWidthDp = with(density) { tabWidthPx.toDp() }
            Box(
                Modifier
                    .padding(horizontal = 4.dp)
                    .graphicsLayer {
                        val progressOffset = dampedDragAnimation.value * tabWidthPx
                        translationX = if (isLtr) {
                            progressOffset + panelOffset.value
                        } else {
                            -progressOffset + panelOffset.value
                        }
                    }
                    .then(
                        if (isBlurEnabled) {
                            Modifier
                                .drawBackdrop(
                                    backdrop = combinedBackdrop,
                                    shape = { pillShape },
                                    effects = {
                                        val progress = dampedDragAnimation.pressProgress
                                        lens(
                                            refractionHeight = 7.dp.toPx() * progress,
                                            refractionAmount = 9.dp.toPx() * progress,
                                            depthEffect = true,
                                            chromaticAberration = 0.2f,
                                        )
                                    },
                                    onDrawFront = {
                                        drawEdgeStroke(
                                            pillShape,
                                            pillHighlight.value,
                                            dampedDragAnimation.pressProgress,
                                        )
                                    },
                                    layerBlock = {
                                        scaleX = dampedDragAnimation.scaleX
                                        scaleY = dampedDragAnimation.scaleY
                                        val velocity = dampedDragAnimation.velocity / 10f
                                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                                    },
                                    onDrawSurface = {
                                        val progress = dampedDragAnimation.pressProgress
                                        drawRect(
                                            color = if (!isDark) Color.Black.copy(alpha = 0.1f)
                                            else Color.White.copy(alpha = 0.1f),
                                            alpha = 1f - progress,
                                        )
                                        drawRect(Color.Black.copy(alpha = 0.03f * progress))
                                    },
                                )
                                .innerShadow(shape = pillShape) {
                                    InnerShadow(
                                        radius = 6.dp * dampedDragAnimation.pressProgress,
                                        color = Color.Black.copy(alpha = 0.15f),
                                        alpha = dampedDragAnimation.pressProgress,
                                    )
                                }
                        } else {
                            Modifier.background(colors.primary.copy(alpha = 0.15f), pillShape)
                        },
                    )
                    .height(56.dp)
                    .width(tabWidthDp),
            )
        }
    }
}
