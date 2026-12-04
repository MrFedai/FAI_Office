/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.shell

import androidx.compose.runtime.saveable.SaverScope
import org.faioffice.core.files.FileRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Back stack: forward, back, Home at the root hands back to the system. */
class ShellNavigatorTest {
    @Test
    fun startsAtHomeAndRootBackGoesToSystem() {
        val nav = ShellNavigator()
        assertEquals(Destination.Home, nav.current)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back(), "back at Home must be left to the system")
        assertEquals(Destination.Home, nav.current)
    }

    @Test
    fun forwardThenBack() {
        val nav = ShellNavigator()
        nav.navigate(Destination.Documents)
        nav.navigate(Destination.Pdf)
        assertEquals(listOf(Destination.Home, Destination.Documents, Destination.Pdf), nav.entries)
        assertTrue(nav.back())
        assertEquals(Destination.Documents, nav.current)
        assertTrue(nav.back())
        assertEquals(Destination.Home, nav.current)
        assertFalse(nav.back())
    }

    @Test
    fun eachDestinationOnceAndHomeClears() {
        val nav = ShellNavigator()
        nav.navigate(Destination.Documents)
        nav.navigate(Destination.Archive)
        nav.navigate(Destination.Documents)
        nav.navigate(Destination.Documents)
        assertEquals(listOf(Destination.Home, Destination.Archive, Destination.Documents), nav.entries)
        nav.navigate(Destination.Home)
        assertEquals(listOf(Destination.Home), nav.entries)
    }

    @Test
    fun viewerThenItsInformationPageThenBack() {
        val nav = ShellNavigator()
        nav.navigate(Destination.Pdf)
        val ref = FileRef(FileRef.Kind.Path, "/belgeler/kılavuz.pdf")
        nav.openFile(ref, FileView.Pdf)
        assertEquals(FileView.Pdf, nav.fileView)
        nav.showInfo()
        assertEquals(FileView.Info, nav.fileView)
        assertTrue(nav.back())
        assertEquals(FileView.Pdf, nav.fileView, "back from the information page returns to the viewer")
        assertEquals(ref, nav.openedFile)
        assertTrue(nav.back())
        assertNull(nav.openedFile, "back from the viewer closes the file")
        assertEquals(Destination.Pdf, nav.current)
    }

    @Test
    fun viewerFallsBackToTheInformationPage() {
        val nav = ShellNavigator()
        nav.openFile(FileRef(FileRef.Kind.Path, "/a.pdf"), FileView.Pdf)
        nav.replaceView(FileView.Info)
        assertEquals(FileView.Info, nav.fileView)
        assertTrue(nav.back())
        assertNull(nav.openedFile, "the replaced viewer is not under the information page")
    }

    @Test
    fun savedStateKeepsTheOpenFileAndItsViews() {
        val nav = ShellNavigator()
        nav.navigate(Destination.RecentFiles)
        val ref = FileRef(FileRef.Kind.Path, "/belgeler/rapor.pdf")
        nav.openFile(ref, FileView.Pdf)
        nav.showInfo()
        val saved = with(ShellNavigator.Saver) { SaverScope { true }.save(nav) }
        val restored = ShellNavigator.Saver.restore(checkNotNull(saved))
        assertNotNull(restored)
        assertEquals(listOf(Destination.Home, Destination.RecentFiles), restored.entries)
        assertEquals(ref, restored.openedFile)
        assertEquals(FileView.Info, restored.fileView)
        restored.back()
        assertEquals(FileView.Pdf, restored.fileView)

        val plain = ShellNavigator()
        val plainSaved = with(ShellNavigator.Saver) { SaverScope { true }.save(plain) }
        val none = ShellNavigator.Saver.restore(checkNotNull(plainSaved))
        assertNull(none?.openedFile)
        assertEquals(FileView.Info, none?.fileView)
    }

    @Test
    fun phoneTabs() {
        assertEquals(5, Destination.PhoneTabs.size)
        assertEquals(Destination.Home, Destination.Archive.phoneTab)
        assertEquals(Destination.Pdf, Destination.Pdf.phoneTab)
        assertEquals(null, Destination.Settings.phoneTab)
        // Every destination is reachable on the phone: bottom bar, Home tiles or the top bar (Settings).
        val reachable = Destination.PhoneTabs + Destination.HomeTiles + Destination.Settings
        assertEquals(Destination.entries.toSet(), reachable.toSet())
    }
}
