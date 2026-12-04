/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import org.faioffice.core.files.DesktopFileAccess
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import java.io.File

/** The annotation contract (P4.6) on the desktop JVM, through the desktop file access. */
class DesktopPdfAnnotationTest : PdfAnnotationContract() {
    override val files: FileAccess = DesktopFileAccess()

    override fun refOf(file: File): FileRef = DesktopFileAccess.refOf(file.toPath())
}
