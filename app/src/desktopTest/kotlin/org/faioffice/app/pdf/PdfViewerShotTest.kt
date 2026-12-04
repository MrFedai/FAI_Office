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

    private val states: List<Pair<String, suspend () -> PdfResult<PdfDocument>>> =
        listOf(
            "viewer" to { PdfResult.Success(PaperDocument(148)) },
            "viewer_read_only" to { PdfResult.Success(PaperDocument(12, PdfFormType.XfaWithFallback)) },
            "loading" to { awaitCancellation() },
            "password" to failure(PdfError.PasswordRequired),
            "password_wrong" to failure(PdfError.WrongPassword),
            "damaged" to failure(PdfError.Damaged),
            "unsupported" to failure(PdfError.Unsupported(PdfError.Feature.XfaForm)),
            "missing" to failure(PdfError.File(FileError.NotFound)),
            "permission" to failure(PdfError.File(FileError.PermissionLost)),
        )

    private fun shot(
        file: File,
        size: Pair<Int, Int>,
        mode: ThemeMode,
        language: AppLanguage,
        answer: suspend () -> PdfResult<PdfDocument>,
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
                CompositionLocalProvider(LocalPdfRenderContext provides EmptyCoroutineContext) {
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
                    for ((state, answer) in states) {
                        val file = File(outDir, "${themeName}_${w}x${h}_pdf_${state}_$tag.png")
                        shot(file, w to h, mode, language, answer)
                    }
                }
            }
        }
    }

    private companion object {
        const val FRAMES = 8
        const val FRAME_NANOS = 50_000_000L
    }
}

/** A4 pages of paper with grey "text lines" between margins, the same in every tile and the placeholder. */
private class PaperDocument(
    override val pageCount: Int,
    private val formType: PdfFormType = PdfFormType.None,
) : PdfDocument {
    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(A4)

    override suspend fun metadata(): PdfResult<PdfMetadata> =
        PdfResult.Success(PdfMetadata(null, null, null, null, null, null, null, null, "1.7", formType, 0))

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

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> = PdfResult.Failure(PdfError.Closed)

    override suspend fun links(index: Int): PdfResult<List<PdfLink>> = PdfResult.Success(emptyList())

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> = PdfResult.Success(emptyList())

    override suspend fun close() = Unit

    private companion object {
        const val MARGIN = 72.0
        const val LINE_STEP = 16.0
        const val LINE_HEIGHT = 6.0
        const val PAPER = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFF9AA0A8.toInt()
        const val HEADING = 0xFF3C4350.toInt()
    }
}
