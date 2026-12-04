/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/** What the viewer makes and edits (PHASE4_PLAN P4.6); every other subtype is [Other]: shown, listed, deletable. */
enum class PdfAnnotationKind {
    Highlight,
    Underline,
    StrikeOut,
    Ink,

    /** A sticky note (/Text). */
    Note,
    FreeText,
    Other,
    ;

    /** Markup on a text selection: made of line boxes ([PdfAnnotationDraft.boxes]). */
    val isTextMarkup: Boolean get() = this == Highlight || this == Underline || this == StrikeOut
}

/** A point in page points from the top left corner of the shown page (the space of [PdfRect]). */
data class PdfPoint(
    val x: Double,
    val y: Double,
)

/**
 * One annotation of a page, as the engine reads it. [index] is its place in the page's annotation array: valid until
 * the annotations of that page change, so callers read the list again after every change. Geometry is in shown page
 * points: [rect] the annotation's box, [boxes] the line boxes of text markup, [strokes] the pen strokes of ink.
 * [color] is `0xAARRGGBB` (null when the annotation has none), [lineWidth] the pen thickness in points (null when
 * not set), [subtype] the PDF name (`Highlight`, `Sound`, or whatever another application wrote).
 */
data class PdfAnnotation(
    val index: Int,
    val kind: PdfAnnotationKind,
    val subtype: String,
    val rect: PdfRect,
    val color: Int?,
    val contents: String?,
    val author: String?,
    val boxes: List<PdfRect> = emptyList(),
    val strokes: List<List<PdfPoint>> = emptyList(),
    val lineWidth: Double? = null,
)

/**
 * A new annotation ([PdfAnnotating.addAnnotation]) in shown page points. Text markup takes the line [boxes] of the
 * selection; ink the pen [strokes] and [lineWidth]; a note and free text their [rect] (a note only its top left
 * corner) and [contents]; free text is written at [fontSize] points.
 */
data class PdfAnnotationDraft(
    val kind: PdfAnnotationKind,
    val color: Int,
    val boxes: List<PdfRect> = emptyList(),
    val strokes: List<List<PdfPoint>> = emptyList(),
    val lineWidth: Double = 0.0,
    val rect: PdfRect? = null,
    val contents: String? = null,
    val fontSize: Double = DEFAULT_FONT_SIZE,
) {
    companion object {
        const val DEFAULT_FONT_SIZE: Double = 12.0
    }
}

/**
 * Annotation editing of an open document (PHASE4_PLAN P4.6). Every call runs on the engine thread; changes stay in
 * the open document until it is saved ([PdfSavable]); renders show them at once. Form fields (widgets) and links are
 * neither listed nor changed (form filling is P4.7); popups go with the note that owns them. An index that names no
 * annotation, or one of those, is [PdfError.InvalidArgument]; [PdfAnnotationKind.Other] cannot be made, recoloured or
 * have its text changed, only moved and deleted.
 */
interface PdfAnnotating {
    /** The annotations of [page] in their order on the page, without widgets, links and popups. */
    suspend fun annotations(page: Int): PdfResult<List<PdfAnnotation>>

    /** Adds [draft] to [page]; its index. */
    suspend fun addAnnotation(
        page: Int,
        draft: PdfAnnotationDraft,
    ): PdfResult<Int>

    /** Moves annotation [index] by ([dx], [dy]) points on the shown page. */
    suspend fun moveAnnotation(
        page: Int,
        index: Int,
        dx: Double,
        dy: Double,
    ): PdfResult<Unit>

    /** New colour (`0xAARRGGBB`); the annotation is drawn again in it. */
    suspend fun recolorAnnotation(
        page: Int,
        index: Int,
        color: Int,
    ): PdfResult<Unit>

    /** New text of a note or of free text. */
    suspend fun setAnnotationText(
        page: Int,
        index: Int,
        text: String,
    ): PdfResult<Unit>

    /** Deletes annotation [index] (and the popup it owns). */
    suspend fun removeAnnotation(
        page: Int,
        index: Int,
    ): PdfResult<Unit>
}
