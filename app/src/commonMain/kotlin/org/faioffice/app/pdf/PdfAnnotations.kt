/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.faioffice.engines.pdf.PdfAnnotating
import org.faioffice.engines.pdf.PdfAnnotation
import org.faioffice.engines.pdf.PdfAnnotationDraft
import org.faioffice.engines.pdf.PdfAnnotationKind
import org.faioffice.engines.pdf.PdfPoint
import org.faioffice.engines.pdf.PdfRect
import org.faioffice.engines.pdf.PdfResult

/** What a gesture on the page does while annotating (DESIGN.md "PDF annotations"). */
enum class AnnotationTool(
    val kind: PdfAnnotationKind?,
) {
    /** Tap selects an annotation, a drag on the selected one moves it; otherwise the page scrolls. */
    Select(null),
    Highlight(PdfAnnotationKind.Highlight),
    Underline(PdfAnnotationKind.Underline),
    StrikeOut(PdfAnnotationKind.StrikeOut),

    /** A drag draws one ink stroke. */
    Pen(PdfAnnotationKind.Ink),

    /** A tap places a sticky note (its text is asked for). */
    Note(PdfAnnotationKind.Note),

    /** A tap places a text box (its text is asked for). */
    Text(PdfAnnotationKind.FreeText),
    ;

    /** Markup tools mark the text selection: a finished selection becomes a highlight, underline or strikeout. */
    val marksText: Boolean get() = kind?.isTextMarkup == true

    /** Tools placed by a tap: the text is asked for first. */
    val placesText: Boolean get() = this == Note || this == Text
}

/** Pen thickness in PDF points (a property of the document, like the colour). */
enum class PenWidth(
    val points: Double,
) {
    Thin(1.0),
    Medium(2.5),
    Thick(5.0),
}

/** An annotation on the page: page [page], index [index] in the engine's list of that page. */
data class AnnotationRef(
    val page: Int,
    val index: Int,
)

/** The text dialog: a new note or text box at [at] on [page], or a new text for [edit]. */
data class AnnotationTextRequest(
    val tool: AnnotationTool,
    val page: Int,
    val at: PdfPoint,
    val edit: AnnotationRef? = null,
    val text: String = "",
)

/**
 * Annotation editing in the viewer (PHASE4_PLAN P4.6) over the open document's [engine]. Holds the annotation mode
 * ([active], [tool], [color], [penWidth]), the selected annotation, a pen stroke being drawn, the text dialog, and the
 * annotation lists of the pages it has read ([annotationsOn]; a few small records per page, no images: the tile cache
 * stays the only cache). Every change goes to the engine on its thread, the page's list is read again and
 * [onChanged] tells the viewer (its tiles of that page are drawn again, the document is marked unsaved).
 */
