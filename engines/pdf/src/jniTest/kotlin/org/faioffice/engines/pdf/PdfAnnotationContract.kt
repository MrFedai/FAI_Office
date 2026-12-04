/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.test.runTest
import org.faioffice.core.files.ByteSink
import org.faioffice.core.files.FaultyFileAccess
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileError
import org.faioffice.core.files.FileOp
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.SafeSave
import org.faioffice.core.files.SaveResult
import org.faioffice.core.files.SaveSource
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Annotation contract (PHASE4_PLAN P4.6) on the desktop JVM and the Android host JVM, like [PdfEditContract]: every
 * kind is created, saved (incremental and whole), reopened and read back the same (kind, line boxes or strokes,
 * colour, text); annotations of another application ([AnnotatedPdf]) read, move, recolour and delete, and the ones
 * no reader knows stay in the file; safe save under injected faults always leaves a file that opens.
 */
abstract class PdfAnnotationContract {
    abstract val files: FileAccess

    abstract fun refOf(file: File): FileRef

    private val corpus = File(System.getProperty("fai.corpus.pdf") ?: "../../corpus/pdf")
    private val required = System.getProperty("fai.pdfium.required") == "true"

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

    private suspend fun PdfEngine.annotated(): PdfDocument = openBytes(AnnotatedPdf.bytes).value("open annotated")

    private fun PdfDocument.annotating(): PdfAnnotating = assertIs<PdfAnnotating>(this)

    private fun PdfDocument.savable(): PdfSavable = assertIs<PdfSavable>(this)

    private suspend fun PdfDocument.list(
        page: Int,
        what: String,
    ): List<PdfAnnotation> = annotating().annotations(page).value(what)

    private suspend fun PdfDocument.saved(incremental: Boolean): ByteArray {
        val bytes = savable().save(incremental).value("save")
        return bytes.toByteArray()
    }

    /** One draft of every kind for an A4 page with text lines at the top (page 2 of [AnnotatedPdf]). */
    private val drafts =
        listOf(
            PdfAnnotationDraft(PdfAnnotationKind.Highlight, YELLOW, boxes = listOf(PdfRect(72.0, 92.0, 300.0, 112.0))),
            PdfAnnotationDraft(
                PdfAnnotationKind.Underline,
                BLUE,
                boxes = listOf(PdfRect(72.0, 132.0, 250.0, 152.0), PdfRect(72.0, 172.0, 160.0, 192.0)),
            ),
            PdfAnnotationDraft(PdfAnnotationKind.StrikeOut, RED, boxes = listOf(PdfRect(72.0, 212.0, 200.0, 232.0))),
            PdfAnnotationDraft(
                PdfAnnotationKind.Ink,
                GREEN,
                strokes =
                    listOf(
                        listOf(PdfPoint(100.0, 300.0), PdfPoint(150.0, 320.0), PdfPoint(200.0, 300.0)),
                        listOf(PdfPoint(100.0, 340.0), PdfPoint(200.0, 340.0)),
                    ),
                lineWidth = 2.5,
            ),
            PdfAnnotationDraft(
                PdfAnnotationKind.Note,
                AMBER,
                rect = PdfRect(400.0, 100.0, 420.0, 120.0),
                contents = "Yapışkan not: kontrol et",
            ),
            PdfAnnotationDraft(
                PdfAnnotationKind.FreeText,
                PURPLE,
                rect = PdfRect(300.0, 400.0, 300.0, 400.0),
                contents = "Serbest metin\nikinci satır",
                fontSize = 14.0,
            ),
        )

