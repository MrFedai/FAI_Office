/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.positionChanged
import org.faioffice.app.theme.FaiAlpha
import org.faioffice.app.theme.FaiColors
import org.faioffice.engines.pdf.PdfRect

/*
 * The text layer over the PDF canvas (PHASE4_PLAN P4.5): search matches and the selection drawn over the pages, the
 * selection gestures, and the conversions between viewport pixels and page points. It sits on the canvas itself
 * (PdfCanvas), before the zoom, tap and scroll handlers: a mouse press is the layer's (drag selects, double click
 * selects a word, Shift + click extends, a click without a drag stays a tap for links); a finger keeps scrolling,
 * pinching and double tapping, and only a long press (a word, then a drag extends it) or a drag on a handle selects.
 */

/** Share of the viewport above a revealed match: it lands in the upper third, not at the very edge. */
private const val REVEAL_SHARE = 3f

/** [rect] of [page] (page points) in viewport pixels. */
fun PdfViewerState.toViewport(
    page: Int,
    rect: PdfRect,
): Rect {
    val left = layout.pageLeft(page, scale, viewportWidth) - scrollX
    val top = layout.pageTop(page, scale) - scrollY
    return Rect(
        left + rect.left.toFloat() * scale,
        top + rect.top.toFloat() * scale,
        left + rect.right.toFloat() * scale,
        top + rect.bottom.toFloat() * scale,
    )
}

/**
 * The point of the page nearest to [point] (viewport pixels), clamped into that page: a drag beside or between pages
 * still moves the selection. Null before the first layout.
 */
fun PdfViewerState.pagePointNear(point: Offset): PdfPagePoint? {
    if (viewportWidth <= 0f) return null
    val y = scrollY + point.y
    val page = layout.pageAt(y, scale)
    val x = (scrollX + point.x - layout.pageLeft(page, scale, viewportWidth)) / scale
    val xPt = x.coerceIn(0f, layout.widthPt(page))
    val yPt = ((y - layout.pageTop(page, scale)) / scale).coerceIn(0f, layout.heightPt(page))
    return PdfPagePoint(page, xPt.toDouble(), yPt.toDouble())
}

/** Scrolls just enough to show [rect] of [page]: a match out of view lands in the upper third of the viewport. */
fun PdfViewerState.reveal(
    page: Int,
    rect: PdfRect,
) {
    if (viewportHeight <= 0f) return
    val box = toViewport(page, rect)
    val dy = if (box.top < 0f || box.bottom > viewportHeight) box.top - viewportHeight / REVEAL_SHARE else 0f
    val dx = if (box.left < 0f || box.right > viewportWidth) box.left - viewportWidth / REVEAL_SHARE else 0f
    if (dx != 0f || dy != 0f) scrollBy(dx, dy)
}

/** Where the handle of [end] stands (viewport pixels): under the first character's start, the last one's end. */
fun PdfViewerState.handleCentre(
    selection: PdfSelectionState,
    end: SelectionEnd,
    radius: Float,
): Offset? {
    val (page, box) = selection.endBox(end) ?: return null
    val rect = toViewport(page, box)
    val x = if (end == SelectionEnd.Start) rect.left else rect.right
    return Offset(x, rect.bottom + radius)
}

/** Colours of the text layer: the theme's `primary` for the selection, `warn` for matches (DESIGN.md, P4.5). */
internal class TextLayerColors(
    colors: FaiColors,
) {
    val selection = colors.primary.copy(alpha = FaiAlpha.PDF_SELECTION)
    val match = colors.warn.copy(alpha = FaiAlpha.PDF_MATCH)
    val current = colors.warn.copy(alpha = FaiAlpha.PDF_MATCH_CURRENT)
    val currentLine = colors.warn
    val handle = colors.primary
}

/**
 * Draws the matches of [search] (the current one stronger and outlined) and the selection of [selection] over the
 * visible pages, then the selection handles when the selection was made by touch. [handleRadius] and [line] are pixels.
 */
internal fun DrawScope.drawTextLayer(
    state: PdfViewerState,
    selection: PdfSelectionState?,
    search: PdfSearchState?,
    colors: TextLayerColors,
    handleRadius: Float,
    line: Float,
) {
    if (selection == null && search == null) return
    selection?.textVersion // a page text that arrives redraws
    val pages = state.layout.pagesBetween(state.scrollY, state.scrollY + state.viewportHeight, state.scale)
    val current = search?.current
    for (page in pages) {
        search?.matchesOn(page)?.forEach { match ->
            val isCurrent = match == current
            for (rect in match.rects) {
                val box = state.toViewport(page, rect)
                drawRect(if (isCurrent) colors.current else colors.match, box.topLeft, box.size)
                if (isCurrent) drawRect(colors.currentLine, box.topLeft, box.size, style = Stroke(line))
            }
        }
        selection?.rectsOn(page)?.forEach { rect ->
            val box = state.toViewport(page, rect)
            drawRect(colors.selection, box.topLeft, box.size)
        }
    }
    if (selection != null && selection.touchHandles) {
        for (end in SelectionEnd.entries) {
            val centre = state.handleCentre(selection, end, handleRadius) ?: continue
            drawLine(colors.handle, centre.copy(y = centre.y - handleRadius * 2), centre, line * 2)
            drawCircle(colors.handle, handleRadius, centre)
        }
    }
}

