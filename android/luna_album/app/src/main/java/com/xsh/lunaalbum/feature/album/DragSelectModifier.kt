// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Callbacks and grid-hit helpers for long-press drag selection (FR-015). */
internal object DragSelectModifier {
    data class Callbacks(
        val onStart: (Int) -> Unit,
        val onMove: (Int) -> Unit,
        val onEnd: () -> Unit,
    )
}

/**
 * Long-press + XY drag range selection modifier for [LazyVerticalGrid] (FR-015).
 *
 * Keys [pointerInput] strictly on [gridState] (never on `selectMode`) so
 * entering selection mode mid-gesture does not cancel the active drag coroutine.
 * Auto-scrolls smoothly when the pointer enters the top or bottom edge zone.
 */
@Composable
internal fun rememberDragSelectModifier(
    gridState: LazyGridState,
    gridPadding: Dp,
    gridGap: Dp,
    callbacks: DragSelectModifier.Callbacks,
): Modifier {
    val current by rememberUpdatedState(callbacks)
    val density = LocalDensity.current
    val paddingPx = with(density) { gridPadding.toPx() }
    val gapPx = with(density) { gridGap.toPx() }
    val edgeZonePx = with(density) { AUTO_SCROLL_EDGE.toPx() }
    val maxStepPx = with(density) { AUTO_SCROLL_STEP.toPx() }

    var autoScrollStep by remember { mutableFloatStateOf(0f) }
    var dragPointer by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(autoScrollStep) {
        if (autoScrollStep == 0f) return@LaunchedEffect
        while (isActive) {
            gridState.scrollBy(autoScrollStep)
            dragPointer?.let { pos ->
                itemIndexAt(gridState, pos, paddingPx, gapPx, fallbackNearest = true)
                    ?.let { current.onMove(it) }
            }
            delay(AUTO_SCROLL_FRAME_MS)
        }
    }

    return Modifier.pointerInput(gridState) {
        detectDragGesturesAfterLongPress(
            onDragStart = { position ->
                dragPointer = position
                itemIndexAt(gridState, position, paddingPx, gapPx, fallbackNearest = false)
                    ?.let { current.onStart(it) }
            },
            onDrag = { change, _ ->
                change.consume()
                val pos = change.position
                dragPointer = pos
                itemIndexAt(gridState, pos, paddingPx, gapPx, fallbackNearest = true)
                    ?.let { current.onMove(it) }
                autoScrollStep = computeAutoScrollStep(
                    pointerY = pos.y,
                    viewportHeight = size.height.toFloat(),
                    edgeZonePx = edgeZonePx,
                    maxStepPx = maxStepPx,
                )
            },
            onDragEnd = {
                autoScrollStep = 0f
                dragPointer = null
                current.onEnd()
            },
            onDragCancel = {
                autoScrollStep = 0f
                dragPointer = null
                current.onEnd()
            },
        )
    }
}

/**
 * Resolves the grid item index under [position]. Handles Compose's contentPadding
 * coordinate shift on both axes and bridges inter-tile gaps so X/Y sweeps stay
 * continuous.
 */
internal fun itemIndexAt(
    gridState: LazyGridState,
    position: Offset,
    horizontalPaddingPx: Float,
    gapTolerancePx: Float,
    fallbackNearest: Boolean,
): Int? {
    val layoutInfo = gridState.layoutInfo
    val items = layoutInfo.visibleItemsInfo
    if (items.isEmpty()) return null
    val minOffsetX = items.minOf { it.offset.x }
    val xShift = if (minOffsetX < horizontalPaddingPx / HALF) horizontalPaddingPx else 0f
    val adjX = position.x - xShift
    val adjY = position.y - layoutInfo.beforeContentPadding

    val direct = items.firstOrNull { info ->
        adjX >= info.offset.x &&
            adjX < info.offset.x + info.size.width &&
            adjY >= info.offset.y &&
            adjY < info.offset.y + info.size.height
    }
    val withinGap = if (direct == null) {
        items.filter { info ->
            adjX >= info.offset.x - gapTolerancePx &&
                adjX <= info.offset.x + info.size.width + gapTolerancePx &&
                adjY >= info.offset.y - gapTolerancePx &&
                adjY <= info.offset.y + info.size.height + gapTolerancePx
        }.minByOrNull { info -> distanceSquaredToCenter(info, adjX, adjY) }
    } else {
        null
    }
    return when {
        direct != null -> direct.index
        withinGap != null -> withinGap.index
        fallbackNearest -> nearestItemIndex(items, adjX, adjY)
        else -> null
    }
}

private fun nearestItemIndex(items: List<LazyGridItemInfo>, adjX: Float, adjY: Float): Int? {
    val minTop = items.minOf { it.offset.y }
    val maxBottom = items.maxOf { it.offset.y + it.size.height }
    return when {
        adjY < minTop -> items.first().index
        adjY > maxBottom -> items.last().index
        else -> items.minByOrNull { info -> distanceSquaredToCenter(info, adjX, adjY) }?.index
    }
}

private fun distanceSquaredToCenter(info: LazyGridItemInfo, x: Float, y: Float): Float {
    val cx = info.offset.x + info.size.width / HALF
    val cy = info.offset.y + info.size.height / HALF
    val dx = x - cx
    val dy = y - cy
    return dx * dx + dy * dy
}

private fun computeAutoScrollStep(
    pointerY: Float,
    viewportHeight: Float,
    edgeZonePx: Float,
    maxStepPx: Float,
): Float = when {
    viewportHeight <= 0f || edgeZonePx <= 0f -> 0f
    pointerY < edgeZonePx -> -maxStepPx * ((edgeZonePx - pointerY.coerceAtLeast(0f)) / edgeZonePx)
    pointerY > viewportHeight - edgeZonePx ->
        maxStepPx * ((pointerY.coerceAtMost(viewportHeight) - (viewportHeight - edgeZonePx)) / edgeZonePx)
    else -> 0f
}

private const val HALF = 2f
private const val AUTO_SCROLL_FRAME_MS = 16L
private val AUTO_SCROLL_EDGE = 56.dp
private val AUTO_SCROLL_STEP = 18.dp
