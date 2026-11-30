/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.TestPdf
import org.faioffice.engines.pdf.createPdfEngine
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * PDFium on the phone (P4.1): the APK's libpdfium.so and libfaipdf.so (arm64-v8a) load, the test PDF of the engine's
 * common tests opens from a file and page 1 renders to a bitmap. Run on the A55:
 * `./gradlew :androidApp:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`.
 */
class PdfiumDeviceTest {
    private fun <T> PdfResult<T>.value(): T =
        when (this) {
            is PdfResult.Success -> value
            is PdfResult.Failure -> fail("expected success, got $error")
        }

    @Test
    fun rendersPageOneThroughTheBridge() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = File(context.cacheDir, "fai-pdf-device-test.pdf")
            val engine = createPdfEngine()
            try {
                file.writeBytes(TestPdf.bytes)
                val doc = engine.openFile(file.absolutePath).value()
                assertEquals(2, doc.pageCount)
                assertEquals(PdfPageSize(TestPdf.PAGE1_WIDTH, TestPdf.PAGE1_HEIGHT), doc.pageSize(0).value())
                // Scale 2: the rectangle (20, 20)-(120, 70) pt becomes x 40..240, y 60..160 from the top.
                val bitmap = doc.renderPage(0, 400, 200).value()
                assertEquals(400 * 200, bitmap.argb.size)
                assertTrue(bitmap.argb.all { it ushr 24 == 0xFF }, "every pixel opaque")
                assertEquals(WHITE, bitmap.pixel(10, 10))
                assertEquals(WHITE, bitmap.pixel(399, 199))
                assertEquals(BLACK, bitmap.pixel(140, 110))
                assertEquals(BLACK, bitmap.pixel(41, 61))
                assertDarkArea(bitmap)
                doc.close()
            } finally {
                engine.close()
                file.delete()
            }
        }

    @Test
    fun opensFromBytes() =
        runBlocking {
            val engine = createPdfEngine()
            try {
                val doc = engine.openBytes(TestPdf.bytes).value()
                assertEquals(PdfPageSize(TestPdf.PAGE2_WIDTH, TestPdf.PAGE2_HEIGHT), doc.pageSize(1).value())
                assertDarkArea(doc.renderPage(0, 400, 200).value())
                doc.close()
            } finally {
                engine.close()
            }
        }

    private fun assertDarkArea(bitmap: PdfBitmap) {
        val dark = bitmap.argb.count { (it and 0xFF) < 0x80 }
        assertTrue(abs(dark - 200 * 100) < 1_000, "dark pixels $dark, expected about 20000")
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
    }
}
