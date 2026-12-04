/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.faioffice.engines.pdf.PdfForm
import org.faioffice.engines.pdf.PdfFormField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The viewer's form state (P4.7) over [FakeFormDocument]: taps, edits, tab order, choices, reset, redraws. */
class PdfFormStateTest {
    private val redrawn = mutableListOf<Set<Int>>()

    private suspend fun TestScope.state(): Pair<PdfFormState, FakeFormDocument> {
        val doc = FakeFormDocument()
        val state = PdfFormState(doc, this) { redrawn += it }
        state.load()
        return state to doc
    }

    private fun PdfFormState.named(
        name: String,
        widget: Int = 0,
    ): PdfFormField = form.fields.filter { it.name == name }[widget]

    @Test
    fun buttonsChangeOnATap() =
        runTest {
            val (state, _) = state()
            state.tap(state.named("agree"))
            advanceUntilIdle()
            assertTrue(state.named("agree").checked)
            assertEquals(listOf(setOf(0)), redrawn)
            state.tap(state.named("size", 2))
            advanceUntilIdle()
            assertEquals(listOf(false, false, true), (0..2).map { state.named("size", it).checked })
            assertNull(state.focused, "a button takes no edit")
            assertTrue(state.form.changed)
        }

    @Test
    fun textIsWrittenWhenTheEditEnds() =
        runTest {
            val (state, doc) = state()
            state.tap(state.named("name"))
            assertEquals(state.named("name").id, state.focused)
            state.edit("Ayşe Yılmaz")
            advanceUntilIdle()
            assertEquals("", state.named("name").value, "not written while typing")
            state.moveFocus()
            advanceUntilIdle()
            assertEquals("Ayşe Yılmaz", state.named("name").value)
            assertEquals(state.named("code").id, state.focused)
            assertEquals(listOf("text name"), doc.changes)
            // Leaving without a change writes nothing.
            state.focus(null)
            advanceUntilIdle()
            assertEquals(listOf("text name"), doc.changes)
        }

    @Test
    fun typingKeepsTheMaximumLengthAndOneLine() =
        runTest {
            val (state, _) = state()
            state.focus(state.named("code"))
            state.edit("123456789")
            assertEquals("12345", state.draft)
            state.focus(state.named("name"))
            state.edit("two\nlines")
            assertEquals("twolines", state.draft)
            state.focus(state.named("notes"))
            state.edit("two\nlines")
            assertEquals("two\nlines", state.draft)
            state.cancelEdit()
            advanceUntilIdle()
            assertEquals("", state.named("notes").value, "Esc drops the draft")
        }

    @Test
    fun tabOrderPassesOverReadOnlyFields() =
        runTest {
            val (state, _) = state()
            state.focus(state.named("langs"))
            state.moveFocus()
            assertEquals(state.named("total").id, state.focused)
            state.moveFocus()
            assertEquals(state.named("name").id, state.focused, "wraps round")
            state.moveFocus(backwards = true)
            assertEquals(state.named("total").id, state.focused)
        }

    @Test
    fun aComboBoxClosesOnAChoiceAListStaysOpen() =
        runTest {
            val (state, _) = state()
            state.tap(state.named("city"))
            state.choose(setOf(2))
            advanceUntilIdle()
            assertNull(state.focused)
            assertEquals("İzmir", state.named("city").value)
            state.tap(state.named("langs"))
            state.choose(setOf(1, 3))
            advanceUntilIdle()
            assertEquals(state.named("langs").id, state.focused)
            assertEquals(listOf(false, true, false, true), state.named("langs").options.map { it.selected })
        }

    @Test
    fun resetAndTheRequiredWarning() =
        runTest {
            val (state, _) = state()
            state.tap(state.named("agree"))
            state.requiredWarning = state.form.missingRequired
            assertEquals(listOf("name"), state.requiredWarning)
            state.focus(state.named("name"))
            state.edit("Ada")
            state.focus(null)
            advanceUntilIdle()
            assertNull(state.requiredWarning, "filled: the warning goes")
            state.reset()
            advanceUntilIdle()
            assertFalse(state.form.changed)
            assertEquals("", state.named("name").value)
        }

    @Test
    fun aTapFindsTheFieldUnderIt() =
        runTest {
            val (state, _) = state()
            assertEquals("name", state.fieldAt(PdfPagePoint(0, 210.0, 90.0))?.name)
            assertNull(state.fieldAt(PdfPagePoint(0, 210.0, 420.0)), "read-only")
            assertNull(state.fieldAt(PdfPagePoint(0, 20.0, 90.0)))
        }

    @Test
    fun changedPagesAreThoseWithADifferentField() {
        val before = PdfForm(FakeFormDocument.sampleFields(), hasJavaScript = false, changed = false)
        val after = before.copy(fields = before.fields.map { if (it.name == "code") it.copy(value = "1") else it })
        assertEquals(setOf(0), PdfFormState.changedPages(before, after))
        assertEquals(emptySet(), PdfFormState.changedPages(before, before))
    }
}
