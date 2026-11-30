/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PdfApiTest {
    @Test
    fun testPdfHasExactCrossReferenceOffsets() {
        val text = TestPdf.bytes.decodeToString()
        assertTrue(text.startsWith("%PDF-1.4\n"))
        val xref = text.substringAfter("startxref\n").substringBefore("\n").toInt()
        assertTrue(text.startsWith("xref\n", xref))
        val entries =
            text
                .substring(xref)
                .lines()
                .drop(3)
                .take(5)
        entries.forEachIndexed { i, entry ->
            assertTrue(text.startsWith("${i + 1} 0 obj", entry.take(10).toInt()), "object ${i + 1} offset")
        }
    }

    @Test
    fun unavailableEngineAnswersNotAvailable() =
        runTest {
            val engine = UnavailablePdfEngine("test")
            assertEquals(PdfResult.Failure(PdfError.NotAvailable("test")), engine.openBytes(TestPdf.bytes))
            assertEquals(PdfResult.Failure(PdfError.NotAvailable("test")), engine.openFile("/no/such.pdf"))
            engine.close()
        }

    @Test
    fun bitmapChecksItsSize() {
        assertFailsWith<IllegalArgumentException> { PdfBitmap(2, 2, IntArray(3)) }
        assertEquals(7, PdfBitmap(2, 1, intArrayOf(5, 7)).pixel(1, 0))
    }
}
