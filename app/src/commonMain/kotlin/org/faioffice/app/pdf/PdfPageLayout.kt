/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import org.faioffice.engines.pdf.PdfPageSize
import kotlin.math.max
import kotlin.math.min

/**
 * Continuous vertical layout of a document's pages (P4.3): pages one under the other, each centred horizontally,
 * [gapPx] screen pixels around and between them at every zoom. Sizes are the pages as shown, /Rotate and CropBox
 * applied by the engine ([PdfPageSize]), so a rotated page lies on its side here too.
 *
 * Positions are in content pixels at a scale in pixels per point: the gaps stay fixed, the pages scale. Heights are
 * kept as prefix sums in points, so a zoom step costs nothing and finding the pages of a viewport is a binary search.
 */
class PdfPageLayout(
    sizes: List<PdfPageSize>,
    val gapPx: Float,
) {
    val pageCount: Int = sizes.size
    private val widths = FloatArray(pageCount) { sizes[it].widthPt.toFloat() }
    private val heights = FloatArray(pageCount) { sizes[it].heightPt.toFloat() }

    /** prefix[i] = sum of the heights of pages before i, in points; prefix[pageCount] = all of them. */
    private val prefix =
        FloatArray(pageCount + 1).also { p -> for (i in 0 until pageCount) p[i + 1] = p[i] + heights[i] }

    /** Width of the widest page, in points. */
    val maxWidthPt: Float = widths.maxOrNull() ?: 0f

    init {
        require(pageCount > 0) { "a document has at least one page" }
    }

    fun widthPt(page: Int): Float = widths[page]

    fun heightPt(page: Int): Float = heights[page]

    fun pageWidth(
        page: Int,
        scale: Float,
    ): Float = widths[page] * scale

    fun pageHeight(
        page: Int,
        scale: Float,
    ): Float = heights[page] * scale

    /** Content width: the widest page and its gaps, at least the viewport. */
    fun contentWidth(
        scale: Float,
        viewportWidth: Float,
    ): Float = max(maxWidthPt * scale + 2 * gapPx, viewportWidth)

    fun contentHeight(scale: Float): Float = prefix[pageCount] * scale + (pageCount + 1) * gapPx

    fun pageTop(
        page: Int,
        scale: Float,
    ): Float = prefix[page] * scale + (page + 1) * gapPx

    fun pageLeft(
        page: Int,
        scale: Float,
        viewportWidth: Float,
    ): Float = (contentWidth(scale, viewportWidth) - pageWidth(page, scale)) / 2

    /** The page whose slot (page plus the gap above it) holds content y [y]; clamped to the first and last page. */
    fun pageAt(
        y: Float,
        scale: Float,
    ): Int {
        var lo = 0
        var hi = pageCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (pageTop(mid, scale) - gapPx <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Pages that intersect content rows [top] until [bottom]; empty when none does. */
    fun pagesBetween(
        top: Float,
        bottom: Float,
        scale: Float,
    ): IntRange {
        if (bottom <= top) return IntRange.EMPTY
        val first = pageAt(top, scale).let { if (pageTop(it, scale) + pageHeight(it, scale) <= top) it + 1 else it }
        val last = pageAt(bottom, scale).let { if (pageTop(it, scale) >= bottom) it - 1 else it }
        return if (first > last || first >= pageCount) IntRange.EMPTY else first..min(last, pageCount - 1)
    }

    /** Scale at which the widest page fills the viewport width (gaps left and right). */
    fun fitWidthScale(viewportWidth: Float): Float = max(viewportWidth - 2 * gapPx, 1f) / maxWidthPt

    /** Scale at which the whole of [page] fits the viewport. */
    fun fitPageScale(
        page: Int,
        viewportWidth: Float,
        viewportHeight: Float,
    ): Float =
        min(
            max(viewportWidth - 2 * gapPx, 1f) / widths[page],
            max(viewportHeight - 2 * gapPx, 1f) / heights[page],
        )
}
