/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.max

/*
 * Text search over [PdfPageText] (PHASE4_PLAN P4.5): plain Kotlin over the characters and boxes the engine already
 * extracts, no PDFium call of its own, so the viewer and the corpus tests share one implementation. Character
 * indices are those of [PdfPageText] (one per code point); a range is [start, end).
 */

/** Characters [start, end) of one page's [PdfPageText]. */
data class PdfTextRange(
    val start: Int,
    val end: Int,
) {
    val isEmpty: Boolean get() = end <= start
}

/**
 * Text folded for matching, with where each folded unit came from: [origin] holds, for every UTF-16 unit of [text],
 * the index of its source character ([sourceLength] characters in all).
 */
class PdfFoldedText internal constructor(
    val text: String,
    private val origin: IntArray,
    private val sourceLength: Int,
) {
    /**
     * Source range of the folded units [start, start + length): up to the next kept character, so marks dropped after
     * the last letter stay with it.
     */
    fun sourceRange(
        start: Int,
        length: Int,
    ): PdfTextRange {
        val last = start + length - 1
        // A folded space stands at the first character of its run: the white space after the match stays out.
        val next = if (last + 1 < text.length) origin[last + 1] else sourceLength
        return PdfTextRange(origin[start], max(next, origin[last] + 1))
    }
}

/**
 * Folding for search. Case follows the Turkish rules (I → ı, İ → i: "I" and "i" do not match each other, "İ" and "i"
 * do); white space of any kind becomes one space. With accents ignored, Latin letters lose their marks (ş → s,
 * ğ → g, é → e), the dotless ı becomes i (so "INFO" then finds "info"), combining marks, Arabic short vowels
 * (harakat) and tatweel are dropped, and the hamza and madda forms of alef become alef.
 */
object PdfTextFolding {
    private const val DOTTED_CAPITAL_I = 0x130
    private const val DOTLESS_I = 0x131
    private const val NO_BREAK_SPACE = 0xA0
    private const val TATWEEL = 0x640
    private const val ALEF = 'ا'
    private const val COMBINING_FIRST = 0x300
    private const val COMBINING_LAST = 0x36F
    private const val CYRILLIC_MARKS_FIRST = 0x483
    private const val CYRILLIC_MARKS_LAST = 0x489
    private const val HEBREW_MARKS_FIRST = 0x591
    private const val HEBREW_MARKS_LAST = 0x5C7
    private const val ARABIC_SIGNS_FIRST = 0x610
    private const val ARABIC_SIGNS_LAST = 0x61A
    private const val HARAKAT_FIRST = 0x64B
    private const val HARAKAT_LAST = 0x65F
    private const val SUPERSCRIPT_ALEF = 0x670
    private const val QURANIC_MARKS_FIRST = 0x6D6
    private const val QURANIC_MARKS_LAST = 0x6ED

    /** Combining marks and Arabic marks that carry no letter of their own (dropped when accents are ignored). */
    private val marks =
        listOf(
            COMBINING_FIRST..COMBINING_LAST,
            CYRILLIC_MARKS_FIRST..CYRILLIC_MARKS_LAST,
            HEBREW_MARKS_FIRST..HEBREW_MARKS_LAST,
            ARABIC_SIGNS_FIRST..ARABIC_SIGNS_LAST,
            HARAKAT_FIRST..HARAKAT_LAST,
            SUPERSCRIPT_ALEF..SUPERSCRIPT_ALEF,
            QURANIC_MARKS_FIRST..QURANIC_MARKS_LAST,
        )

    /** Latin letters with marks, as lower case, to their base letter. */
    private val latin: Map<Char, Char> =
        mapOf(
            'a' to "àáâãäåāăą",
            'c' to "çćĉċč",
            'd' to "ďđð",
            'e' to "èéêëēĕėęě",
            'g' to "ĝğġģ",
            'h' to "ĥħ",
            'i' to "ìíîïĩīĭįı",
            'j' to "ĵ",
            'k' to "ķ",
            'l' to "ĺļľŀł",
            'n' to "ñńņňŉ",
            'o' to "òóôõöøōŏő",
            'r' to "ŕŗř",
            's' to "śŝşšș",
            't' to "ţťŧț",
            'u' to "ùúûüũūŭůűų",
            'w' to "ŵ",
            'y' to "ýÿŷ",
            'z' to "źżž",
        ).flatMap { (base, marked) -> marked.map { it to base } }.toMap()

    /** Alef with hamza or madda (آ أ إ ٱ). */
    private val alefForms = setOf('آ', 'أ', 'إ', 'ٱ')

    /** [codePoints] folded for matching. */
    fun fold(
        codePoints: IntArray,
        ignoreAccents: Boolean,
    ): PdfFoldedText {
        val out = StringBuilder(codePoints.size)
        val origin = IntArray(codePoints.size * 2)
        for ((index, codePoint) in codePoints.withIndex()) {
            val unit = out.length
            when {
                isSpace(codePoint) -> {
                    if (out.isNotEmpty() && out.last() != ' ') {
                        origin[unit] = index
                        out.append(' ')
                    }
                }

                codePoint >= SUPPLEMENTARY -> {
                    origin[unit] = index
                    origin[unit + 1] = index
                    appendCodePoint(out, codePoint)
                }

                else -> {
                    val folded = foldChar(codePoint, ignoreAccents)
                    if (folded != null) {
                        origin[unit] = index
                        out.append(folded)
                    }
                }
            }
        }
        return PdfFoldedText(out.toString(), origin.copyOf(out.length), codePoints.size)
    }

