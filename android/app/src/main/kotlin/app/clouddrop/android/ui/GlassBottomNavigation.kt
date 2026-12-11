package app.clouddrop.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

data class GlassNavItem(val route: String, val label: String, val icon: ImageVector)

@Composable
fun GlassBottomNavigation(
    items: List<GlassNavItem>,
    selectedRoute: String,
    onSelect: (String) -> Unit,
) {
    val selectedIndex = items.indexOfFirst { it.route == selectedRoute }.coerceAtLeast(0)
    val haptic = LocalHapticFeedback.current
    var dragging by remember { mutableStateOf(false) }
    var dragIndex by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    val animatedIndex by animateFloatAsState(
        targetValue = if (dragging) dragIndex else selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 320f),
        label = "glass-nav-slider",
    )

    Box(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 7.dp)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp)
                .shadow(18.dp, RoundedCornerShape(40.dp), clip = false)
                .clip(RoundedCornerShape(40.dp))
                .background(Color(0xD91B2332))
                .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(40.dp)),
        ) {
            val cellWidth = maxWidth / items.size
            val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
            fun indexAt(x: Float): Float {
                if (widthPx <= 0f) return selectedIndex.toFloat()
                return ((x / widthPx) * items.size - 0.5f).coerceIn(0f, items.lastIndex.toFloat())
            }

            Box(
                modifier = Modifier
                    .offset(x = cellWidth * animatedIndex)
                    .width(cellWidth)
                    .fillMaxHeight()
                    .padding(4.dp)
                    .shadow(10.dp, RoundedCornerShape(32.dp), clip = false)
                    .clip(RoundedCornerShape(32.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF153D78), Color(0xFF102B55), Color(0xFF10223D)),
                        ),
                    )
                    .border(1.dp, Color(0xFF62AFFF).copy(alpha = 0.48f), RoundedCornerShape(32.dp)),
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(widthPx, items.size, selectedIndex) {
                        detectDragGestures(
                            onDragStart = { position ->
                                dragging = true
                                dragIndex = indexAt(position.x)
                            },
                            onDrag = { change, _ ->
                                dragIndex = indexAt(change.position.x)
                                change.consume()
                            },
                            onDragEnd = {
                                val target = dragIndex.roundToInt().coerceIn(items.indices)
                                dragging = false
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(items[target].route)
                            },
                            onDragCancel = {
                                dragging = false
                                dragIndex = selectedIndex.toFloat()
                            },
                        )
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val focus = (1f - abs(animatedIndex - index).coerceIn(0f, 1f)).coerceIn(0f, 1f)
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val scale by animateFloatAsState(
                        targetValue = (1f + focus * 0.12f) * if (pressed) 0.96f else 1f,
                        animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
                        label = "nav-item-scale-$index",
                    )
                    val tint by androidx.compose.animation.animateColorAsState(
                        targetValue = if (focus > 0.72f) Color(0xFF66B5FF) else Color(0xFFD0D8E7),
                        animationSpec = androidx.compose.animation.core.tween(120),
                        label = "nav-item-tint-$index",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Tab,
                            ) { onSelect(item.route) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier.size((21f + focus * 3f).dp).graphicsLayerCompat(scale),
                            )
                            Text(
                                text = item.label,
                                color = tint,
                                fontSize = (11.5f + focus * 0.3f).sp,
                                lineHeight = 15.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.graphicsLayerCompat(scale: Float): Modifier = this.then(
    Modifier.graphicsLayer {
        scaleX = scale
        scaleY = scale
    },
)
