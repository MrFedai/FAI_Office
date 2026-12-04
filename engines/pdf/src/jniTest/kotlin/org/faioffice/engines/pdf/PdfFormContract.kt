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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Form filling contract (PHASE4_PLAN P4.7) over corpus/pdf/form-fields.pdf, on the desktop JVM and the Android host
 * JVM like [PdfEditContract]: every field type is filled, saved (whole and incremental, and through the safe-save
 * layer to a file), reopened and read back; MaxLen, read-only, required, radio groups, reset, tab order, and
 * JavaScript that never runs.
 */
abstract class PdfFormContract {
    abstract val files: FileAccess

    abstract fun refOf(file: File): FileRef

    private val corpus = File(System.getProperty("fai.corpus.pdf") ?: "../../corpus/pdf")
    private val required = System.getProperty("fai.pdfium.required") == "true"

    private fun withForm(block: suspend (PdfEngine, PdfDocument) -> Unit) =
        runTest {
            val loaded = TestLibraries.load()
            if (loaded != null) {
                check(!required) { "PDFium required here but not loadable: $loaded" }
                return@runTest
            }
            val engine = NativePdfEngine { TestLibraries.load() }
            try {
                val doc = engine.open(files, refOf(File(corpus, FORM))).value("open $FORM")
                block(engine, doc)
                doc.close()
            } finally {
                engine.close()
            }
        }

    private val PdfDocument.filling: PdfFormFilling get() = this as? PdfFormFilling ?: fail("no form filling")

    private suspend fun PdfDocument.form(): PdfForm = filling.form().value("form")

    private fun PdfForm.named(
        name: String,
        widget: Int = 0,
    ): PdfFormField = fields.filter { it.name == name }.getOrNull(widget) ?: fail("no field $name #$widget")

    /** The values the filled form must hold, here and after every save and reopen. */
    private fun assertFilled(form: PdfForm) {
        assertEquals("Ayşe Yılmaz", form.named("name").value)
        assertEquals("ABCDE", form.named("code").value, "MaxLen 5")
        assertEquals("first line\nsecond line", form.named("notes").value)
        assertTrue(form.named("agree").checked)
        assertEquals(listOf(false, false, true), (0..2).map { form.named("size", it).checked })
        assertEquals("L", form.named("size").value)
        assertEquals("Izmir", form.named("city").value)
        assertEquals(listOf(false, true, false, true), form.named("langs").options.map { it.selected })
        assertEquals("FAI-001", form.named("ref").value)
        assertEquals("42", form.named("total").value)
        assertEquals("Signed", form.named("signoff").value)
        assertEquals(emptyList(), form.missingRequired)
    }

    private suspend fun fill(doc: PdfDocument): PdfForm {
        val filling = doc.filling
        val form = doc.form()
        filling.setText(form.named("name").id, "Ayşe Yılmaz").value("name")
        filling.setText(form.named("code").id, "ABCDEFG").value("code")
        filling.setText(form.named("notes").id, "first line\nsecond line").value("notes")
        filling.setChecked(form.named("agree").id, true).value("agree")
        filling.setChecked(form.named("size", 2).id, true).value("size L")
        filling.selectOptions(form.named("city").id, setOf(2)).value("city")
        filling.selectOptions(form.named("langs").id, setOf(1, 3)).value("langs")
        filling.setText(form.named("total").id, "42").value("total")
        return filling.setText(form.named("signoff").id, "Signed").value("signoff")
    }

    @Test
    fun readsEveryFieldType() =
        withForm { _, doc ->
            assertEquals(PdfFormType.AcroForm, doc.metadata().value("metadata").formType)
            val form = doc.form()
            val names = form.fields.map { it.name }
            assertEquals(TAB_ORDER, names)
            val types = form.fields.associate { it.name to it.type }
            assertEquals(PdfFieldType.Text, types["name"])
            assertEquals(PdfFieldType.CheckBox, types["agree"])
            assertEquals(PdfFieldType.RadioButton, types["size"])
            assertEquals(PdfFieldType.ComboBox, types["city"])
            assertEquals(PdfFieldType.ListBox, types["langs"])
            val name = form.named("name")
            assertTrue(name.required)
            assertEquals(PdfRect(200.0, 82.0, 450.0, 102.0), name.rect)
            assertEquals(1, form.named("signoff").id.pageIndex)
            assertEquals(5, form.named("code").maxLength)
            assertTrue(form.named("notes").multiline)
            assertTrue(form.named("ref").readOnly)
            assertFalse(form.named("ref").fillable)
            assertEquals("FAI-001", form.named("ref").value)
            assertEquals(listOf("S", "M", "L"), (0..2).map { form.named("size", it).exportValue })
            assertEquals("M", form.named("size").value)
            assertTrue(form.named("size", 1).checked)
            assertEquals(listOf("Ankara", "Istanbul", "Izmir"), form.named("city").options.map { it.label })
            assertEquals("Ankara", form.named("city").value)
            assertTrue(form.named("langs").multiSelect)
            assertEquals(4, form.named("langs").options.size)
            assertTrue(form.named("total").hasJavaScript)
            assertTrue(form.hasJavaScript)
            assertFalse(form.changed)
            assertEquals(listOf("name"), form.missingRequired)
        }

