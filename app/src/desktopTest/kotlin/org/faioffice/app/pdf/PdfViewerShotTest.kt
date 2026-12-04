/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.faioffice.app.App
import org.faioffice.app.files.FileHub
import org.faioffice.app.files.FileServices
import org.faioffice.app.files.FilesModel
import org.faioffice.app.files.SampleFiles
import org.faioffice.app.i18n.AppLanguage
import org.faioffice.app.screens.LocalPdfRenderContext
import org.faioffice.app.screens.LocalViewerStart
import org.faioffice.app.screens.ViewerDialog
import org.faioffice.app.screens.ViewerPanel
import org.faioffice.app.screens.ViewerStart
import org.faioffice.app.shell.Destination
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.theme.ThemeMode
import org.faioffice.core.files.FileError
import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfFormType
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfMetadata
import org.faioffice.engines.pdf.PdfOutlineItem
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfPageText
import org.faioffice.engines.pdf.PdfRegion
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.PdfTextPosition
import org.faioffice.engines.pdf.PdfTextSelection
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * PDF viewer screenshots (P4.4) into build/bakis/: the viewer and every state as
 * <theme>_<size>_pdf_<state>_<lang>.png in both themes, `en` and `tr`, at 390x844 and 1920x950, over the sample
 * library's long Turkish file name. The engine is scripted (the app's desktop tests carry no PDFium): its answers are
 * the typed errors the corpus files give (engines/pdf PdfCorpusContract: password-user.pdf, damaged/, xfa-only.pdf),
 * and its pages are paper with grey text lines, rendered on the scene's thread so a shot shows them complete.
 */
class PdfViewerShotTest {
    private val outDir = File(System.getProperty("bakis.dir") ?: "build/bakis")
    private val themes = listOf("acik" to ThemeMode.Light, "koyu" to ThemeMode.Dark)
    private val languages = listOf("en" to AppLanguage.English, "tr" to AppLanguage.Turkish)
    private val sizes = listOf(390 to 844, 1920 to 950)
    private val systemLocale: Locale = Locale.getDefault()

    @AfterTest
    fun restore() = Locale.setDefault(systemLocale)

    private fun failure(error: PdfError): suspend () -> PdfResult<PdfDocument> = { PdfResult.Failure(error) }

    private fun document(document: PdfDocument): suspend () -> PdfResult<PdfDocument> = { PdfResult.Success(document) }

    /** The 148-page manual with its outline (panels and dialogs); [plain] has no outline. */
    private val manual = document(PaperDocument(148, outline = MANUAL))
    private val plain = document(PaperDocument(148))
    private val goToInvalid = ViewerStart(dialog = ViewerDialog.GoToPage, goToText = "412", checkGoTo = true)

    private val states: List<Triple<String, suspend () -> PdfResult<PdfDocument>, ViewerStart?>> =
        listOf(
            Triple("viewer", plain, null),
            Triple("viewer_read_only", document(PaperDocument(12, PdfFormType.XfaWithFallback)), null),
            Triple("loading", { awaitCancellation() }, null),
            Triple("password", failure(PdfError.PasswordRequired), null),
            Triple("password_wrong", failure(PdfError.WrongPassword), null),
            Triple("damaged", failure(PdfError.Damaged), null),
            Triple("unsupported", failure(PdfError.Unsupported(PdfError.Feature.XfaForm)), null),
            Triple("missing", failure(PdfError.File(FileError.NotFound)), null),
            Triple("permission", failure(PdfError.File(FileError.PermissionLost)), null),
            // P4.4b: panels and dialogs.
            Triple("thumbnails", manual, ViewerStart(panel = ViewerPanel.Thumbnails)),
            Triple("outline", manual, ViewerStart(panel = ViewerPanel.Outline)),
            Triple("outline_empty", plain, ViewerStart(panel = ViewerPanel.Outline)),
            Triple("goto", manual, ViewerStart(dialog = ViewerDialog.GoToPage)),
            Triple("goto_invalid", manual, goToInvalid),
            Triple("doc_info", manual, ViewerStart(dialog = ViewerDialog.DocumentInfo)),
            Triple("link", manual, ViewerStart(dialog = ViewerDialog.ExternalLink(LINK))),
            // P4.5: search with matches and without, a selection with its bar, a scan without text.
            Triple("search", plain, ViewerStart(searchQuery = "musluğunu")),
            Triple("search_none", plain, ViewerStart(searchQuery = "bulaşık makinesi")),
            Triple("selection", plain, ViewerStart(selection = PaperDocument.SHOT_SELECTION)),
            Triple("no_text", document(PaperDocument(12, scanned = true)), ViewerStart(searchQuery = "garanti")),
        )

