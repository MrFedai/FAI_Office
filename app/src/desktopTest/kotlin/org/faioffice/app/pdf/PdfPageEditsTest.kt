/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.ui.input.key.Key
import org.faioffice.engines.pdf.PdfPageSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The page grid's list, undo and inputs (P4.9); the engine side is PdfEditContract in engines/pdf. */
class PdfPageEditsTest {
    private val letter = PdfPageSize(612.0, 792.0)

    private fun edits(count: Int = 6): PdfPageEdits =
        PdfPageEdits(PdfPageSource(FakePdfDocument(List(count) { A4 }), List(count) { A4 }, "Rapor.pdf"))

    private val PdfPageEdits.order: List<Int> get() = pages.map { it.page }

    private fun PdfPageEdits.select(vararg positions: Int) = positions.forEach { toggle(pages[it].id) }

    @Test
    fun startsWithEveryPageInOrderAndNothingToUndo() {
        val e = edits()
        assertEquals(listOf(0, 1, 2, 3, 4, 5), e.order)
        assertFalse(e.canUndo)
        assertEquals(e.order, e.picks().map { it.pageIndex })
    }

    @Test
    fun rotateDeleteAndMoveAreEachOneUndoStep() {
        val e = edits()
        e.select(1, 3)
        e.rotateSelected(1)
        assertEquals(listOf(0, 1, 0, 1, 0, 0), e.pages.map { it.turns })
        e.rotateSelected(-2)
        assertEquals(3, e.pages[1].turns)
        assertEquals(PdfPageSize(842.0, 595.0), e.sizeOf(e.pages[1]))
        e.deleteSelected()
        assertEquals(listOf(0, 2, 4, 5), e.order)
        assertTrue(e.selection.isEmpty())
        e.move(0, 3)
        assertEquals(listOf(2, 4, 5, 0), e.order)
        e.undo()
        assertEquals(listOf(0, 2, 4, 5), e.order)
        e.undo()
        assertEquals(listOf(0, 1, 2, 3, 4, 5), e.order)
        assertEquals(3, e.pages[1].turns)
        e.undo()
        e.undo()
        assertEquals(List(6) { 0 }, e.pages.map { it.turns })
        assertFalse(e.canUndo)
    }

    @Test
    fun aDragIsOneUndoStepAndAnUnmovedDragNone() {
        val e = edits()
        e.startDrag()
        e.dragTo(0, 1)
        e.dragTo(1, 2)
        e.dragTo(2, 4)
        e.endDrag()
        assertEquals(listOf(1, 2, 3, 4, 0, 5), e.order)
        e.startDrag()
        e.endDrag()
        e.undo()
        assertEquals(listOf(0, 1, 2, 3, 4, 5), e.order)
        assertFalse(e.canUndo)
    }

    @Test
    fun selectedPagesMoveAsABlockAndStopAtTheEnds() {
        val e = edits()
        e.select(1, 3)
        e.moveSelected(-5)
        assertEquals(listOf(1, 3, 0, 2, 4, 5), e.order)
        e.moveSelected(2)
        assertEquals(listOf(0, 2, 1, 3, 4, 5), e.order)
        e.moveSelected(10)
        assertEquals(listOf(0, 2, 4, 5, 1, 3), e.order)
        e.moveSelected(1)
        assertEquals(3, e.pagesUndoDepth())
    }

    private fun PdfPageEdits.pagesUndoDepth(): Int {
        var depth = 0
        val copy = pages
        while (canUndo) {
            undo()
            depth++
        }
        // Back to the start; the steps are counted, the list is the file's again.
        assertEquals(copy.size, pages.size)
        return depth
    }

    @Test
    fun aPdfKeepsAtLeastOnePage() {
        val e = edits(2)
        e.selectAll()
        assertFalse(e.canDelete)
        e.deleteSelected()
        assertEquals(2, e.pages.size)
    }

