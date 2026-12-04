/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.InMemoryFileAccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WasmPdfEngineTest {
    @Test
    fun webStubReportsNotAvailable() =
        runTest {
            val engine = createPdfEngine()
            val result = engine.openBytes(TestPdf.bytes)
            assertIs<PdfResult.Failure>(result)
            val error = result.error
            assertIs<PdfError.NotAvailable>(error)
            assertTrue(error.reason.contains("Phase 10"))
            // Opening a FileRef (P4.2) answers the same, without reading the file.
            val files = InMemoryFileAccess()
            assertEquals(result, engine.open(files, files.addFile("/a.pdf", TestPdf.bytes)))
        }

    @Test
    fun webEditorReportsNotAvailable() =
        runTest {
            val error = createPdfEditor().compose(emptyList()).errorOrNull()
            assertIs<PdfError.NotAvailable>(error)
            assertTrue(error.reason.contains("Phase 10"))
        }
}
