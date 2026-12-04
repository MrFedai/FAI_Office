/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.InMemoryFileAccess
import org.faioffice.core.files.SafeSave
import org.faioffice.engines.pdf.PdfBytes
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfEditor
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfPagePick
import org.faioffice.engines.pdf.PdfResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The page grid's work (P4.9) over a scripted editor: what goes to the engine for save as, extract and split, the
 * files safe save writes where the dialogs said, undo until saved, merge with the order the user set.
 */
class PdfPageGridModelTest {
    private val files = InMemoryFileAccess().apply { addFolder("/out") }
    private val main = FakePdfDocument(List(6) { A4 })

    /** Writes each composed file as "source:page:turns" per page, so the saved bytes show what was asked. */
    private inner class ScriptedEditor(
        var fail: Boolean = false,
    ) : PdfEditor {
        val calls = mutableListOf<List<PdfPagePick>>()
        val documents = mutableListOf<PdfDocument>(main)

        override suspend fun compose(pages: List<PdfPagePick>): PdfResult<PdfBytes> {
            calls += pages
            if (fail) return PdfResult.Failure(PdfError.Damaged)
            val text = pages.joinToString(" ") { pick -> describe(pick) }
            return PdfResult.Success(PdfBytes(listOf(text.encodeToByteArray())))
        }

        private fun describe(pick: PdfPagePick) =
            "${documents.indexOf(pick.document)}:${pick.pageIndex}:${pick.quarterTurns}"
    }

    /** The dialogs: new files go to /out under the proposed names, picked files are [toPick]. */
    private inner class ScriptedFiles : PdfPageFiles {
        override val safeSave = SafeSave(files, files.addFolder("/journal"))
        var cancel = false
        var toPick: List<FileRef> = emptyList()

        override suspend fun createPdfs(
            stem: String,
            count: Int,
            title: String,
        ): List<PdfSaveTarget>? =
            if (cancel) null else pdfNames(stem, count).map { PdfSaveTarget(files.ref("/out/$it"), it, false) }

        override suspend fun pickPdfs(title: String): List<FileRef> = toPick
    }

    private val editor = ScriptedEditor()
    private val dialogs = ScriptedFiles()
    private val opened = mutableMapOf<FileRef, PdfDocument?>()

    private fun model(platform: PdfPageFiles? = dialogs) =
        PdfPageGridModel(
            PdfPageEdits(PdfPageSource(main, List(6) { A4 }, "Rapor.pdf")),
            editor,
            platform,
            openPdf = { ref ->
                opened[ref]?.let { PdfResult.Success(it) } ?: PdfResult.Failure(PdfError.Damaged)
            },
            nameOf = { it.location.substringAfterLast('/') },
        )

    private fun written(name: String): String? = files.contents(files.ref("/out/$name"))?.decodeToString()

    @Test
    fun saveAsWritesTheWholeGridAndEndsUndo() =
        runTest {
            val m = model()
            m.edits.move(5, 0)
            m.edits.toggle(m.edits.pages[1].id)
            m.edits.rotateSelected(1)
            m.saveAs("Rapor (düzenlenmiş)", "title")
            assertEquals("0:5:0 0:0:1 0:1:0 0:2:0 0:3:0 0:4:0", written("Rapor (düzenlenmiş).pdf"))
            assertEquals(GridNotice.Saved(listOf("Rapor (düzenlenmiş).pdf")), m.notice)
            assertFalse(m.edits.canUndo)
            assertFalse(m.busy)
        }

    @Test
    fun extractWritesTheSelectedPagesInGridOrder() =
        runTest {
            val m = model()
            m.edits.move(4, 1)
            listOf(4, 1).forEach { m.edits.toggle(m.edits.pages[it].id) }
            m.extract("Rapor (sayfalar)", "title")
            assertEquals("0:4:0 0:3:0", written("Rapor (sayfalar).pdf"))
            // Extracting is not saving the grid: its changes can still be undone.
            assertTrue(m.edits.canUndo)
        }

    @Test
    fun splitWritesOneFilePerRange() =
        runTest {
            val m = model()
            m.split(listOf(0..1, 2..4, 5..5), "Rapor", "title")
            assertEquals("0:0:0 0:1:0", written("Rapor-1.pdf"))
            assertEquals("0:2:0 0:3:0 0:4:0", written("Rapor-2.pdf"))
            assertEquals("0:5:0", written("Rapor-3.pdf"))
            m.split(checkNotNull(splitEvery(4, 6)), "Her4", "title")
            assertEquals("0:0:0 0:1:0 0:2:0 0:3:0", written("Her4-1.pdf"))
            assertEquals("0:4:0 0:5:0", written("Her4-2.pdf"))
        }

    @Test
    fun aFailedOrCancelledSaveWritesNothingAndKeepsUndo() =
        runTest {
            val m = model()
            m.edits.move(0, 1)
            dialogs.cancel = true
            m.saveAs("Rapor", "title")
            assertTrue(editor.calls.isEmpty())
            assertNull(m.notice)
            dialogs.cancel = false
            editor.fail = true
            m.saveAs("Rapor", "title")
            assertEquals(GridNotice.SaveFailed, m.notice)
            assertNull(written("Rapor.pdf"))
            assertTrue(m.edits.canUndo)
            val none = model(platform = null)
            none.saveAs("Rapor", "title")
            assertEquals(GridNotice.NoSaving, none.notice)
            assertFalse(none.canSave)
        }

    @Test
    fun mergeInsertsPickedFilesInTheChosenOrderAndUndoRemovesThem() =
        runTest {
            val m = model()
            val a = FakePdfDocument(List(2) { A4 })
            val b = FakePdfDocument(List(3) { A4 })
            opened[files.ref("/in/a.pdf")] = a
            opened[files.ref("/in/b.pdf")] = b
            dialogs.toPick = listOf(files.ref("/in/a.pdf"), files.ref("/in/broken.pdf"), files.ref("/in/b.pdf"))
            m.pickInserts("title")
            assertEquals(GridNotice.NotOpened(listOf("broken.pdf")), m.notice)
            assertEquals(listOf("a.pdf", "b.pdf"), m.pending.map { it.source.name })
            m.movePending(1, 0)
            m.edits.toggle(m.edits.pages[1].id)
            m.insert()
            editor.documents += listOf(b, a)
            assertTrue(m.pending.isEmpty())
            val pages = m.edits.pages
            assertEquals(
                listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1, 1 to 2, 2 to 0, 2 to 1, 0 to 2),
                pages.take(8).map { it.source to it.page },
            )
            m.saveAs("Birleşik", "title")
            assertEquals(
                "0:0:0 0:1:0 1:0:0 1:1:0 1:2:0 2:0:0 2:1:0 0:2:0 0:3:0 0:4:0 0:5:0",
                written("Birleşik.pdf"),
            )
            m.close()
            assertEquals(1, a.closes.get())
            assertEquals(1, b.closes.get())
            assertEquals(0, main.closes.get())
        }

    @Test
    fun cancellingTheMergeClosesThePickedFiles() =
        runTest {
            val m = model()
            val a = FakePdfDocument(List(2) { A4 })
            opened[files.ref("/in/a.pdf")] = a
            dialogs.toPick = listOf(files.ref("/in/a.pdf"))
            m.pickInserts("title")
            m.cancelInsert()
            assertTrue(m.pending.isEmpty())
            assertEquals(1, a.closes.get())
            assertEquals(6, m.edits.pages.size)
            assertFalse(m.edits.canUndo)
        }
}
