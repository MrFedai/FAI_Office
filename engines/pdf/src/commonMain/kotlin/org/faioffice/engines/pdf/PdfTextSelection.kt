/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlin.math.max
import kotlin.math.min

/*
 * Text selection over [PdfPageText] (PHASE4_PLAN P4.5): hit testing, words, highlight rectangles and the selected
 * text, in page points and character indices; the viewer only turns pointer positions into points and draws.
 */

/** Minimum vertical overlap (share of the lower box) for two characters to stand on one line. */
private const val SAME_LINE = 0.5

/** Weight of the vertical distance when a point falls between characters: the nearest line wins over a near column. */
private const val LINE_WEIGHT = 4.0

private const val APOSTROPHE = '\''.code
private const val RIGHT_QUOTE = 0x2019

private fun PdfRect.isEmptyBox(): Boolean = width <= 0.0 && height <= 0.0

/**
 * The rectangles that cover [range]: the boxes of its characters joined line by line (characters PDFium adds have no
 * box and add nothing). Either writing direction: a line's rectangle is the union of its boxes.
 */
fun PdfPageText.rects(range: PdfTextRange): List<PdfRect> {
    val out = ArrayList<PdfRect>()
    var line: PdfRect? = null
    for (i in max(range.start, 0) until min(range.end, charCount)) {
        val box = box(i)
        if (box.isEmptyBox()) continue
        val current = line
        line =
            if (current != null && sameLine(current, box)) {
                PdfRect(
                    min(current.left, box.left),
                    min(current.top, box.top),
                    max(current.right, box.right),
                    max(current.bottom, box.bottom),
                )
            } else {
                current?.let(out::add)
                box
            }
    }
    line?.let(out::add)
    return out
}

private fun sameLine(
    a: PdfRect,
    b: PdfRect,
): Boolean = min(a.bottom, b.bottom) - max(a.top, b.top) >= SAME_LINE * min(a.height, b.height)

/**
 * The character at ([xPt], [yPt]) in page points: the one whose box holds the point, otherwise the nearest one
 * (nearest line first, then nearest along it). Null on a page without boxed characters.
 */
fun PdfPageText.charIndexAt(
    xPt: Double,
    yPt: Double,
): Int? {
    var best: Int? = null
    var bestScore = Double.MAX_VALUE
    for (i in 0 until charCount) {
        val box = box(i)
        if (box.isEmptyBox()) continue
        val dx = max(max(box.left - xPt, xPt - box.right), 0.0)
        val dy = max(max(box.top - yPt, yPt - box.bottom), 0.0)
        val score = dy * LINE_WEIGHT + dx
        if (score < bestScore) {
            bestScore = score
            best = i
        }
    }
    return best
}

/** The word around [index] (letters, digits, marks, an apostrophe inside a word); the character itself otherwise. */
fun PdfPageText.wordAt(index: Int): PdfTextRange {
    if (index !in 0 until charCount) return PdfTextRange(0, 0)
    if (!isWordChar(index)) return PdfTextRange(index, index + 1)
    var start = index
    while (start > 0 && isWordChar(start - 1)) start--
    var end = index + 1
    while (end < charCount && isWordChar(end)) end++
    return PdfTextRange(start, end)
}

private fun PdfPageText.isLetterOrDigitAt(index: Int): Boolean {
    val codePoint = codePoints.getOrNull(index) ?: return false
    return codePoint >= SUPPLEMENTARY || codePoint.toChar().isLetterOrDigit()
}

private fun PdfPageText.isWordChar(index: Int): Boolean {
    val codePoint = codePoints[index]
    if (codePoint == APOSTROPHE || codePoint == RIGHT_QUOTE) {
        // Inside a word only: İstanbul'da is one word; a closing quote is not part of one.
        return isLetterOrDigitAt(index - 1) && isLetterOrDigitAt(index + 1)
    }
    if (isLetterOrDigitAt(index)) return true
    val category = codePoint.toChar().category
    return category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK
}

/** The characters of [range] as text, line breaks as "\n" (PDFium writes "\r\n"). */
fun PdfPageText.textOf(range: PdfTextRange): String {
    val start = max(range.start, 0)
    val end = min(range.end, charCount)
    if (end <= start) return ""
    // UTF-16 offsets of the code point range: a character outside the BMP takes two units.
    var unit = 0
    var unitStart = 0
    for (i in 0 until end) {
        if (i == start) unitStart = unit
        unit += if (codePoints[i] >= SUPPLEMENTARY) 2 else 1
    }
    return text.substring(unitStart, unit).replace("\r\n", "\n").replace('\r', '\n')
}

/** A character on a page: one end of a text selection. */
data class PdfTextPosition(
    val page: Int,
    val index: Int,
) : Comparable<PdfTextPosition> {
    override fun compareTo(other: PdfTextPosition): Int =
        if (page != other.page) page.compareTo(other.page) else index.compareTo(other.index)
}

/**
 * A text selection from [anchor] (where it started) to [focus] (the end being moved), both characters included;
 * either may come first in reading order. It may run across pages: every page between them is selected whole.
 */
data class PdfTextSelection(
    val anchor: PdfTextPosition,
    val focus: PdfTextPosition,
) {
    val start: PdfTextPosition get() = minOf(anchor, focus)
    val end: PdfTextPosition get() = maxOf(anchor, focus)

    val pages: IntRange get() = start.page..end.page

    /** The selected characters of [page], a page of [charCount] characters; empty off the selection. */
    fun rangeOn(
        page: Int,
        charCount: Int,
    ): PdfTextRange {
        if (page !in pages || charCount == 0) return PdfTextRange(0, 0)
        val from = if (page == start.page) start.index else 0
        val to = if (page == end.page) end.index + 1 else charCount
        return PdfTextRange(from.coerceIn(0, charCount), to.coerceIn(0, charCount))
    }

    companion object {
        /** All of [page] (select all on a page); null for a page without text. */
        fun wholePage(
            page: Int,
            text: PdfPageText,
        ): PdfTextSelection? {
            if (!text.hasText) return null
            return PdfTextSelection(PdfTextPosition(page, 0), PdfTextPosition(page, text.charCount - 1))
        }

        /** The word at [index] of [page]. */
        fun word(
            page: Int,
            text: PdfPageText,
            index: Int,
        ): PdfTextSelection {
            val word = text.wordAt(index)
            val last = max(word.end - 1, word.start)
            return PdfTextSelection(PdfTextPosition(page, word.start), PdfTextPosition(page, last))
        }
    }
}

/**
 * The selected text, page after page, read through [textOf] (a page's text; null for a page that cannot be read,
 * which adds nothing). Pages are joined by a line break; white space at the end of a page is dropped.
 */
suspend fun PdfTextSelection.text(textOf: suspend (Int) -> PdfPageText?): String {
    val parts = ArrayList<String>()
    for (page in pages) {
        val text = textOf(page) ?: continue
        val part = text.textOf(rangeOn(page, text.charCount)).trimEnd()
        if (part.isNotEmpty()) parts += part
    }
    return parts.joinToString("\n")
}
