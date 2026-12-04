/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * AcroForm filling (PHASE4_PLAN P4.7), on a document whose [PdfMetadata.formType] is [PdfFormType.AcroForm]: read
 * the fields, change their values through PDFium's form layer (which writes each field's appearance anew, so the
 * rendered page shows the value), and put back the values the document had when it was opened or last saved
 * ([resetForm]). JavaScript of the form is never run. Every call runs on the engine thread; each change answers the
 * whole form as it is afterwards. A read-only field, a value of the wrong kind or an unknown field is
 * [PdfError.InvalidArgument]; a document without a fillable form answers an empty [PdfForm].
 */
interface PdfFormFilling {
    suspend fun form(): PdfResult<PdfForm>

    /** Text of a text field or editable combo box: cut to the field's maximum length, one line unless multi-line. */
    suspend fun setText(
        id: PdfFieldId,
        text: String,
    ): PdfResult<PdfForm>

    /** Checks or clears a check box; [checked] true on a radio button chooses it (the others of its group clear). */
    suspend fun setChecked(
        id: PdfFieldId,
        checked: Boolean,
    ): PdfResult<PdfForm>

    /** Chooses the options at [indices]: exactly one of a combo box; of a list box one, none, or several if multi. */
    suspend fun selectOptions(
        id: PdfFieldId,
        indices: Set<Int>,
    ): PdfResult<PdfForm>

    /** Puts every field back as it was when the document was opened or last saved. */
    suspend fun resetForm(): PdfResult<PdfForm>
}

/** A widget of a form field: page [pageIndex] and its position in the page's annotation list. */
data class PdfFieldId(
    val pageIndex: Int,
    val annotIndex: Int,
)

enum class PdfFieldType {
    Text,
    CheckBox,
    RadioButton,
    ComboBox,
    ListBox,
    PushButton,
    Signature,
    Unknown,
}

data class PdfFieldOption(
    val label: String,
    val selected: Boolean,
)

/**
 * One widget of a form field. Widgets of one field (the buttons of a radio group) share [name]. [rect] is in page
 * points from the top left of the shown page, like [PdfLink.rect]. [value] is the field's value (the chosen export
 * value for buttons, line breaks as `\n`); [checked] the state of this widget; [exportValue] what checking it sets.
 * [maxLength] is 0 when the field has no limit.
 */
data class PdfFormField(
    val id: PdfFieldId,
    val name: String,
    val type: PdfFieldType,
    val rect: PdfRect,
    val value: String,
    val checked: Boolean = false,
    val exportValue: String = "",
    val options: List<PdfFieldOption> = emptyList(),
    val readOnly: Boolean = false,
    val required: Boolean = false,
    val multiline: Boolean = false,
    val password: Boolean = false,
    val multiSelect: Boolean = false,
    val editable: Boolean = false,
    val maxLength: Int = 0,
    val hasJavaScript: Boolean = false,
) {
    /** The viewer can change it: a fillable type and not read-only. */
    val fillable: Boolean get() = !readOnly && type in FILLABLE

    /** Has a value for the "required" check: text, a chosen option, or this button checked. */
    val filled: Boolean
        get() =
            when (type) {
                PdfFieldType.CheckBox, PdfFieldType.RadioButton -> checked
                PdfFieldType.ListBox -> options.any { it.selected }
                else -> value.isNotBlank()
            }

    private companion object {
        val FILLABLE =
            setOf(
                PdfFieldType.Text,
                PdfFieldType.CheckBox,
                PdfFieldType.RadioButton,
                PdfFieldType.ComboBox,
                PdfFieldType.ListBox,
            )
    }
}

/**
 * The form of a document: its widgets in tab order (pages in order, each page's annotation order), whether it holds
 * JavaScript (which is never run; the viewer says so once), and whether any value differs from the document as it
 * was opened or last saved ([changed]).
 */
data class PdfForm(
    val fields: List<PdfFormField>,
    val hasJavaScript: Boolean,
    val changed: Boolean,
) {
    /** Names of required fields without a value (a radio group counts once), in tab order. */
    val missingRequired: List<String>
        get() =
            fields
                .filter { it.required }
                .groupBy { it.name }
                .filterValues { widgets -> widgets.none { it.filled } }
                .keys
                .toList()

    /**
     * The fillable field after [from] in tab order (before it when [backwards]), wrapping round and passing over
     * fields that cannot be filled; the first (last) fillable field when [from] is null or unknown; null when nothing
     * can be filled.
     */
    fun next(
        from: PdfFieldId?,
        backwards: Boolean = false,
    ): PdfFormField? {
        val step = if (backwards) -1 else 1
        val at = fields.indexOfFirst { it.id == from }
        val start =
            when {
                at >= 0 -> at
                backwards -> 0
                else -> -1
            }
        return (1..fields.size).map { fields[(start + it * step).mod(fields.size)] }.firstOrNull { it.fillable }
    }

    fun field(id: PdfFieldId): PdfFormField? = fields.firstOrNull { it.id == id }

    companion object {
        val EMPTY = PdfForm(emptyList(), hasJavaScript = false, changed = false)
    }
}
