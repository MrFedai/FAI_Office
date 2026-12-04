/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.engines.pdf

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Search and selection over page text (P4.5): folding rules, ranges, rectangles, words, streaming and cancelling. */
class PdfTextSearchTest {
    private fun find(
        query: String,
        text: String,
        ignoreAccents: Boolean = false,
    ): List<String> {
        val page = lines(text)
        return PdfTextQuery(query, ignoreAccents).find(page).map { page.textOf(it) }
    }

    @Test
    fun caseFollowsTheTurkishRules() {
        // İ and i are one letter, I and ı another.
        assertEquals(listOf("İstanbul"), find("istanbul", "İstanbul'da"))
        assertEquals(listOf("İSTANBUL"), find("istanbul", "İSTANBUL"))
        assertEquals(listOf("ılık"), find("ILIK", "ılık süt"))
        assertEquals(listOf("IRMAK"), find("ırmak", "IRMAK"))
        assertEquals(emptyList(), find("ilik", "ılık"))
        assertEquals(emptyList(), find("ISTANBUL", "istanbul"))
        assertEquals(listOf("Çağrı", "çağrı"), find("ÇAĞRI", "Çağrı ve çağrı"))
    }

    @Test
    fun accentsAreAnOption() {
        assertEquals(emptyList(), find("cagri", "Çağrı ışığı"))
        assertEquals(listOf("Çağrı"), find("cagri", "Çağrı ışığı", ignoreAccents = true))
        assertEquals(listOf("ışığı"), find("isigi", "Çağrı ışığı", ignoreAccents = true))
        assertEquals(listOf("Gümüşhane"), find("GUMUSHANE", "Gümüşhane", ignoreAccents = true))
        assertEquals(listOf("café", "cafe"), find("cafe", "café cafe", ignoreAccents = true))
        // Without the option, "INFO" folds to "ınfo" and does not find English "info"; with it, it does.
        assertEquals(emptyList(), find("INFO", "info"))
        assertEquals(listOf("info"), find("INFO", "info", ignoreAccents = true))
        // A combining mark after the last letter stays with it.
        assertEquals(listOf("é"), find("e", "é", ignoreAccents = true))
    }

    @Test
    fun arabicMarksAreAnOption() {
        val voweled = "السَّلَامُ عليكم"
        assertEquals(emptyList(), find("السلام", voweled))
        assertEquals(listOf("السَّلَامُ"), find("السلام", voweled, ignoreAccents = true))
        assertEquals(listOf("أحمد"), find("احمد", "أحمد", ignoreAccents = true))
        assertEquals(listOf("مرحبا"), find("مرحبا", "مرحبا بالعالم"))
    }

    @Test
    fun whiteSpaceMatchesAcrossLines() {
        assertEquals(listOf("metin:\nÇağrı"), find("metin: çağrı", "Türkçe metin:\nÇağrı"))
        assertEquals(listOf("a  b"), find(" a b ", "x a  b y"))
        assertEquals(emptyList(), find("   ", "a b"))
        assertTrue(PdfTextQuery(" \n").isEmpty)
    }

    @Test
    fun matchesDoNotOverlap() {
        val page = lines("aaaa")
        assertEquals(listOf(PdfTextRange(0, 2), PdfTextRange(2, 4)), PdfTextQuery("aa").find(page))
    }

    @Test
    fun rectanglesJoinLineByLine() {
        val page = lines("abc\ndef")
        val rects = page.rects(PdfTextRange(1, 6))
        assertEquals(listOf(PdfRect(10.0, 0.0, 30.0, 12.0), PdfRect(0.0, 20.0, 20.0, 32.0)), rects)
    }

    @Test
    fun wordsAndHitTesting() {
        val page = lines("Çağrı İstanbul'da, 'alıntı'")
        val hit = checkNotNull(page.charIndexAt(75.0, 6.0))
        assertEquals("İstanbul'da", page.textOf(page.wordAt(hit)))
        // A quote that closes is not part of the word.
        val quote = page.text.indexOf("alıntı")
        assertEquals("alıntı", page.textOf(page.wordAt(quote)))
        assertEquals(",", page.textOf(page.wordAt(page.text.indexOf(','))))
        // Beside the text: the nearest character of the nearest line.
        assertEquals(page.charCount - 1, page.charIndexAt(9_999.0, 7.0))
        assertEquals(null, lines("").charIndexAt(0.0, 0.0))
    }

