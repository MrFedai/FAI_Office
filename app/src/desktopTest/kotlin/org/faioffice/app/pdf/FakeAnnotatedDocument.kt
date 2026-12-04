/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import org.faioffice.engines.pdf.PdfAnnotating
import org.faioffice.engines.pdf.PdfAnnotation
import org.faioffice.engines.pdf.PdfAnnotationDraft
import org.faioffice.engines.pdf.PdfAnnotationKind
import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfBytes
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfFormType
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfMetadata
import org.faioffice.engines.pdf.PdfOutlineItem
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfPageText
import org.faioffice.engines.pdf.PdfPoint
import org.faioffice.engines.pdf.PdfRect
import org.faioffice.engines.pdf.PdfRegion
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.PdfSavable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A scripted annotated document (P4.6 tests and screenshots): A4 pages of grey text lines, annotations kept in lists
 * per page and drawn into the renders (markup boxes, ink lines, a note square, a text box frame), so the viewer shows
 * what the engine would. [save] answers the bytes of [saved] (null: a failure); calls are recorded.
 */
internal class FakeAnnotatedDocument(
    override val pageCount: Int,
    initial: Map<Int, List<PdfAnnotation>> = emptyMap(),
) : PdfDocument,
    PdfAnnotating,
    PdfSavable {
    private val lists = initial.mapValues { it.value.toMutableList() }.toMutableMap()
    val drafts = mutableListOf<Pair<Int, PdfAnnotationDraft>>()
    val calls = mutableListOf<String>()
    var saved: ByteArray? = "%PDF-1.7 annotated".encodeToByteArray()
    var refuse = false

    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(A4)

    override suspend fun metadata(): PdfResult<PdfMetadata> =
        PdfResult.Success(PdfMetadata(null, null, null, null, null, null, null, null, "1.7", PdfFormType.None, 0))

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> = paper(index, widthPx / A4.widthPt, PdfRegion(0, 0, widthPx, heightPx))

    override suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> = paper(index, scale, region)

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> = PdfResult.Failure(PdfError.Closed)

    override suspend fun links(index: Int): PdfResult<List<PdfLink>> = PdfResult.Success(emptyList())

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> = PdfResult.Success(emptyList())

    override suspend fun close() = Unit

    override suspend fun annotations(page: Int): PdfResult<List<PdfAnnotation>> =
        PdfResult.Success(lists[page].orEmpty().mapIndexed { i, a -> a.copy(index = i) })

    override suspend fun addAnnotation(
        page: Int,
        draft: PdfAnnotationDraft,
    ): PdfResult<Int> {
        calls += "add $page ${draft.kind}"
        if (refuse) return PdfResult.Failure(PdfError.InvalidArgument("refused"))
        drafts += page to draft
        val list = lists.getOrPut(page) { mutableListOf() }
        list += annotationOf(list.size, draft)
        return PdfResult.Success(list.size - 1)
    }

    override suspend fun moveAnnotation(
        page: Int,
        index: Int,
        dx: Double,
        dy: Double,
    ): PdfResult<Unit> =
        edit(page, index, "move $page $index $dx $dy") { a ->
            a.copy(
                rect = a.rect.shift(dx, dy),
                boxes = a.boxes.map { it.shift(dx, dy) },
                strokes = a.strokes.map { s -> s.map { PdfPoint(it.x + dx, it.y + dy) } },
            )
        }

    override suspend fun recolorAnnotation(
        page: Int,
        index: Int,
        color: Int,
    ): PdfResult<Unit> = edit(page, index, "recolor $page $index") { it.copy(color = color) }

    override suspend fun setAnnotationText(
        page: Int,
        index: Int,
        text: String,
    ): PdfResult<Unit> = edit(page, index, "text $page $index $text") { it.copy(contents = text) }

    override suspend fun removeAnnotation(
        page: Int,
        index: Int,
    ): PdfResult<Unit> {
        calls += "remove $page $index"
        val list = lists[page] ?: return PdfResult.Failure(PdfError.InvalidArgument("no page"))
        if (refuse || index !in list.indices) return PdfResult.Failure(PdfError.InvalidArgument("no annotation"))
        list.removeAt(index)
        return PdfResult.Success(Unit)
    }

    override suspend fun save(incremental: Boolean): PdfResult<PdfBytes> {
        calls += "save $incremental"
        val bytes = saved ?: return PdfResult.Failure(PdfError.OutOfMemory)
        return PdfResult.Success(PdfBytes(listOf(bytes)))
    }

    private fun edit(
        page: Int,
        index: Int,
        call: String,
        change: (PdfAnnotation) -> PdfAnnotation,
    ): PdfResult<Unit> {
        calls += call
        val list = lists[page]
        if (refuse || list == null || index !in list.indices) {
            return PdfResult.Failure(PdfError.InvalidArgument("no annotation"))
        }
        list[index] = change(list[index])
        return PdfResult.Success(Unit)
    }

    private fun paper(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> {
        val pixels = IntArray(region.width * region.height)
        val annotations = lists[index].orEmpty()
        for (y in 0 until region.height) {
            val yPt = (region.top + y) / scale
            val line = yPt > MARGIN && yPt < A4.heightPt - MARGIN && yPt % LINE_STEP < LINE_HEIGHT
            for (x in 0 until region.width) {
                val xPt = (region.left + x) / scale
                val text = line && xPt > MARGIN && xPt < A4.widthPt - MARGIN - ((yPt / LINE_STEP).toInt() % 5) * 18
                var pixel = if (text) TEXT else PAPER
                for (a in annotations) pixel = draw(a, xPt, yPt, pixel)
                pixels[y * region.width + x] = pixel
            }
        }
        return PdfResult.Success(PdfBitmap(region.width, region.height, pixels))
    }

    companion object {
        const val PAPER = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFF9AA0A8.toInt()
        private const val MARGIN = 60.0
        private const val LINE_STEP = 18.0
        private const val LINE_HEIGHT = 7.0

        fun annotationOf(
            index: Int,
            draft: PdfAnnotationDraft,
        ): PdfAnnotation {
            val at = draft.rect ?: PdfRect(0.0, 0.0, 0.0, 0.0)
            val rect =
                when {
                    draft.boxes.isNotEmpty() -> union(draft.boxes)
                    draft.strokes.isNotEmpty() -> bounds(draft.strokes.flatten(), draft.lineWidth / 2)
                    draft.kind == PdfAnnotationKind.Note -> PdfRect(at.left, at.top, at.left + 20, at.top + 20)
                    else -> PdfRect(at.left, at.top, at.left + 150, at.top + 36)
                }
            return PdfAnnotation(
                index = index,
                kind = draft.kind,
                subtype = draft.kind.name,
                rect = rect,
                color = draft.color,
                contents = draft.contents,
                author = null,
                boxes = draft.boxes,
                strokes = draft.strokes,
                lineWidth = draft.lineWidth.takeIf { it > 0 },
            )
        }

        private fun PdfRect.shift(
            dx: Double,
            dy: Double,
        ) = PdfRect(left + dx, top + dy, right + dx, bottom + dy)

        private fun union(boxes: List<PdfRect>) =
            PdfRect(
                boxes.minOf { it.left },
                boxes.minOf { it.top },
                boxes.maxOf { it.right },
                boxes.maxOf { it.bottom },
            )

        private fun bounds(
            points: List<PdfPoint>,
            margin: Double,
        ) = PdfRect(
            points.minOf { it.x } - margin,
            points.minOf { it.y } - margin,
            points.maxOf { it.x } + margin,
            points.maxOf { it.y } + margin,
        )

        /** [under] with annotation [a] drawn at page point ([x], [y]). */
        private fun draw(
            a: PdfAnnotation,
            x: Double,
            y: Double,
            under: Int,
        ): Int {
            val color = a.color ?: return under
            val hit =
                when (a.kind) {
                    PdfAnnotationKind.Highlight -> a.boxes.any { it.contains(x, y) }
                    PdfAnnotationKind.Underline -> a.boxes.any { near(it, x, y, it.bottom) }
                    PdfAnnotationKind.StrikeOut -> a.boxes.any { near(it, x, y, (it.top + it.bottom) / 2) }
                    PdfAnnotationKind.Ink -> onStroke(a, x, y)
                    PdfAnnotationKind.Note -> a.rect.contains(x, y)
                    PdfAnnotationKind.FreeText -> frame(a.rect, x, y)
                    PdfAnnotationKind.Other -> false
                }
            return when {
                !hit -> under
                a.kind == PdfAnnotationKind.Highlight -> multiply(under, color)
                else -> color
            }
        }

        private fun near(
            box: PdfRect,
            x: Double,
            y: Double,
            at: Double,
        ) = x in box.left..box.right && abs(y - at) < 1.0

        private fun frame(
            r: PdfRect,
            x: Double,
            y: Double,
        ) = r.contains(x, y) && (x - r.left < 1 || r.right - x < 1 || y - r.top < 1 || r.bottom - y < 1)

        private fun onStroke(
            a: PdfAnnotation,
            x: Double,
            y: Double,
        ): Boolean {
            val half = max(a.lineWidth ?: 1.0, 1.0) / 2
            for (stroke in a.strokes) {
                for (i in 1 until stroke.size) {
                    if (distance(stroke[i - 1], stroke[i], x, y) <= half) return true
                }
            }
            return false
        }

        /** Distance from ([x], [y]) to the segment [a]-[b]. */
        private fun distance(
            a: PdfPoint,
            b: PdfPoint,
            x: Double,
            y: Double,
        ): Double {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else min(1.0, max(0.0, ((x - a.x) * dx + (y - a.y) * dy) / length))
            val px = a.x + t * dx - x
            val py = a.y + t * dy - y
            return kotlin.math.sqrt(px * px + py * py)
        }

        private fun multiply(
            under: Int,
            over: Int,
        ): Int {
            fun channel(shift: Int) = ((under shr shift and 0xFF) * (over shr shift and 0xFF) / 255) shl shift
            return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
        }
    }
}