    /** [text] (a query) folded the same way, without white space at its ends. */
    fun fold(
        text: String,
        ignoreAccents: Boolean,
    ): String = fold(codePointsOf(text), ignoreAccents).text.trim()

    private fun foldChar(
        codePoint: Int,
        ignoreAccents: Boolean,
    ): Char? {
        val lower =
            when (codePoint) {
                'I'.code -> DOTLESS_I.toChar()
                DOTTED_CAPITAL_I -> 'i'
                else -> codePoint.toChar().lowercaseChar()
            }
        return when {
            !ignoreAccents -> lower
            codePoint == TATWEEL || marks.any { codePoint in it } -> null
            lower in alefForms -> ALEF
            else -> latin[lower] ?: lower
        }
    }

    private fun isSpace(codePoint: Int): Boolean =
        codePoint == NO_BREAK_SPACE || (codePoint < SUPPLEMENTARY && codePoint.toChar().isWhitespace())
}

/**
 * A search query: [text] folded once ([PdfTextFolding]); [ignoreAccents] is the viewer's "Ignore accents" option.
 * Matches do not overlap and may cross line breaks (white space of any kind matches any other).
 */
class PdfTextQuery(
    val text: String,
    val ignoreAccents: Boolean = false,
) {
    val folded: String = PdfTextFolding.fold(text, ignoreAccents)

    /** A query of white space only finds nothing. */
    val isEmpty: Boolean get() = folded.isEmpty()

    /** The matches in [page] in reading order. */
    fun find(page: PdfPageText): List<PdfTextRange> {
        if (isEmpty) return emptyList()
        val text = PdfTextFolding.fold(page.codePoints, ignoreAccents)
        val matches = ArrayList<PdfTextRange>()
        var from = 0
        while (true) {
            val at = text.text.indexOf(folded, from)
            if (at < 0) break
            matches += text.sourceRange(at, folded.length)
            from = at + folded.length
        }
        return matches
    }
}

/** One match: its characters on [page] and the rectangles to highlight (one per line it covers). */
data class PdfTextMatch(
    val page: Int,
    val range: PdfTextRange,
    val rects: List<PdfRect>,
)

/** The search result of one page: [hasText] false for a page without text (a scan without a text layer). */
data class PdfPageMatches(
    val page: Int,
    val hasText: Boolean,
    val matches: List<PdfTextMatch>,
)

/**
 * Searches [query] page by page in the order of [pages] (default: all) and emits each page's matches as soon as it is
 * searched: results stream in, and cancelling the collector stops the search between pages (each page is one
 * [PdfDocument.pageText] call on the engine thread). A page's text is let go once it is searched. A page that cannot
 * be read counts as a page without text; a closed document ends the search.
 */
fun PdfDocument.searchText(
    query: PdfTextQuery,
    pages: Iterable<Int> = 0 until pageCount,
): Flow<PdfPageMatches> =
    flow {
        if (query.isEmpty) return@flow
        for (page in pages) {
            currentCoroutineContext().ensureActive()
            val result = pageText(page)
            if (result is PdfResult.Failure && result.error == PdfError.Closed) return@flow
            val text = result.getOrNull()
            val matches = text?.let { query.find(it).map { range -> PdfTextMatch(page, range, it.rects(range)) } }
            emit(PdfPageMatches(page, text?.hasText == true, matches.orEmpty()))
        }
    }

/** Pages from [start] to the end, then from the first page up to [start]: a search that begins where the reader is. */
fun searchOrder(
    start: Int,
    pageCount: Int,
): List<Int> {
    val first = start.coerceIn(0, max(pageCount - 1, 0))
    return (first until pageCount) + (0 until first)
}

/** True when the page holds any character that is not white space. */
val PdfPageText.hasText: Boolean
    get() = codePoints.any { it >= SUPPLEMENTARY || !it.toChar().isWhitespace() }

internal const val SUPPLEMENTARY = 0x10000
private const val HIGH_SURROGATE = 0xD800
private const val LOW_SURROGATE = 0xDC00
private const val SURROGATE_BITS = 10
private const val SURROGATE_MASK = 0x3FF

private fun appendCodePoint(
    out: StringBuilder,
    codePoint: Int,
) {
    val offset = codePoint - SUPPLEMENTARY
    out.append((HIGH_SURROGATE + (offset shr SURROGATE_BITS)).toChar())
    out.append((LOW_SURROGATE + (offset and SURROGATE_MASK)).toChar())
}

/** The code points of [text]; a lone surrogate stays one unit. */
internal fun codePointsOf(text: String): IntArray {
    val out = IntArray(text.length)
    var count = 0
    var i = 0
    while (i < text.length) {
        val high = text[i]
        val low = text.getOrNull(i + 1)
        if (high.isHighSurrogate() && low != null && low.isLowSurrogate()) {
            val offset = ((high.code - HIGH_SURROGATE) shl SURROGATE_BITS) + (low.code - LOW_SURROGATE)
            out[count++] = SUPPLEMENTARY + offset
            i += 2
        } else {
            out[count++] = high.code
            i++
        }
    }
    return out.copyOf(count)
}