    @Test
    fun readsTheAnnotationsOfAnotherApplication() =
        withEngine { engine ->
            val doc = engine.annotated()
            val list = doc.annotating().annotations(0).value("list")
            assertEquals(
                listOf("Highlight", "Ink", "Text", "Sound", "FAIUnknown"),
                list.map { it.subtype },
                "subtypes (no popup, no link)",
            )
            assertEquals(
                listOf(
                    PdfAnnotationKind.Highlight,
                    PdfAnnotationKind.Ink,
                    PdfAnnotationKind.Note,
                    PdfAnnotationKind.Other,
                    PdfAnnotationKind.Other,
                ),
                list.map { it.kind },
            )
            val highlight = list[0]
            assertEquals(AnnotatedPdf.HIGHLIGHT_TEXT, highlight.contents)
            assertEquals(AnnotatedPdf.AUTHOR, highlight.author)
            // PDFium gives no /C colour for an annotation with its own appearance; the note has none.
            assertColor(AMBER_PDF, list[2].color, "note colour")
            assertNear(PdfRect(72.0, 80.0, 340.0, 102.0), highlight.boxes.single(), "highlight box")
            assertNear(PdfRect(72.0, 80.0, 340.0, 102.0), highlight.rect, "highlight rect")
            val ink = list[1]
            assertPoints(
                listOf(listOf(PdfPoint(100.0, 342.0), PdfPoint(150.0, 322.0), PdfPoint(200.0, 342.0))),
                ink.strokes,
                "ink strokes",
            )
            assertEquals(AnnotatedPdf.NOTE_TEXT, list[2].contents)
            assertTrue(doc.list(1, "page 2").isEmpty(), "page 2 has none")
            doc.close()
            // Form fields and links are not annotations to edit here.
            for (name in listOf("acroform.pdf", "outline-links.pdf")) {
                val other = engine.open(files, refOf(File(corpus, name))).value(name)
                assertTrue(other.list(0, name).isEmpty(), "$name lists none")
                other.close()
            }
        }

    @Test
    fun everyKindSurvivesAnIncrementalSave() = roundTrip(incremental = true)

    @Test
    fun everyKindSurvivesAWholeSave() = roundTrip(incremental = false)

    private fun roundTrip(incremental: Boolean) =
        withEngine { engine ->
            val doc = engine.annotated()
            val annotating = doc.annotating()
            for (draft in drafts) annotating.addAnnotation(1, draft).value("add ${draft.kind}")
            val created = annotating.annotations(1).value("list")
            checkDrafts(created)
            val bytes = doc.saved(incremental)
            doc.close()
            if (incremental) {
                val original = AnnotatedPdf.bytes
                assertTrue(bytes.size > original.size, "an update is appended")
                assertTrue(bytes.copyOf(original.size).contentEquals(original), "original bytes kept as they were")
            }
            val reopened = engine.openBytes(bytes).value("reopen")
            val again = reopened.annotating().annotations(1).value("reopened list")
            checkDrafts(again)
            assertEquals(created.map { it.contents }, again.map { it.contents }, "same texts after the save")
            // The other application's annotations, the unknown ones included, are still there.
            val first = reopened.annotating().annotations(0).value("page 1")
            assertEquals(listOf("Highlight", "Ink", "Text", "Sound", "FAIUnknown"), first.map { it.subtype })
            assertContains(String(bytes, Charsets.ISO_8859_1), AnnotatedPdf.UNKNOWN_MARKER)
            reopened.close()
        }

    /** [list] holds what [drafts] asked for, in order. */
    private fun checkDrafts(list: List<PdfAnnotation>) {
        assertEquals(drafts.map { it.kind }, list.map { it.kind }, "kinds")
        for ((draft, annotation) in drafts.zip(list)) {
            val what = draft.kind.name
            assertColor(draft.color, annotation.color, "$what colour")
            when (draft.kind) {
                PdfAnnotationKind.Ink -> {
                    assertPoints(draft.strokes, annotation.strokes, "$what strokes")
                    assertEquals(draft.lineWidth, annotation.lineWidth ?: 0.0, TOLERANCE, "$what width")
                }

                PdfAnnotationKind.Note, PdfAnnotationKind.FreeText -> {
                    assertEquals(draft.contents, annotation.contents, "$what text")
                    val at = assertNotNull(draft.rect)
                    assertEquals(at.left, annotation.rect.left, TOLERANCE, "$what left")
                    assertEquals(at.top, annotation.rect.top, TOLERANCE, "$what top")
                }

                else -> {
                    assertEquals(draft.boxes.size, annotation.boxes.size, "$what boxes")
                    draft.boxes.zip(annotation.boxes).forEach { (want, got) -> assertNear(want, got, "$what box") }
                }
            }
        }
    }

    @Test
    fun newAnnotationsAreDrawn() =
        withEngine { engine ->
            val doc = engine.annotated()
            val before = doc.renderPage(1, PAGE_W, PAGE_H).value("before")
            for (draft in drafts) doc.annotating().addAnnotation(1, draft).value("add ${draft.kind}")
            val after = doc.renderPage(1, PAGE_W, PAGE_H).value("after")
            for (annotation in doc.annotating().annotations(1).value("list")) {
                val area = annotation.rect
                assertTrue(
                    ink(after, area) > ink(before, area),
                    "${annotation.kind} drawn: ${ink(before, area)} -> ${ink(after, area)} pixels in $area",
                )
            }
            doc.close()
        }