    @Test
    fun fillsEveryFieldTypeSavesAndReadsBack() =
        withForm { engine, doc ->
            val filled = fill(doc)
            assertFilled(filled)
            assertTrue(filled.changed)
            val savable = doc as? PdfSavable ?: fail("not savable")
            val whole = savable.save(incremental = false).value("save")
            assertFalse(doc.form().changed, "saved values are the new baseline")
            // Kept for the manual check in another PDF reader (P4.7 "Done when").
            File(
                "build/form-check",
            ).apply { mkdirs() }.resolve("form-fields-filled.pdf").writeBytes(whole.toByteArray())
            val reopened = engine.openBytes(whole.toByteArray()).value("reopen")
            assertFilled(reopened.form())
            assertFalse(reopened.form().changed)
            reopened.close()
        }

    @Test
    fun savesIncrementallyOnTopOfTheOriginal() =
        withForm { engine, doc ->
            fill(doc)
            val bytes = (doc as PdfSavable).save(incremental = true).value("save").toByteArray()
            val original = File(corpus, FORM).readBytes()
            assertTrue(bytes.size > original.size)
            assertTrue(bytes.copyOf(original.size).contentEquals(original), "an incremental update keeps the original")
            val reopened = engine.openBytes(bytes).value("reopen")
            assertFilled(reopened.form())
            reopened.close()
        }

