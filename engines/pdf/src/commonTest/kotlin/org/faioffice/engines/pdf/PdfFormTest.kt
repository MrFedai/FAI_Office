/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tab order and the required check of [PdfForm] (P4.7), on every platform: plain data, no engine. */
class PdfFormTest {
    private val rect = PdfRect(0.0, 0.0, 10.0, 10.0)

    private fun field(
        page: Int,
        index: Int,
        name: String,
        type: PdfFieldType = PdfFieldType.Text,
        value: String = "",
        checked: Boolean = false,
        readOnly: Boolean = false,
        required: Boolean = false,
    ) = PdfFormField(
        id = PdfFieldId(page, index),
        name = name,
        type = type,
        rect = rect,
        value = value,
        checked = checked,
        readOnly = readOnly,
        required = required,
    )

    private val form =
        PdfForm(
            listOf(
                field(0, 0, "a", required = true),
                field(0, 1, "fixed", readOnly = true, required = true, value = "x"),
                field(0, 2, "pick", PdfFieldType.RadioButton, required = true),
                field(0, 3, "pick", PdfFieldType.RadioButton, required = true, checked = true),
                field(0, 4, "push", PdfFieldType.PushButton),
                field(1, 0, "b", PdfFieldType.CheckBox, required = true),
            ),
            hasJavaScript = false,
            changed = false,
        )

    @Test
    fun tabOrderSkipsWhatCannotBeFilledAndWraps() {
        val order = generateSequence(form.next(null)) { form.next(it.id) }.take(4).map { it.id }.toList()
        assertEquals(listOf(PdfFieldId(0, 0), PdfFieldId(0, 2), PdfFieldId(0, 3), PdfFieldId(1, 0)), order)
        assertEquals(PdfFieldId(0, 0), form.next(PdfFieldId(1, 0))?.id)
        assertEquals(PdfFieldId(1, 0), form.next(PdfFieldId(0, 0), backwards = true)?.id)
        assertEquals(PdfFieldId(0, 2), form.next(PdfFieldId(0, 1))?.id, "from a read-only field: the first")
        assertNull(PdfForm.EMPTY.next(null))
    }

    @Test
    fun requiredFieldsWithoutAValueAreNamedOnce() {
        assertEquals(listOf("a", "b"), form.missingRequired)
        val filled = form.copy(fields = form.fields.map { it.copy(value = "v", checked = true) })
        assertEquals(emptyList(), filled.missingRequired)
    }

    @Test
    fun fillableTypes() {
        assertTrue(form.fields[0].fillable)
        assertFalse(form.fields[1].fillable)
        assertFalse(form.fields[4].fillable)
        assertEquals(true, form.field(PdfFieldId(1, 0))?.fillable)
    }
}
