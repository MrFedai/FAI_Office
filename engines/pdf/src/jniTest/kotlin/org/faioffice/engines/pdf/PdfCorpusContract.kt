/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileAccessException
import org.faioffice.core.files.FileError
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.RandomAccessReader
import org.faioffice.core.files.SafeSaveOnly
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The corpus contract of the PDF engine (PHASE4_PLAN P4.2): one suite, run on the desktop JVM (DesktopPdfCorpusTest)
 * and on the Android host JVM (AndroidHostPdfCorpusTest), each with its platform's [FileAccess]. Both JVMs load the
 * desktop build of the bridge from `fai.pdfium.dir`; the corpus is `fai.corpus.pdf` (corpus/pdf, written by
 * corpus/pdf/generate.py, whose constants the expected values below mirror). Where the build sets
 * `fai.pdfium.required`, a missing library fails the suite instead of skipping it.
 */
abstract class PdfCorpusContract {
    /** The platform's file access for path references. */
    abstract val files: FileAccess

    /** A reference [files] opens for [file]. */
    abstract fun refOf(file: File): FileRef

    private val corpus = File(System.getProperty("fai.corpus.pdf") ?: "../../corpus/pdf")
    private val required = System.getProperty("fai.pdfium.required") == "true"

    private fun ref(name: String): FileRef = refOf(File(corpus, name))

    /** Runs [block] with an engine over the test bridge; skipped where no bridge is built and none is required. */
    private fun withEngine(block: suspend (PdfEngine, FileAccess) -> Unit) =
        runTest {
            val loaded = TestLibraries.load()
            if (loaded != null) {
                check(!required) { "PDFium required here but not loadable: $loaded" }
                return@runTest
            }
            val engine = NativePdfEngine { TestLibraries.load() }
            try {
                block(engine, files)
            } finally {
                engine.close()
            }
        }

    private suspend fun PdfEngine.doc(
        name: String,
        password: String? = null,
    ): PdfDocument = open(files, ref(name), password).value(name)

    private suspend fun PdfDocument.text(index: Int): String = pageText(index).value("text of page $index").text

    @Test
    fun onePage() =
        withEngine { engine, _ ->
            val doc = engine.doc("one-page.pdf")
            assertEquals(1, doc.pageCount)
            assertEquals(PdfPageSize(595.0, 842.0), doc.pageSize(0).value())
            val text = doc.text(0)
            assertContains(text, "Hello from the FAI Office corpus.")
            assertContains(text, "Tek sayfalık örnek belge.")
            val meta = doc.metadata().value()
            assertEquals("FAI Office corpus: one page", meta.title)
            assertEquals("FAI Office", meta.author)
            assertEquals("Tek sayfalık örnek", meta.subject)
            assertEquals("corpus/pdf/generate.py", meta.producer)
            assertEquals("D:20261201120000Z", meta.creationDate)
            assertEquals("1.7", meta.version)
            assertEquals(PdfFormType.None, meta.formType)
            assertEquals(0, meta.signatureCount)
            assertEquals(emptyList(), doc.outline().value())
            assertEquals(emptyList(), doc.links(0).value())
            doc.close()
        }