    @Test
    fun keepsShownCoordinatesOnATurnedPage() =
        withEngine { engine ->
            // Page 5 of pages-20.pdf carries /Rotate 90: shown coordinates go through the turn and back.
            val doc = engine.open(files, refOf(File(corpus, "pages-20.pdf"))).value("open")
            val kinds = setOf(PdfAnnotationKind.Highlight, PdfAnnotationKind.Ink, PdfAnnotationKind.Note)
            val picked = drafts.filter { it.kind in kinds }
            for (draft in picked) doc.annotating().addAnnotation(4, draft).value("add ${draft.kind}")
            val bytes = doc.saved(false)
            doc.close()
            val reopened = engine.openBytes(bytes).value("reopen")
            val list = reopened.annotating().annotations(4).value("list")
            assertEquals(picked.map { it.kind }, list.map { it.kind })
            assertNear(picked[0].boxes.single(), list[0].boxes.single(), "turned highlight")
            assertPoints(picked[1].strokes, list[1].strokes, "turned ink")
            assertEquals(picked[2].rect?.left ?: 0.0, list[2].rect.left, TOLERANCE, "turned note left")
            assertEquals(picked[2].rect?.top ?: 0.0, list[2].rect.top, TOLERANCE, "turned note top")
            reopened.close()
        }

    @Test
    fun movesRecoloursAndRewritesExistingAnnotations() =
        withEngine { engine ->
            val doc = engine.annotated()
            val annotating = doc.annotating()
            annotating.moveAnnotation(0, 0, 10.0, 20.0).value("move highlight")
            annotating.recolorAnnotation(0, 1, RED).value("recolour ink")
            annotating.setAnnotationText(0, 2, "Yeni not metni").value("note text")
            annotating.addAnnotation(1, drafts.last()).value("free text")
            annotating.recolorAnnotation(1, 0, GREEN).value("recolour free text")
            annotating.setAnnotationText(1, 0, "Değişti").value("free text text")
            val bytes = doc.saved(true)
            doc.close()
            val reopened = engine.openBytes(bytes).value("reopen")
            val list = reopened.annotating().annotations(0).value("list")
            assertNear(PdfRect(82.0, 100.0, 350.0, 122.0), list[0].boxes.single(), "moved highlight")
            assertColor(RED, list[1].color, "recoloured ink")
            assertEquals("Yeni not metni", list[2].contents)
            val free = reopened.list(1, "page 2").single()
            assertColor(GREEN, free.color, "recoloured free text")
            assertEquals("Değişti", free.contents)
            reopened.close()
        }

    @Test
    fun deletesAnnotationsOfAnotherApplication() =
        withEngine { engine ->
            val doc = engine.annotated()
            val annotating = doc.annotating()
            // The note (and its popup), then the ink: indices are read again after each change.
            val note = annotating.annotations(0).value("list").first { it.kind == PdfAnnotationKind.Note }
            annotating.removeAnnotation(0, note.index).value("remove note")
            val ink = annotating.annotations(0).value("list").first { it.kind == PdfAnnotationKind.Ink }
            annotating.removeAnnotation(0, ink.index).value("remove ink")
            for (incremental in listOf(true, false)) {
                val bytes = doc.saved(incremental)
                val reopened = engine.openBytes(bytes).value("reopen")
                val left = reopened.annotating().annotations(0).value("list")
                assertEquals(listOf("Highlight", "Sound", "FAIUnknown"), left.map { it.subtype }, "after delete")
                reopened.close()
            }
            doc.close()
        }

