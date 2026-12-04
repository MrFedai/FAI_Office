/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfFieldId
import org.faioffice.engines.pdf.PdfFieldOption
import org.faioffice.engines.pdf.PdfFieldType
import org.faioffice.engines.pdf.PdfForm
import org.faioffice.engines.pdf.PdfFormField
import org.faioffice.engines.pdf.PdfFormFilling
import org.faioffice.engines.pdf.PdfFormType
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfMetadata
import org.faioffice.engines.pdf.PdfOutlineItem
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfPageText
import org.faioffice.engines.pdf.PdfRect
import org.faioffice.engines.pdf.PdfRegion
import org.faioffice.engines.pdf.PdfResult

/**
 * A one-page A4 form laid out like corpus/pdf/form-fields.pdf (P4.7), filled in memory: what the engine does with
 * PDFium (MaxLen, read-only, radio groups, reset to the opening values) on plain data. It draws grey label bars, the
 * field boxes and each value as dark ink (blocks as long as the text, a filled box or dot for a chosen button), so a
 * screenshot shows what was filled. Records every change.
 */
internal class FakeFormDocument(
    opening: List<PdfFormField> = sampleFields(),
    private val scripts: Boolean = true,
) : PdfDocument,
    PdfFormFilling {
    private val initial = opening
    var fields: List<PdfFormField> = opening
        private set
    val changes = mutableListOf<String>()

    override val pageCount: Int = 1

    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(A4)

    override suspend fun metadata(): PdfResult<PdfMetadata> =
        PdfResult.Success(PdfMetadata(null, null, null, null, null, null, null, null, "1.7", PdfFormType.AcroForm, 0))

    override suspend fun form(): PdfResult<PdfForm> = PdfResult.Success(PdfForm(fields, scripts, fields != initial))

    override suspend fun setText(
        id: PdfFieldId,
        text: String,
    ): PdfResult<PdfForm> =
        change(id, "text") { field ->
            val max = field.maxLength
            field.copy(value = if (max > 0) text.take(max) else text)
        }

    override suspend fun setChecked(
        id: PdfFieldId,
        checked: Boolean,
    ): PdfResult<PdfForm> {
        val field = fields.firstOrNull { it.id == id }
        if (field?.type == PdfFieldType.RadioButton) {
            if (!checked) return PdfResult.Failure(PdfError.InvalidArgument("radio"))
            changes += "radio ${field.name} ${field.exportValue}"
            fields =
                fields.map {
                    if (it.name != field.name) it else it.copy(checked = it.id == id, value = field.exportValue)
                }
            return form()
        }
        return change(id, "check") { it.copy(checked = checked, value = if (checked) it.exportValue else "Off") }
    }

    override suspend fun selectOptions(
        id: PdfFieldId,
        indices: Set<Int>,
    ): PdfResult<PdfForm> =
        change(id, "options") { field ->
            val options = field.options.mapIndexed { i, o -> o.copy(selected = i in indices) }
            field.copy(options = options, value = options.firstOrNull { it.selected }?.label.orEmpty())
        }

    override suspend fun resetForm(): PdfResult<PdfForm> {
        changes += "reset"
        fields = initial
        return form()
    }

    private suspend fun change(
        id: PdfFieldId,
        what: String,
        edit: (PdfFormField) -> PdfFormField,
    ): PdfResult<PdfForm> {
        val field = fields.firstOrNull { it.id == id } ?: return PdfResult.Failure(PdfError.InvalidArgument("id"))
        if (!field.fillable) return PdfResult.Failure(PdfError.InvalidArgument("read-only"))
        changes += "$what ${field.name}"
        fields = fields.map { if (it.id == id) edit(it) else it }
        return form()
    }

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
        val pixels = IntArray(region.width * region.height) { PAPER }
        val current = fields
        for (y in 0 until region.height) {
            val yPt = (region.top + y) / scale
            for (x in 0 until region.width) {
                val xPt = (region.left + x) / scale
                pixels[y * region.width + x] = colourAt(current, xPt, yPt)
            }
        }
        return PdfResult.Success(PdfBitmap(region.width, region.height, pixels))
    }

    private fun colourAt(
        current: List<PdfFormField>,
        x: Double,
        y: Double,
    ): Int {
        if (y in 40.0..56.0 && x in 72.0..330.0) return HEADING
        val field = current.firstOrNull { it.rect.contains(x, y) }
        if (field == null) {
            val label = current.firstOrNull { y in it.rect.top + 6..it.rect.top + 14 }
            return if (label != null && x in 72.0..150.0) TEXT else PAPER
        }
        val r = field.rect
        val edge = x - r.left < 1 || r.right - x < 1 || y - r.top < 1 || r.bottom - y < 1
        return when {
            edge -> LINE
            inked(field, x, y) -> INK
            else -> PAPER
        }
    }

    /** Where a value shows: a block per character on the first line(s), a box or dot for a chosen button. */
    private fun inked(
        field: PdfFormField,
        x: Double,
        y: Double,
    ): Boolean {
        val r = field.rect
        return when (field.type) {
            PdfFieldType.CheckBox, PdfFieldType.RadioButton -> {
                field.checked && x in r.left + 4..r.right - 4 && y in r.top + 4..r.bottom - 4
            }

            PdfFieldType.ListBox -> {
                val row = ((y - r.top - 3) / 13).toInt()
                val option = field.options.getOrNull(row)
                option != null && x in r.left + 4..r.left + 4 + option.label.length * 5.5 &&
                    (y - r.top - 3) % 13 in 3.0..10.0 && (option.selected || x < r.left + 12)
            }

            else -> {
                val lines = field.value.split('\n')
                val row = ((y - r.top - 4) / 14).toInt()
                val line = lines.getOrNull(row) ?: return false
                (y - r.top - 4) % 14 in 3.0..11.0 && x in r.left + 4..r.left + 4 + line.length * 5.5
            }
        }
    }

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> = PdfResult.Failure(PdfError.Closed)

    override suspend fun links(index: Int): PdfResult<List<PdfLink>> = PdfResult.Success(emptyList())

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> = PdfResult.Success(emptyList())

    override suspend fun close() = Unit

    companion object {
        const val PAPER = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFF9AA0A8.toInt()
        const val HEADING = 0xFF2F6FDE.toInt()
        const val LINE = 0xFF666666.toInt()
        const val INK = 0xFF1A1A1A.toInt()

        private fun rect(
            left: Double,
            top: Double,
            right: Double,
            bottom: Double,
        ) = PdfRect(left, top, right, bottom)

        private fun options(vararg labels: String) = labels.map { PdfFieldOption(it, false) }

        /** The fields of corpus/pdf/form-fields.pdf page 1, in tab order, as it opens. */
        fun sampleFields(): List<PdfFormField> =
            listOf(
                PdfFormField(
                    PdfFieldId(0, 0),
                    "name",
                    PdfFieldType.Text,
                    rect(200.0, 82.0, 450.0, 102.0),
                    "",
                    required = true,
                ),
                PdfFormField(
                    PdfFieldId(0, 1),
                    "code",
                    PdfFieldType.Text,
                    rect(200.0, 112.0, 300.0, 132.0),
                    "",
                    maxLength = 5,
                ),
                PdfFormField(
                    PdfFieldId(0, 2),
                    "notes",
                    PdfFieldType.Text,
                    rect(200.0, 142.0, 450.0, 212.0),
                    "",
                    multiline = true,
                ),
                PdfFormField(
                    PdfFieldId(0, 3),
                    "agree",
                    PdfFieldType.CheckBox,
                    rect(200.0, 228.0, 216.0, 244.0),
                    "Off",
                    exportValue = "Yes",
                ),
                radio(4, 200.0, "S", false),
                radio(5, 260.0, "M", true),
                radio(6, 320.0, "L", false),
                PdfFormField(
                    PdfFieldId(0, 7),
                    "city",
                    PdfFieldType.ComboBox,
                    rect(200.0, 292.0, 350.0, 312.0),
                    "Ankara",
                    options = listOf(PdfFieldOption("Ankara", true)) + options("İstanbul", "İzmir", "Eskişehir"),
                ),
                PdfFormField(
                    PdfFieldId(0, 8),
                    "langs",
                    PdfFieldType.ListBox,
                    rect(200.0, 322.0, 350.0, 402.0),
                    "",
                    options = options("English", "Deutsch", "Français", "Türkçe"),
                    multiSelect = true,
                ),
                PdfFormField(
                    PdfFieldId(0, 9),
                    "ref",
                    PdfFieldType.Text,
                    rect(200.0, 412.0, 350.0, 432.0),
                    "FAI-001",
                    readOnly = true,
                ),
                PdfFormField(
                    PdfFieldId(0, 10),
                    "total",
                    PdfFieldType.Text,
                    rect(200.0, 442.0, 350.0, 462.0),
                    "",
                    hasJavaScript = true,
                ),
            )

        private fun radio(
            index: Int,
            left: Double,
            export: String,
            checked: Boolean,
        ) = PdfFormField(
            PdfFieldId(0, index),
            "size",
            PdfFieldType.RadioButton,
            rect(left, 258.0, left + 14, 272.0),
            "M",
            checked = checked,
            exportValue = export,
        )
    }
}
