/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.InMemoryFileAccess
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
            val files = InMemoryFileAccess()
            val ref = files.addFile("/a.pdf", TestPdf.bytes)
            assertEquals(PdfResult.Failure(PdfError.NotAvailable("test")), engine.open(files, ref))
            engine.close()
        }

    @Test
    fun bitmapChecksItsSize() {
        assertFailsWith<IllegalArgumentException> { PdfBitmap(2, 2, IntArray(3)) }
        assertEquals(7, PdfBitmap(2, 1, intArrayOf(5, 7)).pixel(1, 0))
    }

    @Test
    fun pageTextBuildsUtf16AndBoxes() {
        // "Aş", a character outside the BMP (U+1F600), and something that is no code point.
        val text = PdfPageText(intArrayOf(0x41, 0x15F, 0x1F600, -5), DoubleArray(16) { it.toDouble() })
        assertEquals(4, text.charCount)
        assertEquals("Aş😀�", text.text)
        assertEquals(PdfRect(4.0, 5.0, 6.0, 7.0), text.box(1))
        assertFailsWith<IllegalArgumentException> { PdfPageText(intArrayOf(1), DoubleArray(3)) }
        val rect = PdfRect(10.0, 20.0, 30.0, 60.0)
        assertEquals(20.0, rect.width)
        assertEquals(40.0, rect.height)
        assertTrue(rect.contains(10.0, 60.0))
        assertTrue(!rect.contains(9.9, 30.0))
    }

    @Test
    fun resultHelpers() {
        assertEquals(3, PdfResult.Success(3).getOrNull())
        assertEquals(null, PdfResult.Failure(PdfError.Damaged).getOrNull())
        assertEquals(PdfError.Damaged, PdfResult.Failure(PdfError.Damaged).errorOrNull())
        assertEquals(null, PdfResult.Success(3).errorOrNull())
    }
}
