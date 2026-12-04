/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toArgb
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
import org.faioffice.app.screens.AnnotationStart
import org.faioffice.app.screens.LocalPdfRenderContext
import org.faioffice.app.screens.LocalViewerStart
import org.faioffice.app.screens.ViewerStart
import org.faioffice.app.shell.Destination
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.theme.FaiPalette
import org.faioffice.app.theme.ThemeMode
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.InMemoryFileAccess
import org.faioffice.core.files.SafeSave
import org.faioffice.engines.pdf.PdfAnnotation
import org.faioffice.engines.pdf.PdfAnnotationDraft
import org.faioffice.engines.pdf.PdfAnnotationKind
import org.faioffice.engines.pdf.PdfPoint
import org.faioffice.engines.pdf.PdfRect
import org.faioffice.engines.pdf.PdfResult
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Annotation screenshots (P4.6) into build/bakis/ as <theme>_<size>_pdf_annot_<scene>_<lang>.png, both themes, `en` and
 * `tr`, 390x844 and 1920x950, over a 148-page manual whose first page carries a highlight, an underline, an ink
 * drawing, a sticky note, a text box and an annotation no reader knows: `toolbar` (the tool strip, highlight chosen),
 * `ink` (the pen drawing a stroke), `note` (the text of a new sticky note), `panel` (the annotation list, one
 * selected) and `unsaved` (the question when the viewer closes with unsaved changes).
 */
class PdfAnnotationShotTest {
    private val outDir = File(System.getProperty("bakis.dir") ?: "build/bakis")
    private val themes = listOf("acik" to ThemeMode.Light, "koyu" to ThemeMode.Dark)
    private val languages = listOf("en" to AppLanguage.English, "tr" to AppLanguage.Turkish)
    private val sizes = listOf(390 to 844, 1920 to 950)
    private val systemLocale: Locale = Locale.getDefault()

    @AfterTest
    fun restore() = Locale.setDefault(systemLocale)

    private val palette = FaiPalette.light

    private val note =
        "Bu paragrafı bir sonraki sürümde güncelleyelim; tablo 3'teki ölçüler eski kalıba göre yazılmış."

    private val scenes: List<Pair<String, AnnotationStart>> =
        listOf(
            "toolbar" to AnnotationStart(tool = AnnotationTool.Highlight),
            "ink" to
                AnnotationStart(
                    tool = AnnotationTool.Pen,
                    stroke = List(40) { PdfPoint(120.0 + it * 6.0, 520.0 + 30 * kotlin.math.sin(it / 5.0)) },
                ),
            "note" to
                AnnotationStart(
                    tool = AnnotationTool.Note,
                    text = AnnotationTextRequest(AnnotationTool.Note, 0, PdfPoint(420.0, 200.0), text = note),
                ),
            "panel" to AnnotationStart(list = true, selectIndex = 3),
            "unsaved" to AnnotationStart(unsaved = true),
        )

    /** The first page's annotations, as another application and this one would leave them. */
    private fun annotated(): FakeAnnotatedDocument {
        val drafts =
            listOf(
                PdfAnnotationDraft(
                    PdfAnnotationKind.Highlight,
                    palette.annotYellow.toArgb(),
                    boxes = listOf(PdfRect(60.0, 70.0, 480.0, 81.0), PdfRect(60.0, 88.0, 380.0, 99.0)),
                ),
                PdfAnnotationDraft(
                    PdfAnnotationKind.Underline,
                    palette.annotBlue.toArgb(),
                    boxes = listOf(PdfRect(60.0, 124.0, 420.0, 134.0)),
                ),
                PdfAnnotationDraft(
                    PdfAnnotationKind.Ink,
                    palette.annotRed.toArgb(),
                    strokes = listOf(List(30) { PdfPoint(80.0 + it * 12.0, 300.0 + 18 * kotlin.math.cos(it / 3.0)) }),
                    lineWidth = 2.5,
                ),
                PdfAnnotationDraft(
                    PdfAnnotationKind.Note,
                    palette.annotYellow.toArgb(),
                    rect = PdfRect(500.0, 150.0, 500.0, 150.0),
                    contents = "Şekil numaralarını kontrol et.",
                ),
                PdfAnnotationDraft(
                    PdfAnnotationKind.FreeText,
                    palette.annotViolet.toArgb(),
                    rect = PdfRect(80.0, 420.0, 80.0, 420.0),
                    contents = "Onaylandı — 04.12.2026",
                ),
            )
        val first = drafts.mapIndexed { i, draft -> FakeAnnotatedDocument.annotationOf(i, draft) }
        val box = PdfRect(480.0, 600.0, 540.0, 640.0)
        val unknown = PdfAnnotation(5, PdfAnnotationKind.Other, "FAIUnknown", box, null, null, null)
        return FakeAnnotatedDocument(148, mapOf(0 to first + unknown))
    }

    /** Dialogs that are never shown here: the viewer only needs to know saving works on this platform. */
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
        start: AnnotationStart,
    ) {
        val sample = SampleFiles()
        val document = annotated()
        val engine = ScriptedPdfEngine { _, _ -> PdfResult.Success(document) }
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
                    LocalViewerStart provides ViewerStart(annotations = start),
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
    fun writesAnnotationShots() {
        outDir.mkdirs()
        for ((themeName, mode) in themes) {
            for ((tag, language) in languages) {
                for ((w, h) in sizes) {
                    for ((scene, start) in scenes) {
                        val file = File(outDir, "${themeName}_${w}x${h}_pdf_annot_${scene}_$tag.png")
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