    @Test
    fun savesSafelyToAFileAndReopensIt() =
        withForm { engine, doc ->
            fill(doc)
            val bytes = (doc as PdfSavable).save(incremental = false).value("save")
            val dir = Files.createTempDirectory("fai-pdf-form").toFile()
            try {
                val journal = File(dir, "journal").apply { mkdirs() }
                val target = File(dir, "Doldurulmuş form.pdf")
                val saved =
                    SafeSave(files, refOf(journal)).saveAsCopy(
                        refOf(target),
                        object : SaveSource {
                            override suspend fun writeTo(sink: ByteSink) = bytes.writeTo(sink)
                        },
                    )
                assertIs<SaveResult.Saved>(saved)
                val reopened = engine.open(files, refOf(target)).value("reopen from file")
                assertFilled(reopened.form())
                reopened.close()
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun keepsTheMaximumLengthAndOneLine() =
        withForm { _, doc ->
            val form = doc.form()
            val after = doc.filling.setText(form.named("code").id, "123456789").value("code")
            assertEquals("12345", after.named("code").value)
            val name = doc.filling.setText(form.named("name").id, "two\nlines").value("name")
            assertEquals("two lines", name.named("name").value)
        }

    @Test
    fun readOnlyFieldsStayAsTheyAre() =
        withForm { _, doc ->
            val ref = doc.form().named("ref")
            assertIs<PdfError.InvalidArgument>(doc.filling.setText(ref.id, "changed").errorOrNull())
            assertEquals("FAI-001", doc.form().named("ref").value)
            assertFalse(doc.form().changed)
        }

    @Test
    fun aRadioGroupHoldsOneChoice() =
        withForm { _, doc ->
            val form = doc.form()
            val small = doc.filling.setChecked(form.named("size", 0).id, true).value("size S")
            assertEquals(listOf(true, false, false), (0..2).map { small.named("size", it).checked })
            assertEquals("S", small.named("size").value)
            assertIs<PdfError.InvalidArgument>(doc.filling.setChecked(form.named("size", 0).id, false).errorOrNull())
            val large = doc.filling.setChecked(form.named("size", 2).id, true).value("size L")
            assertEquals(listOf(false, false, true), (0..2).map { large.named("size", it).checked })
        }

    @Test
    fun choiceFieldsTakeValidOptionsOnly() =
        withForm { _, doc ->
            val form = doc.form()
            val filling = doc.filling
            assertIs<PdfError.InvalidArgument>(filling.selectOptions(form.named("city").id, setOf(0, 1)).errorOrNull())
            assertIs<PdfError.InvalidArgument>(filling.selectOptions(form.named("langs").id, setOf(9)).errorOrNull())
            assertIs<PdfError.InvalidArgument>(filling.setText(form.named("agree").id, "x").errorOrNull())
            val cleared = filling.selectOptions(form.named("langs").id, setOf(0, 2)).value("langs")
            assertEquals(listOf(true, false, true, false), cleared.named("langs").options.map { it.selected })
            val one = doc.filling.selectOptions(form.named("langs").id, setOf(3)).value("langs")
            assertEquals(listOf(false, false, false, true), one.named("langs").options.map { it.selected })
        }

    @Test
    fun resetPutsBackTheValuesAsOpenedOrSaved() =
        withForm { _, doc ->
            val opened = doc.form()
            fill(doc)
            val reset = doc.filling.resetForm().value("reset")
            assertEquals(opened.fields, reset.fields)
            assertFalse(reset.changed)
            // After a save, reset goes back to the saved values.
            fill(doc)
            (doc as PdfSavable).save(incremental = false).value("save")
            val changed = doc.filling.setText(opened.named("name").id, "Someone else").value("name")
            assertTrue(changed.changed)
            assertFilled(doc.filling.resetForm().value("reset after save"))
        }

    @Test
    fun tabOrderFollowsPagesAndSkipsReadOnlyFields() =
        withForm { _, doc ->
            val form = doc.form()
            val forward = generateSequence(form.next(null)) { form.next(it.id) }.take(form.fields.size).toList()
            val expected = TAB_ORDER.filter { it != "ref" }
            assertEquals(expected, forward.take(expected.size).map { it.name })
            assertEquals("name", form.next(form.named("signoff").id)?.name, "wraps round")
            assertEquals("signoff", form.next(form.named("name").id, backwards = true)?.name)
            assertEquals("total", form.next(form.named("langs").id)?.name, "the read-only field is skipped")
        }

    @Test
    fun javaScriptIsNeverRun() =
        withForm { _, doc ->
            val form = doc.form()
            assertTrue(form.hasJavaScript)
            // Its keystroke script would refuse every change, its calculate script would write 999.
            val after = doc.filling.setText(form.named("total").id, "42").value("total")
            assertEquals("42", after.named("total").value)
            val later = doc.filling.setText(form.named("name").id, "Ada").value("name")
            assertEquals("42", later.named("total").value)
        }

    @Test
    fun theRenderedPageShowsAValueAfterItChanges() =
        withForm { engine, doc ->
            val field = doc.form().named("name")
            val before = darkPixels(doc, field.rect)
            doc.filling.setText(field.id, "WWWWWWWWWW").value("name")
            val after = darkPixels(doc, field.rect)
            assertTrue(after > before + MIN_INK, "field ink before $before, after $after")
            val saved = (doc as PdfSavable).save(incremental = false).value("save")
            val reopened = engine.openBytes(saved.toByteArray()).value("reopen")
            val reread = darkPixels(reopened, field.rect)
            assertTrue(reread > before + MIN_INK, "saved appearance: field ink $reread")
            reopened.close()
        }

    @Test
    fun documentsWithoutAFormAnswerAnEmptyOne() =
        withForm { engine, _ ->
            val plain = engine.open(files, refOf(File(corpus, "one-page.pdf"))).value("open")
            val filling = plain as? PdfFormFilling ?: fail("no form filling")
            assertEquals(PdfForm.EMPTY, filling.form().value("form"))
            assertIs<PdfError.InvalidArgument>(filling.setText(PdfFieldId(0, 0), "x").errorOrNull())
            plain.close()
            assertEquals(PdfError.Closed, filling.form().errorOrNull())
        }

    /** Dark pixels inside [rect] (less its border) rendered at [SCALE] pixels per point. */
    private suspend fun darkPixels(
        doc: PdfDocument,
        rect: PdfRect,
    ): Int {
        val region =
            PdfRegion(
                ((rect.left + INSET) * SCALE).toInt(),
                ((rect.top + INSET) * SCALE).toInt(),
                ((rect.width - 2 * INSET) * SCALE).toInt(),
                ((rect.height - 2 * INSET) * SCALE).toInt(),
            )
        val bitmap = doc.renderRegion(0, SCALE, region).value("render")
        return bitmap.argb.count { luminance(it) < DARK }
    }

    private companion object {
        const val FORM = "form-fields.pdf"
        const val SCALE = 2.0
        const val INSET = 2.0
        const val DARK = 80
        const val MIN_INK = 50

        val TAB_ORDER =
            listOf("name", "code", "notes", "agree", "size", "size", "size", "city", "langs", "ref", "total", "signoff")

        @Suppress("MagicNumber") // channel shifts and weights
        fun luminance(argb: Int): Int {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000
        }

        fun <T> PdfResult<T>.value(what: String): T =
            when (this) {
                is PdfResult.Success -> value
                is PdfResult.Failure -> fail("$what: expected success, got $error")
            }
    }
}
