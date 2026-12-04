/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.engines.pdf.PdfAnnotationDraft
import org.faioffice.engines.pdf.PdfAnnotationKind
import org.faioffice.engines.pdf.PdfPoint
import org.faioffice.engines.pdf.PdfRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Annotation mode (P4.6) over a scripted engine: what each tool sends, selection, move, recolour, delete, refusals. */
class PdfAnnotationStateTest {
    private val document = FakeAnnotatedDocument(3)
    private val changed = mutableListOf<Int>()
    private val state = PdfAnnotationState(document, 3, YELLOW) { changed += it }

    @Test
    fun penStrokeBecomesOneInkAnnotation() =
        runTest {
            state.active = true
            state.choose(AnnotationTool.Pen)
            state.penWidth = PenWidth.Thick
            state.startStroke(PdfPagePoint(1, 100.0, 100.0))
            state.extendStroke(PdfPoint(150.0, 120.0))
            state.extendStroke(PdfPoint(200.0, 110.0))
            state.endStroke()
            val (page, draft) = document.drafts.single()
            assertEquals(1, page)
            assertEquals(PdfAnnotationKind.Ink, draft.kind)
            assertEquals(3, draft.strokes.single().size)
            assertEquals(PenWidth.Thick.points, draft.lineWidth)
            assertEquals(YELLOW, draft.color)
            assertEquals(listOf(1), changed, "page 2 drawn again, document unsaved")
            assertNull(state.stroke)
            assertEquals(1, state.annotationsOn(1).size)
        }

    @Test
    fun aTapPlacesANoteAfterItsTextIsGiven() =
        runTest {
            state.active = true
            state.choose(AnnotationTool.Note)
            state.place(PdfPagePoint(0, 300.0, 200.0))
            assertEquals(AnnotationTool.Note, state.textRequest?.tool)
            state.submitText("Kontrol et: şekil 3")
            val (_, draft) = document.drafts.single()
            assertEquals(PdfAnnotationKind.Note, draft.kind)
            assertEquals("Kontrol et: şekil 3", draft.contents)
            assertEquals(PdfRect(300.0, 200.0, 300.0, 200.0), draft.rect)
            // An empty text adds nothing.
            state.place(PdfPagePoint(0, 10.0, 10.0))
            state.submitText("  ")
            assertEquals(1, document.drafts.size)
        }

    @Test
    fun markupMarksTheGivenLinesOnEachPage() =
        runTest {
            state.choose(AnnotationTool.Underline)
            assertTrue(state.tool.marksText)
            val boxes =
                mapOf(
                    2 to listOf(PdfRect(72.0, 100.0, 300.0, 114.0)),
                    1 to listOf(PdfRect(72.0, 700.0, 200.0, 714.0)),
                )
            state.markText(PdfAnnotationKind.Underline, boxes)
            assertEquals(listOf(1, 2), document.drafts.map { it.first }, "page order")
            assertTrue(document.drafts.all { it.second.kind == PdfAnnotationKind.Underline })
        }

    @Test
    fun selectsMovesRecoloursEditsAndDeletes() =
        runTest {
            document.addAnnotation(0, note(100.0, 100.0))
            document.addAnnotation(0, note(400.0, 400.0))
            state.active = true
            state.load(0)
            val ref = state.hit(PdfPagePoint(0, 405.0, 405.0), 4.0)
            assertEquals(AnnotationRef(0, 1), ref)
            assertNull(state.hit(PdfPagePoint(0, 250.0, 250.0), 4.0))
            state.select(ref)
            state.dragBy(10.0, 5.0)
            state.dragBy(5.0, 5.0)
            state.endDrag()
            assertTrue("move 0 1 15.0 10.0" in document.calls)
            assertEquals(415.0, state.selectedAnnotation?.rect?.left)
            state.recolor(RED)
            assertEquals(RED, state.selectedAnnotation?.color)
            assertTrue(state.canEditText)
            state.editText()
            state.submitText("Yeni metin")
            assertEquals("Yeni metin", state.selectedAnnotation?.contents)
            state.delete()
            assertNull(state.selected)
            assertEquals(1, state.annotationsOn(0).size)
            assertEquals(4, changed.size, "move, recolour, text, delete each changed the page")
        }

    @Test
    fun aRefusedChangeIsReportedAndLeavesTheDocumentSaved() =
        runTest {
            document.refuse = true
            state.startStroke(PdfPagePoint(0, 1.0, 1.0))
            state.endStroke()
            assertTrue(state.failed)
            assertTrue(changed.isEmpty())
        }

    @Test
    fun choosingATwiceGoesBackToSelectAndClosingResets() {
        state.active = true
        state.choose(AnnotationTool.Pen)
        state.choose(AnnotationTool.Pen)
        assertEquals(AnnotationTool.Select, state.tool)
        state.choose(AnnotationTool.Text)
        state.close()
        assertFalse(state.active)
        assertEquals(AnnotationTool.Select, state.tool)
    }

    private fun note(
        x: Double,
        y: Double,
    ) = PdfAnnotationDraft(PdfAnnotationKind.Note, YELLOW, rect = PdfRect(x, y, x, y), contents = "not")

    private companion object {
        const val YELLOW = 0xFFFFD43B.toInt()
        const val RED = 0xFFF03E3E.toInt()
    }
}