    @Test
    fun twentyPagesWithSizesRotationAndCropBox() =
        withEngine { engine, _ ->
            val doc = engine.doc("pages-20.pdf")
            assertEquals(20, doc.pageCount)
            val sizes = listOf(595.0 to 842.0, 612.0 to 792.0, 842.0 to 595.0, 420.0 to 595.0)
            for (i in 0 until 20) {
                // Page 5 is A4 with /Rotate 90, page 6 Letter with a crop box.
                val expected =
                    when (i) {
                        4 -> 842.0 to 595.0
                        5 -> 495.0 to 742.0
                        else -> sizes[i % sizes.size]
                    }
                assertEquals(PdfPageSize(expected.first, expected.second), doc.pageSize(i).value(), "page $i")
            }
            assertContains(doc.text(0), "Page 1 of 20")
            assertContains(doc.text(19), "Page 20 of 20")
            assertContains(doc.text(19), "Sayfa 20 / 20: ığüşöç İĞÜŞÖÇ")
            // Text at x 60, baseline 80 pt below the top: the "P" starts there on an upright page ...
            val upright = doc.pageText(0).value()
            val p = upright.box(upright.text.indexOf("Page 1"))
            assertNear(60.0, p.left, 2.0, "left of P on page 1")
            assertNear(80.0, p.bottom, 3.0, "bottom of P on page 1")
            // ... and on the page turned a quarter clockwise it stands at x 762 from the left, 60 from the top.
            val turned = doc.pageText(4).value()
            val q = turned.box(turned.text.indexOf("Page 5"))
            assertNear(762.0, q.left, 3.0, "left of P on page 5")
            assertNear(60.0, q.top, 2.0, "top of P on page 5")
            for (i in 0 until doc.pageCount) {
                val size = doc.pageSize(i).value()
                val text = doc.pageText(i).value()
                for (c in 0 until text.charCount) {
                    val box = text.box(c)
                    val inside = box.left >= -1 && box.top >= -1 && box.right <= size.widthPt + 1
                    assertTrue(inside && box.bottom <= size.heightPt + 1, "page $i char $c box $box outside $size")
                }
            }
            doc.close()
        }

    @Test
    fun hundredPagesInheritSizeAndResources() =
        withEngine { engine, _ ->
            val doc = engine.doc("pages-100.pdf")
            assertEquals(100, doc.pageCount)
            for (i in listOf(0, 56, 99)) assertEquals(PdfPageSize(595.0, 842.0), doc.pageSize(i).value())
            assertContains(doc.text(56), "Page 57 of 100")
            assertContains(doc.text(99), "Satır: hızlı kaydırma denemesi, sayfa 100.")
            doc.close()
        }

    @Test
    fun scannedPagesRenderAndKeepTheirTextLayer() =
        withEngine { engine, _ ->
            val doc = engine.doc("scanned.pdf")
            assertEquals(2, doc.pageCount)
            assertContains(doc.text(0), "Taranmış belge, sayfa 1.")
            assertEquals("", doc.text(1).trim())
            for (i in 0 until 2) {
                val bitmap = doc.renderPage(i, 119, 168).value()
                val dark = bitmap.argb.count { (it and 0xFF) < 0x80 }
                assertTrue(dark > 100, "page $i of the scan shows its image: $dark dark pixels")
            }
            doc.close()
        }

    @Test
    fun turkishText() =
        withEngine { engine, _ ->
            val doc = engine.doc("turkish.pdf")
            val text = doc.text(0)
            assertContains(text, "Türkçe metin: Çağrı ışığı İstanbul'da.")
            assertContains(text, "Gümüşhane, Öğretmen, Şule, ılık süt.")
            val meta = doc.metadata().value()
            assertEquals("Türkçe örnek", meta.title)
            assertEquals("İ ı Ğ ğ Ş ş", meta.subject)
            doc.close()
        }

    @Test
    fun arabicText() =
        withEngine { engine, _ ->
            val doc = engine.doc("arabic.pdf")
            val text = doc.text(0)
            assertContains(text, "Arabic sample (right to left):")
            assertContains(text, "مرحبا بالعالم")
            assertContains(text, "السلام عليكم")
            doc.close()
        }

    @Test
    fun outlineAndLinks() =
        withEngine { engine, _ ->
            val doc = engine.doc("outline-links.pdf")
            assertEquals(3, doc.pageCount)
            val expected =
                listOf(
                    PdfOutlineItem("Bölüm 1: Giriş", 0, null, listOf(PdfOutlineItem("1.1 Ayrıntılar", 1, null))),
                    PdfOutlineItem("Bölüm 2", 2, null),
                    PdfOutlineItem("Web site", null, "https://example.org/fai-office"),
                )
            assertEquals(expected, doc.outline().value())
            val links = doc.links(0).value()
            assertEquals(2, links.size, "links of page 1: $links")
            val toPage3 = links.single { it.pageIndex == 2 }
            assertEquals(null, toPage3.uri)
            assertNear(72.0, toPage3.rect.left, 0.5, "link left")
            assertNear(122.0, toPage3.rect.top, 0.5, "link top")
            assertNear(300.0, toPage3.rect.right, 0.5, "link right")
            assertNear(142.0, toPage3.rect.bottom, 0.5, "link bottom")
            assertEquals("https://example.org/fai-office/links", links.single { it.pageIndex == null }.uri)
            // The label "Go to page 3" lies inside its link.
            val text = doc.pageText(0).value()
            val label = text.box(text.text.indexOf("Go to page 3"))
            assertTrue(toPage3.rect.contains(label.left + 1, (label.top + label.bottom) / 2), "$label in $toPage3")
            assertEquals(listOf(0), doc.links(1).value().map { it.pageIndex })
            assertEquals(emptyList(), doc.links(2).value())
            doc.close()
        }