    @Test
    fun selectionRunsAcrossPages() =
        runTest {
            val pages = listOf(lines("first page\nend"), lines("middle"), lines("last page"))
            val selection = PdfTextSelection(PdfTextPosition(2, 3), PdfTextPosition(0, 6))
            assertEquals(PdfTextPosition(0, 6), selection.start)
            assertEquals(PdfTextRange(6, 14), selection.rangeOn(0, pages[0].charCount))
            assertEquals(PdfTextRange(0, 6), selection.rangeOn(1, pages[1].charCount))
            assertEquals(PdfTextRange(0, 4), selection.rangeOn(2, pages[2].charCount))
            assertEquals("page\nend\nmiddle\nlast", selection.text { pages[it] })
            val word = PdfTextSelection.word(0, pages[0], 2)
            assertEquals("first", word.text { pages[it] })
            assertEquals("last page", checkNotNull(PdfTextSelection.wholePage(2, pages[2])).text { pages[it] })
            assertEquals(null, PdfTextSelection.wholePage(0, lines(" \n ")))
        }

    @Test
    fun searchStreamsPageByPageAndStopsWhenCancelled() =
        runTest {
            val doc = TextDocument(100) { "Page ${it + 1} of 100\nSatır: sayfa ${it + 1}." }
            // Taking a few results stops the search: later pages are never read.
            val first = doc.searchText(PdfTextQuery("SAYFA")).take(3).toList()
            assertEquals(listOf(0, 1, 2), first.map { it.page })
            assertEquals(3, doc.reads)
            // A running search delivers each page as it goes and stops between pages when cancelled.
            doc.reads = 0
            doc.delayMs = 10
            val seen = ArrayList<PdfPageMatches>()
            val job = launch { doc.searchText(PdfTextQuery("sayfa"), searchOrder(50, 100)).collect { seen += it } }
            advanceTimeBy(55)
            runCurrent()
            assertEquals(listOf(50, 51, 52, 53, 54), seen.map { it.page })
            assertTrue(seen.all { it.hasText && it.matches.size == 1 })
            job.cancel()
            advanceTimeBy(1_000)
            assertEquals(5, seen.size)
            assertTrue(doc.reads <= 6, "${doc.reads} pages read after the cancel")
        }

    @Test
    fun searchOrderStartsAtThePageInView() {
        assertEquals(listOf(2, 3, 0, 1), searchOrder(2, 4))
        assertEquals(listOf(0, 1, 2), searchOrder(-5, 3))
        assertEquals(emptyList(), searchOrder(0, 0))
    }

    @Test
    fun pagesWithoutTextAreMarked() =
        runTest {
            val doc = TextDocument(3) { if (it == 1) " \r\n" else "text $it" }
            val results = doc.searchText(PdfTextQuery("text")).toList()
            assertEquals(listOf(true, false, true), results.map { it.hasText })
            assertFalse(lines("\n").hasText)
            // An empty query reads nothing.
            doc.reads = 0
            assertEquals(emptyList(), doc.searchText(PdfTextQuery(" ")).toList())
            assertEquals(0, doc.reads)
        }

    companion object {
        /** [text] laid out 10 pt per character, lines 20 pt apart and 12 tall; a line break has no box. */
        fun lines(text: String): PdfPageText {
            val codePoints = testCodePoints(text)
            val boxes = DoubleArray(codePoints.size * 4)
            var line = 0
            var column = 0
            for ((i, codePoint) in codePoints.withIndex()) {
                if (codePoint == '\n'.code) {
                    line++
                    column = 0
                    continue
                }
                val box = doubleArrayOf(column * 10.0, line * 20.0, column * 10.0 + 10.0, line * 20.0 + 12.0)
                box.copyInto(boxes, i * 4)
                column++
            }
            return PdfPageText(codePoints, boxes)
        }
    }
}

/** A document of [pageCount] pages whose text is [text]; counts the pages read, each read taking [delayMs]. */
private class TextDocument(
    override val pageCount: Int,
    private val text: (Int) -> String,
) : PdfDocument {
    var reads = 0
    var delayMs = 0L

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> {
        if (delayMs > 0) delay(delayMs)
        reads++
        return PdfResult.Success(PdfTextSearchTest.lines(text(index)))
    }

    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(PdfPageSize(595.0, 842.0))

    override suspend fun metadata(): PdfResult<PdfMetadata> = PdfResult.Failure(PdfError.Closed)

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> = PdfResult.Failure(PdfError.Closed)

    override suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> = PdfResult.Failure(PdfError.Closed)

    override suspend fun links(index: Int): PdfResult<List<PdfLink>> = PdfResult.Success(emptyList())

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> = PdfResult.Success(emptyList())

    override suspend fun close() = Unit
}

/** Code points of [text] for the test pages (the Android host test cannot see the engine's internal helper). */
private fun testCodePoints(text: String): IntArray {
    val out = ArrayList<Int>(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val next = text.getOrNull(i + 1)
        if (c.isHighSurrogate() && next != null && next.isLowSurrogate()) {
            out += SUPPLEMENTARY_START + ((c - Char.MIN_HIGH_SURROGATE) shl 10) + (next - Char.MIN_LOW_SURROGATE)
            i += 2
        } else {
            out += c.code
            i++
        }
    }
    return out.toIntArray()
}

private const val SUPPLEMENTARY_START = 0x10000