/**
 * Mouse selection: drag selects from the press, double click selects a word, Shift + click extends the selection; a
 * click that does not drag clears it and goes on to [tap] (links). Every mouse press is consumed here, so the zoom
 * double tap and the drag scroll below are left to touch.
 */
internal suspend fun PointerInputScope.mouseSelection(
    state: PdfViewerState,
    selection: PdfSelectionState,
    tap: State<((Offset) -> Unit)?>,
) {
    var lastUp = 0L
    var lastPosition = Offset.Zero
    var clicks = 0
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.type != PointerType.Mouse || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        val shift = currentEvent.keyboardModifiers.isShiftPressed
        val soon = down.uptimeMillis - lastUp < viewConfiguration.doubleTapTimeoutMillis
        val close = (down.position - lastPosition).getDistance() < viewConfiguration.touchSlop
        clicks = if (soon && close) clicks + 1 else 1
        down.consume()
        selection.touchHandles = false
        val start = state.pagePointNear(down.position)
        if (start != null && shift) selection.extendTo(start)
        if (start != null && !shift && clicks >= 2) selection.selectWord(start)
        var dragging = false
        var change: PointerInputChange? = down
        while (change != null && change.pressed) {
            change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            if (change == null) break
            change.consume()
            if (!change.pressed) {
                lastUp = change.uptimeMillis
                lastPosition = change.position
                break
            }
            if (!dragging && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                dragging = true
                if (start != null && !shift && clicks == 1) selection.startAt(start)
            }
            if (dragging) dragTo(state, selection, change.position)
        }
        if (!dragging && !shift && clicks == 1) {
            selection.clear()
            tap.value?.invoke(down.position)
        }
    }
}

/**
 * Touch selection: a long press selects the word under the finger and a drag before lifting extends it; a press on a
 * handle drags that end. Anything else (scroll, pinch, tap, double tap) is left alone.
 */
internal suspend fun PointerInputScope.touchSelection(
    state: PdfViewerState,
    selection: PdfSelectionState,
    handleRadius: Float,
    handleReach: Float,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.type == PointerType.Mouse) return@awaitEachGesture
        val handle =
            if (selection.touchHandles) {
                SelectionEnd.entries.firstOrNull { end ->
                    val centre = state.handleCentre(selection, end, handleRadius)
                    centre != null && (centre - down.position).getDistance() <= handleReach
                }
            } else {
                null
            }
        if (handle != null) {
            down.consume()
            selection.grab(handle)
            dragSelection(down.id, state, selection)
            return@awaitEachGesture
        }
        val gone = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitLeave(down) }
        if (gone != null) return@awaitEachGesture
        val point = state.pagePointAt(down.position) ?: return@awaitEachGesture
        down.consume()
        selection.touchHandles = true
        selection.selectWord(point)
        dragSelection(down.id, state, selection)
    }
}

/** Waits until the finger of [down] lifts, moves past the slop, another finger joins or someone takes it. */
private suspend fun AwaitPointerEventScope.awaitLeave(down: PointerInputChange): Boolean {
    var left = false
    while (!left) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == down.id }
        left = change == null || !change.pressed || change.isConsumed || event.changes.size > 1 ||
            (change.position - down.position).getDistance() > viewConfiguration.touchSlop
    }
    return true
}

/** Extends the selection with pointer [id] until it lifts, consuming its events (no scroll meanwhile). */
private suspend fun AwaitPointerEventScope.dragSelection(
    id: PointerId,
    state: PdfViewerState,
    selection: PdfSelectionState,
) {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == id } ?: return
        change.consume()
        if (!change.pressed) return
        if (change.positionChanged()) dragTo(state, selection, change.position)
    }
}

/** Moves the selection's moving end to [position]; past the top or bottom edge the canvas scrolls with it. */
private fun dragTo(
    state: PdfViewerState,
    selection: PdfSelectionState,
    position: Offset,
) {
    when {
        position.y < 0f -> state.scrollBy(0f, position.y)
        position.y > state.viewportHeight -> state.scrollBy(0f, position.y - state.viewportHeight)
    }
    state.pagePointNear(position)?.let(selection::extendTo)
}
