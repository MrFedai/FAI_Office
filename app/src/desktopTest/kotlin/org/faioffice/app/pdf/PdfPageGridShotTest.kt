/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.faioffice.app.App
import org.faioffice.app.files.FileActions
import org.faioffice.app.files.FileHub
import org.faioffice.app.files.FileServices
import org.faioffice.app.files.FilesModel
import org.faioffice.app.files.SampleFiles
import org.faioffice.app.i18n.AppLanguage
import org.faioffice.app.screens.GridDialog
import org.faioffice.app.screens.LocalPdfRenderContext
import org.faioffice.app.screens.LocalViewerStart
import org.faioffice.app.screens.PageGridStart
import org.faioffice.app.screens.ViewerStart
import org.faioffice.app.shell.Destination
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.theme.ThemeMode
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.InMemoryFileAccess
import org.faioffice.core.files.SafeSave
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
 * Page grid screenshots (P4.9) into build/bakis/ as <theme>_<size>_pdf_grid_<scene>_<lang>.png, both themes, `en`
 * and `tr`, 390x844 and 1920x950: `pages` (pages selected, one lifted by a drag), `merge` (three files in the merge
 * order dialog, real-length Turkish names), `split` (the split dialog with ranges). Engine and dialogs are scripted
 * like the viewer shots (PdfViewerShotTest); the pages show their number in blocks so order and turns read.
 */
class PdfPageGridShotTest {
    private val outDir = File(System.getProperty("bakis.dir") ?: "build/bakis")
    private val themes = listOf("acik" to ThemeMode.Light, "koyu" to ThemeMode.Dark)
    private val languages = listOf("en" to AppLanguage.English, "tr" to AppLanguage.Turkish)
    private val sizes = listOf(390 to 844, 1920 to 950)
    private val systemLocale: Locale = Locale.getDefault()

    @AfterTest
    fun restore() = Locale.setDefault(systemLocale)

    private fun inserted(
        name: String,
        pages: Int,
    ) = PdfPageSource(BlockPaper(pages), List(pages) { A4 }, name)

    private val scenes: List<Pair<String, PageGridStart>> =
        listOf(
            "pages" to PageGridStart(selected = setOf(1, 4, 5), dragging = 2, dragBy = Offset(0.55f, 0.3f)),
            "merge" to
                PageGridStart(
                    selected = setOf(3),
                    dialog = GridDialog.Merge,
                    insert =
                        listOf(
                            inserted("Ek-A Teknik çizimler ve ölçü tabloları (WŞ-9120).pdf", 12),
                            inserted("Garanti belgesi.pdf", 2),
                            inserted("Yetkili servis noktaları listesi — Aralık 2026.pdf", 5),
                        ),
                ),
            "split" to PageGridStart(dialog = GridDialog.Split, splitText = "1-12, 13-60, 61-148"),
        )

    /** Dialogs that are never shown here: the grid only needs to know saving works on this platform. */
    private object ShotPages : PdfPageFiles {
        override val safeSave: SafeSave by lazy {
            val files = InMemoryFileAccess()
            SafeSave(files, files.addFolder("/journal"))
        }

        override suspend fun createPdfs(
            stem: String,
            count: Int,
            title: String,
        ): List<PdfSaveTarget>? = null

        override suspend fun pickPdfs(title: String): List<FileRef> = emptyList()
    }

    private fun shot(
        file: File,
        size: Pair<Int, Int>,
        mode: ThemeMode,
        language: AppLanguage,
        start: PageGridStart,
    ) {
        val sample = SampleFiles()
        val engine = ScriptedPdfEngine { _, _ -> PdfResult.Success(BlockPaper(148)) }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val hub = FileHub(sample.access, scope, sample.library, engine)
        val actions =
            object : FileActions by sample.actions {
                override val pdfPages: PdfPageFiles = ShotPages
            }
        val model = FilesModel(FileServices(sample.access, hub, actions, sample.library), scope)
        runBlocking { model.refresh() }
        val nav =
            ShellNavigator().apply {
                navigate(Destination.Pdf)
                openFile(sample.refs.getValue("manual"), FileView.Pdf)
            }
        val scene =
            ImageComposeScene(size.first, size.second, Density(1f)) {
                CompositionLocalProvider(
                    LocalPdfRenderContext provides EmptyCoroutineContext,
                    LocalViewerStart provides ViewerStart(pageGrid = start),
                ) {
                    App(mode, language, navigator = nav, files = model)
                }
            }
        try {
            repeat(FRAMES) { scene.render(it * FRAME_NANOS) }
            val png = scene.render(FRAMES * FRAME_NANOS).encodeToData(EncodedImageFormat.PNG)
            file.writeBytes(checkNotNull(png).bytes)
        } finally {
            scene.close()
        }
        assertTrue(file.length() > 0, "empty shot: $file")
    }

    @Test
    fun writesPageGridShots() {
        outDir.mkdirs()
        for ((themeName, mode) in themes) {
            for ((tag, language) in languages) {
                for ((w, h) in sizes) {
                    for ((scene, start) in scenes) {
                        val file = File(outDir, "${themeName}_${w}x${h}_pdf_grid_${scene}_$tag.png")
                        shot(file, w to h, mode, language, start)
                    }
                }
            }
        }
    }

    private companion object {
        const val FRAMES = 12
        const val FRAME_NANOS = 50_000_000L
    }
}

/**
 * A4 paper with a dark heading bar and grey text lines; the heading's length follows the page number, so a reordered
 * or turned page reads as such in a thumbnail.
 */
private class BlockPaper(
    override val pageCount: Int,
) : PdfDocument {
    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(A4)

    override suspend fun metadata(): PdfResult<PdfMetadata> =
        PdfResult.Success(PdfMetadata(null, null, null, null, null, null, null, null, "1.7", PdfFormType.None, 0))

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> = paper(index, widthPx / A4.widthPt, PdfRegion(0, 0, widthPx, heightPx))

    override suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> = paper(index, scale, region)

    private fun paper(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> {
        val pixels = IntArray(region.width * region.height)
        val headingEnd = MARGIN + (A4.widthPt - 2 * MARGIN) * ((index % HEADING_STEPS) + 1) / HEADING_STEPS
        for (y in 0 until region.height) {
            val yPt = (region.top + y) / scale
            val heading = yPt > MARGIN && yPt < MARGIN + HEADING_HEIGHT
            val line = yPt > MARGIN + 2 * HEADING_HEIGHT && yPt < A4.heightPt - MARGIN && yPt % LINE_STEP < LINE_HEIGHT
            for (x in 0 until region.width) {
                val xPt = (region.left + x) / scale
                val ink =
                    when {
                        heading -> xPt > MARGIN && xPt < headingEnd
                        line -> xPt > MARGIN && xPt < A4.widthPt - MARGIN - ((yPt / LINE_STEP).toInt() % 5) * 18
                        else -> false
                    }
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
        const val MARGIN = 60.0
        const val HEADING_HEIGHT = 40.0
        const val HEADING_STEPS = 6
        const val LINE_STEP = 18.0
        const val LINE_HEIGHT = 7.0
        const val PAPER = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFF9AA0A8.toInt()
        const val HEADING = 0xFF2F6FDE.toInt()
    }
}