    @Test
    fun insertedFilesGoAfterTheSelectionInTheirOrder() {
        val e = edits(3)
        val a = e.addSource(PdfPageSource(FakePdfDocument(List(2) { letter }), List(2) { letter }, "a.pdf"))
        val b = e.addSource(PdfPageSource(FakePdfDocument(listOf(A4)), listOf(A4), "b.pdf"))
        assertEquals(3, e.insertPosition)
        e.select(0)
        assertEquals(1, e.insertPosition)
        e.insert(listOf(b, a), e.insertPosition)
        assertEquals(listOf(0 to 0, 2 to 0, 1 to 0, 1 to 1, 0 to 1, 0 to 2), e.pages.map { it.source to it.page })
        assertEquals(3, e.selection.size)
        val picks = e.picks()
        assertEquals(e.sources[b].document, picks[1].document)
        assertEquals(1, picks[3].pageIndex)
        e.undo()
        assertEquals(listOf(0, 1, 2), e.order)
        assertTrue(e.selection.isEmpty())
    }

    @Test
    fun savingEndsTheUndoHistory() {
        val e = edits()
        e.move(5, 0)
        assertTrue(e.changed)
        e.markSaved()
        assertFalse(e.canUndo)
        assertFalse(e.changed)
        assertEquals(listOf(5, 0, 1, 2, 3, 4), e.order)
    }

    @Test
    fun splitRangesAndEveryN() {
        assertEquals(listOf(0..2, 3..7, 8..8), parseSplitRanges("1-3, 4–8; 9", 10))
        assertEquals(listOf(0..9), parseSplitRanges(" 1 - 10 ", 10))
        assertNull(parseSplitRanges("", 10))
        assertNull(parseSplitRanges("0-3", 10))
        assertNull(parseSplitRanges("4-2", 10))
        assertNull(parseSplitRanges("1-11", 10))
        assertNull(parseSplitRanges("1-2-3", 10))
        assertNull(parseSplitRanges("a", 10))
        assertEquals(listOf(0..2, 3..5, 6..6), splitEvery(3, 7))
        assertEquals(listOf(0..6), splitEvery(7, 7))
        assertNull(splitEvery(0, 7))
        assertNull(splitEvery(8, 7))
    }

    @Test
    fun newFileNames() {
        assertEquals(listOf("Rapor (sayfalar).pdf"), pdfNames("Rapor (sayfalar)", 1))
        assertEquals(listOf("Rapor-1.pdf", "Rapor-2.pdf"), pdfNames("Rapor", 2))
        assertEquals("Kılavuz", pdfStem("Kılavuz.PDF"))
        assertEquals("notlar.txt", pdfStem("notlar.txt"))
    }

    @Test
    fun keysMoveTheCursorSelectAndMovePages() {
        val e = edits()
        assertEquals(GridKey.Right, gridKeyFor(Key.DirectionRight, ctrl = false, shift = false))
        assertEquals(GridKey.MoveRight, gridKeyFor(Key.DirectionRight, ctrl = true, shift = false))
        assertEquals(GridKey.RotateLeft, gridKeyFor(Key.R, ctrl = true, shift = true))
        assertNull(gridKeyFor(Key.R, ctrl = false, shift = false))
        assertNull(gridKeyFor(Key.Escape, ctrl = false, shift = false))
        e.apply(GridKey.Down, 3)
        assertEquals(3, e.cursor)
        e.apply(GridKey.Toggle, 3)
        e.apply(GridKey.MoveUp, 3)
        assertEquals(listOf(3, 0, 1, 2, 4, 5), e.order)
        e.apply(GridKey.RotateRight, 3)
        assertEquals(1, e.pages[0].turns)
        e.apply(GridKey.Delete, 3)
        assertEquals(listOf(0, 1, 2, 4, 5), e.order)
        e.apply(GridKey.Undo, 3)
        assertEquals(listOf(3, 0, 1, 2, 4, 5), e.order)
        e.apply(GridKey.Last, 3)
        assertEquals(5, e.cursor)
        e.apply(GridKey.SelectAll, 3)
        assertEquals(6, e.selection.size)
    }
}
