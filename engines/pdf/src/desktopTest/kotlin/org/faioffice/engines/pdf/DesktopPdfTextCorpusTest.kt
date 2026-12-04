/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.engines.pdf

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.faioffice.core.files.DesktopFileAccess
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Search and selection (P4.5) on the PDF corpus through PDFium: matches and their positions in Turkish and Arabic
 * text, the selected text of a word, of a line span and of a page, a scanned page without text, and a search over the
 * 100-page file that streams its pages and stops when cancelled. Expected values mirror corpus/pdf/generate.py.
 */
class DesktopPdfTextCorpusTest {
    private val corpus = File(System.getProperty("fai.corpus.pdf") ?: "../../corpus/pdf")
    private val required = System.getProperty("fai.pdfium.required") == "true"
    private val files = DesktopFileAccess()

    private fun withDoc(
        name: String,
        block: suspend (PdfDocument) -> Unit,
    ) = runBlocking {
        val loaded = TestLibraries.load()
        if (loaded != null) {
            check(!required) { "PDFium required here but not loadable: $loaded" }
            return@runBlocking
        }
        val engine = NativePdfEngine { TestLibraries.load() }
        try {
            val doc = engine.open(files, DesktopFileAccess.refOf(File(corpus, name).toPath())).value(name)
            block(doc)
            doc.close()
        } finally {
            engine.close()
        }
    }

    private fun <T> PdfResult<T>.value(what: String = "call"): T =
        when (this) {
            is PdfResult.Success -> value
            is PdfResult.Failure -> fail("$what: expected success, got $error")
        }

    private fun near(
        expected: Double,
        actual: Double,
        tolerance: Double,
        what: String,
    ) = assertTrue(abs(expected - actual) <= tolerance, "$what: $actual, expected $expected ± $tolerance")

    @Test
    fun turkishMatchesFollowTheTurkishRules() =
        withDoc("turkish.pdf") { doc ->
            val text = doc.pageText(0).value()
            // Line 1 at baseline 760 (82 pt below the top of the A4 page), 16 pt Helvetica from x 72.
            val istanbul = PdfTextQuery("İSTANBUL").find(text)
            assertEquals(listOf("İstanbul"), istanbul.map { text.textOf(it) })
            val rects = text.rects(istanbul.single())
            assertEquals(1, rects.size, "one line: $rects")
            near(82.0, rects.single().bottom, 5.0, "bottom of İstanbul")
            assertTrue(rects.single().left > 72.0 && rects.single().right < 595.0, "İstanbul inside line 1: $rects")
            // I is not İ: "ılık" is found by ILIK, not by "ilik".
            assertEquals(listOf("ılık"), PdfTextQuery("ILIK").find(text).map { text.textOf(it) })
            assertEquals(emptyList(), PdfTextQuery("ilik").find(text))
            assertEquals(emptyList(), PdfTextQuery("cagri").find(text))
            val cagri = PdfTextQuery("cagri isigi", ignoreAccents = true).find(text)
            assertEquals(listOf("Çağrı ışığı"), cagri.map { text.textOf(it) })
            // Line 2 (baseline 740 in PDFium's 16 pt leading): below line 1.
            val sule = PdfTextQuery("şule").find(text).single()
            assertTrue(text.rects(sule).single().top > rects.single().bottom - 1.0, "Şule on line 2")
        }

    @Test
    fun turkishSelection() =
        withDoc("turkish.pdf") { doc ->
            val text = doc.pageText(0).value()
            // A double click in the middle of "Çağrı" selects the word.
            val box = text.rects(PdfTextQuery("çağrı").find(text).single()).single()
            val hit = checkNotNull(text.charIndexAt((box.left + box.right) / 2, (box.top + box.bottom) / 2))
            val word = PdfTextSelection.word(0, text, hit)
            assertEquals("Çağrı", word.text { text })
            assertEquals("İstanbul'da", PdfTextSelection.word(0, text, text.text.indexOf("stanbul")).text { text })
            // A drag from "metin" on line 1 to "Öğretmen" on line 2 selects across the line break.
            val from = text.text.indexOf("metin")
            val to = text.text.indexOf("Öğretmen") + "Öğretmen".length - 1
            val span = PdfTextSelection(PdfTextPosition(0, to), PdfTextPosition(0, from))
            assertEquals("metin: Çağrı ışığı İstanbul'da.\nGümüşhane, Öğretmen", span.text { text })
            val all = checkNotNull(PdfTextSelection.wholePage(0, text)).text { text }
            assertEquals("Türkçe metin: Çağrı ışığı İstanbul'da.\nGümüşhane, Öğretmen, Şule, ılık süt.", all)
        }

