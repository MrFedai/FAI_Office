/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.files

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.faioffice.app.pdf.A4
import org.faioffice.app.pdf.FakePdfDocument
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.ScriptedPdfEngine
import org.faioffice.app.shell.Destination
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.core.files.FileError
import org.faioffice.core.files.FileRef
import org.faioffice.core.formats.FileFormat
import org.faioffice.core.formats.FormatDetection
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * P4.4 routing: a PDF from every entry point (picker, "Open with", share, desktop hand-over, recent files and family
 * lists) lands in the viewer instead of the information page; other files and PDFs without an engine (Web) keep the
 * information page; the viewer's document stays open while its information page shows.
 */
class PdfViewerRouteTest {
    private val ref = FileRef(FileRef.Kind.Memory, "/Rapor.pdf")

    private fun request(
        detection: FormatDetection?,
        pdf: PdfCheck? = null,
        error: FileError? = null,
        origin: OpenOrigin = OpenOrigin.Picker,
    ) = OpenRequest(ref, origin, null, detection, error, pdf)

    @Test
    fun viewDecision() {
        val pdf = FormatDetection(FileFormat.Pdf)
        assertEquals(FileView.Pdf, openViewFor(request(pdf, PdfCheck(3, null)), shown = null))
        assertEquals(FileView.Pdf, openViewFor(request(pdf, PdfCheck(null, PdfError.PasswordRequired)), null))
        assertEquals(FileView.Pdf, openViewFor(request(pdf, PdfCheck(null, PdfError.Damaged)), null))
        assertEquals(
            FileView.Info,
            openViewFor(request(pdf, PdfCheck(null, PdfError.NotAvailable("web"))), null),
            "no engine on this platform: the information page",
        )
        assertEquals(FileView.Info, openViewFor(request(FormatDetection(FileFormat.Docx)), null))
        assertEquals(FileView.Info, openViewFor(request(null, error = FileError.NotFound), null))
        assertEquals(
            FileView.Pdf,
            openViewFor(request(null, error = FileError.NotFound), FileView.Pdf),
            "a recent PDF that is gone: the viewer says so",
        )
        assertEquals(FileView.Info, openViewFor(request(FormatDetection(FileFormat.Zip)), FileView.Pdf))
    }

    @Test
    fun everyOriginOpensAPdfInTheViewer() =
        runBlocking {
            val pdf = request(FormatDetection(FileFormat.Pdf), PdfCheck(3, null))
            for (origin in OpenOrigin.entries) {
                val model = FilesModel(null, CoroutineScope(Dispatchers.Unconfined))
                val nav = ShellNavigator().apply { navigate(Destination.Documents) }
                model.handle(FileEvent.Opened(pdf.copy(origin = origin)), nav)
                assertEquals(ref, nav.openedFile, "$origin")
                assertEquals(FileView.Pdf, nav.fileView, "$origin")
            }
            val model = FilesModel(null, CoroutineScope(Dispatchers.Unconfined))
            val nav = ShellNavigator()
            model.handle(FileEvent.Opened(request(FormatDetection(FileFormat.Odt))), nav)
            assertEquals(FileView.Info, nav.fileView, "other formats keep the information page")
        }

    @Test
    fun libraryListsOpenPdfsInTheViewerAndKeepIt() =
        runBlocking {
            val sample = SampleFiles()
            val model = sample.model()
            val nav = ShellNavigator().apply { navigate(Destination.RecentFiles) }
            val lecture = model.recents.first { it.format == FileFormat.Pdf }
            model.open(lecture.ref, nav, lecture.format)
            assertEquals(FileView.Pdf, nav.fileView, "a recent PDF opens in the viewer at once")
            nav.showInfo()
            // The resolved event arrives while the information page shows: it stays there.
            val resolved = request(FormatDetection(FileFormat.Pdf), PdfCheck(1, null)).copy(ref = lecture.ref)
            model.handle(FileEvent.Opened(resolved), nav)
            assertEquals(FileView.Info, nav.fileView)

            val docx = model.recents.first { it.format == FileFormat.Docx }
            model.open(docx.ref, nav, docx.format)
            assertEquals(FileView.Info, nav.fileView)
        }

    @Test
    fun viewerModelOpensThroughTheHubAndClosesWithTheFile() =
        runBlocking {
            val sample = SampleFiles()
            val document = FakePdfDocument(List(2) { A4 })
            val engine = ScriptedPdfEngine { _, _ -> PdfResult.Success(document) }
            val hub = FileHub(sample.access, CoroutineScope(Dispatchers.Unconfined), sample.library, engine)
            val model = FilesModel(FileServices(sample.access, hub, sample.actions, sample.library), this)
            val manual = sample.refs.getValue("manual")
            val viewer = model.pdfViewer(manual)!!
            viewer.load()
            assertIs<PdfViewStatus.Ready>(viewer.status)
            assertSame(viewer, model.pdfViewer(manual), "the same file keeps its model (information page and back)")
            assertEquals(listOf<Pair<FileRef, String?>>(manual to null), engine.opened)
            model.keepViewerOf(manual)
            assertEquals(0, document.closes.get())
            model.keepViewerOf(null)
            // Closing runs in the model's scope (this runBlocking): let it run.
            kotlinx.coroutines.yield()
            assertEquals(1, document.closes.get(), "the file closed: its document too")
            assertNotSame(viewer, model.pdfViewer(manual))
        }
}