    @Test
    fun formsAndSignatures() =
        withEngine { engine, _ ->
            val form = engine.doc("acroform.pdf")
            assertEquals(PdfFormType.AcroForm, form.metadata().value().formType)
            assertContains(form.text(0), "Form örneği (AcroForm)")
            form.close()
            val signed = engine.doc("signed.pdf")
            assertEquals(1, signed.metadata().value().signatureCount)
            assertContains(signed.text(0), "İmzalı belge örneği")
            signed.close()
            assertEquals(PdfResult.Failure(XFA), engine.open(files, ref("xfa-only.pdf")))
        }

    @Test
    fun passwordsAndSecurityHandlers() =
        withEngine { engine, _ ->
            val name = "password-user.pdf"
            assertEquals(PdfResult.Failure(PdfError.PasswordRequired), engine.open(files, ref(name)))
            assertEquals(PdfResult.Failure(PdfError.WrongPassword), engine.open(files, ref(name), "yanlış"))
            val user = engine.doc(name, "fai-test")
            assertContains(user.text(0), "Şifreli belge")
            user.close()
            val owner = engine.doc(name, "fai-owner")
            assertEquals(1, owner.pageCount)
            owner.close()
            val open = engine.doc("password-owner-only.pdf")
            assertContains(open.text(0), "Owner password only")
            open.close()
            val unsupported = PdfError.Unsupported(PdfError.Feature.SecurityHandler)
            assertEquals(PdfResult.Failure(unsupported), engine.open(files, ref("unsupported-security.pdf")))
        }

    @Test
    fun pdfA() =
        withEngine { engine, _ ->
            val doc = engine.doc("pdfa.pdf")
            assertEquals(1, doc.pageCount)
            val meta = doc.metadata().value()
            assertEquals("1.4", meta.version)
            assertEquals("FAI Office PDF/A corpus", meta.title)
            assertContains(doc.text(0), "PDF/A arşiv belgesi")
            assertContains(doc.text(0), "Gömülü yazı tipi, çıktı amacı ve XMP.")
            doc.close()
        }

    @Test
    fun repairableFilesOpen() =
        withEngine { engine, _ ->
            for (name in listOf("repaired/shifted-xref.pdf", "repaired/truncated-startxref.pdf")) {
                val doc = engine.doc(name)
                assertEquals(20, doc.pageCount, name)
                assertContains(doc.text(0), "Page 1 of 20")
                doc.close()
            }
        }

    @Test
    fun pagesThatCannotLoadGiveTypedErrors() =
        withEngine { engine, _ ->
            // The tree claims one page but its only kid is itself.
            val doc = engine.doc("pages-loop.pdf")
            assertEquals(1, doc.pageCount)
            val missing = PdfResult.Failure(PdfError.PageNotFound)
            assertEquals(missing, doc.pageSize(0))
            assertEquals(missing, doc.pageText(0))
            assertEquals(missing, doc.links(0))
            assertEquals(missing, doc.renderPage(0, 10, 10))
            assertEquals(missing, doc.renderRegion(0, 1.0, PdfRegion(0, 0, 10, 10)))
            doc.close()
        }

    @Test
    fun everyDamagedFileGivesATypedError() =
        withEngine { engine, _ ->
            val damaged =
                File(corpus, "damaged")
                    .listFiles()
                    .orEmpty()
                    .filter { it.isFile }
                    .sortedBy { it.name }
            assertTrue(damaged.size >= 10, "damaged files: ${damaged.map { it.name }}")
            val answers = damaged.associate { it.name to engine.open(files, refOf(it)) }
            val wrong = answers.filterValues { it != PdfResult.Failure(PdfError.Damaged) }
            assertTrue(wrong.isEmpty(), "expected Damaged for every file, got $wrong")
            // The same through the other two ways of opening.
            for (file in damaged) {
                assertEquals(PdfResult.Failure(PdfError.Damaged), engine.openBytes(file.readBytes()).orDamaged())
                assertEquals(PdfResult.Failure(PdfError.Damaged), engine.openFile(file.path).orDamaged())
            }
        }

