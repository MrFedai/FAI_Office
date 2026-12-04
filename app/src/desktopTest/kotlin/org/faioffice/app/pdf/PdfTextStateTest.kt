/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfMetadata
import org.faioffice.engines.pdf.PdfOutlineItem
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfPageText
import org.faioffice.engines.pdf.PdfRegion
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.PdfTextMatch
import org.faioffice.engines.pdf.PdfTextPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The viewer's search and selection state (P4.5) over a scripted document: streaming, stepping, cancel, copy. */
class PdfTextStateTest {
    @Test
    fun searchStartsAtThePageInViewAndKeepsReadingOrder() =
        runTest {
            val doc = LinesDocument(listOf("bir", "Su musluğu", "", "iki", "SU ve su", "üç"))
            val search = PdfSearchState(doc, this)
            val revealed = ArrayList<PdfTextMatch>()
            search.onReveal = { revealed += it }
            search.open()
            search.query = "su"
            search.search(fromPage = 3)
            assertTrue(search.running)
            advanceUntilIdle()
            assertFalse(search.running)
            assertTrue(search.isCurrent())
            // Pages 3..5 first, then 0..2; the list stays in reading order and the first match found is current.
            assertEquals(listOf(1, 4, 4), search.matches.map { it.page })
            assertEquals(1, search.currentIndex)
            assertEquals(listOf(4), revealed.map { it.page })
            assertEquals(setOf(2), search.noTextPages)
            assertEquals(2, search.matchesOn(4).size)
            search.next()
            search.next()
            assertEquals(0, search.currentIndex, "next wraps round to the first match")
            search.previous()
            assertEquals(2, search.currentIndex, "previous wraps round to the last match")
            assertEquals(listOf(4, 4, 1, 4), revealed.map { it.page })
            // Typing makes the results stale until the next search; closing clears them.
            search.query = "sux"
            assertFalse(search.isCurrent())
            search.close()
            assertFalse(search.isOpen)
            assertEquals(emptyList(), search.matches)
            assertEquals(-1, search.currentIndex)
        }

    @Test
    fun searchStreamsAndANewQueryCancelsTheOldOne() =
        runTest {
            val doc = LinesDocument(List(100) { "Sayfa ${it + 1}: hızlı kaydırma" }, delayMs = 10)
            val search = PdfSearchState(doc, this)
            search.query = "SAYFA"
            search.search(fromPage = 0)
            advanceTimeBy(35)
            runCurrent()
            assertEquals(3, search.matches.size, "three pages searched, three matches shown")
            assertTrue(search.running)
            // A new query stops the old search between pages and starts again.
            search.query = "kaydırma 50"
            search.search(fromPage = 0)
            val readsAtRestart = doc.reads
            advanceUntilIdle()
            assertEquals(0, search.matches.size)
            assertEquals(readsAtRestart + 100, doc.reads, "the old search read no further page")
            search.query = "sayfa 50:"
            search.search(fromPage = 0)
            advanceUntilIdle()
            assertEquals(listOf(49), search.matches.map { it.page })
        }

    @Test
    fun searchStopsAtItsLimit() =
        runTest {
            val doc = LinesDocument(List(3) { "a ".repeat(PdfSearchState.MAX_MATCHES) })
            val search = PdfSearchState(doc, this)
            search.query = "a"
            search.search(fromPage = 0)
            advanceUntilIdle()
            assertEquals(PdfSearchState.MAX_MATCHES, search.matches.size)
            assertTrue(search.capped)
            assertTrue(doc.reads <= 2, "${doc.reads} pages read")
        }

    @Test
    fun selectionByWordDragAndPage() =
        runTest {
            val doc = LinesDocument(listOf("Çağrı İstanbul'da\nikinci satır", "orta sayfa", "", "son sayfa burada"))
            val selection = PdfSelectionState(doc, this)
            // A double click (or a long press) on "İstanbul'da": x 75 is its second letter.
            selection.selectWord(PdfPagePoint(0, 75.0, 6.0))
            advanceUntilIdle()
            assertEquals("İstanbul'da", selection.selectedText())
            assertEquals(1, selection.rectsOn(0).size)
            // Dragging on to page 4 selects through page 2 and the empty page 3.
            selection.extendTo(PdfPagePoint(3, 25.0, 6.0))
            advanceUntilIdle()
            assertEquals(PdfTextPosition(3, 2), selection.selection?.focus)
            assertEquals("İstanbul'da\nikinci satır\norta sayfa\nson", selection.selectedText())
            assertEquals(2, selection.rectsOn(0).size, "two lines on the first page")
            // A handle: taking the start makes the end the anchor.
            selection.grab(SelectionEnd.Start)
            assertEquals(PdfTextPosition(3, 2), selection.selection?.anchor)
            // Select all on a page without text says so and keeps the selection.
            selection.selectPage(2)
            advanceUntilIdle()
            assertEquals(2, selection.noTextPage)
            assertTrue(selection.hasSelection)
            selection.selectPage(1)
            advanceUntilIdle()
            assertEquals("orta sayfa", selection.selectedText())
            selection.clear()
            assertFalse(selection.hasSelection)
            assertEquals("", selection.selectedText())
        }

    @Test
    fun selectionKeepsFewPageTexts() =
        runTest {
            val doc = LinesDocument(List(10) { "sayfa $it" })
            val selection = PdfSelectionState(doc, this)
            selection.selectWord(PdfPagePoint(0, 5.0, 6.0))
            advanceUntilIdle()
            for (page in 1 until 10) {
                selection.extendTo(PdfPagePoint(page, 5.0, 6.0))
                advanceUntilIdle()
            }
            assertEquals(PdfTextPosition(9, 0), selection.selection?.focus)
            assertTrue((0 until 10).count { selection.cachedText(it) != null } <= PdfSelectionState.MAX_TEXTS)
            assertTrue(selection.cachedText(0) != null, "the anchor's page stays")
            assertNull(selection.cachedText(4))
            // Copy reads the pages it no longer holds; the last page up to the character under the pointer.
            assertEquals((0 until 9).joinToString("\n") { "sayfa $it" } + "\ns", selection.selectedText())
        }
}

/**
 * A document of one text per page laid out 10 pt per character, lines ("\n", no box) 20 pt apart and 12 tall; each
 * text read waits [delayMs] and is counted in [reads].
 */
private class LinesDocument(
    private val texts: List<String>,
    private val delayMs: Long = 0,
) : PdfDocument {
    var reads = 0

    override val pageCount: Int get() = texts.size

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> {
        if (delayMs > 0) delay(delayMs)
        reads++
        val text = texts[index]
        val boxes = DoubleArray(text.length * 4)
        var line = 0
        var column = 0
        text.forEachIndexed { i, char ->
            if (char == '\n') {
                line++
                column = 0
            } else {
                val box = doubleArrayOf(column * 10.0, line * 20.0, column * 10.0 + 10.0, line * 20.0 + 12.0)
                box.copyInto(boxes, i * 4)
                column++
            }
        }
        return PdfResult.Success(PdfPageText(IntArray(text.length) { text[it].code }, boxes))
    }

    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(A4)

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