    @Test
    fun refusesFormFieldsLinksAndUnknownIndices() =
        withEngine { engine ->
            val form = engine.open(files, refOf(File(corpus, "acroform.pdf"))).value("acroform")
            assertIs<PdfError.InvalidArgument>(form.annotating().removeAnnotation(0, 0).errorOrNull(), "widget")
            assertIs<PdfError.InvalidArgument>(form.annotating().moveAnnotation(0, 1, 5.0, 5.0).errorOrNull())
            form.close()
            val doc = engine.annotated()
            val annotating = doc.annotating()
            assertIs<PdfError.InvalidArgument>(annotating.removeAnnotation(0, LINK_INDEX).errorOrNull(), "link")
            assertIs<PdfError.InvalidArgument>(annotating.removeAnnotation(0, 99).errorOrNull(), "no such index")
            assertIs<PdfError.InvalidArgument>(annotating.recolorAnnotation(0, SOUND_INDEX, RED).errorOrNull())
            val other = PdfAnnotationDraft(PdfAnnotationKind.Other, RED, rect = PdfRect(1.0, 1.0, 9.0, 9.0))
            assertIs<PdfError.InvalidArgument>(annotating.addAnnotation(0, other).errorOrNull())
            assertEquals(PdfError.PageNotFound, annotating.annotations(2).errorOrNull())
            assertEquals(5, annotating.annotations(0).value("unchanged").size)
            doc.close()
            assertEquals(PdfError.Closed, doc.savable().save(true).errorOrNull())
            assertEquals(PdfError.Closed, annotating.annotations(0).errorOrNull())
        }

    /**
     * Safe save (P3.3) of an annotated file into the file itself, with a fault injected at each step in turn
     * (atomic replace as on the desktop, backup and rewrite as with Android content URIs): every save that fails
     * leaves the file opening with the old annotations or, past the replace, the new ones.
     */
    @Test
    fun safeSaveUnderFaultsLeavesAReadableFile() =
        withEngine { engine ->
            val dir = Files.createTempDirectory("fai-pdf-annot").toFile()
            try {
                val target = File(dir, "Açıklamalı belge.pdf").apply { writeBytes(AnnotatedPdf.bytes) }
                val journal = File(dir, "journal").apply { mkdirs() }
                val doc = engine.open(files, refOf(target)).value("open")
                doc.annotating().addAnnotation(1, drafts.first()).value("add")
                val bytes = doc.savable().save(true).value("save")
                doc.close()
                var failures = 0
                for (atomic in listOf(true, false)) {
                    for (op in listOf(FileOp.CreateIn, FileOp.Write, FileOp.Flush, FileOp.Read, FileOp.Replace)) {
                        for (skip in 0 until FAULT_POSITIONS) {
                            target.writeBytes(AnnotatedPdf.bytes)
                            val faulty = FaultyFileAccess(files, atomicReplace = atomic)
                            // One step fails once (a transient error); the save must clean up after it.
                            var seen = 0
                            faulty.faults = { at, _ ->
                                if (at == op && seen++ == skip) FileError.IoError("fault") else null
                            }
                            val saved = SafeSave(faulty, refOf(journal)).save(refOf(target), BytesSource(bytes))
                            if (saved is SaveResult.Failed) failures++
                            val count = pageTwoCount(engine, target, "atomic=$atomic $op #$skip: $saved")
                            if (saved is SaveResult.Saved) {
                                assertEquals(1, count, "saved, so the new highlight is there")
                            } else {
                                assertTrue(count in 0..1, "old or new version after $op #$skip")
                            }
                        }
                    }
                }
                assertTrue(failures > 0, "the faults stopped some saves")
                target.writeBytes(AnnotatedPdf.bytes)
                assertIs<SaveResult.Saved>(SafeSave(files, refOf(journal)).save(refOf(target), BytesSource(bytes)))
                assertEquals(1, pageTwoCount(engine, target, "clean save"))
            } finally {
                dir.deleteRecursively()
            }
        }

    /**
     * One save path for both kinds of change (P4.6 + P4.7): a filled field and a new highlight on the corpus form go
     * into the same file, incremental and whole; the widgets never show in the annotation list.
     */
    @Test
    fun aFilledFormAndAnAnnotationSaveTogether() =
        withEngine { engine ->
            for (incremental in listOf(true, false)) {
                val doc = engine.open(files, refOf(File(corpus, FORM))).value("open $FORM")
                val filling = assertIs<PdfFormFilling>(doc)
                val fields = filling.form().value("form").fields
                val name = fields.first { it.name == "name" }
                filling.setText(name.id, "Ayşe Yılmaz").value("fill")
                val highlight = PdfAnnotationDraft(PdfAnnotationKind.Highlight, YELLOW, boxes = listOf(FORM_BOX))
                doc.annotating().addAnnotation(0, highlight).value("annotate")
                val bytes = doc.saved(incremental)
                doc.close()
                val reopened = engine.openBytes(bytes).value("reopen incremental=$incremental")
                val form = assertIs<PdfFormFilling>(reopened).form().value("form again")
                assertEquals("Ayşe Yılmaz", form.fields.first { it.name == "name" }.value, "incremental=$incremental")
                val list = reopened.list(0, "list again")
                assertEquals(listOf(PdfAnnotationKind.Highlight), list.map { it.kind }, "incremental=$incremental")
                reopened.close()
            }
        }