    private fun shot(
        file: File,
        size: Pair<Int, Int>,
        mode: ThemeMode,
        language: AppLanguage,
        answer: suspend () -> PdfResult<PdfDocument>,
        start: ViewerStart?,
    ) {
        val sample = SampleFiles()
        val engine = ScriptedPdfEngine { _, _ -> answer() }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val hub = FileHub(sample.access, scope, sample.library, engine)
        val model = FilesModel(FileServices(sample.access, hub, sample.actions, sample.library), scope)
        runBlocking { model.refresh() }
        val ref = sample.refs.getValue("manual")
        val nav =
            ShellNavigator().apply {
                navigate(Destination.Pdf)
                openFile(ref, FileView.Pdf)
            }
        val scene =
            ImageComposeScene(size.first, size.second, Density(1f)) {
                CompositionLocalProvider(
                    LocalPdfRenderContext provides EmptyCoroutineContext,
                    LocalViewerStart provides start,
                ) {
                    App(mode, language, navigator = nav, files = model)
                }
            }
        try {
            // Open, lay out, render the visible tiles: a few frames on the scene's own thread.
            repeat(FRAMES) { scene.render(it * FRAME_NANOS) }
            val png = scene.render(FRAMES * FRAME_NANOS).encodeToData(EncodedImageFormat.PNG)
            file.writeBytes(checkNotNull(png).bytes)
        } finally {
            scene.close()
        }
        assertTrue(file.length() > 0, "empty shot: $file")
    }

    @Test
    fun writesViewerShots() {
        outDir.mkdirs()
        for ((themeName, mode) in themes) {
            for ((tag, language) in languages) {
                for ((w, h) in sizes) {
                    for ((state, answer, start) in states) {
                        val file = File(outDir, "${themeName}_${w}x${h}_pdf_${state}_$tag.png")
                        shot(file, w to h, mode, language, answer, start)
                    }
                }
            }
        }
    }

    private companion object {
        const val FRAMES = 8
        const val FRAME_NANOS = 50_000_000L

        /** A real-length address: the dialog shows it whole. */
        const val LINK =
            "https://destek.ornek-uretici.com.tr/kilavuzlar/camasir-makinesi/ws-9120/garanti-ve-servis?dil=tr&bolum=7"

        /** A manual's outline at real length, Turkish titles, three levels, one web entry. */
        val MANUAL: List<PdfOutlineItem> =
            listOf(
                PdfOutlineItem("Güvenlik uyarıları", 2, null),
                PdfOutlineItem(
                    "Kurulum",
                    8,
                    null,
                    listOf(
                        PdfOutlineItem("Ambalajın açılması ve taşıma cıvatalarının sökülmesi", 9, null),
                        PdfOutlineItem(
                            "Su bağlantısı",
                            12,
                            null,
                            listOf(PdfOutlineItem("Su giriş hortumunun musluğa bağlanması", 13, null)),
                        ),
                        PdfOutlineItem("Elektrik bağlantısı", 15, null),
                    ),
                ),
                PdfOutlineItem("Programlar ve tüketim değerleri", 22, null),
                PdfOutlineItem("Bakım ve temizlik", 61, null),
                PdfOutlineItem("Arıza giderme: hata kodları E01–E35 ve yapılması gerekenler", 87, null),
                PdfOutlineItem("Teknik özellikler", 131, null),
                PdfOutlineItem("Garanti ve servis (web)", null, LINK),
            )
    }
}

/**
 * A4 pages of paper with grey "text lines" between margins, the same in every tile and the placeholder. Their text
 * (P4.5) is a Turkish manual's sentences, one per grey line, each character's box spread along its bar; a [scanned]
 * document has pages without text.
 */
