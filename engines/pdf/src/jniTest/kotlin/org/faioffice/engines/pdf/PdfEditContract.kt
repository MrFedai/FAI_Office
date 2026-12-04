/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.ByteSink
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.SafeSave
import org.faioffice.core.files.SaveResult
import org.faioffice.core.files.SaveSource
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Page editing contract (PHASE4_PLAN P4.9) over the corpus, on the desktop JVM and the Android host JVM like
 * [PdfCorpusContract]: after every operation, and after a safe save and a reopen, the page count, the order, the
 * rotation (the shown size) and the text of each page are those of the picked source pages.
 */
abstract class PdfEditContract {
    abstract val files: FileAccess

    abstract fun refOf(file: File): FileRef

    private val corpus = File(System.getProperty("fai.corpus.pdf") ?: "../../corpus/pdf")
    private val required = System.getProperty("fai.pdfium.required") == "true"
    private val editor: PdfEditor = NativePdfEditor

    private fun withEngine(block: suspend (PdfEngine) -> Unit) =
        runTest {
            val loaded = TestLibraries.load()
            if (loaded != null) {
                check(!required) { "PDFium required here but not loadable: $loaded" }
                return@runTest
            }
            val engine = NativePdfEngine { TestLibraries.load() }
            try {
                block(engine)
            } finally {
                engine.close()
            }
        }

    private suspend fun PdfEngine.doc(name: String): PdfDocument =
        open(files, refOf(File(corpus, name))).value("open $name")

    /** What page [index] of a composed file must be: the text and the shown size of its pick. */
    private data class Expected(
        val text: String,
        val size: PdfPageSize,
    )

    private suspend fun expected(pick: PdfPagePick): Expected {
        val size = pick.document.pageSize(pick.pageIndex).value("size")
        val turned = Math.floorMod(pick.quarterTurns, 2) == 1
        return Expected(
            pick.document.pageText(pick.pageIndex).value("text").text,
            if (turned) PdfPageSize(size.heightPt, size.widthPt) else size,
        )
    }

    /** Composes [picks], opens the result from memory and checks every page against its pick. */
    private suspend fun PdfEngine.composeAndCheck(picks: List<PdfPagePick>): PdfBytes {
        val bytes = editor.compose(picks).value("compose")
        check(openBytes(bytes.toByteArray()).value("reopen"), picks)
        return bytes
    }

    private suspend fun check(
        document: PdfDocument,
        picks: List<PdfPagePick>,
    ) {
        try {
            assertEquals(picks.size, document.pageCount, "page count")
            picks.forEachIndexed { i, pick ->
                val want = expected(pick)
                val text = document.pageText(i).value("text $i").text
                if (Math.floorMod(pick.quarterTurns, QUARTER_TURNS) == 0) {
                    assertEquals(want.text, text, "text of page $i")
                } else {
                    // PDFium reads a turned page in its shown orientation, so its lines may come in another order.
                    assertEquals(lines(want.text), lines(text), "text lines of page $i")
                }
                assertNear(want.size, document.pageSize(i).value("size $i"), "size of page $i")
            }
        } finally {
            document.close()
        }
    }

    @Test
    fun reorderRotateAndDeletePages() =
        withEngine { engine ->
            val doc = engine.doc("pages-20.pdf")
            // Pages 4, 1 (turned right), 5 (already /Rotate 90, turned right again), 20 (turned left); the rest deleted.
            val picks =
                listOf(
                    PdfPagePick(doc, 3),
                    PdfPagePick(doc, 0, 1),
                    PdfPagePick(doc, 4, 1),
                    PdfPagePick(doc, 19, -1),
                )
            engine.composeAndCheck(picks)
            assertEquals(PdfPageSize(842.0, 595.0), expected(picks[1]).size)
            assertContains(expected(picks[0]).text, "Page 4 of 20")
            // A half turn keeps the size: the text still comes out.
            engine.composeAndCheck(listOf(PdfPagePick(doc, 1, 2), PdfPagePick(doc, 2, 3)))
            doc.close()
        }

    @Test
    fun mergesSeveralFilesInTheChosenOrder() =
        withEngine { engine ->
            val one = engine.doc("one-page.pdf")
            val twenty = engine.doc("pages-20.pdf")
            val turkish = engine.doc("turkish.pdf")
            val arabic = engine.doc("arabic.pdf")
            val picks =
                (0 until turkish.pageCount).map { PdfPagePick(turkish, it) } +
                    PdfPagePick(one, 0) +
                    (0 until twenty.pageCount).map { PdfPagePick(twenty, it) } +
                    (0 until arabic.pageCount).map { PdfPagePick(arabic, it) }
            engine.composeAndCheck(picks)
            // The same files, another order.
            engine.composeAndCheck(picks.reversed())
            listOf(one, twenty, turkish, arabic).forEach { it.close() }
        }

    @Test
    fun extractsSelectedPages() =
        withEngine { engine ->
            val doc = engine.doc("pages-100.pdf")
            val picks = listOf(2, 56, 7, 99).map { PdfPagePick(doc, it) }
            engine.composeAndCheck(picks)
            assertContains(expected(picks[1]).text, "Page 57 of 100")
            doc.close()
        }

    @Test
    fun splitsByRangesAndEveryNPages() =
        withEngine { engine ->
            val doc = engine.doc("pages-20.pdf")
            val ranges = listOf(0..2, 3..9, 10..19)
            for (range in ranges) engine.composeAndCheck(range.map { PdfPagePick(doc, it) })
            val parts = (0 until doc.pageCount).chunked(7)
            assertEquals(listOf(7, 7, 6), parts.map { it.size })
            for (part in parts) engine.composeAndCheck(part.map { PdfPagePick(doc, it) })
            doc.close()
        }

