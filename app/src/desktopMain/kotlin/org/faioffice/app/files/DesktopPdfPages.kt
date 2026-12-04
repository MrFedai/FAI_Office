/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.files

import kotlinx.coroutines.suspendCancellableCoroutine
import org.faioffice.app.pdf.PdfPageFiles
import org.faioffice.app.pdf.PdfSaveTarget
import org.faioffice.app.pdf.pdfNames
import org.faioffice.app.pdf.pdfStem
import org.faioffice.core.files.DesktopFileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.SafeSave
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Path
import kotlin.coroutines.resume

/**
 * The page grid's dialogs on the desktop (P4.9): the system save dialog (AWT, the Windows common dialog, GTK on
 * Linux) for new PDFs and the open dialog for PDFs to insert, both over the main window ([window]), and the app's
 * one [safeSave]. Several new files (split) take one dialog: the chosen name, then `-1`, `-2` … beside it.
 */
internal class DesktopPdfPages(
    override val safeSave: SafeSave,
    private val window: () -> Frame?,
) : PdfPageFiles {
    override suspend fun createPdfs(
        stem: String,
        count: Int,
        title: String,
    ): List<PdfSaveTarget>? {
        val owner = window() ?: return null
        val chosen =
            onDialogThread {
                val dialog = FileDialog(owner, title, FileDialog.SAVE).apply { file = "$stem.pdf" }
                dialog.isVisible = true
                val files = dialog.files.orEmpty()
                dialog.dispose()
                files.firstOrNull()
            } ?: return null
        return targets(chosen.toPath(), count)
    }

    override suspend fun pickPdfs(title: String): List<FileRef> {
        val owner = window() ?: return emptyList()
        return onDialogThread {
            val dialog =
                FileDialog(owner, title, FileDialog.LOAD).apply {
                    isMultipleMode = true
                    setFilenameFilter { _, name -> name.endsWith(PDF, ignoreCase = true) }
                }
            dialog.isVisible = true
            val files = dialog.files.orEmpty()
            dialog.dispose()
            files.map { DesktopFileAccess.refOf(it.toPath()) }
        }
    }

    /** Runs a modal dialog on the event thread (AWT runs its own loop meanwhile) and hands back what it gave. */
    private suspend fun <T> onDialogThread(block: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            EventQueue.invokeLater { continuation.resume(block()) }
        }

    companion object {
        private const val PDF = ".pdf"

        /**
         * Where [count] new files go after the save dialog answered [chosen]: that file for one (".pdf" added when
         * the name has none; then not over an existing file, which the dialog did not ask about), otherwise
         * `name-1.pdf` … beside it, never over an existing file.
         */
        fun targets(
            chosen: Path,
            count: Int,
        ): List<PdfSaveTarget> {
            val name = chosen.fileName.toString()
            val hasExtension = name.endsWith(PDF, ignoreCase = true)
            if (count == 1) {
                val path = if (hasExtension) chosen else chosen.resolveSibling(name + PDF)
                return listOf(PdfSaveTarget(DesktopFileAccess.refOf(path), path.fileName.toString(), hasExtension))
            }
            return pdfNames(pdfStem(name), count).map { file ->
                PdfSaveTarget(DesktopFileAccess.refOf(chosen.resolveSibling(file)), file, overwrite = false)
            }
        }
    }
}
