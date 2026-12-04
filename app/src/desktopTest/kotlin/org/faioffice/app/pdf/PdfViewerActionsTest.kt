/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.ui.input.key.Key
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfOutlineItem
import org.faioffice.engines.pdf.PdfRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P4.4b: go to page input, link and outline targets, the viewer's keys. */
class PdfViewerActionsTest {
    @Test
    fun goToPageAcceptsOnlyPagesOfTheDocument() {
        assertEquals(PageInput.Valid(0), parsePageInput("1", 148))
        assertEquals(PageInput.Valid(147), parsePageInput(" 148 ", 148))
        assertEquals(PageInput.Valid(41), parsePageInput("42", 148))
        for (bad in listOf("", "  ", "0", "149", "-3", "+3", "4.5", "12a", "abc", "99999999999999999999")) {
            assertEquals(PageInput.Invalid, parsePageInput(bad, 148), "'$bad' is not a page")
        }
        assertEquals(PageInput.Invalid, parsePageInput("2", 1), "one page: only 1")
    }

    @Test
    fun internalLinksJumpAndExternalOnesAsk() {
        assertEquals(LinkTarget.Page(4), linkTarget(4, null, 10))
        assertEquals(LinkTarget.Page(4), linkTarget(4, "https://example.org", 10), "a page wins over an address")
        assertNull(linkTarget(10, null, 10), "a page outside the document leads nowhere")
        assertNull(linkTarget(-1, null, 10))
        assertEquals(LinkTarget.External("https://example.org/a b"), linkTarget(null, " https://example.org/a b ", 10))
        assertEquals(LinkTarget.External("HTTP://EXAMPLE.ORG"), linkTarget(null, "HTTP://EXAMPLE.ORG", 10))
        assertEquals(LinkTarget.External("mailto:ayse@example.org"), linkTarget(null, "mailto:ayse@example.org", 10))
        for (blocked in listOf("file:///etc/passwd", "javascript:alert(1)", "intent://x", "relative/path", "", null)) {
            assertNull(linkTarget(null, blocked, 10), "'$blocked' is not opened")
        }
    }

    @Test
    fun theLinkUnderAPointIsTheLastDrawn() {
        val under = PdfLink(PdfRect(10.0, 10.0, 100.0, 40.0), 2, null)
        val over = PdfLink(PdfRect(50.0, 20.0, 80.0, 30.0), null, "https://example.org")
        val links = listOf(under, over)
        assertEquals(over, links.at(PdfPagePoint(0, 60.0, 25.0)))
        assertEquals(under, links.at(PdfPagePoint(0, 20.0, 25.0)))
        assertNull(links.at(PdfPagePoint(0, 200.0, 25.0)))
        assertEquals(LinkTarget.Page(2), under.target(5))
        assertEquals(LinkTarget.External("https://example.org"), over.target(5))
    }

    @Test
    fun outlineFlattensInReadingOrder() {
        val tree =
            listOf(
                PdfOutlineItem("1 Giriş", 0, null, listOf(PdfOutlineItem("1.1 Kurulum", 2, null))),
                PdfOutlineItem("2 Kullanım", 5, null, listOf(PdfOutlineItem("Web", null, "https://example.org"))),
            )
        val rows = tree.flatten()
        assertEquals(listOf("1 Giriş", "1.1 Kurulum", "2 Kullanım", "Web"), rows.map { it.item.title })
        assertEquals(listOf(0, 1, 0, 1), rows.map { it.depth })
        assertEquals(LinkTarget.Page(2), rows[1].item.target(10))
        assertEquals(LinkTarget.External("https://example.org"), rows[3].item.target(10))
    }

    @Test
    fun viewerKeysLeaveZoomAndBackKeysAlone() {
        assertEquals(ViewerKey.PageDown, viewerKeyFor(Key.PageDown, ctrl = false, alt = false, shift = false))
        assertEquals(ViewerKey.PageUp, viewerKeyFor(Key.PageUp, ctrl = false, alt = false, shift = false))
        assertEquals(ViewerKey.FirstPage, viewerKeyFor(Key.MoveHome, ctrl = false, alt = false, shift = false))
        assertEquals(ViewerKey.LastPage, viewerKeyFor(Key.MoveEnd, ctrl = false, alt = false, shift = false))
        assertEquals(ViewerKey.FirstPage, viewerKeyFor(Key.MoveHome, ctrl = true, alt = false, shift = false))
        assertEquals(ViewerKey.LastPage, viewerKeyFor(Key.MoveEnd, ctrl = true, alt = false, shift = false))
        assertEquals(ViewerKey.GoToPage, viewerKeyFor(Key.G, ctrl = true, alt = false, shift = false))
        assertEquals(ViewerKey.Search, viewerKeyFor(Key.F, ctrl = true, alt = false, shift = false))
        assertNull(viewerKeyFor(Key.G, ctrl = false, alt = false, shift = false), "plain G types nothing here")
        assertNull(viewerKeyFor(Key.F, ctrl = false, alt = false, shift = false))
        // P4.5: Ctrl + C copies the selection, Ctrl + A selects the page; plain C and A type nothing here.
        assertEquals(ViewerKey.Copy, viewerKeyFor(Key.C, ctrl = true, alt = false, shift = false))
        assertEquals(ViewerKey.SelectAll, viewerKeyFor(Key.A, ctrl = true, alt = false, shift = false))
        assertNull(viewerKeyFor(Key.C, ctrl = false, alt = false, shift = false))
        assertNull(viewerKeyFor(Key.A, ctrl = false, alt = false, shift = false))
        assertNull(viewerKeyFor(Key.PageDown, ctrl = true, alt = false, shift = false), "Ctrl+PageDown is not a page")
        // The canvas's zoom keys and the shell's back keys pass through.
        for (zoom in listOf(Key.Equals, Key.Plus, Key.Minus, Key.Zero, Key.One, Key.Two, Key.NumPadAdd)) {
            assertNull(viewerKeyFor(zoom, ctrl = true, alt = false, shift = false), "$zoom stays a zoom key")
        }
        assertNull(viewerKeyFor(Key.DirectionLeft, ctrl = false, alt = true, shift = false), "Alt+Left is back")
        assertNull(viewerKeyFor(Key.Escape, ctrl = false, alt = false, shift = false), "Esc is back")
        assertNull(viewerKeyFor(Key.PageDown, ctrl = false, alt = false, shift = true), "Shift chords are left alone")
    }
}