    /** Opens [file] (it must open) and counts the annotations of page 2. */
    private suspend fun pageTwoCount(
        engine: PdfEngine,
        file: File,
        what: String,
    ): Int {
        val doc = engine.open(files, refOf(file)).value("reopen $what")
        try {
            return doc.list(1, what).size
        } finally {
            doc.close()
        }
    }

    private class BytesSource(
        private val bytes: PdfBytes,
    ) : SaveSource {
        override suspend fun writeTo(sink: ByteSink) = bytes.writeTo(sink)
    }

    private companion object {
        const val FORM = "form-fields.pdf"
        val FORM_BOX = PdfRect(72.0, 300.0, 300.0, 320.0)
        const val TOLERANCE = 0.6
        const val PAGE_W = 595
        const val PAGE_H = 842
        const val WHITE = 0xFFFFFFFF.toInt()
        const val LINK_INDEX = 4
        const val SOUND_INDEX = 5
        const val FAULT_POSITIONS = 3
        const val CHANNEL_TOLERANCE = 2
        const val YELLOW = 0xFFFFD400.toInt()
        const val BLUE = 0xFF1E88E5.toInt()
        const val AMBER_PDF = 0xFFFFCC00.toInt()
        const val RED = 0xFFE53935.toInt()
        const val GREEN = 0xFF43A047.toInt()
        const val AMBER = 0xFFFFC107.toInt()
        const val PURPLE = 0xFF8E24AA.toInt()

        fun <T> PdfResult<T>.value(what: String): T =
            when (this) {
                is PdfResult.Success -> value
                is PdfResult.Failure -> fail("$what: expected success, got $error")
            }

        /** Pixels that are not white inside [area] (page points at 1 px per point). */
        fun ink(
            bitmap: PdfBitmap,
            area: PdfRect,
        ): Int {
            val columns = span(area.left, area.right, bitmap.width)
            val rows = span(area.top, area.bottom, bitmap.height)
            return rows.sumOf { y -> columns.count { x -> bitmap.pixel(x, y) != WHITE } }
        }

        fun span(
            from: Double,
            to: Double,
            size: Int,
        ): IntRange = from.toInt().coerceIn(0, size - 1)..to.toInt().coerceIn(0, size - 1)

        @Suppress("MagicNumber") // channels of 0xAARRGGBB
        fun assertColor(
            expected: Int,
            actual: Int?,
            what: String,
        ) {
            assertNotNull(actual, "$what: no colour")
            val near =
                (0..24 step 8).all { shift ->
                    abs((expected shr shift and 0xFF) - (actual shr shift and 0xFF)) <= CHANNEL_TOLERANCE
                }
            assertTrue(near, "$what: ${actual.toUInt().toString(16)}, expected ${expected.toUInt().toString(16)}")
        }

        fun assertNear(
            expected: PdfRect,
            actual: PdfRect,
            what: String,
        ) = assertTrue(
            abs(expected.left - actual.left) <= TOLERANCE && abs(expected.top - actual.top) <= TOLERANCE &&
                abs(expected.right - actual.right) <= TOLERANCE && abs(expected.bottom - actual.bottom) <= TOLERANCE,
            "$what: $actual, expected $expected",
        )

        fun assertPoints(
            expected: List<List<PdfPoint>>,
            actual: List<List<PdfPoint>>,
            what: String,
        ) {
            assertEquals(expected.map { it.size }, actual.map { it.size }, "$what: point counts")
            expected.flatten().zip(actual.flatten()).forEach { (want, got) ->
                val near = abs(want.x - got.x) <= TOLERANCE && abs(want.y - got.y) <= TOLERANCE
                assertTrue(near, "$what: $got, expected $want")
            }
        }

        fun assertContains(
            text: String,
            expected: String,
        ) = assertTrue(text.contains(expected), "expected \"$expected\" in the file")
    }
}
