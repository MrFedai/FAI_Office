/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.faioffice.engines.pdf.PdfFieldId
import org.faioffice.engines.pdf.PdfFieldType
import org.faioffice.engines.pdf.PdfForm
import org.faioffice.engines.pdf.PdfFormField
import org.faioffice.engines.pdf.PdfFormFilling
import org.faioffice.engines.pdf.PdfResult

/**
 * The AcroForm of the open PDF in the viewer (PHASE4_PLAN P4.7, DESIGN.md "PDF form filling"). The engine holds the
 * values; this keeps the last [form] it answered, the field being edited ([focused]: a text field's [draft], or the
 * open option list of a combo / list box), and whether the script notice was closed. A tap on a check box or radio
 * button changes it at once; text is written when the edit ends (another field, Tab, Enter on one line, the editor
 * closed). Every change goes to the engine in order; the pages whose fields changed are drawn again ([pagesChanged]).
 */
@Stable
class PdfFormState(
    private val filling: PdfFormFilling,
    private val scope: CoroutineScope,
    private val pagesChanged: (Set<Int>) -> Unit,
) {
    var form: PdfForm by mutableStateOf(PdfForm.EMPTY)
        private set

    var focused: PdfFieldId? by mutableStateOf(null)
        private set

    /** Text of the focused text field while it is edited. */
    var draft: String by mutableStateOf("")
        private set

    /** The script notice was closed for this file. */
    var scriptsNoticeClosed: Boolean by mutableStateOf(false)

    /** Required fields without a value when a save was asked for: shown until they are filled or the dialog closes. */
    var requiredWarning: List<String>? by mutableStateOf(null)

    private val order = Mutex()

    /** Something can be filled in. */
    val fillable: Boolean get() = form.fields.any { it.fillable }

    val showScriptsNotice: Boolean get() = form.hasJavaScript && !scriptsNoticeClosed

    val focusedField: PdfFormField? get() = focused?.let(form::field)

    suspend fun load() {
        order.withLock { (filling.form() as? PdfResult.Success)?.let { form = it.value } }
    }

    /** The fillable field under [point] (page points), the topmost when fields overlap. */
    fun fieldAt(point: PdfPagePoint): PdfFormField? =
        form.fields.lastOrNull {
            it.fillable && it.id.pageIndex == point.page && it.rect.contains(point.xPt, point.yPt)
        }

    /** A tap on [field]: buttons change at once, text and choice fields take the focus. */
    fun tap(field: PdfFormField) {
        when (field.type) {
            PdfFieldType.CheckBox -> {
                focus(null)
                apply { filling.setChecked(field.id, !field.checked) }
            }

            PdfFieldType.RadioButton -> {
                focus(null)
                if (!field.checked) apply { filling.setChecked(field.id, true) }
            }

            else -> {
                focus(field)
            }
        }
    }

    /** Ends the edit in progress (its text is written) and edits [field] instead; null leaves every field. */
    fun focus(field: PdfFormField?) {
        commit()
        focused = field?.takeIf { it.fillable }?.id
        draft = field?.value.orEmpty()
    }

    /** Tab / Shift+Tab: the next (previous) fillable field in tab order; a button there takes no edit, only focus. */
    fun moveFocus(backwards: Boolean = false) {
        val next = form.next(focused, backwards) ?: return
        focus(next)
    }

    /** The edited text: kept to one line and to the field's maximum length as typed. */
    fun edit(text: String) {
        val field = focusedField ?: return
        val shaped = if (field.multiline) text else text.replace("\r", "").replace("\n", "")
        draft = if (field.maxLength > 0 && shaped.length > field.maxLength) shaped.take(field.maxLength) else shaped
    }

    /** Leaves the focused text field without writing its draft (Esc). */
    fun cancelEdit() {
        focused = null
        draft = ""
    }

    /** Chooses the options at [indices] of the focused combo or list box; a combo box closes its list. */
    fun choose(indices: Set<Int>) {
        val field = focusedField ?: return
        if (field.type == PdfFieldType.ComboBox) focused = null
        apply { filling.selectOptions(field.id, indices) }
    }

    /** Puts back the values as opened or last saved. */
    fun reset(): Job {
        focused = null
        draft = ""
        requiredWarning = null
        return apply { filling.resetForm() }
    }

    /** Writes the focused text field's draft when it changed; the write's job, null when there is nothing to write. */
    fun commit(): Job? {
        val field = focusedField ?: return null
        val text = draft
        if (field.type != PdfFieldType.Text || text == field.value) return null
        return apply { filling.setText(field.id, text) }
    }

    /** Waits for every change asked for so far (before saving). */
    suspend fun settled() = order.withLock { }

    private fun apply(change: suspend () -> PdfResult<PdfForm>): Job =
        scope.launch {
            order.withLock {
                val before = form
                val after = (change() as? PdfResult.Success)?.value ?: return@withLock
                form = after
                requiredWarning = requiredWarning?.let { after.missingRequired.ifEmpty { null } }
                val pages = changedPages(before, after)
                if (pages.isNotEmpty()) pagesChanged(pages)
            }
        }

    companion object {
        /** Pages holding a field whose value, check or options differ between [before] and [after]. */
        fun changedPages(
            before: PdfForm,
            after: PdfForm,
        ): Set<Int> {
            val old = before.fields.associateBy { it.id }
            return after.fields
                .filter { field ->
                    val was = old[field.id]
                    was == null ||
                        was.value != field.value ||
                        was.checked != field.checked ||
                        was.options != field.options
                }.mapTo(mutableSetOf()) { it.id.pageIndex }
        }
    }
}