    @Test
    fun everyPageOfEveryReadableFileWorks() =
        withEngine { engine, _ ->
            val readable =
                corpus
                    .walk()
                    .filter { it.isFile && it.extension == "pdf" && it.parentFile.name != "damaged" }
                    .map { it.relativeTo(corpus).path }
                    .filter { it !in NOT_READABLE }
                    .sorted()
                    .toList()
            assertTrue(readable.size >= 12, "readable files: $readable")
            for (name in readable) {
                val doc = engine.doc(name)
                doc.metadata().value(name)
                doc.outline().value(name)
                for (i in 0 until doc.pageCount) {
                    doc.pageText(i).value("$name page $i")
                    doc.links(i).value("$name page $i")
                    doc.renderPage(i, 48, 64).value("$name page $i")
                }
                doc.close()
            }
        }

    @Test
    fun regionsAreTilesOfThePage() =
        withEngine { engine, _ ->
            val doc = engine.doc("one-page.pdf")
            val whole = doc.renderPage(0, 595, 842).value()
            val same = doc.renderRegion(0, 1.0, PdfRegion(0, 0, 595, 842)).value()
            assertTrue(whole.argb.contentEquals(same.argb), "scale 1 region equals the whole page")
            val tile = doc.renderRegion(0, 1.0, PdfRegion(64, 60, 128, 64)).value()
            for (y in 0 until tile.height) {
                for (x in 0 until tile.width) {
                    assertEquals(whole.pixel(64 + x, 60 + y), tile.pixel(x, y), "tile pixel $x, $y")
                }
            }
            assertTrue(tile.argb.any { (it and 0xFF) < 0x80 }, "the tile holds part of the heading")
            val outside = doc.renderRegion(0, 2.0, PdfRegion(5000, 5000, 32, 32)).value()
            assertTrue(outside.argb.all { it == WHITE }, "a region beyond the page is white")
            for (bad in listOf(0.0, -1.0, Double.NaN, PdfDocument.MAX_SCALE * 2)) {
                assertTrue(doc.renderRegion(0, bad, PdfRegion(0, 0, 8, 8)).errorOrNull() is PdfError.InvalidArgument)
            }
            assertTrue(doc.renderRegion(0, 1.0, PdfRegion(0, 0, 0, 8)).errorOrNull() is PdfError.InvalidArgument)
            assertEquals(PdfResult.Failure(PdfError.PageNotFound), doc.renderRegion(1, 1.0, PdfRegion(0, 0, 8, 8)))
            doc.close()
            assertEquals(PdfResult.Failure(PdfError.Closed), doc.renderRegion(0, 1.0, PdfRegion(0, 0, 8, 8)))
            assertEquals(PdfResult.Failure(PdfError.Closed), doc.outline())
            assertEquals(PdfResult.Failure(PdfError.Closed), doc.metadata())
        }

    @Test
    fun fileRefOpensHoldTheFileUntilClose() =
        withEngine { engine, files ->
            val counting = CountingFileAccess(files)
            val doc = engine.open(counting, ref("pages-100.pdf")).value()
            assertEquals(1, counting.open.get())
            assertContains(doc.text(42), "Page 43 of 100")
            assertTrue(counting.bytesRead.get() > 0)
            doc.close()
            awaitZero(counting.open)
            // Closing the engine closes what is still open, and the files with it.
            val second = engine.open(counting, ref("one-page.pdf")).value()
            assertEquals(1, counting.open.get())
            engine.close()
            awaitZero(counting.open)
            assertEquals(PdfResult.Failure(PdfError.Closed), second.pageSize(0))
            assertEquals(PdfResult.Failure(PdfError.Closed), engine.open(files, ref("one-page.pdf")))
        }

