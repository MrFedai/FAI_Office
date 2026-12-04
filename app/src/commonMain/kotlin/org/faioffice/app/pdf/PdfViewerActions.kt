/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.ui.input.key.Key
import org.faioffice.core.text.lowercase
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfOutlineItem

/** A point on [page] in page points from its top left corner (the space of link rectangles). */
data class PdfPagePoint(
    val page: Int,
    val xPt: Double,
    val yPt: Double,
)

/** Where a link or an outline entry leads (P4.4b). */
sealed interface LinkTarget {
    /** A page of this document: the viewer jumps there. */
    data class Page(
        val index: Int,
    ) : LinkTarget

    /** An address outside the app: the viewer asks before the platform's browser opens it. */
    data class External(
        val uri: String,
    ) : LinkTarget
}

/**
 * Schemes the viewer hands to the platform (browser, mail app). Anything else (`file:`, `javascript:`, app
 * schemes) is not opened from a PDF: a link must not run code or reach local files behind the reader's back.
 */
private val externalSchemes = setOf("http", "https", "mailto")

/** URI schemes are ASCII: folded the English way, never the Turkish dotless i. */
private const val SCHEME_LANGUAGE = "en"

/**
 * Where [pageIndex] / [uri] lead in a document of [pageCount] pages: an internal page first, then a web or mail
 * address; null for a page outside the document, a scheme the viewer does not open, or no target.
 */
fun linkTarget(
    pageIndex: Int?,
    uri: String?,
    pageCount: Int,
): LinkTarget? {
    if (pageIndex != null) return if (pageIndex in 0 until pageCount) LinkTarget.Page(pageIndex) else null
    val address = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val scheme = address.substringBefore(':', missingDelimiterValue = "").lowercase(SCHEME_LANGUAGE)
    return if (scheme in externalSchemes) LinkTarget.External(address) else null
}

fun PdfLink.target(pageCount: Int): LinkTarget? = linkTarget(pageIndex, uri, pageCount)

fun PdfOutlineItem.target(pageCount: Int): LinkTarget? = linkTarget(pageIndex, uri, pageCount)

/** The link under [point] (page points); the last one drawn wins where links overlap. */
fun List<PdfLink>.at(point: PdfPagePoint): PdfLink? = lastOrNull { it.rect.contains(point.xPt, point.yPt) }

/** One outline entry flattened for a list: its [depth] from 0 for the top level. */
data class OutlineRow(
    val item: PdfOutlineItem,
    val depth: Int,
)

/** The outline tree in reading order, every level shown. */
fun List<PdfOutlineItem>.flatten(depth: Int = 0): List<OutlineRow> =
    flatMap { item -> listOf(OutlineRow(item, depth)) + item.children.flatten(depth + 1) }

/** What the go to page field holds: a page (from 0) to show, or a value that is not a page of the document. */
sealed interface PageInput {
    data class Valid(
        val index: Int,
    ) : PageInput

    data object Invalid : PageInput
}

/** Reads the go to page field: a whole number from 1 to [pageCount] (spaces around it ignored). */
fun parsePageInput(
    text: String,
    pageCount: Int,
): PageInput {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return PageInput.Invalid
    val number = trimmed.toIntOrNull() ?: return PageInput.Invalid
    return if (number in 1..pageCount) PageInput.Valid(number - 1) else PageInput.Invalid
}

/** Desktop keys of the viewer screen (P4.4b), beside the canvas's zoom keys (Ctrl + plus / minus / 0 / 1 / 2). */
enum class ViewerKey { PageDown, PageUp, FirstPage, LastPage, GoToPage, Search, Copy, SelectAll }

/**
 * The viewer action of [key] with the modifiers held: Page Down / Page Up (a screen), Home / End and Ctrl + Home /
 * End (first / last page), Ctrl + G (go to page), Ctrl + F (search, P4.5), Ctrl + C (copy the selection) and Ctrl + A
 * (select all on the page in view). Meta stands for Ctrl (macOS). Null for anything else, the zoom keys and Alt
 * chords included, so they reach the canvas and the shell.
 */
fun viewerKeyFor(
    key: Key,
    ctrl: Boolean,
    alt: Boolean,
    shift: Boolean,
): ViewerKey? {
    if (alt || shift) return null
    return when (key) {
        Key.PageDown -> ViewerKey.PageDown.takeIf { !ctrl }
        Key.PageUp -> ViewerKey.PageUp.takeIf { !ctrl }
        Key.MoveHome -> ViewerKey.FirstPage
        Key.MoveEnd -> ViewerKey.LastPage
        Key.G -> ViewerKey.GoToPage.takeIf { ctrl }
        Key.F -> ViewerKey.Search.takeIf { ctrl }
        Key.C -> ViewerKey.Copy.takeIf { ctrl }
        Key.A -> ViewerKey.SelectAll.takeIf { ctrl }
        else -> null
    }
}
