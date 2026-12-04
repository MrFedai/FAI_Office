/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfPagePick
import org.faioffice.engines.pdf.PdfPageSize

/**
 * One page of the page grid (P4.9): page [page] of source [source] (0: the document in the viewer, then the inserted
 * files in the order they came), turned [turns] quarter turns clockwise on top of its own rotation. [id] stays with
 * the page through moves (list keys, selection).
 */
data class GridPage(
    val id: Long,
    val source: Int,
    val page: Int,
    val turns: Int = 0,
) {
    /** Whether the page shows on its side compared with its source page. */
    val sideways: Boolean get() = turns % 2 != 0
}

/** A document whose pages the grid holds: its shown page sizes and its file [name] (labels, accessible names). */
class PdfPageSource(
    val document: PdfDocument,
    val sizes: List<PdfPageSize>,
    val name: String,
)

/**
 * The page list of the page grid and its undo history (PHASE4_PLAN P4.9). Every operation changes only this list:
 * the documents stay as they are, a new PDF is written from [picks] (engine [org.faioffice.engines.pdf.PdfEditor]).
 * Each operation is one undo step, a drag included ([startDrag] … [dragTo] … [endDrag]); [markSaved] after a save
 * empties the history ("undo until saved"). Selection is by page [GridPage.id]; [cursor] is the keyboard position.
 */
