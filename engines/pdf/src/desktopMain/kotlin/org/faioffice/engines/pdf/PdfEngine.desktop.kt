/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import java.io.File

/** Desktop JVM: PDFium and the bridge from the app's resources folder (see [DesktopPdfiumLibraries]). */
actual fun createPdfEngine(): PdfEngine = NativePdfEngine { DesktopPdfiumLibraries.load() }

/** Page editing over the bridge (P4.9): it works on documents the engine opened, so the libraries are loaded. */
actual fun createPdfEditor(): PdfEditor = NativePdfEditor

/**
 * Finds and loads PDFium (`libpdfium.so` / `pdfium.dll`) and the JNI bridge (`libfaipdf.so` / `faipdf.dll`), the
 * same way on every desktop OS. The first folder holding both wins:
 * 1. the system property `fai.pdfium.dir` (tests, a developer's own PDFium),
 * 2. `compose.application.resources.dir`: the packaged app's `resources` folder and the one `:app:run` prepares
 *    (app/build.gradle.kts copies both libraries into the OS / architecture resource folder),
 * then, as a last try, the JVM's `java.library.path`. PDFium is loaded first, so the bridge finds it on systems
 * without an rpath (Windows).
 */
object DesktopPdfiumLibraries {
    const val DIR_PROPERTY: String = "fai.pdfium.dir"
    private const val RESOURCES_PROPERTY = "compose.application.resources.dir"
    private val names = listOf("pdfium", "faipdf")

    fun defaultFolders(): List<File> =
        listOfNotNull(System.getProperty(DIR_PROPERTY), System.getProperty(RESOURCES_PROPERTY)).map(::File)

    /** Null when loaded, otherwise why not; [systemPath] false skips `java.library.path`. */
    fun load(
        folders: List<File> = defaultFolders(),
        systemPath: Boolean = true,
    ): String? {
        val folder = folders.firstOrNull { dir -> names.all { File(dir, System.mapLibraryName(it)).isFile } }
        if (folder == null && !systemPath) return "PDFium library not found in ${folders.joinToString()}"
        return try {
            if (folder != null) {
                names.forEach { System.load(File(folder, System.mapLibraryName(it)).absolutePath) }
            } else {
                names.forEach { System.loadLibrary(it) }
            }
            null
        } catch (e: UnsatisfiedLinkError) {
            "PDFium library not loadable: ${e.message}"
        } catch (e: SecurityException) {
            "PDFium library not loadable: ${e.message}"
        }
    }
}
