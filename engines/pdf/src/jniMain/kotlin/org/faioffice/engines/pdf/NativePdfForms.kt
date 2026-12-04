/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/** The pages of an open document as its form needs them; engine thread only. */
internal interface FormPages {
    /** The document's bridge handle (0 once closed). */
    val document: Long
    val pageCount: Int

    /** The loaded page (announced to the form layer), 0 when it cannot be loaded. */
    fun page(index: Int): Long

    fun geometry(page: Long): PageGeometry
}

/**
 * The AcroForm of one [NativePdfDocument] (P4.7) over its form fill environment [handle] ([PdfiumNative.formInit]).
 * Engine thread only. Every change goes through PDFium's form layer, which writes the field's appearance anew; the
 * values when the form was first read (or last saved) are the [baseline] that [reset] restores and that tells
 * whether the form [PdfForm.changed].
 */
@Suppress("TooManyFunctions") // one function per form call and its helpers
internal class NativeForm(
    val handle: Long,
) {
    private var baseline: Map<PdfFieldId, FieldState>? = null

    /** Pages that hold widgets, found by the first read; later reads load only these. */
    private var fieldPages: List<Int>? = null
    private var documentScripts = -1

    fun read(pages: FormPages): PdfResult<PdfForm> {
        val fields = fields(pages)
        val base = baseline ?: fields.associate { it.id to it.state() }.also { baseline = it }
        if (documentScripts < 0) documentScripts = PdfiumNative.documentScripts(pages.document)
        val changed = fields.any { field -> base[field.id].let { it != null && it != field.state() } }
        return PdfResult.Success(PdfForm(fields, documentScripts > 0 || fields.any { it.hasJavaScript }, changed))
    }

    fun setText(
        pages: FormPages,
        id: PdfFieldId,
        text: String,
    ): PdfResult<PdfForm> =
        change(pages, id) { page, field ->
            if (field.type == PdfFieldType.Text || (field.type == PdfFieldType.ComboBox && field.editable)) {
                write(page, id, fitted(field, text))
            } else {
                PdfError.InvalidArgument("${field.name} takes no text")
            }
        }

    fun setChecked(
        pages: FormPages,
        id: PdfFieldId,
        checked: Boolean,
    ): PdfResult<PdfForm> =
        change(pages, id) { page, field ->
            when {
                field.type == PdfFieldType.CheckBox -> if (field.checked != checked) click(page, id) else null
                field.type != PdfFieldType.RadioButton -> PdfError.InvalidArgument("${field.name} is not a button")
                !checked -> PdfError.InvalidArgument("a radio button clears when another of its group is chosen")
                else -> if (field.checked) null else click(page, id)
            }
        }

    fun selectOptions(
        pages: FormPages,
        id: PdfFieldId,
        indices: Set<Int>,
    ): PdfResult<PdfForm> = change(pages, id) { page, field -> select(page, field, indices) }

    /** Puts back every fillable field that differs from the [baseline]; radio buttons last, so a group ends chosen. */
    fun reset(pages: FormPages): PdfResult<PdfForm> {
        val current = read(pages)
        val base = baseline
        if (current !is PdfResult.Success || base == null) return current
        val differing =
            current.value.fields
                .filter { it.fillable && base[it.id].let { want -> want != null && want != it.state() } }
                .sortedBy { it.type == PdfFieldType.RadioButton }
        for (field in differing) {
            val page = pages.page(field.id.pageIndex)
            if (page == 0L) return PdfResult.Failure(PdfError.PageNotFound)
            // Read again: restoring one widget may have restored another of the same field.
            val now = field(page, field.id.pageIndex, field.id.annotIndex, pages.geometry(page)) ?: continue
            restore(page, now, base.getValue(field.id))?.let { return PdfResult.Failure(it) }
        }
        return read(pages)
    }

    /** After a save: the values now in the document are the new baseline. */
    fun saved(pages: FormPages) {
        baseline = null
        read(pages)
    }

    private fun restore(
        page: Long,
        field: PdfFormField,
        want: FieldState,
    ): PdfError? {
        if (field.state() == want) return null
        val chosen =
            want.selected.indices
                .filter { want.selected[it] }
                .toSet()
        return when (field.type) {
            PdfFieldType.Text -> {
                write(page, field.id, want.value)
            }

            PdfFieldType.ComboBox -> {
                when {
                    chosen.isNotEmpty() -> select(page, field, chosen)
                    field.editable -> write(page, field.id, want.value)
                    else -> null
                }
            }

            PdfFieldType.ListBox -> {
                select(page, field, chosen)
            }

            PdfFieldType.CheckBox -> {
                click(page, field.id)
            }

            PdfFieldType.RadioButton -> {
                if (want.checked && !field.checked) click(page, field.id) else null
            }

            else -> {
                null
            }
        }
    }

    /** Checks that [id] is a fillable field, applies [edit] and answers the form afterwards. */
    private inline fun change(
        pages: FormPages,
        id: PdfFieldId,
        edit: (page: Long, field: PdfFormField) -> PdfError?,
    ): PdfResult<PdfForm> {
        if (baseline == null) read(pages)
        val page = if (id.pageIndex in 0 until pages.pageCount) pages.page(id.pageIndex) else 0L
        val field = if (page == 0L) null else field(page, id.pageIndex, id.annotIndex, pages.geometry(page))
        val error =
            when {
                field == null -> PdfError.InvalidArgument("no form field at $id")
                !field.fillable -> PdfError.InvalidArgument("${field.name} cannot be filled in")
                else -> edit(page, field)
            }
        return if (error != null) PdfResult.Failure(error) else read(pages)
    }

    private fun write(
        page: Long,
        id: PdfFieldId,
        text: String,
    ): PdfError? = error(PdfiumNative.formSetText(handle, page, id.annotIndex, text.toByteArray(Charsets.UTF_16LE)))

    private fun click(
        page: Long,
        id: PdfFieldId,
    ): PdfError? = error(PdfiumNative.formClick(handle, page, id.annotIndex))

    private fun select(
        page: Long,
        field: PdfFormField,
        indices: Set<Int>,
    ): PdfError? {
        val count = field.options.size
        val index = field.id.annotIndex

        fun choose(
            option: Int,
            selected: Boolean,
        ) = error(PdfiumNative.formSelectOption(handle, page, index, option, selected))

        return when {
            indices.any { it !in 0 until count } -> {
                PdfError.InvalidArgument("option outside 0 until $count")
            }

            field.type == PdfFieldType.ComboBox -> {
                if (indices.size == 1) choose(indices.first(), true) else PdfError.InvalidArgument("one option")
            }

            field.type != PdfFieldType.ListBox -> {
                PdfError.InvalidArgument("${field.name} has no options")
            }

            !field.multiSelect && indices.size > 1 -> {
                PdfError.InvalidArgument("${field.name} takes one option")
            }

            else -> {
                // Clear first, so a single-choice list never holds two.
                val clear = field.options.indices.filter { field.options[it].selected && it !in indices }
                val add = indices.filter { !field.options[it].selected }
                clear.firstNotNullOfOrNull { choose(it, false) } ?: add.firstNotNullOfOrNull { choose(it, true) }
            }
        }
    }

    private fun fields(pages: FormPages): List<PdfFormField> {
        val out = ArrayList<PdfFormField>()
        val withFields = ArrayList<Int>()
        for (pageIndex in fieldPages ?: (0 until pages.pageCount)) {
            val page = pages.page(pageIndex)
            if (page == 0L) continue
            val geometry = pages.geometry(page)
            val before = out.size
            val count = PdfiumNative.annotCount(page).coerceIn(0, MAX_ANNOTS)
            for (i in 0 until count) field(page, pageIndex, i, geometry)?.let(out::add)
            if (out.size > before) withFields += pageIndex
        }
        if (fieldPages == null) fieldPages = withFields
        return out
    }

    /** Widget [index] of a loaded page, null when it is no widget, is hidden or belongs to no known field type. */
    @Suppress("MagicNumber") // the bridge's array layout, see PdfiumNative.formField
    private fun field(
        page: Long,
        pageIndex: Int,
        index: Int,
        geometry: PageGeometry,
    ): PdfFormField? {
        val info = DoubleArray(INFO_FIELDS)
        if (!PdfiumNative.formField(handle, page, index, info)) return null
        val type = typeOf(info[0].toInt())
        if (info[9].toInt() and (ANNOT_HIDDEN or ANNOT_NO_VIEW) != 0 || type == PdfFieldType.Unknown) return null
        val flags = info[1].toInt()

        fun text(
            what: Int,
            option: Int = 0,
        ) = PdfiumNative.utf16(PdfiumNative.formFieldText(handle, page, index, what, option)).orEmpty()

        val options =
            (0 until info[8].toInt().coerceIn(0, MAX_OPTIONS)).map { option ->
                val selected = PdfiumNative.formOptionSelected(handle, page, index, option)
                PdfFieldOption(text(PdfiumNative.TEXT_OPTION, option), selected)
            }
        val box = geometry.rect(info[2], info[3], info[4], info[5])
        val button = type == PdfFieldType.CheckBox || type == PdfFieldType.RadioButton
        return PdfFormField(
            id = PdfFieldId(pageIndex, index),
            name = text(PdfiumNative.TEXT_NAME),
            type = type,
            rect = PdfRect(box[0], box[1], box[2], box[3]),
            value = lines(text(PdfiumNative.TEXT_VALUE)),
            checked = info[6] != 0.0,
            exportValue = if (button) text(PdfiumNative.TEXT_EXPORT) else "",
            options = options,
            readOnly = flags and FF_READ_ONLY != 0,
            required = flags and FF_REQUIRED != 0,
            multiline = type == PdfFieldType.Text && flags and FF_MULTILINE != 0,
            password = type == PdfFieldType.Text && flags and FF_PASSWORD != 0,
            multiSelect = type == PdfFieldType.ListBox && flags and FF_MULTI_SELECT != 0,
            editable = type == PdfFieldType.ComboBox && flags and FF_EDIT != 0,
            maxLength = if (type == PdfFieldType.Text) info[7].toInt().coerceAtLeast(0) else 0,
            hasJavaScript = info[10] > 0.0,
        )
    }

    /** What decides "changed" and what [reset] restores. */
    private data class FieldState(
        val value: String,
        val checked: Boolean,
        val selected: List<Boolean>,
    )

    private fun PdfFormField.state() = FieldState(value, checked, options.map { it.selected })

    private fun error(code: Int): PdfError? = if (code == 0) null else PdfiumNative.error(code)

    companion object {
        private const val INFO_FIELDS = 11
        private const val MAX_ANNOTS = 10_000
        private const val MAX_OPTIONS = 10_000

        // Field flags (/Ff, PDF 32000 12.7.3.1, 12.7.4.3, 12.7.4.4).
        private const val FF_READ_ONLY = 1
        private const val FF_REQUIRED = 1 shl 1
        private const val FF_MULTILINE = 1 shl 12
        private const val FF_PASSWORD = 1 shl 13
        private const val FF_EDIT = 1 shl 18
        private const val FF_MULTI_SELECT = 1 shl 21

        // Annotation flags (/F): not shown.
        private const val ANNOT_HIDDEN = 1 shl 1
        private const val ANNOT_NO_VIEW = 1 shl 5

        private val TYPES =
            listOf(
                PdfFieldType.Unknown,
                PdfFieldType.PushButton,
                PdfFieldType.CheckBox,
                PdfFieldType.RadioButton,
                PdfFieldType.ComboBox,
                PdfFieldType.ListBox,
                PdfFieldType.Text,
                PdfFieldType.Signature,
            )

        /** FPDF_FORMFIELD_* of fpdf_formfill.h. */
        fun typeOf(code: Int): PdfFieldType = TYPES.getOrElse(code) { PdfFieldType.Unknown }

        /** Line breaks as `\n` (PDFium writes `\r`). */
        fun lines(value: String): String = value.replace("\r\n", "\n").replace('\r', '\n')

        /** [text] as the field takes it: one line unless multi-line, at most its maximum length in characters. */
        fun fitted(
            field: PdfFormField,
            text: String,
        ): String {
            val shaped = if (field.multiline) lines(text) else text.replace(LINE_BREAKS, " ")
            val max = field.maxLength
            return if (max <= 0 || shaped.codePointCount(0, shaped.length) <= max) {
                shaped
            } else {
                shaped.substring(0, shaped.offsetByCodePoints(0, max))
            }
        }

        private val LINE_BREAKS = Regex("\r\n|[\r\n]")
    }
}
