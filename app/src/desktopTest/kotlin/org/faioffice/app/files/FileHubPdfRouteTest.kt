/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.files

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.InMemoryFileAccess
import org.faioffice.core.formats.FileFormat
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfEngine
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Format detection routes PDFs to the PDF module (P4.2): FileHub asks the engine, other formats never reach it. */
class FileHubPdfRouteTest {
    private val pdf = "%PDF-1.7\n1 0 obj <<>> endobj\ntrailer <<>>\n%%EOF\n".encodeToByteArray()

    /** Answers every open with [answer] and records what it was asked to open. */
    private class FakeEngine(
        private val answer: PdfError,
    ) : PdfEngine {
        val opened = mutableListOf<FileRef>()

        override suspend fun open(
            files: FileAccess,
            ref: FileRef,
            password: String?,
        ): PdfResult<PdfDocument> {
            opened += ref
            return PdfResult.Failure(answer)
        }

        override suspend fun openFile(
            path: String,
            password: String?,
        ): PdfResult<PdfDocument> = PdfResult.Failure(answer)

        override suspend fun openBytes(
            bytes: ByteArray,
            password: String?,
        ): PdfResult<PdfDocument> = PdfResult.Failure(answer)

        override suspend fun close() = Unit
    }

    @Test
    fun pdfsGoToThePdfModuleOthersDoNot() =
        runTest {
            val files = InMemoryFileAccess()
            val engine = FakeEngine(PdfError.PasswordRequired)
            val logs = mutableListOf<String>()
            val hub = FileHub(files, backgroundScope, null, engine) { logs += it }
            val report = files.addFile("/Rapor.pdf", pdf)
            val note = files.addFile("/not.txt", "merhaba".encodeToByteArray())

            val opened = hub.resolve(report, OpenOrigin.Picker)
            assertEquals(FileFormat.Pdf, opened.detection?.format)
            assertEquals(PdfCheck(null, PdfError.PasswordRequired), opened.pdf)
            assertTrue(logs.single().endsWith(", PDF: PasswordRequired"), logs.single())

            assertNull(hub.resolve(note, OpenOrigin.Picker).pdf)
            assertEquals(listOf(report), engine.opened)
        }
}
