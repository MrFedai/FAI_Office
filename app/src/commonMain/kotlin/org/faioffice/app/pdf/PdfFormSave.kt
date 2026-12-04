/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

/**
 * The form's part of the viewer's one save flow (P4.7 on P4.6's [PdfDocumentSave]; no save of its own): before Save,
 * Save as copy or the save in the closing question, the field edit in progress ends and the engine settles, so the
 * written file holds every typed value; with required fields empty the save waits for the dialog's "Save anyway"
 * ([PdfFormState.requiredWarning]).
 */
class PdfFormSave(
    private val state: PdfFormState,
) {
    /** The save waiting for "Save anyway" while the required-fields dialog shows. */
    private var pending: (suspend () -> Unit)? = null

    /** Runs [save] once the form is settled; asks first when required fields are empty, unless [anyway]. */
    suspend fun beforeSave(
        anyway: Boolean = false,
        save: suspend () -> Unit,
    ) {
        // The typed text first (its write is launched; join it so the lock below comes after it), then every change.
        state.commit()?.join()
        state.focus(null)
        state.settled()
        val missing = state.form.missingRequired
        if (missing.isNotEmpty() && !anyway) {
            pending = save
            state.requiredWarning = missing
            return
        }
        pending = null
        state.requiredWarning = null
        save()
    }

    /** "Save anyway" in the required-fields dialog: the save that waited. */
    suspend fun saveAnyway() {
        val save = pending ?: return
        beforeSave(anyway = true, save = save)
    }

    /** The dialog closed without saving. */
    fun cancel() {
        pending = null
        state.requiredWarning = null
    }
}