@Stable
class PdfPageEdits(
    first: PdfPageSource,
) {
    private val sourceList = mutableListOf(first)
    private var nextId = 0L

    val sources: List<PdfPageSource> get() = sourceList

    var pages: List<GridPage> by mutableStateOf(List(first.sizes.size) { GridPage(nextId++, 0, it) })
        private set

    var selection: Set<Long> by mutableStateOf(emptySet())
        private set

    /** Keyboard position in [pages]. */
    var cursor: Int by mutableIntStateOf(0)
        private set

    private var history: List<List<GridPage>> by mutableStateOf(emptyList())

    /** Whether a step can be undone (and so whether the pages differ from the file or the last save). */
    val canUndo: Boolean get() = history.isNotEmpty()

    /** Pages in the grid that are changed and not saved: the user is asked before they are thrown away. */
    val changed: Boolean get() = canUndo

    private var dragStart: List<GridPage>? = null

    val selectedPages: List<GridPage> get() = pages.filter { it.id in selection }

    /** The engine's picks for [list] (the whole grid by default). */
    fun picks(list: List<GridPage> = pages): List<PdfPagePick> =
        list.map { PdfPagePick(sourceList[it.source].document, it.page, it.turns) }

    fun sizeOf(page: GridPage): PdfPageSize {
        val size = sourceList[page.source].sizes[page.page]
        return if (page.sideways) PdfPageSize(size.heightPt, size.widthPt) else size
    }

    fun toggle(id: Long) {
        selection = if (id in selection) selection - id else selection + id
        pages.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { cursor = it }
    }

    fun selectAll() {
        selection = pages.mapTo(HashSet()) { it.id }
    }

    fun clearSelection() {
        selection = emptySet()
    }

    /** Moves the keyboard position to [index] (kept inside the list). */
    fun moveCursor(index: Int) {
        cursor = index.coerceIn(0, pages.size - 1)
    }

    /** Space on the keyboard position: selects or unselects that page. */
    fun toggleAtCursor() {
        pages.getOrNull(cursor)?.let { toggle(it.id) }
    }

    /** Turns the selected pages by [turns] quarter turns clockwise (negative: anticlockwise). */
    fun rotateSelected(turns: Int) {
        if (selection.isEmpty()) return
        change(pages.map { if (it.id in selection) it.copy(turns = (it.turns + turns).mod(QUARTER_TURNS)) else it })
    }

    /** Whether the selection can go: a PDF keeps at least one page. */
    val canDelete: Boolean get() = selection.isNotEmpty() && selection.size < pages.size

    fun deleteSelected() {
        if (!canDelete) return
        change(pages.filter { it.id !in selection })
        selection = emptySet()
        cursor = cursor.coerceIn(0, pages.size - 1)
    }

    /**
     * Moves the selected pages, as one block in their order, by [delta] places (the keyboard: Ctrl + arrows); the
     * block stops at the ends.
     */
    fun moveSelected(delta: Int) {
        if (selection.isEmpty() || delta == 0) return
        val selected = selectedPages
        val rest = pages.filter { it.id !in selection }
        val firstAt = pages.indexOfFirst { it.id in selection }
        val target = (firstAt + delta).coerceIn(0, rest.size)
        val moved = rest.take(target) + selected + rest.drop(target)
        if (moved == pages) return
        change(moved)
        cursor = target
    }

    /** A drag starts: the list before it is the one undo step of the whole drag. */
    fun startDrag() {
        dragStart = pages
    }

    /** During a drag: the page at [from] now sits at [to] (no undo step of its own). */
    fun dragTo(
        from: Int,
        to: Int,
    ) {
        if (from == to || from !in pages.indices || to !in pages.indices) return
        val list = pages.toMutableList()
        list.add(to, list.removeAt(from))
        pages = list
        cursor = to
    }

    /** The drag ended (or was cancelled): one undo step when the order changed. */
    fun endDrag() {
        val before = dragStart ?: return
        dragStart = null
        if (before != pages) history = history + listOf(before)
    }

    /** Moves the page at [from] to [to] in one step (tests, accessibility actions). */
    fun move(
        from: Int,
        to: Int,
    ) {
        startDrag()
        dragTo(from, to)
        endDrag()
    }

    /** Adds a document; its pages join with [insert]. Returns its source number. */
    fun addSource(source: PdfPageSource): Int {
        sourceList += source
        return sourceList.size - 1
    }

    /**
     * Inserts every page of [sourceNumbers], file after file in that order, at [at] (the merge); the inserted pages
     * become the selection.
     */
    fun insert(
        sourceNumbers: List<Int>,
        at: Int,
    ) {
        val added =
            sourceNumbers.flatMap { number -> List(sourceList[number].sizes.size) { GridPage(nextId++, number, it) } }
        if (added.isEmpty()) return
        val position = at.coerceIn(0, pages.size)
        change(pages.take(position) + added + pages.drop(position))
        selection = added.mapTo(HashSet()) { it.id }
        cursor = position
    }

    /** Where inserted files go: after the last selected page, at the end when nothing is selected. */
    val insertPosition: Int
        get() = pages.indexOfLast { it.id in selection }.let { if (it < 0) pages.size else it + 1 }

    fun undo() {
        val previous = history.lastOrNull() ?: return
        history = history.dropLast(1)
        pages = previous
        selection = selection.filterTo(HashSet()) { id -> previous.any { it.id == id } }
        cursor = cursor.coerceIn(0, pages.size - 1)
    }

    /** The grid was saved as a new file: what is shown now is kept, the history starts again. */
    fun markSaved() {
        history = emptyList()
    }

    private fun change(next: List<GridPage>) {
        if (next == pages) return
        history = (history + listOf(pages)).takeLast(MAX_UNDO)
        pages = next
    }

    private companion object {
        const val QUARTER_TURNS = 4
        const val MAX_UNDO = 100
    }
}

/**
 * Pages of each new file of a split, as 0-based ranges over [pageCount] pages: [parseSplitRanges] reads "1-3, 4-8, 9"
 * (1-based, inclusive, commas or semicolons between, "-" or "–" inside), [splitEvery] cuts every n pages.
 */
fun parseSplitRanges(
    text: String,
    pageCount: Int,
): List<IntRange>? {
    val parts = text.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    return parts.map { part ->
        val bounds = part.split('-', '–').map { it.trim() }
        val first = bounds.first().toIntOrNull() ?: return null
        val last = if (bounds.size == 2) bounds[1].toIntOrNull() ?: return null else first
        if (bounds.size > 2 || first < 1 || last > pageCount || first > last) return null
        first - 1 until last
    }
}