private class PaperDocument(
    override val pageCount: Int,
    private val formType: PdfFormType = PdfFormType.None,
    private val outline: List<PdfOutlineItem> = emptyList(),
    private val scanned: Boolean = false,
) : PdfDocument {
    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(A4)

    override suspend fun metadata(): PdfResult<PdfMetadata> =
        PdfResult.Success(
            PdfMetadata(
                title = "Kullanım Kılavuzu — Çamaşır Makinesi WŞ-9120".takeIf { outline.isNotEmpty() },
                author = "Örnek Üretici A.Ş. Teknik Yayınlar Birimi".takeIf { outline.isNotEmpty() },
                subject = null,
                keywords = null,
                creator = null,
                producer = null,
                creationDate = null,
                modificationDate = null,
                version = "1.7",
                formType = formType,
                signatureCount = 0,
            ),
        )

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> = paper(widthPx / A4.widthPt, PdfRegion(0, 0, widthPx, heightPx))

    override suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> = paper(scale, region)

    private fun paper(
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> {
        val pixels = IntArray(region.width * region.height)
        for (y in 0 until region.height) {
            val yPt = (region.top + y) / scale
            val line = yPt > MARGIN && yPt < A4.heightPt - MARGIN && yPt % LINE_STEP < LINE_HEIGHT
            val heading = yPt > MARGIN && yPt < MARGIN + LINE_STEP
            for (x in 0 until region.width) {
                val xPt = (region.left + x) / scale
                val right = if (heading) A4.widthPt / 2 else A4.widthPt - MARGIN - ((yPt / LINE_STEP).toInt() % 5) * 18
                val ink = line && xPt > MARGIN && xPt < right
                pixels[y * region.width + x] = if (ink) (if (heading) HEADING else TEXT) else PAPER
            }
        }
        return PdfResult.Success(PdfBitmap(region.width, region.height, pixels))
    }

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> =
        PdfResult.Success(if (scanned) PdfPageText(IntArray(0), DoubleArray(0)) else paperText(index))

    override suspend fun links(index: Int): PdfResult<List<PdfLink>> = PdfResult.Success(emptyList())

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> = PdfResult.Success(outline)

    override suspend fun close() = Unit

    companion object {
        const val MARGIN = 72.0
        const val LINE_STEP = 16.0
        const val LINE_HEIGHT = 6.0
        const val PAPER = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFF9AA0A8.toInt()
        const val HEADING = 0xFF3C4350.toInt()

        val SENTENCES =
            listOf(
                "Kapağı açmadan önce fişi prizden çekin ve su musluğunu kapatın.",
                "Deterjan çekmecesini ılık suyla yıkayın; kireç birikirse sirke kullanın.",
                "Pompa filtresini ayda bir temizleyin, altına düz bir kap koyun.",
                "Makineyi taşımadan önce taşıma cıvatalarını yeniden takın.",
                "Uzun süre kullanmayacaksanız su musluğunu kapatıp kapağı aralık bırakın.",
                "Hata kodu E03 görünürse tahliye hortumunun bükülmediğini denetleyin.",
            )
        private const val HEADING_TEXT = "Bakım ve temizlik"
        private const val BOX_PAD = 3.0

        /** The text of [page]: the heading line, then one sentence per grey line, lines joined by "\r\n". */
        fun paperText(page: Int): PdfPageText {
            val codePoints = ArrayList<Int>()
            val boxes = ArrayList<Double>()
            var line = 0
            var top = (MARGIN / LINE_STEP).toInt() * LINE_STEP + LINE_STEP
            while (top < A4.heightPt - MARGIN) {
                val heading = line == 0
                val sentence = if (heading) HEADING_TEXT else SENTENCES[(page + line) % SENTENCES.size]
                val right = if (heading) A4.widthPt / 2 else A4.widthPt - MARGIN - ((top / LINE_STEP).toInt() % 5) * 18
                val width = (right - MARGIN) / sentence.length
                if (line > 0) {
                    "\r\n".forEach {
                        codePoints += it.code
                        repeat(4) { boxes += 0.0 }
                    }
                }
                sentence.forEachIndexed { i, char ->
                    codePoints += char.code
                    val left = MARGIN + i * width
                    boxes += listOf(left, top - BOX_PAD, left + width, top + LINE_HEIGHT + BOX_PAD)
                }
                line++
                top += LINE_STEP
            }
            return PdfPageText(codePoints.toIntArray(), boxes.toDoubleArray())
        }

        /** From "deterjan" on the second sentence line of page 1 to "cıvatalarını" three lines on. */
        val SHOT_SELECTION: PdfTextSelection by lazy {
            val text = paperText(0).text
            val start = text.indexOf("Deterjan")
            val end = text.indexOf("cıvatalarını") + "cıvatalarını".length - 1
            PdfTextSelection(PdfTextPosition(0, start), PdfTextPosition(0, end))
        }
    }
}
