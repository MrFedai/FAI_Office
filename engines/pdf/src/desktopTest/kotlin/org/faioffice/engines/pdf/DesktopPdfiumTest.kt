/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * PDFium through the JNI bridge on the desktop JVM (P4.1). engines/pdf/build.gradle.kts builds the bridge and points
 * `fai.pdfium.dir` at it; where it does (Linux x64) `fai.pdfium.required` makes a missing library a failure, so the
 * render tests cannot pass by finding nothing. Elsewhere they only check the "not available" answer.
 */
class DesktopPdfiumTest {
    private val required = System.getProperty("fai.pdfium.required") == "true"

    private suspend fun <T> withEngine(block: suspend (PdfEngine) -> T): T? {
        val engine = createPdfEngine()
        try {
            val probe = engine.openBytes(TestPdf.bytes)
            if (probe is PdfResult.Failure && probe.error is PdfError.NotAvailable) {
                check(!required) { "PDFium required here but not available: ${probe.error}" }
                return null
            }
            (probe as? PdfResult.Success)?.value?.close()
            return block(engine)
        } finally {
            engine.close()
        }
    }

    private fun <T> PdfResult<T>.value(): T =
        when (this) {
            is PdfResult.Success -> value
            is PdfResult.Failure -> fail("expected success, got $error")
        }

    @Test
    fun opensBytesAndReadsPages() =
        runTest {
            withEngine { engine ->
                val doc = engine.openBytes(TestPdf.bytes).value()
                assertEquals(2, doc.pageCount)
                assertEquals(PdfPageSize(TestPdf.PAGE1_WIDTH, TestPdf.PAGE1_HEIGHT), doc.pageSize(0).value())
                assertEquals(PdfPageSize(TestPdf.PAGE2_WIDTH, TestPdf.PAGE2_HEIGHT), doc.pageSize(1).value())
                assertEquals(PdfResult.Failure(PdfError.PageNotFound), doc.pageSize(2))
                doc.close()
                assertEquals(PdfResult.Failure(PdfError.Closed), doc.pageSize(0))
                doc.close()
            }
        }

    @Test
    fun trimMemoryBetweenRendersLeavesTheDocumentWorking() =
        runTest {
            withEngine { engine ->
                val doc = engine.openBytes(TestPdf.bytes).value()
                // Tile-sized renders (1 MB, above the bridge's mmap threshold), then a trim, then the same render.
                val region = PdfRegion(0, 0, 512, 512)
                val before = doc.renderRegion(0, 4.0, region).value()
                doc.trimMemory()
                val after = doc.renderRegion(0, 4.0, region).value()
                assertTrue(before.argb.contentEquals(after.argb), "same pixels after the trim")
                doc.close()
                doc.trimMemory()
            }
        }

    @Test
    fun rendersPageOneFromAFile() =
        runTest {
            withEngine { engine ->
                val file = Files.createTempFile("fai-pdf-test-", ".pdf").toFile()
                try {
                    file.writeBytes(TestPdf.bytes)
                    val doc = engine.openFile(file.absolutePath).value()
                    // Scale 2: the rectangle (20, 20)-(120, 70) pt becomes x 40..240, y 60..160 from the top.
                    val bitmap = doc.renderPage(0, 400, 200).value()
                    assertEquals(400, bitmap.width)
                    assertEquals(200, bitmap.height)
                    assertEquals(400 * 200, bitmap.argb.size)
                    assertTrue(bitmap.argb.all { it ushr 24 == 0xFF }, "every pixel opaque")
                    assertEquals(WHITE, bitmap.pixel(10, 10))
                    assertEquals(WHITE, bitmap.pixel(399, 199))
                    assertEquals(BLACK, bitmap.pixel(140, 110))
                    assertEquals(BLACK, bitmap.pixel(41, 61))
                    val dark = bitmap.argb.count { (it and 0xFF) < 0x80 }
                    assertTrue(abs(dark - 200 * 100) < 1_000, "dark pixels $dark, expected about 20000")
                    doc.close()
                } finally {
                    file.delete()
                }
            }
        }

    @Test
    fun typedErrorsInsteadOfCrashes() =
        runTest {
            withEngine { engine ->
                val damaged = "%PDF-1.4\nnot a pdf at all".encodeToByteArray()
                assertEquals(PdfResult.Failure(PdfError.Damaged), engine.openBytes(damaged))
                assertIs<PdfResult.Failure>(engine.openBytes(ByteArray(0)))
                assertEquals(PdfResult.Failure(PdfError.FileNotReadable), engine.openFile("/no/such/file.pdf"))
                val doc = engine.openBytes(TestPdf.bytes).value()
                assertIs<PdfResult.Failure>(doc.renderPage(0, 0, 10))
                assertIs<PdfResult.Failure>(doc.renderPage(0, PdfDocument.MAX_BITMAP_SIDE + 1, 10))
                assertEquals(PdfResult.Failure(PdfError.PageNotFound), doc.renderPage(5, 10, 10))
                doc.close()
            }
        }

    @Test
    fun engineCloseClosesItsDocuments() =
        runTest {
            withEngine { engine ->
                val doc = engine.openBytes(TestPdf.bytes).value()
                engine.close()
                assertEquals(PdfResult.Failure(PdfError.Closed), doc.pageSize(0))
                assertEquals(PdfResult.Failure(PdfError.Closed), engine.openBytes(TestPdf.bytes))
            }
        }

    @Test
    fun missingLibraryAnswersNotAvailable() =
        runTest {
            val empty = Files.createTempDirectory("fai-no-pdfium-").toFile()
            try {
                val engine = NativePdfEngine { DesktopPdfiumLibraries.load(listOf(empty), systemPath = false) }
                val result = engine.openBytes(TestPdf.bytes)
                assertIs<PdfResult.Failure>(result)
                assertIs<PdfError.NotAvailable>(result.error)
                assertIs<PdfResult.Failure>(engine.openFile(File(empty, "x.pdf").path))
                engine.close()
            } finally {
                empty.delete()
            }
        }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
    }
}
