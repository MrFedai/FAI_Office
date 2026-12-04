/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.PathFileAccess
import java.io.File

/**
 * The corpus contract (P4.2) on the Android host JVM: the Android build of the engine code and Android's
 * [PathFileAccess], over the desktop build of the bridge (the host is a desktop machine). The arm64 bridge itself
 * runs in androidApp's device test.
 */
class AndroidHostPdfCorpusTest : PdfCorpusContract() {
    override val files: FileAccess = PathFileAccess()

    override fun refOf(file: File): FileRef = PathFileAccess.refOf(file.toPath())
}
