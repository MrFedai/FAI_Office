/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfPageSize
import kotlin.coroutines.CoroutineContext
import kotlin.math.pow
import kotlin.math.roundToInt

/** Zoom factor of one Ctrl + wheel notch and of one Ctrl + plus / minus press. */
private const val WHEEL_STEP = 1.1f
private const val KEY_STEP = 1.25f
private const val MILLI = 1000f

/**
 * Canvas state for [document] (pages [pageSizes], [PdfDocument.pageSizes]): kept while both stay the same; its
 * renders are cancelled and its images dropped when it leaves the composition.
 */
@Composable
fun rememberPdfViewerState(
    document: PdfDocument,
    pageSizes: List<PdfPageSize>,
    cacheBytes: Long = PdfViewerState.CACHE_BYTES,
    renderContext: CoroutineContext = Dispatchers.Default,
): PdfViewerState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val state =
        remember(document, pageSizes, cacheBytes) {
            with(density) {
                PdfViewerState(
                    document,
                    pageSizes,
                    scope,
                    PdfViewerMetrics(
                        gapPx = FaiSpace.s8.toPx(),
                        actualSizeScale = this.density * PdfViewerState.POINTS_TO_DP,
                        cacheBytes = cacheBytes,
                    ),
                    renderContext,
                )
            }
        }
    DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}

/**
 * The PDF viewer canvas (PHASE4_PLAN P4.3): pages in one continuous vertical scroll, zoom by pinch, double tap,
 * Ctrl + wheel and Ctrl + plus / minus, fit page (Ctrl + 0), 100 % (Ctrl + 1) and fit width (Ctrl + 2). Pages are
 * drawn from the tile cache of [state] over low-resolution placeholders; rendering happens off the main thread
 * ([PdfViewerState]). The viewer screen around it (bars, panels, states) is P4.4; a single tap goes to [onTap]
 * (viewport pixels: the screen's links). P4.5: with [selection] the text layer's gestures and highlight join it
 * (PdfTextLayer.kt), and the matches of [search] are drawn over the pages.
 */
@Composable
fun PdfCanvas(
    state: PdfViewerState,
    modifier: Modifier = Modifier,
    onTap: ((Offset) -> Unit)? = null,
    selection: PdfSelectionState? = null,
    search: PdfSearchState? = null,
) {
    val colors = FaiTheme.colors
    val scope = rememberCoroutineScope()
    val tap = rememberUpdatedState(onTap)
    LaunchedEffect(state) { state.run() }
    val vertical = rememberScrollableState { delta -> state.scrollBy(0f, delta).y }
    val horizontal = rememberScrollableState { delta -> state.scrollBy(delta, 0f).x }
    val textColors = remember(colors) { TextLayerColors(colors) }
    val density = LocalDensity.current
    val handleRadius = with(density) { FaiSize.pdfSelectionHandle.toPx() / 2 }
    val handleReach = with(density) { FaiSize.touchMin.toPx() / 2 }
    val line = with(density) { FaiSize.border.toPx() }
    val textGestures =
        if (selection == null) {
            Modifier
        } else {
            Modifier
                .pointerInput(state, selection) { mouseSelection(state, selection, tap) }
                .pointerInput(state, selection) { touchSelection(state, selection, handleRadius, handleReach) }
        }
    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { state.setViewport(it.width.toFloat(), it.height.toFloat()) }
            .then(textGestures)
            .pointerInput(state) { ctrlWheelZoom(state) }
            .pointerInput(state) { pinchZoom(state) }
            .pointerInput(state) {
                detectTapGestures(
                    onTap = { tap.value?.invoke(it) },
                    onDoubleTap = { scope.launch { state.toggleZoom(it) } },
                )
            }.scrollable(vertical, Orientation.Vertical, reverseDirection = true)
            .scrollable(horizontal, Orientation.Horizontal, reverseDirection = true)
            .onKeyEvent { zoomKey(state, it) }
            .focusable(),
    ) {
        drawPdf(state, colors.bg, colors.surface)
        drawTextLayer(state, selection, search, textColors, handleRadius, line)
    }
}

/** Ctrl + wheel (Cmd + wheel on macOS) zooms around the pointer; the plain wheel scrolls (the scrollables). */
private suspend fun PointerInputScope.ctrlWheelZoom(state: PdfViewerState) =
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val zoomKey = event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed
            if (event.type != PointerEventType.Scroll || !zoomKey) continue
            val change = event.changes.firstOrNull() ?: continue
            val notches = change.scrollDelta.y
            if (notches != 0f) state.zoomBy(WHEEL_STEP.pow(-notches), change.position)
            event.changes.forEach { it.consume() }
        }
    }

