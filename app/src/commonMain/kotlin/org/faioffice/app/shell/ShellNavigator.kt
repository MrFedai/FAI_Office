/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.faioffice.core.files.FileRef

/** How an open file is shown: its information page (P3.8) or the PDF viewer (P4.4). */
enum class FileView { Info, Pdf }

/**
 * Small state based back stack of [Destination]s, no navigation library. The first entry ([root], Home) never
 * leaves the stack: going back there returns false so the platform handles it (Android closes the app).
 * Each destination is on the stack at most once; navigating to the root clears the stack.
 *
 * Above the destinations sits at most one open file ([openedFile]) shown as [fileView]: the information page (P3.8)
 * or the PDF viewer (P4.4). The viewer may show the information page over itself ([showInfo]); back returns to the
 * viewer, then closes the file; choosing a destination closes it too. The whole state is saved with [Saver]
 * (Android: it survives process death; the page then reads the file again from its reference).
 */
@Stable
class ShellNavigator(
    val root: Destination = Destination.Home,
) {
    private val stack = mutableStateListOf(root)

    /** Destination on top of the stack, shown by the shell. */
    val current: Destination get() = stack.last()

    /** File shown over [current]; null when none is open. */
    var openedFile: FileRef? by mutableStateOf(null)
        private set

    /** Views of the open file, the one shown last (at most the viewer and its information page over it). */
    private val views = mutableStateListOf<FileView>()

    /** How [openedFile] is shown; [FileView.Info] when no file is open. */
    val fileView: FileView get() = views.lastOrNull() ?: FileView.Info

    /** The views [ref] is open in, bottom first (the viewer under its information page); empty when it is not open. */
    fun viewsOf(ref: FileRef): List<FileView> = if (openedFile == ref) views.toList() else emptyList()

    /** True when [back] has an entry to return to (an open file or a destination below the top). */
    val canGoBack: Boolean get() = openedFile != null || stack.size > 1

    /** Back stack, bottom (root) first. */
    val entries: List<Destination> get() = stack.toList()

    /** Progress 0..1 of a predictive back gesture in flight (Android); 0 when none. */
    var backProgress: Float by mutableFloatStateOf(0f)

    /** Shows [destination] (closing an open file); no-op when it is already shown. */
    fun navigate(destination: Destination) {
        closeFile()
        if (destination == current) return
        if (destination == root) {
            stack.removeRange(1, stack.size)
            return
        }
        stack.remove(destination)
        stack.add(destination)
    }

    /** Shows [ref] over the current destination as [view] (its information page unless told otherwise). */
    fun openFile(
        ref: FileRef,
        view: FileView = FileView.Info,
    ) {
        openedFile = ref
        views.clear()
        views.add(view)
    }

    /** Shows the information page of the open file over its viewer; back returns to the viewer. */
    fun showInfo() {
        if (openedFile != null && fileView != FileView.Info) views.add(FileView.Info)
    }

    /** Shows the open file as [view] in place of its current view (the viewer falling back to the information page). */
    fun replaceView(view: FileView) {
        if (openedFile == null) return
        views.removeAt(views.lastIndex)
        views.add(view)
    }

    /** Closes the open file, back to [current]. */
    fun closeFile() {
        openedFile = null
        views.clear()
    }

    /**
     * Back: the open file's previous view (its viewer under the information page), else closes the open file, else
     * returns to the previous destination; false at the root (the system handles back).
     */
    fun back(): Boolean {
        if (openedFile != null) {
            if (views.size > 1) views.removeAt(views.lastIndex) else closeFile()
            return true
        }
        if (!canGoBack) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    companion object {
        private const val VIEWS = "views:"

        /**
         * Saved form: the destination names bottom first, the open file's views ("views:Pdf,Info", bottom first),
         * then the open file's serialised reference or "".
         */
        val Saver: Saver<ShellNavigator, List<String>> =
            Saver(
                save = { nav ->
                    nav.stack.map { it.name } + (VIEWS + nav.views.joinToString(",") { it.name }) +
                        (nav.openedFile?.serialize() ?: "")
                },
                restore = { saved -> restore(saved) },
            )

        private fun restore(saved: List<String>): ShellNavigator? {
            val destinations =
                saved.dropLast(1).mapNotNull { name ->
                    Destination.entries.firstOrNull { it.name == name }
                }
            val root = destinations.firstOrNull() ?: return null
            val savedViews =
                saved
                    .firstOrNull { it.startsWith(VIEWS) }
                    ?.removePrefix(VIEWS)
                    ?.split(',')
                    ?.mapNotNull { name -> FileView.entries.firstOrNull { it.name == name } }
                    .orEmpty()
            return ShellNavigator(root).apply {
                destinations.drop(1).forEach { stack.add(it) }
                val ref = saved.lastOrNull()?.let(FileRef::parse) ?: return@apply
                openFile(ref, savedViews.firstOrNull() ?: FileView.Info)
                savedViews.drop(1).forEach { views.add(it) }
            }
        }
    }
}

/** Navigator that survives recomposition, configuration changes and (Android) process death. */
@Composable
fun rememberShellNavigator(root: Destination = Destination.Home): ShellNavigator =
    rememberSaveable(saver = ShellNavigator.Saver) { ShellNavigator(root) }
