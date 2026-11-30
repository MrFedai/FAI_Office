/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WasmPdfEngineTest {
    @Test
    fun webStubReportsNotAvailable() =
        runTest {
            val result = createPdfEngine().openBytes(TestPdf.bytes)
            assertIs<PdfResult.Failure>(result)
            val error = result.error
            assertIs<PdfError.NotAvailable>(error)
            assertTrue(error.reason.contains("Phase 10"))
        }
}