/** Two or more fingers zoom around their centre and pan with it; one finger is left to the scrollables. */
private suspend fun PointerInputScope.pinchZoom(state: PdfViewerState) =
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val pan = event.calculatePan()
                val zoom = event.calculateZoom()
                state.scrollBy(-pan.x, -pan.y)
                if (zoom != 1f) state.zoomBy(zoom, event.calculateCentroid(useCurrent = true))
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }

private fun zoomKey(
    state: PdfViewerState,
    event: KeyEvent,
): Boolean {
    if (event.type != KeyEventType.KeyDown || !(event.isCtrlPressed || event.isMetaPressed)) return false
    val centre = Offset(state.viewportWidth / 2, state.viewportHeight / 2)
    when (event.key) {
        Key.Equals, Key.Plus, Key.NumPadAdd -> state.zoomBy(KEY_STEP, centre)
        Key.Minus, Key.NumPadSubtract -> state.zoomBy(1 / KEY_STEP, centre)
        Key.Zero, Key.NumPad0 -> state.fitPage()
        Key.One, Key.NumPad1 -> state.actualSize()
        Key.Two, Key.NumPad2 -> state.fitWidth()
        else -> return false
    }
    return true
}

/**
 * Draws the visible pages: [paper] where nothing is rendered yet, the placeholder scaled to the page, the tiles of
 * the previous render scale, then those of the current one. Only cache look-ups and image draws: no rendering here.
 */
internal fun DrawScope.drawPdf(
    state: PdfViewerState,
    background: Color,
    paper: Color,
) {
    state.tileVersion // a new tile redraws
    drawRect(background)
    val scale = state.scale
    val layout = state.layout
    val pages = layout.pagesBetween(state.scrollY, state.scrollY + state.viewportHeight, scale)
    for (page in pages) {
        val left = layout.pageLeft(page, scale, state.viewportWidth) - state.scrollX
        val top = layout.pageTop(page, scale) - state.scrollY
        val width = layout.pageWidth(page, scale)
        val height = layout.pageHeight(page, scale)
        drawRect(paper, Offset(left, top), Size(width, height))
        state.cache[TileKey.placeholder(page)]?.let { image ->
            val x0 = left.roundToInt()
            val y0 = top.roundToInt()
            drawImage(
                image,
                dstOffset = IntOffset(x0, y0),
                dstSize = IntSize((left + width).roundToInt() - x0, (top + height).roundToInt() - y0),
                filterQuality = FilterQuality.Low,
            )
        }
        if (state.previousMilli != 0) drawTiles(state, page, state.previousMilli, left, top)
        drawTiles(state, page, state.renderMilli, left, top)
    }
}

private fun DrawScope.drawTiles(
    state: PdfViewerState,
    page: Int,
    milli: Int,
    left: Float,
    top: Float,
) {
    if (milli == 0) return
    val range = state.visibleTiles(page, milli) ?: return
    val toScreen = state.scale / (milli / MILLI)
    val tile = TileKey.TILE_PX
    val pageWidth = state.renderedWidth(page, milli)
    val pageHeight = state.renderedHeight(page, milli)
    for (row in range.firstRow..range.lastRow) {
        for (column in range.firstColumn..range.lastColumn) {
            val image = state.cache[TileKey(page, milli, column, row)] ?: continue
            // Edges rounded from the same values for neighbours: no seams between tiles at any zoom.
            val x0 = (left + column * tile * toScreen).roundToInt()
            val y0 = (top + row * tile * toScreen).roundToInt()
            val x1 = (left + minOf(pageWidth, (column + 1) * tile) * toScreen).roundToInt()
            val y1 = (top + minOf(pageHeight, (row + 1) * tile) * toScreen).roundToInt()
            val srcWidth = minOf(image.width, pageWidth - column * tile)
            val srcHeight = minOf(image.height, pageHeight - row * tile)
            drawImage(
                image,
                srcSize = IntSize(srcWidth, srcHeight),
                dstOffset = IntOffset(x0, y0),
                dstSize = IntSize(x1 - x0, y1 - y0),
                filterQuality = FilterQuality.Low,
            )
        }
    }
}
