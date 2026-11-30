/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * Android host test (JVM): the Android engine finds no libpdfium.so / libfaipdf.so here, so it must answer
 * [PdfError.NotAvailable] instead of crashing, and keep doing so on later calls. The phone side (libraries in the
 * APK, page 1 rendered) is androidApp's PdfiumDeviceTest.
 */
class AndroidHostPdfEngineTest {
    @Test
    fun missingLibrariesAnswerNotAvailable() =
        runTest {
            val engine = createPdfEngine()
            val bytes = engine.openBytes(TestPdf.bytes)
            assertIs<PdfResult.Failure>(bytes)
            assertIs<PdfError.NotAvailable>(bytes.error)
            val file = engine.openFile("/no/such/file.pdf")
            assertIs<PdfResult.Failure>(file)
            assertIs<PdfError.NotAvailable>(file.error)
            engine.close()
        }
}
