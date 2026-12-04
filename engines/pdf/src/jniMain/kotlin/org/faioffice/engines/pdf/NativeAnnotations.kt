/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlin.math.max
import kotlin.math.min

/**
 * Annotation editing of a [NativePdfDocument] (P4.6) through the bridge, on the document's cached pages and the engine
 * thread. Maps shown page points to PDF space and back ([PageGeometry]). PDFium draws the appearance of highlight,
 * underline, strikeout, ink and note itself ([PdfiumNative.annotRefresh] writes it into the file); free text gets
 * its appearance from [FreeTextAppearance]. Holds nothing between calls (no cache beyond the document's pages).
 */
internal class NativeAnnotations(
    private val document: NativePdfDocument,
) : PdfAnnotating {
    override suspend fun annotations(page: Int): PdfResult<List<PdfAnnotation>> =
        document.withPage(page) { handle ->
            val geometry = document.geometry(handle)
            val count = PdfiumNative.annotCount(handle).coerceIn(0, MAX_ANNOTATIONS)
            PdfResult.Success((0 until count).mapNotNull { read(handle, geometry, it) })
        }

    override suspend fun addAnnotation(
        page: Int,
        draft: PdfAnnotationDraft,
    ): PdfResult<Int> =
        document.withPage(page) { handle ->
            val geometry = document.geometry(handle)
            create(handle, geometry, draft)?.let { index ->
                PdfiumNative.annotRefresh(handle)
                document.annotationsChanged(handle)
                PdfResult.Success(index)
            } ?: PdfResult.Failure(PdfError.InvalidArgument("annotation not created"))
        }

    override suspend fun moveAnnotation(
        page: Int,
        index: Int,
        dx: Double,
        dy: Double,
    ): PdfResult<Unit> =
        edit(page, index) { handle, geometry, _ ->
            val origin = geometry.pdf(0.0, 0.0)
            val moved = geometry.pdf(dx, dy)
            PdfiumNative.annotMove(handle, index, moved[0] - origin[0], moved[1] - origin[1])
        }

    override suspend fun recolorAnnotation(
        page: Int,
        index: Int,
        color: Int,
    ): PdfResult<Unit> =
        edit(page, index) { handle, geometry, annotation ->
            when (annotation.kind) {
                PdfAnnotationKind.Other -> false
                PdfAnnotationKind.FreeText -> writeFreeText(handle, geometry, index, annotation, color = color)
                else -> PdfiumNative.annotSetColor(handle, index, color, true) && keepColor(handle, index, color)
            }
        }

    override suspend fun setAnnotationText(
        page: Int,
        index: Int,
        text: String,
    ): PdfResult<Unit> =
        edit(page, index) { handle, geometry, annotation ->
            when (annotation.kind) {
                PdfAnnotationKind.FreeText -> writeFreeText(handle, geometry, index, annotation, text = text)
                PdfAnnotationKind.Note -> PdfiumNative.annotSetText(handle, index, CONTENTS, utf16(text))
                else -> false
            }
        }

    override suspend fun removeAnnotation(
        page: Int,
        index: Int,
    ): PdfResult<Unit> = edit(page, index) { handle, _, _ -> PdfiumNative.annotRemove(handle, index) }

    /** Runs [change] on annotation [index] of [page] (one the list shows), then has PDFium draw what changed. */
    private suspend fun edit(
        page: Int,
        index: Int,
        change: (Long, PageGeometry, PdfAnnotation) -> Boolean,
    ): PdfResult<Unit> =
        document.withPage(page) { handle ->
            val geometry = document.geometry(handle)
            val annotation =
                if (index in 0 until PdfiumNative.annotCount(handle)) read(handle, geometry, index) else null
            when {
                annotation == null -> {
                    PdfResult.Failure(PdfError.InvalidArgument("no annotation $index on page $page"))
                }

                !change(handle, geometry, annotation) -> {
                    PdfResult.Failure(PdfError.InvalidArgument("annotation $index not changed"))
                }

                else -> {
                    PdfiumNative.annotRefresh(handle)
                    document.annotationsChanged(handle)
                    PdfResult.Success(Unit)
                }
            }
        }

    /** Annotation [index] in shown page points; null for widgets, links, popups and an index without one. */
    @Suppress("MagicNumber") // the bridge's array layout, see PdfiumNative.annotRead
    private fun read(
        page: Long,
        geometry: PageGeometry,
        index: Int,
    ): PdfAnnotation? {
        val out = DoubleArray(READ_FIELDS)
        val subtype = PdfiumNative.annotRead(page, index, out)
        if (subtype < 0 || subtype in HIDDEN) return null
        val kind = KINDS[subtype] ?: PdfAnnotationKind.Other
        val name = NAMES[subtype] ?: entry(page, index, SUBTYPE) ?: UNKNOWN
        val rect = rectOf(geometry.rect(out[0], out[1], out[2], out[3]))
        val boxes =
            if (out[6] > 0) {
                val quads = PdfiumNative.annotQuads(page, index) ?: DoubleArray(0)
                (0 until quads.size / QUAD).map { quadBox(geometry, quads, it * QUAD) }
            } else {
                emptyList()
            }
        val strokes = if (out[7] > 0) strokes(geometry, PdfiumNative.annotInk(page, index)) else emptyList()
        val contents = entry(page, index, CONTENTS_KEY)
        val color =
            if (kind == PdfAnnotationKind.FreeText) {
                entry(page, index, DA_KEY)?.let(FreeTextAppearance::colorOf)
            } else {
                out[4].takeIf { it >= 0 }?.toLong()?.toInt()
                    ?: entry(page, index, COLOR_KEY)?.toUIntOrNull(HEX)?.toInt()
            }
        return PdfAnnotation(
            index = index,
            kind = kind,
            subtype = name,
            rect = rect,
            color = color,
            contents = contents,
            author = entry(page, index, AUTHOR_KEY),
            boxes = boxes,
            strokes = strokes,
            lineWidth = out[5].takeIf { it >= 0 },
        )
    }

    private fun entry(
        page: Long,
        index: Int,
        key: String,
    ): String? = PdfiumNative.utf16(PdfiumNative.annotText(page, index, key.encodeToByteArray()))

    /** Creates [draft]; its index, or null when the bridge refused it. */
    private fun create(
        page: Long,
        geometry: PageGeometry,
        draft: PdfAnnotationDraft,
    ): Int? {
        val index = createKind(page, geometry, draft) ?: return null
        if (draft.kind != PdfAnnotationKind.FreeText) keepColor(page, index, draft.color)
        return index
    }

    /**
     * PDFium answers no /C once an annotation has an appearance stream (and draws one at the first render), so the
     * colour the viewer gave is also kept in a private entry ([COLOR_KEY]) to read it back.
     */
    private fun keepColor(
        page: Long,
        index: Int,
        color: Int,
    ): Boolean {
        val digits = color.toUInt().toString(HEX)
        return PdfiumNative.annotSetText(page, index, COLOR, utf16(digits.padStart(ARGB_DIGITS, '0')))
    }

    private fun createKind(
        page: Long,
        geometry: PageGeometry,
        draft: PdfAnnotationDraft,
    ): Int? =
        when (draft.kind) {
            PdfAnnotationKind.Highlight, PdfAnnotationKind.Underline, PdfAnnotationKind.StrikeOut -> {
                createMarkup(page, geometry, draft)
            }

            PdfAnnotationKind.Ink -> {
                createInk(page, geometry, draft)
            }

            PdfAnnotationKind.Note -> {
                createNote(page, geometry, draft)
            }

            PdfAnnotationKind.FreeText -> {
                createFreeText(page, geometry, draft)
            }

            PdfAnnotationKind.Other -> {
                null
            }
        }

    @Suppress("MagicNumber") // quad corners, PDF order: upper left, upper right, lower left, lower right
    private fun createMarkup(
        page: Long,
        geometry: PageGeometry,
        draft: PdfAnnotationDraft,
    ): Int? {
        if (draft.boxes.isEmpty()) return null
        val quads = DoubleArray(draft.boxes.size * QUAD)
        draft.boxes.forEachIndexed { i, box ->
            val corners =
                listOf(
                    geometry.pdf(box.left, box.top),
                    geometry.pdf(box.right, box.top),
                    geometry.pdf(box.left, box.bottom),
                    geometry.pdf(box.right, box.bottom),
                )
            corners.forEachIndexed { c, point ->
                quads[i * QUAD + c * 2] = point[0]
                quads[i * QUAD + c * 2 + 1] = point[1]
            }
        }
        val rect = bounds(quads.asList(), 0.0)
        val subtype = SUBTYPES.getValue(draft.kind)
        return PdfiumNative.annotCreate(page, subtype, rect, draft.color, 0.0, quads, null, null).takeIf { it >= 0 }
    }

    private fun createInk(
        page: Long,
        geometry: PageGeometry,
        draft: PdfAnnotationDraft,
    ): Int? {
        val strokes = draft.strokes.filter { it.isNotEmpty() }
        if (strokes.isEmpty() || draft.lineWidth <= 0.0) return null
        val points = strokes.flatMap { stroke -> stroke.flatMap { geometry.pdf(it.x, it.y).asList() } }
        val lengths = IntArray(strokes.size) { strokes[it].size }
        val rect = bounds(points, draft.lineWidth / 2)
        val subtype = SUBTYPES.getValue(PdfAnnotationKind.Ink)
        return PdfiumNative
            .annotCreate(page, subtype, rect, draft.color, draft.lineWidth, null, points.toDoubleArray(), lengths)
            .takeIf { it >= 0 }
    }

    private fun createNote(
        page: Long,
        geometry: PageGeometry,
        draft: PdfAnnotationDraft,
    ): Int? {
        val at = draft.rect ?: return null
        val corners = corners(geometry, at.left, at.top, at.left + NOTE_SIZE, at.top + NOTE_SIZE)
        val subtype = SUBTYPES.getValue(PdfAnnotationKind.Note)
        val index =
            PdfiumNative.annotCreate(page, subtype, bounds(corners, 0.0), draft.color, 0.0, null, null, null)
        if (index < 0) return null
        draft.contents?.let { PdfiumNative.annotSetText(page, index, CONTENTS, utf16(it)) }
        return index
    }

    private fun createFreeText(
        page: Long,
        geometry: PageGeometry,
        draft: PdfAnnotationDraft,
    ): Int? {
        val at = draft.rect ?: return null
        val text = draft.contents?.takeIf { it.isNotBlank() } ?: return null
        val corners = corners(geometry, at.left, at.top, at.right, at.bottom)
        val subtype = SUBTYPES.getValue(PdfAnnotationKind.FreeText)
        val index = PdfiumNative.annotCreate(page, subtype, bounds(corners, 0.0), 0, 0.0, null, null, null)
        if (index < 0) return null
        val placed =
            PdfAnnotation(index, PdfAnnotationKind.FreeText, NAMES.getValue(subtype), at, draft.color, text, null)
        return index.takeIf { writeFreeText(page, geometry, index, placed, draft.fontSize) }
    }

    /**
     * Writes free text [annotation] with a new [text] or [color]: /Contents, /DA, a rect that fits the text from its
     * top left corner, and the appearance stream ([FreeTextAppearance]).
     */
    private fun writeFreeText(
        page: Long,
        geometry: PageGeometry,
        index: Int,
        annotation: PdfAnnotation,
        fontSize: Double? = null,
        text: String = annotation.contents.orEmpty(),
        color: Int = annotation.color ?: FreeTextAppearance.BLACK,
    ): Boolean {
        val da = annotation.takeIf { fontSize == null }?.let { entry(page, index, DA_KEY) }
        val size = fontSize ?: da?.let(FreeTextAppearance::fontSizeOf) ?: PdfAnnotationDraft.DEFAULT_FONT_SIZE
        val box = FreeTextAppearance.size(text, size)
        val left = annotation.rect.left
        val top = annotation.rect.top
        val corners = corners(geometry, left, top, left + box.first, top + box.second)
        val rect = bounds(corners, 0.0)
        return PdfiumNative.annotSetRect(page, index, rect) &&
            PdfiumNative.annotSetText(page, index, CONTENTS, utf16(text)) &&
            PdfiumNative.annotSetText(page, index, DA, utf16(FreeTextAppearance.da(size, color))) &&
            PdfiumNative.annotSetAppearance(page, index, utf16(FreeTextAppearance.stream(rect, text, size, color)))
    }

    @Suppress("MagicNumber") // eight doubles per quad
    private fun quadBox(
        geometry: PageGeometry,
        quads: DoubleArray,
        at: Int,
    ): PdfRect {
        val xs = listOf(quads[at], quads[at + 2], quads[at + 4], quads[at + 6])
        val ys = listOf(quads[at + 1], quads[at + 3], quads[at + 5], quads[at + 7])
        return rectOf(geometry.rect(xs.min(), ys.min(), xs.max(), ys.max()))
    }

    private fun strokes(
        geometry: PageGeometry,
        values: DoubleArray?,
    ): List<List<PdfPoint>> {
        if (values == null) return emptyList()
        val strokes = mutableListOf<List<PdfPoint>>()
        var at = 0
        while (at < values.size) {
            val n = values[at].toInt()
            at++
            if (n < 0 || at + 2 * n > values.size) break
            strokes +=
                List(n) {
                    val shown = geometry.shown(values[at + 2 * it], values[at + 2 * it + 1])
                    PdfPoint(shown[0], shown[1])
                }
            at += 2 * n
        }
        return strokes
    }

    private companion object {
        const val READ_FIELDS = 9
        const val QUAD = 8
        const val MAX_ANNOTATIONS = 10_000

        /** Side of a note's icon in points (PDFium draws it at 20 x 20). */
        const val NOTE_SIZE = 20.0

        const val CONTENTS_KEY = "Contents"
        const val AUTHOR_KEY = "T"
        const val DA_KEY = "DA"
        const val SUBTYPE = "Subtype"
        const val UNKNOWN = "Unknown"

        /** Private entry with the colour as 0xAARRGGBB hex digits (see keepColor). */
        const val COLOR_KEY = "FAIColor"
        const val HEX = 16
        const val ARGB_DIGITS = 8
        val COLOR = COLOR_KEY.encodeToByteArray()
        val CONTENTS = CONTENTS_KEY.encodeToByteArray()
        val DA = DA_KEY.encodeToByteArray()

        // FPDF_ANNOT_* (fpdf_annot.h).
        const val TEXT = 1
        const val LINK = 2
        const val FREE_TEXT = 3
        const val HIGHLIGHT = 9
        const val UNDERLINE = 10
        const val STRIKE_OUT = 12
        const val INK = 15
        const val POPUP = 16
        const val WIDGET = 20
        const val XFA_WIDGET = 27

        /** Never listed: form fields (P4.7), links (the viewer follows them) and popups (they go with their note). */
        val HIDDEN = setOf(LINK, POPUP, WIDGET, XFA_WIDGET)

        val SUBTYPES =
            mapOf(
                PdfAnnotationKind.Note to TEXT,
                PdfAnnotationKind.FreeText to FREE_TEXT,
                PdfAnnotationKind.Highlight to HIGHLIGHT,
                PdfAnnotationKind.Underline to UNDERLINE,
                PdfAnnotationKind.StrikeOut to STRIKE_OUT,
                PdfAnnotationKind.Ink to INK,
            )
        val KINDS = SUBTYPES.entries.associate { (kind, subtype) -> subtype to kind }

        /** PDF names of FPDF_ANNOT_* 1 to 28; 0 (unknown to PDFium) is read from the file. */
        val NAMES: Map<Int, String> =
            (
                "Text Link FreeText Line Square Circle Polygon PolyLine Highlight Underline Squiggly StrikeOut Stamp " +
                    "Caret Ink Popup FileAttachment Sound Movie Widget Screen PrinterMark TrapNet Watermark 3D " +
                    "RichMedia XFAWidget Redact"
            ).split(' ').withIndex().associate { (i, name) -> i + 1 to name }

        fun utf16(text: String): ByteArray = text.toByteArray(Charsets.UTF_16LE)

        /** Two shown points (left, top and right, bottom) in PDF space, as x, y pairs for [bounds]. */
        fun corners(
            geometry: PageGeometry,
            left: Double,
            top: Double,
            right: Double,
            bottom: Double,
        ): List<Double> = geometry.pdf(left, top).asList() + geometry.pdf(right, bottom).asList()

        @Suppress("MagicNumber") // left, top, right, bottom of the bridge's shown box
        fun rectOf(box: DoubleArray) = PdfRect(box[0], box[1], box[2], box[3])

        /** PDF rect (left, bottom, right, top) around x, y pairs, [margin] wider on every side. */
        fun bounds(
            xy: List<Double>,
            margin: Double,
        ): DoubleArray {
            var left = Double.MAX_VALUE
            var bottom = Double.MAX_VALUE
            var right = -Double.MAX_VALUE
            var top = -Double.MAX_VALUE
            for (i in 0 until xy.size / 2) {
                left = min(left, xy[2 * i])
                right = max(right, xy[2 * i])
                bottom = min(bottom, xy[2 * i + 1])
                top = max(top, xy[2 * i + 1])
            }
            return doubleArrayOf(left - margin, bottom - margin, right + margin, top + margin)
        }
    }
}