/** Every [n] pages a new file; null when [n] is not a page count of the document. */
fun splitEvery(
    n: Int,
    pageCount: Int,
): List<IntRange>? =
    if (n !in 1..pageCount) {
        null
    } else {
        (0 until pageCount step n).map { it until minOf(it + n, pageCount) }
    }

/** File names of new PDFs from [stem]: `stem.pdf` for one, `stem-1.pdf` … `stem-k.pdf` for several. */
fun pdfNames(
    stem: String,
    count: Int,
): List<String> = if (count == 1) listOf("$stem.pdf") else List(count) { "$stem-${it + 1}.pdf" }

/** What a key does in the page grid (desktop keys, DESIGN.md "Page grid"). */
enum class GridKey {
    Left,
    Right,
    Up,
    Down,
    First,
    Last,
    Toggle,
    MoveLeft,
    MoveRight,
    MoveUp,
    MoveDown,
    Delete,
    Undo,
    SelectAll,
    RotateRight,
    RotateLeft,
}

/**
 * The grid's keys: arrows, Home and End move the keyboard position, Space selects there, Ctrl + arrows move the
 * selected pages, Delete / Backspace delete them, Ctrl+Z undoes, Ctrl+A selects all, Ctrl+R turns right and
 * Ctrl+Shift+R left. Null for any other key (Esc and the back keys stay with the shell).
 */
fun gridKeyFor(
    key: Key,
    ctrl: Boolean,
    shift: Boolean,
): GridKey? =
    when (key) {
        Key.DirectionLeft -> if (ctrl) GridKey.MoveLeft else GridKey.Left
        Key.DirectionRight -> if (ctrl) GridKey.MoveRight else GridKey.Right
        Key.DirectionUp -> if (ctrl) GridKey.MoveUp else GridKey.Up
        Key.DirectionDown -> if (ctrl) GridKey.MoveDown else GridKey.Down
        Key.MoveHome -> GridKey.First
        Key.MoveEnd -> GridKey.Last
        Key.Spacebar -> GridKey.Toggle
        Key.Delete, Key.Backspace -> GridKey.Delete
        Key.Z -> if (ctrl && !shift) GridKey.Undo else null
        Key.A -> if (ctrl) GridKey.SelectAll else null
        Key.R -> rotateKey(ctrl, shift)
        else -> null
    }

private fun rotateKey(
    ctrl: Boolean,
    shift: Boolean,
): GridKey? =
    when {
        !ctrl -> null
        shift -> GridKey.RotateLeft
        else -> GridKey.RotateRight
    }

/** Applies [key] to [edits]; [columns] is the grid's row length (Up / Down). */
fun PdfPageEdits.apply(
    key: GridKey,
    columns: Int,
) {
    val row = columns.coerceAtLeast(1)
    when (key) {
        GridKey.Left -> moveCursor(cursor - 1)
        GridKey.Right -> moveCursor(cursor + 1)
        GridKey.Up -> moveCursor(cursor - row)
        GridKey.Down -> moveCursor(cursor + row)
        GridKey.First -> moveCursor(0)
        GridKey.Last -> moveCursor(pages.size - 1)
        GridKey.Toggle -> toggleAtCursor()
        GridKey.MoveLeft -> moveSelected(-1)
        GridKey.MoveRight -> moveSelected(1)
        GridKey.MoveUp -> moveSelected(-row)
        GridKey.MoveDown -> moveSelected(row)
        GridKey.Delete -> deleteSelected()
        GridKey.Undo -> undo()
        GridKey.SelectAll -> selectAll()
        GridKey.RotateRight -> rotateSelected(1)
        GridKey.RotateLeft -> rotateSelected(-1)
    }
}

/** The name of [name] without a final ".pdf" (any case), for the names of new files. */
fun pdfStem(name: String): String = if (name.endsWith(".pdf", ignoreCase = true)) name.dropLast(PDF_EXT) else name

private const val PDF_EXT = 4
