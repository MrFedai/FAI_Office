/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.FaultyFileAccess
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileError
import org.faioffice.core.files.FileOp
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.InMemoryFileAccess
import org.faioffice.core.files.SafeSave
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The viewer's save flow (P4.6) through safe save: Save writes the open file and opens it again, a fault at any step
 * leaves the old file and the unsaved state, a locked file points to Save as copy, the copy goes where the dialog
 * said and leaves the open file and the unsaved state alone.
 */
class PdfDocumentSaveTest {
    private val memory = InMemoryFileAccess().apply { addFolder("/out") }
    private val old = "%PDF-1.7 old".encodeToByteArray()
    private val target = memory.addFile("/docs/Sözleşme.pdf", old)
    private val document = FakeAnnotatedDocument(1)
    private var reopened = 0

    private inner class Files(
        access: FileAccess,
    ) : PdfPageFiles {
        override val safeSave = SafeSave(access, memory.addFolder("/journal"))

        override suspend fun createPdfs(
            stem: String,
            count: Int,
            title: String,
        ): List<PdfSaveTarget> = listOf(PdfSaveTarget(memory.ref("/out/$stem.pdf"), "$stem.pdf", false))

        override suspend fun pickPdfs(title: String): List<FileRef> = emptyList()
    }

    private fun flow(access: FileAccess = memory) = PdfDocumentSave(target, Files(access)) { reopened++ }

    @Test
    fun saveWritesTheFileAndOpensItAgain() =
        runTest {
            val save = flow()
            save.markChanged()
            assertTrue(save.save(document))
            assertContentEquals(document.saved, memory.contents(target))
            assertFalse(save.changed)
            assertEquals(SaveNotice.Saved, save.notice)
            assertEquals(1, reopened)
            assertEquals(listOf("save true"), document.calls, "an incremental update first")
        }

    @Test
    fun aWholeFileWhenNoUpdateCanBeWritten() =
        runTest {
            val save = flow()
            save.markChanged()
            document.saved = null
            assertFalse(save.save(document))
            assertEquals(listOf("save true", "save false"), document.calls)
            assertEquals(SaveNotice.Failed, save.notice)
            assertTrue(save.changed)
            assertContentEquals(old, memory.contents(target))
        }

    @Test
    fun aFaultAtAnyStepKeepsTheOldFile() =
        runTest {
            for (atomic in listOf(true, false)) {
                for (op in listOf(FileOp.CreateIn, FileOp.Write, FileOp.Flush, FileOp.Read, FileOp.Replace)) {
                    memory.addFile("/docs/Sözleşme.pdf", old)
                    val faulty = FaultyFileAccess(memory, atomicReplace = atomic)
                    faulty.faults = { at, _ -> if (at == op) FileError.IoError("fault") else null }
                    val save = flow(faulty)
                    save.markChanged()
                    val saved = save.save(document)
                    val now = memory.contents(target)
                    if (saved) {
                        assertContentEquals(document.saved, now, "atomic=$atomic $op saved")
                    } else {
                        assertContentEquals(old, now, "atomic=$atomic $op: the old file stays")
                        assertTrue(save.changed)
                        assertEquals(SaveNotice.Failed, save.notice)
                    }
                }
            }
        }

    @Test
    fun aLockedFileOffersACopy() =
        runTest {
            val faulty = FaultyFileAccess(memory)
            faulty.faults = { op, ref -> if (op == FileOp.Replace && ref == target) FileError.Locked else null }
            val save = flow(faulty)
            save.markChanged()
            assertFalse(save.save(document))
            assertEquals(SaveNotice.Locked, save.notice)
            assertTrue(save.saveAsCopy(document, "Sözleşme (kopya)", "title"))
            assertEquals(SaveNotice.CopySaved("Sözleşme (kopya).pdf"), save.notice)
            assertContentEquals(document.saved, memory.contents(memory.ref("/out/Sözleşme (kopya).pdf")))
            assertContentEquals(old, memory.contents(target))
            assertTrue(save.changed, "the open file still has its changes")
            assertEquals(0, reopened)
        }

    @Test
    fun noSavingWithoutTheFileDialogs() =
        runTest {
            val save = PdfDocumentSave(target, null) { reopened++ }
            save.markChanged()
            assertFalse(save.canSave)
            assertFalse(save.save(document))
            assertEquals(SaveNotice.NotHere, save.notice)
            save.discard()
            assertFalse(save.changed)
        }
}