    @Test
    fun fileErrorsAreTyped() =
        withEngine { engine, _ ->
            assertEquals(
                PdfResult.Failure(PdfError.File(FileError.NotFound)),
                engine.open(files, ref("no-such-file.pdf")),
            )
            // A provider that fails while PDFium reads (grant lost) gives that file error, never a crash.
            val failing = CountingFileAccess(files, failAfterBytes = 0)
            assertEquals(
                PdfResult.Failure(PdfError.File(FileError.PermissionLost)),
                engine.open(failing, ref("one-page.pdf")),
            )
        }

    @Test
    fun theThreeWaysOfOpeningAgree() =
        withEngine { engine, _ ->
            val file = File(corpus, "outline-links.pdf")
            val docs =
                listOf(
                    engine.open(files, refOf(file)).value(),
                    engine.openFile(file.path).value(),
                    engine.openBytes(file.readBytes()).value(),
                )
            val outlines = docs.map { it.outline().value() }
            val texts = docs.map { it.text(1) }
            assertEquals(1, outlines.toSet().size)
            assertEquals(1, texts.toSet().size)
            docs.forEach { it.close() }
        }

    private suspend fun awaitZero(counter: AtomicInteger) =
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (counter.get() != 0) delay(10) }
        }

    /** [delegate] with a count of open readRandom blocks and bytes read; reads fail after [failAfterBytes]. */
    @OptIn(SafeSaveOnly::class)
    private class CountingFileAccess(
        private val delegate: FileAccess,
        private val failAfterBytes: Long = Long.MAX_VALUE,
    ) : FileAccess by delegate {
        val open = AtomicInteger()
        val bytesRead = AtomicLong()

        override suspend fun <T> readRandom(
            ref: FileRef,
            block: suspend (RandomAccessReader) -> T,
        ) = delegate.readRandom(ref) { reader ->
            open.incrementAndGet()
            try {
                block(
                    object : RandomAccessReader {
                        override val size: Long = reader.size

                        override suspend fun readAt(
                            position: Long,
                            buffer: ByteArray,
                            offset: Int,
                            length: Int,
                        ): Int {
                            if (bytesRead.get() >= failAfterBytes) throw FileAccessException(FileError.PermissionLost)
                            val n = reader.readAt(position, buffer, offset, length)
                            if (n > 0) bytesRead.addAndGet(n.toLong())
                            return n
                        }
                    },
                )
            } finally {
                open.decrementAndGet()
            }
        }
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        val XFA = PdfError.Unsupported(PdfError.Feature.XfaForm)

        /** Files outside damaged/ whose open or pages fail on purpose (each has its own test). */
        val NOT_READABLE = setOf("xfa-only.pdf", "password-user.pdf", "unsupported-security.pdf", "pages-loop.pdf")

        fun <T> PdfResult<T>.value(what: String = "call"): T =
            when (this) {
                is PdfResult.Success -> value
                is PdfResult.Failure -> fail("$what: expected success, got $error")
            }

        /** openBytes / openFile of an empty file may stop before PDFium; any typed "not a PDF" counts as Damaged. */
        fun PdfResult<PdfDocument>.orDamaged(): PdfResult<PdfDocument> =
            if (this is PdfResult.Failure && error is PdfError.Unknown) PdfResult.Failure(PdfError.Damaged) else this

        fun assertContains(
            text: String,
            expected: String,
        ) {
            val normal = text.replace("\r\n", "\n")
            assertTrue(normal.contains(expected), "expected \"$expected\" in \"$normal\"")
        }

        fun assertNear(
            expected: Double,
            actual: Double,
            tolerance: Double,
            what: String,
        ) {
            assertTrue(abs(expected - actual) <= tolerance, "$what: $actual, expected $expected ± $tolerance")
        }
    }
}

/** Loads the desktop bridge from `fai.pdfium.dir` into this JVM (desktop tests and Android host tests). */
internal object TestLibraries {
    fun load(): String? {
        val dir = System.getProperty("fai.pdfium.dir") ?: return "fai.pdfium.dir not set"
        return try {
            listOf("pdfium", "faipdf").forEach { System.load(File(dir, System.mapLibraryName(it)).absolutePath) }
            null
        } catch (e: UnsatisfiedLinkError) {
            "PDFium not loadable from $dir: ${e.message}"
        }
    }
}
