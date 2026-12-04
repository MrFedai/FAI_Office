/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.files

import org.faioffice.core.files.DesktopFileAccess
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** Where the page grid's new files go after the desktop save dialog (P4.9). */
class DesktopPdfPagesTest {
    private val folder = Path.of("/tmp", "Belgeler")

    @Test
    fun oneFileGoesWhereTheDialogSaid() {
        val target = DesktopPdfPages.targets(folder.resolve("Kılavuz (düzenlenmiş).pdf"), 1).single()
        assertEquals("Kılavuz (düzenlenmiş).pdf", target.name)
        assertEquals(DesktopFileAccess.refOf(folder.resolve("Kılavuz (düzenlenmiş).pdf")), target.ref)
        // The dialog asked about an existing file of that name.
        assertEquals(true, target.overwrite)
    }

    @Test
    fun aNameWithoutExtensionGetsOneAndIsNotWrittenOverUnasked() {
        val target = DesktopPdfPages.targets(folder.resolve("Rapor"), 1).single()
        assertEquals("Rapor.pdf", target.name)
        assertEquals(false, target.overwrite)
    }

    @Test
    fun severalFilesGoBesideTheChosenNameNumbered() {
        val targets = DesktopPdfPages.targets(folder.resolve("Bölüm.PDF"), 3)
        assertEquals(listOf("Bölüm-1.pdf", "Bölüm-2.pdf", "Bölüm-3.pdf"), targets.map { it.name })
        assertEquals(DesktopFileAccess.refOf(folder.resolve("Bölüm-2.pdf")), targets[1].ref)
        assertEquals(listOf(false, false, false), targets.map { it.overwrite })
    }
}
