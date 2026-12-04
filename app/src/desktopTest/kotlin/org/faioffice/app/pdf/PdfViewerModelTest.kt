/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.FileError
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfFormType
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** The viewer's states (P4.4): engine errors map to screens, the password flow, closing, the saved position. */
class PdfViewerModelTest {
    @Test
    fun engineErrorsMapToViewerStates() {
        val cases =
            mapOf(
                PdfError.PasswordRequired to PdfViewStatus.Password(wrong = false),
                PdfError.WrongPassword to PdfViewStatus.Password(wrong = true),
                PdfError.Damaged to PdfViewStatus.Damaged,
                PdfError.Unsupported(PdfError.Feature.XfaForm) to PdfViewStatus.Unsupported(PdfError.Feature.XfaForm),
                PdfError.Unsupported(PdfError.Feature.SecurityHandler) to
                    PdfViewStatus.Unsupported(PdfError.Feature.SecurityHandler),
                PdfError.File(FileError.NotFound) to PdfViewStatus.Missing,
                PdfError.File(FileError.PermissionLost) to PdfViewStatus.PermissionLost,
                PdfError.File(FileError.Locked) to PdfViewStatus.Unreadable,
                PdfError.OutOfMemory to PdfViewStatus.Unreadable,
                PdfError.NotAvailable("web") to PdfViewStatus.NotAvailable,
            )
        for ((error, status) in cases) assertEquals(status, PdfViewStatus.of(error), "$error")
    }

    @Test
    fun passwordPromptThenWrongThenRight() =
        runTest {
            val document = FakePdfDocument(List(3) { A4 })
            val tried = mutableListOf<String?>()
            val model =
                PdfViewerModel { password ->
                    tried += password
                    when (password) {
                        null -> PdfResult.Failure(PdfError.PasswordRequired)
                        "doğru" -> PdfResult.Success(document)
                        else -> PdfResult.Failure(PdfError.WrongPassword)
                    }
                }
            model.load()
            assertEquals(PdfViewStatus.Password(wrong = false), model.status)
            model.submitPassword("yanlış")
            assertEquals(PdfViewStatus.Password(wrong = true), model.status)
            model.submitPassword("doğru")
            val ready = assertIs<PdfViewStatus.Ready>(model.status)
            assertSame(document, ready.document)
            assertEquals(List(3) { A4 }, ready.pageSizes)
            assertEquals(PdfFormType.None, ready.formType, "no metadata: no form notice")
            assertEquals(listOf(null, "yanlış", "doğru"), tried)
        }

    @Test
    fun loadsOnceAndCloseClosesTheDocument() =
        runTest {
            val document = FakePdfDocument(List(2) { A4 })
            var opens = 0
            val model =
                PdfViewerModel {
                    opens++
                    PdfResult.Success(document)
                }
            model.load()
            model.load()
            assertEquals(1, opens, "back from the information page keeps the open document")
            model.close()
            assertEquals(1, document.closes.get())
            model.close()
            assertEquals(1, document.closes.get(), "closing twice closes once")
        }

    @Test
    fun documentWhosePagesFailIsDamagedAndClosed() =
        runTest {
            val document =
                object : PdfDocument by FakePdfDocument(listOf(A4)) {
                    var closed = 0

                    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> =
                        PdfResult.Failure(PdfError.PageNotFound)

                    override suspend fun close() {
                        closed++
                    }
                }
            val model = PdfViewerModel { PdfResult.Success(document) }
            model.load()
            assertEquals(PdfViewStatus.Damaged, model.status)
            assertEquals(1, document.closed)
        }

    @Test
    fun positionSavesAsPlainValues() {
        val position = PdfViewerPosition(page = 41, offsetPt = -12.5f, fit = PdfFit.None, zoom = 1.75f)
        val scope = SaverScope { true }
        val saved = with(PdfViewerPosition.Saver) { scope.save(position) }
        assertEquals(listOf(41, -12.5f, "None", 1.75f), saved)
        assertEquals(position, PdfViewerPosition.Saver.restore(checkNotNull(saved)))
    }
}