    @Test
    fun takesAPageTwice() =
        withEngine { engine ->
            val doc = engine.doc("pages-20.pdf")
            engine.composeAndCheck(listOf(PdfPagePick(doc, 0), PdfPagePick(doc, 5), PdfPagePick(doc, 0, 1)))
            doc.close()
        }

    @Test
    fun savesSafelyAndReopensFromTheFile() =
        withEngine { engine ->
            val doc = engine.doc("pages-20.pdf")
            val other = engine.doc("one-page.pdf")
            val picks = listOf(PdfPagePick(other, 0, 1)) + (19 downTo 10).map { PdfPagePick(doc, it, it) }
            val bytes = editor.compose(picks).value("compose")
            val dir = Files.createTempDirectory("fai-pdf-edit").toFile()
            try {
                val journal = File(dir, "journal").apply { mkdirs() }
                val target = File(dir, "Birleştirilmiş sayfalar.pdf")
                val saved = SafeSave(files, refOf(journal)).saveAsCopy(refOf(target), BytesSource(bytes))
                assertIs<SaveResult.Saved>(saved)
                assertEquals(bytes.size, target.length())
                check(engine.open(files, refOf(target)).value("reopen from file"), picks)
            } finally {
                dir.deleteRecursively()
            }
            listOf(doc, other).forEach { it.close() }
        }

    @Test
    fun refusesBadPicks() =
        withEngine { engine ->
            val doc = engine.doc("one-page.pdf")
            assertEquals(PdfError.PageNotFound, editor.compose(listOf(PdfPagePick(doc, 1))).errorOrNull())
            assertIs<PdfError.InvalidArgument>(editor.compose(emptyList()).errorOrNull())
            doc.close()
            assertEquals(PdfError.Closed, editor.compose(listOf(PdfPagePick(doc, 0))).errorOrNull())
        }

    /**
     * Merging the 100-page file with itself (PHASE4_PLAN P4.9 "Done when"): 200 pages, every one checked. On Linux the
     * process's peak resident memory is reset before the merge and read after it: the growth must stay inside the
     * desktop share left in the 300 MB viewing budget (4 MB; printed as `fai_budget merge100_peak_kb`).
     */
    @Test
    fun mergesTheHundredPageFileWithItselfWithinTheBudget() =
        withEngine { engine ->
            val first = engine.doc("pages-100.pdf")
            val second = engine.doc("pages-100.pdf")
            val picks = (0 until 100).map { PdfPagePick(first, it) } + (0 until 100).map { PdfPagePick(second, it) }
            // Warm-up: the code paths load before the measured run.
            editor.compose(picks.take(2)).value("warm-up")
            val before = PeakMemory.reset()
            val bytes = editor.compose(picks).value("compose")
            val peak = PeakMemory.peakKb()
            if (before != null && peak != null) {
                val growth = peak - before
                println("fai_budget merge100_peak_kb $growth (file ${bytes.size} bytes)")
                assertTrue(growth < MERGE_BUDGET_KB, "merging 100 + 100 pages grew the peak RSS by $growth KB")
            }
            check(engine.openBytes(bytes.toByteArray()).value("reopen"), picks)
            assertTrue(bytes.size < MERGE_FILE_LIMIT, "200 pages written as ${bytes.size} bytes")
            first.close()
            second.close()
        }

    private class BytesSource(
        private val bytes: PdfBytes,
    ) : SaveSource {
        override suspend fun writeTo(sink: ByteSink) = bytes.writeTo(sink)
    }

    /** Linux: the peak resident set (VmHWM) of this process, which writing 5 to clear_refs resets. */
    private object PeakMemory {
        private val status = File("/proc/self/status")

        /** Resets the peak; the resident set now in KB, or null where this cannot be measured. */
        fun reset(): Long? =
            try {
                File("/proc/self/clear_refs").writeText("5")
                field("VmRSS")
            } catch (_: java.io.IOException) {
                null
            }

        fun peakKb(): Long? = field("VmHWM")

        private fun field(name: String): Long? =
            if (!status.canRead()) {
                null
            } else {
                status
                    .readLines()
                    .firstOrNull { it.startsWith("$name:") }
                    ?.substringAfter(':')
                    ?.trim()
                    ?.substringBefore(' ')
                    ?.toLongOrNull()
            }
    }

    private companion object {
        /** Desktop share left in the viewing budget: 300 MB less the 295.6 MB measured (P4.3). */
        const val MERGE_BUDGET_KB = 4L * 1024

        /** 200 small text pages, the font copied once per source: far below this. */
        const val MERGE_FILE_LIMIT = 512L * 1024
        const val SIZE_TOLERANCE = 0.5
        const val QUARTER_TURNS = 4

        fun lines(text: String): List<String> = text.split("\r\n", "\n").map { it.trim() }.sorted()

        fun <T> PdfResult<T>.value(what: String): T =
            when (this) {
                is PdfResult.Success -> value
                is PdfResult.Failure -> fail("$what: expected success, got $error")
            }

        fun assertContains(
            text: String,
            expected: String,
        ) = assertTrue(text.contains(expected), "expected \"$expected\" in \"$text\"")

        fun assertNear(
            expected: PdfPageSize,
            actual: PdfPageSize,
            what: String,
        ) = assertTrue(
            kotlin.math.abs(expected.widthPt - actual.widthPt) <= SIZE_TOLERANCE &&
                kotlin.math.abs(expected.heightPt - actual.heightPt) <= SIZE_TOLERANCE,
            "$what: $actual, expected $expected",
        )
    }
}