    @Test
    fun arabicMatchesAndSelection() =
        withDoc("arabic.pdf") { doc ->
            val text = doc.pageText(0).value()
            val salam = PdfTextQuery("السلام").find(text)
            assertEquals(listOf("السلام"), salam.map { text.textOf(it) })
            // The lines are drawn from x 300 at baselines 740 and 700 (102 and 142 pt below the top).
            val rect = text.rects(salam.single()).single()
            assertTrue(rect.left >= 299.0, "Arabic line 2 starts at x 300: $rect")
            near(142.0, rect.bottom, 8.0, "bottom of السلام")
            val marhaba = text.rects(PdfTextQuery("مرحبا بالعالم").find(text).single())
            assertEquals(1, marhaba.size, "one line: $marhaba")
            assertTrue(marhaba.single().bottom < rect.top + 1.0, "line 1 above line 2")
            // The word under a point in the middle of the second line's first word.
            val hit = checkNotNull(text.charIndexAt((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2))
            assertEquals("السلام", PdfTextSelection.word(0, text, hit).text { text })
        }

    @Test
    fun scannedPageWithoutTextIsMarked() =
        withDoc("scanned.pdf") { doc ->
            val results = doc.searchText(PdfTextQuery("BELGE")).toList()
            assertEquals(listOf(0, 1), results.map { it.page })
            assertEquals(listOf(true, false), results.map { it.hasText })
            assertEquals(1, results[0].matches.size)
            assertEquals(null, PdfTextSelection.wholePage(1, doc.pageText(1).value()))
        }

    @Test
    fun hundredPagesStreamAndCancel() =
        withDoc("pages-100.pdf") { doc ->
            val reads = AtomicInteger()
            val counting = CountingText(doc, reads)
            // The whole file: every page once, page 57's own line found on page 57 only.
            val all = counting.searchText(PdfTextQuery("PAGE 57 OF 100")).toList()
            assertEquals(100, all.size)
            assertEquals(listOf(56), all.filter { it.matches.isNotEmpty() }.map { it.page })
            val satir = counting.searchText(PdfTextQuery("SATIR: HIZLI"), searchOrder(40, 100)).take(1).toList()
            assertEquals(40, satir.single().page)
            val first = satir.single().matches.single()
            assertEquals("Satır: hızlı", textOf(doc, first))
            // Results stream in and a cancel stops the search between pages, well before the end.
            reads.set(0)
            val seen = AtomicInteger()
            withContext(Dispatchers.Default) {
                withTimeout(30_000) {
                    val job = launch { counting.searchText(PdfTextQuery("sayfa")).collect { seen.incrementAndGet() } }
                    while (seen.get() < 5) yield()
                    job.cancel()
                    job.join()
                }
            }
            assertTrue(seen.get() in 5 until 100, "${seen.get()} pages delivered before the cancel took effect")
            assertTrue(reads.get() <= seen.get() + 1, "${reads.get()} pages read for ${seen.get()} delivered")
        }

    private suspend fun textOf(
        doc: PdfDocument,
        match: PdfTextMatch,
    ): String = doc.pageText(match.page).value().textOf(match.range)
}

/** [doc] with its page text reads counted. */
private class CountingText(
    private val doc: PdfDocument,
    private val reads: AtomicInteger,
) : PdfDocument by doc {
    override suspend fun pageText(index: Int): PdfResult<PdfPageText> {
        reads.incrementAndGet()
        return doc.pageText(index)
    }
}