@Stable
class PdfAnnotationState(
    private val engine: PdfAnnotating,
    val pageCount: Int,
    initialColor: Int,
    private val onChanged: (page: Int) -> Unit,
) {
    var active: Boolean by mutableStateOf(false)

    var tool: AnnotationTool by mutableStateOf(AnnotationTool.Select)

    /** The colour new annotations get (`0xAARRGGBB`, one of the annotation palette tokens). */
    var color: Int by mutableIntStateOf(initialColor)

    var penWidth: PenWidth by mutableStateOf(PenWidth.Medium)

    var selected: AnnotationRef? by mutableStateOf(null)
        private set

    /** The annotation panel (list) is open. */
    var listOpen: Boolean by mutableStateOf(false)

    /** Page and points of the pen stroke being drawn. */
    var stroke: Pair<Int, List<PdfPoint>>? by mutableStateOf(null)
        private set

    /** How far the selected annotation is being dragged (page points), drawn until the move lands. */
    var dragOffset: PdfPoint? by mutableStateOf(null)
        private set

    var textRequest: AnnotationTextRequest? by mutableStateOf(null)

    /** The last change the engine refused (a strip says so until the next change). */
    var failed: Boolean by mutableStateOf(false)

    private var lists: Map<Int, List<PdfAnnotation>> by mutableStateOf(emptyMap())

    /** Whether every page's list has been read (the panel). */
    var allLoaded: Boolean by mutableStateOf(false)
        private set

    /** The annotations of [page] read so far; empty until [load]. */
    fun annotationsOn(page: Int): List<PdfAnnotation> = lists[page].orEmpty()

    /** Every annotation read so far, page by page (the panel). */
    val rows: List<Pair<Int, PdfAnnotation>>
        get() = lists.keys.sorted().flatMap { page -> lists.getValue(page).map { page to it } }

    val selectedAnnotation: PdfAnnotation?
        get() = selected?.let { ref -> annotationsOn(ref.page).firstOrNull { it.index == ref.index } }

    /** Reads the annotations of [page] unless known. */
    suspend fun load(page: Int) {
        if (page !in 0 until pageCount || page in lists) return
        read(page)
    }

    /** Reads every page's list (the panel), page by page. */
    suspend fun loadAll() {
        for (page in 0 until pageCount) load(page)
        allLoaded = true
    }

    fun choose(next: AnnotationTool) {
        tool = if (tool == next && next != AnnotationTool.Select) AnnotationTool.Select else next
        stroke = null
        if (tool != AnnotationTool.Select) selected = null
    }

    fun select(ref: AnnotationRef?) {
        selected = ref
        dragOffset = null
    }

    /** Leaves annotation mode: tool back to select, nothing selected, nothing half drawn. */
    fun close() {
        active = false
        tool = AnnotationTool.Select
        selected = null
        stroke = null
        dragOffset = null
        textRequest = null
    }

    /** The topmost annotation under [point] (with [slop] points around small ones), or null. */
    fun hit(
        point: PdfPagePoint,
        slop: Double,
    ): AnnotationRef? {
        val found =
            annotationsOn(point.page).lastOrNull { a ->
                val r = a.rect
                point.xPt in r.left - slop..r.right + slop && point.yPt in r.top - slop..r.bottom + slop
            } ?: return null
        return AnnotationRef(point.page, found.index)
    }

    // ---- Pen ----

    fun startStroke(at: PdfPagePoint) {
        stroke = at.page to listOf(PdfPoint(at.xPt, at.yPt))
    }

    /** The stroke goes on to [at] (points of the stroke's own page, so it may run past the page edge). */
    fun extendStroke(at: PdfPoint) {
        val (page, points) = stroke ?: return
        stroke = page to points + at
    }

    /** The stroke ends: one ink annotation (a single tap draws a dot). */
    suspend fun endStroke() {
        val (page, points) = stroke ?: return
        val drawn = if (points.size == 1) points + points.first() else points
        val ink = PdfAnnotationKind.Ink
        add(page, PdfAnnotationDraft(ink, color, strokes = listOf(drawn), lineWidth = penWidth.points))
        stroke = null
    }

    fun cancelStroke() {
        stroke = null
    }

    // ---- Move ----

    fun dragBy(
        dx: Double,
        dy: Double,
    ) {
        val now = dragOffset ?: PdfPoint(0.0, 0.0)
        dragOffset = PdfPoint(now.x + dx, now.y + dy)
    }

    /** The drag of the selected annotation ended: it moves by the dragged distance. */
    suspend fun endDrag() {
        val offset = dragOffset ?: return
        val ref = selected
        if (ref == null || (offset.x == 0.0 && offset.y == 0.0)) {
            dragOffset = null
            return
        }
        change(ref.page, engine.moveAnnotation(ref.page, ref.index, offset.x, offset.y))
        dragOffset = null
    }

    // ---- Creating ----

    /** Marks the text [selection] holds with the current markup tool and clears it; true when there was some. */
    suspend fun markSelection(selection: PdfSelectionState): Boolean {
        val kind = tool.kind?.takeIf { it.isTextMarkup } ?: return false
        val pages = selection.selection?.pages ?: return false
        val boxes = pages.associateWith { selection.rectsOn(it) }.filterValues { it.isNotEmpty() }
        if (boxes.isEmpty()) return false
        selection.clear()
        markText(kind, boxes)
        return true
    }

    /** Marks the selected text ([boxes]: the selection's line boxes per page) with [kind]. */
    suspend fun markText(
        kind: PdfAnnotationKind,
        boxes: Map<Int, List<PdfRect>>,
    ) {
        for (page in boxes.keys.sorted()) {
            val lines = boxes.getValue(page)
            if (lines.isNotEmpty()) add(page, PdfAnnotationDraft(kind, color, boxes = lines))
        }
    }

    /** Asks for the text of a note or text box placed at [at]. */
    fun place(at: PdfPagePoint) {
        if (!tool.placesText) return
        textRequest = AnnotationTextRequest(tool, at.page, PdfPoint(at.xPt, at.yPt))
    }

    /** Asks for a new text of the selected note or text box. */
    fun editText() {
        val ref = selected ?: return
        val annotation = selectedAnnotation ?: return
        val tool = if (annotation.kind == PdfAnnotationKind.Note) AnnotationTool.Note else AnnotationTool.Text
        val at = PdfPoint(annotation.rect.left, annotation.rect.top)
        textRequest = AnnotationTextRequest(tool, ref.page, at, ref, annotation.contents.orEmpty())
    }

    /** The text dialog was confirmed with [text]. */
    suspend fun submitText(text: String) {
        val request = textRequest ?: return
        textRequest = null
        if (text.isBlank()) return
        val edit = request.edit
        if (edit != null) {
            change(edit.page, engine.setAnnotationText(edit.page, edit.index, text))
            return
        }
        val kind = request.tool.kind ?: return
        val at = request.at
        val draft = PdfAnnotationDraft(kind, color, rect = PdfRect(at.x, at.y, at.x, at.y), contents = text)
        add(request.page, draft)
    }

    // ---- Changing the selected one ----

    val canRecolor: Boolean get() = selectedAnnotation?.kind.let { it != null && it != PdfAnnotationKind.Other }

    val canEditText: Boolean
        get() = selectedAnnotation?.kind.let { it == PdfAnnotationKind.Note || it == PdfAnnotationKind.FreeText }

    suspend fun recolor(next: Int) {
        color = next
        val ref = selected ?: return
        if (!canRecolor) return
        change(ref.page, engine.recolorAnnotation(ref.page, ref.index, next))
    }

    suspend fun delete(ref: AnnotationRef? = selected) {
        ref ?: return
        if (selected == ref) selected = null
        change(ref.page, engine.removeAnnotation(ref.page, ref.index))
    }

    private suspend fun add(
        page: Int,
        draft: PdfAnnotationDraft,
    ) {
        val result = engine.addAnnotation(page, draft)
        change(page, result)
        val index = (result as? PdfResult.Success)?.value
        if (index != null && tool == AnnotationTool.Select) selected = AnnotationRef(page, index)
    }

    /** After an engine call on [page]: the list is read again and the viewer told, or the refusal shown. */
    private suspend fun change(
        page: Int,
        result: PdfResult<*>,
    ) {
        failed = result is PdfResult.Failure
        read(page)
        if (!failed) onChanged(page)
        // An index may now name another annotation: keep the selection only while it still stands.
        selected?.let { ref -> if (annotationsOn(ref.page).none { it.index == ref.index }) selected = null }
    }

    private suspend fun read(page: Int) {
        val list = (engine.annotations(page) as? PdfResult.Success)?.value ?: return
        lists = lists + (page to list)
    }
}
