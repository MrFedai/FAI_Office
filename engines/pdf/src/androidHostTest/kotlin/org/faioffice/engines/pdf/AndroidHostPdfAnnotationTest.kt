/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.PathFileAccess
import java.io.File

/** The annotation contract (P4.6) on the Android host JVM, through Android's [PathFileAccess]. */
class AndroidHostPdfAnnotationTest : PdfAnnotationContract() {
    override val files: FileAccess = PathFileAccess()

    override fun refOf(file: File): FileRef = PathFileAccess.refOf(file.toPath())
}
