/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.InMemoryFileAccess
import org.faioffice.core.files.SafeSave
import org.faioffice.engines.pdf.PdfBytes
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfFormField
import org.faioffice.engines.pdf.PdfFormFilling
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.PdfSavable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Form filling (P4.7) through the viewer's one save flow (P4.6): a filled field marks the document changed, Save
 * writes the field being typed in too (through safe save), the file opened again holds the value; empty required
 * fields ask first and "Save anyway" goes on with the save asked for.
 */
class PdfFormSaveTest {
    private val memory = InMemoryFileAccess()
    private val target = memory.addFile("/docs/Form.pdf", "%PDF-1.7 empty".encodeToByteArray())

    /** [FakeFormDocument] that saves its field values as `name=value` lines after a PDF header. */
    private class SavableForm(
        private val inner: FakeFormDocument,
    ) : PdfDocument by inner,
        PdfFormFilling by inner,
        PdfSavable {
        override suspend fun save(incremental: Boolean): PdfResult<PdfBytes> {
            val text = HEADER + inner.fields.joinToString("\n") { "${it.name}=${it.value}" }
            return PdfResult.Success(PdfBytes(listOf(text.encodeToByteArray())))
        }
    }

    private inner class Files : PdfPageFiles {
        override val safeSave = SafeSave(memory, memory.addFolder("/journal"))

        override suspend fun createPdfs(
            stem: String,
            count: Int,
            title: String,
        ): List<PdfSaveTarget> = emptyList()

        override suspend fun pickPdfs(title: String): List<FileRef> = emptyList()
    }

    private class Setup(
        val document: SavableForm,
        val state: PdfFormState,
        val gate: PdfFormSave,
        val save: PdfDocumentSave,
    )

    private suspend fun TestScope.setup(): Setup {
        val document = SavableForm(FakeFormDocument())
        val save = PdfDocumentSave(target, Files()) {}
        val state = PdfFormState(document, this) { save.markChanged() }
        state.load()
        return Setup(document, state, PdfFormSave(state), save)
    }

    private fun PdfFormState.named(name: String): PdfFormField = form.fields.first { it.name == name }

    /** The saved file "opened again": its field values. */
    private fun reopened(): Map<String, String> =
        assertNotNull(memory.contents(target), "the saved file")
            .decodeToString()
            .removePrefix(HEADER)
            .lines()
            .associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test
    fun aFilledFieldIsSavedIntoTheOpenFile() =
        runTest {
            val s = setup()
            s.state.tap(s.state.named("agree"))
            advanceUntilIdle()
            assertTrue(s.save.changed, "a filled field marks the document changed")
            s.state.tap(s.state.named("name"))
            s.state.edit("Ayşe Yılmaz")
            // Still typing: Save writes the text first.
            var saved = false
            s.gate.beforeSave { saved = s.save.save(s.document) }
            assertTrue(saved)
            assertFalse(s.save.changed)
            assertEquals(SaveNotice.Saved, s.save.notice)
            val values = reopened()
            assertEquals("Ayşe Yılmaz", values["name"])
            assertNull(s.state.requiredWarning)
        }

    @Test
    fun emptyRequiredFieldsAskBeforeTheSave() =
        runTest {
            val s = setup()
            s.state.tap(s.state.named("agree"))
            advanceUntilIdle()
            var saves = 0
            s.gate.beforeSave { if (s.save.save(s.document)) saves++ }
            assertEquals(0, saves, "asked first")
            assertEquals(listOf("name"), s.state.requiredWarning)
            assertTrue(s.save.changed)
            s.gate.saveAnyway()
            assertEquals(1, saves)
            assertNull(s.state.requiredWarning)
            assertFalse(s.save.changed)
            assertEquals("", reopened()["name"])
        }

    private companion object {
        const val HEADER = "%PDF-1.7\n"
    }
}
