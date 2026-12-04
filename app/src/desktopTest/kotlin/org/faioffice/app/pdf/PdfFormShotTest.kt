/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.faioffice.app.App
import org.faioffice.app.files.FileHub
import org.faioffice.app.files.FileServices
import org.faioffice.app.files.FilesModel
import org.faioffice.app.files.SampleFiles
import org.faioffice.app.i18n.AppLanguage
import org.faioffice.app.screens.FormStart
import org.faioffice.app.screens.LocalPdfRenderContext
import org.faioffice.app.screens.LocalViewerStart
import org.faioffice.app.screens.ViewerStart
import org.faioffice.app.shell.Destination
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.theme.ThemeMode
import org.faioffice.engines.pdf.PdfFieldType
import org.faioffice.engines.pdf.PdfFormField
import org.faioffice.engines.pdf.PdfResult
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Form filling screenshots (P4.7) into build/bakis/ as <theme>_<size>_pdf_form_<scene>_<lang>.png, both themes, `en`
 * and `tr`, 390x844 and 1920x950, over [FakeFormDocument] (the corpus form's layout): `text` (a filled form, check
 * box and radio chosen, the notes field in edit), `choice` (the city combo box open), `scripts` (the notice of a form
 * with JavaScript) and `required` (Save a copy with the required name empty: the dialog and the outlined field).
 */
class PdfFormShotTest {
    private val outDir = File(System.getProperty("bakis.dir") ?: "build/bakis")
    private val themes = listOf("acik" to ThemeMode.Light, "koyu" to ThemeMode.Dark)
    private val languages = listOf("en" to AppLanguage.English, "tr" to AppLanguage.Turkish)
    private val sizes = listOf(390 to 844, 1920 to 950)
    private val systemLocale: Locale = Locale.getDefault()

    @AfterTest
    fun restore() = Locale.setDefault(systemLocale)

    /** The sample form filled in with real-length Turkish values; [withName] false leaves the required name empty. */
    private fun filled(withName: Boolean = true): List<PdfFormField> =
        FakeFormDocument.sampleFields().map { field ->
            when (field.name) {
                "name" -> {
                    field.copy(value = if (withName) "Ayşe Yılmaz-Karaosmanoğlu" else "")
                }

                "code" -> {
                    field.copy(value = "34710")
                }

                "agree" -> {
                    field.copy(checked = true, value = "Yes")
                }

                "size" -> {
                    field.copy(checked = field.exportValue == "L", value = "L")
                }

                "langs" -> {
                    field.copy(
                        options =
                            field.options.mapIndexed {
                                i,
                                o,
                                ->
                                o.copy(selected = i == 0 || i == 3)
                            },
                    )
                }

                else -> {
                    field
                }
            }
        }

    private val scenes: List<Triple<String, () -> FakeFormDocument, FormStart>> =
        listOf(
            Triple(
                "text",
                { FakeFormDocument(filled()) },
                FormStart(
                    focus = "notes",
                    draft = "Teslimat hafta içi 09.00–17.00 arası;\nkapıda imza gerekiyor.",
                    scriptsNoticeClosed = true,
                ),
            ),
            Triple("choice", { FakeFormDocument(filled()) }, FormStart(focus = "city", scriptsNoticeClosed = true)),
            Triple("scripts", { FakeFormDocument() }, FormStart()),
            Triple(
                "required",
                { FakeFormDocument(filled(withName = false)) },
                FormStart(required = true, scriptsNoticeClosed = true),
            ),
        )

    private fun shot(
        file: File,
        size: Pair<Int, Int>,
        mode: ThemeMode,
        language: AppLanguage,
        doc: FakeFormDocument,
        start: FormStart,
    ) {
        val sample = SampleFiles()
        val engine = ScriptedPdfEngine { _, _ -> PdfResult.Success(doc) }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val hub = FileHub(sample.access, scope, sample.library, engine)
        val model = FilesModel(FileServices(sample.access, hub, sample.actions, sample.library), scope)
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
                    LocalViewerStart provides ViewerStart(form = start),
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
    fun writesFormShots() {
        outDir.mkdirs()
        for ((themeName, mode) in themes) {
            for ((tag, language) in languages) {
                for ((w, h) in sizes) {
                    for ((scene, doc, start) in scenes) {
                        val file = File(outDir, "${themeName}_${w}x${h}_pdf_form_${scene}_$tag.png")
                        shot(file, w to h, mode, language, doc(), start)
                    }
                }
            }
        }
    }

    @Test
    fun theSampleHoldsEveryFillableType() {
        val types =
            FakeFormDocument
                .sampleFields()
                .filter { it.fillable }
                .map { it.type }
                .toSet()
        val expected =
            setOf(
                PdfFieldType.Text,
                PdfFieldType.CheckBox,
                PdfFieldType.RadioButton,
                PdfFieldType.ComboBox,
                PdfFieldType.ListBox,
            )
        assertTrue(types == expected, "fillable types: $types")
    }

    private companion object {
        const val FRAMES = 12
        const val FRAME_NANOS = 50_000_000L
    }
}
