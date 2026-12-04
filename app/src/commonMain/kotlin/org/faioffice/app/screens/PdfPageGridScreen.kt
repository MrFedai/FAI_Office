/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.faioffice.app.pdf.GridNotice
import org.faioffice.app.pdf.GridPage
import org.faioffice.app.pdf.LocalPdfEditor
import org.faioffice.app.pdf.PdfPageEdits
import org.faioffice.app.pdf.PdfPageGridModel
import org.faioffice.app.pdf.PdfPageSource
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.pdf.TileKey
import org.faioffice.app.pdf.apply
import org.faioffice.app.pdf.gridKeyFor
import org.faioffice.app.pdf.pdfStem
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_back
import org.faioffice.app.resources.grid_count
import org.faioffice.app.resources.grid_delete
import org.faioffice.app.resources.grid_extract
import org.faioffice.app.resources.grid_hint_desktop
import org.faioffice.app.resources.grid_hint_touch
import org.faioffice.app.resources.grid_insert
import org.faioffice.app.resources.grid_more
import org.faioffice.app.resources.grid_name_edited
import org.faioffice.app.resources.grid_name_pages
import org.faioffice.app.resources.grid_no_saving
import org.faioffice.app.resources.grid_not_opened
import org.faioffice.app.resources.grid_open
import org.faioffice.app.resources.grid_page_label
import org.faioffice.app.resources.grid_pick_title
import org.faioffice.app.resources.grid_rotate_left
import org.faioffice.app.resources.grid_rotate_right
import org.faioffice.app.resources.grid_save
import org.faioffice.app.resources.grid_save_failed
import org.faioffice.app.resources.grid_save_title
import org.faioffice.app.resources.grid_saved
import org.faioffice.app.resources.grid_select_all
import org.faioffice.app.resources.grid_select_none
import org.faioffice.app.resources.grid_selected
import org.faioffice.app.resources.grid_split
import org.faioffice.app.resources.grid_undo
import org.faioffice.app.resources.grid_working
import org.faioffice.app.shell.BackLayer
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.LocalFocusRingVisible
import org.faioffice.app.shell.MenuButton
import org.faioffice.app.shell.MenuItem
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.core.files.FileResult
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfResult
import org.jetbrains.compose.resources.stringResource

/** The page grid's dialogs (P4.9). */
enum class GridDialog { Merge, Split, Discard }

/**
 * What a page grid opens with (screenshots and tests): selected grid positions, a page lifted by a drag at
 * [dragging] moved by [dragBy] cells, a dialog, files waiting in the merge dialog, the split dialog's text.
 */
data class PageGridStart(
    val selected: Set<Int> = emptySet(),
    val dragging: Int? = null,
    val dragBy: Offset = Offset.Zero,
    val dialog: GridDialog? = null,
    val insert: List<PdfPageSource> = emptyList(),
    val splitText: String? = null,
)

/** A drag in the grid: the lifted page [id], where it was grabbed inside its cell and where the pointer is. */
@Stable
private class GridDrag {
    var id: Long? by mutableStateOf(null)
    var grab: Offset = Offset.Zero
    var pointer: Offset by mutableStateOf(Offset.Zero)
}

/**
 * The page grid (PHASE4_PLAN P4.9, DESIGN.md section 6 "Page grid"): every page of the document as a thumbnail over
 * the viewer, to select, reorder (drag; keys on the desktop), turn and delete, then write as new PDFs: the whole grid
 * ("Save as new PDF"), the selected pages (extract), several files (split); pages of other PDFs join through the
 * merge dialog. Every change is a step of undo until the grid is saved; the open file never changes. Thumbnails are
 * the canvas's placeholders from its one tile cache ([PdfViewerState.gridThumbnails]). [close] leaves the grid.
 */
@Composable
internal fun PdfPageGridScreen(
    view: ViewerScope,
    canvas: PdfViewerState,
    ready: PdfViewStatus.Ready,
    close: () -> Unit,
    start: PageGridStart? = null,
) {
    val editor = LocalPdfEditor.current
    val services = view.files.services
    val model =
        remember(ready.document) {
            PdfPageGridModel(
                PdfPageEdits(PdfPageSource(ready.document, ready.pageSizes, view.name)),
                editor,
                view.files.actions.pdfPages,
                openPdf = { ref -> services?.hub?.openPdf(ref) ?: PdfResult.Failure(PdfError.NotAvailable("")) },
                nameOf = { ref ->
                    (services?.access?.info(ref) as? FileResult.Success)?.value?.name
                        ?: ref.location.substringAfterLast('/')
                },
            ).also { model -> start?.let { applyStart(model, it) } }
        }
    val edits = model.edits
    var dialog by remember { mutableStateOf(start?.dialog) }
    val scope = rememberCoroutineScope()
    val leave: () -> Unit = {
        if (edits.changed && dialog == null) dialog = GridDialog.Discard else close()
    }
    // The inserted files close with the grid, also when it leaves without the back keys (the viewer closed).
    DisposableEffect(model) {
        onDispose {
            canvas.setGridSources(emptyList())
            CoroutineScope(Dispatchers.Default).launch { model.close() }
        }
    }
    val sourceCount = edits.sources.size
    LaunchedEffect(sourceCount) { canvas.setGridSources(edits.sources.drop(1).map { it.document to it.sizes }) }
    val stem = pdfStem(view.name)
    val texts =
        GridTexts(
            edited = stringResource(Res.string.grid_name_edited, stem),
            pages = stringResource(Res.string.grid_name_pages, stem),
            stem = stem,
            saveTitle = stringResource(Res.string.grid_save_title),
            pickTitle = stringResource(Res.string.grid_pick_title),
        )
    Column(Modifier.fillMaxSize().background(FaiTheme.colors.bg)) {
        GridBar(view.layout, model, texts, leave) { dialog = it }
        GridStrip(view.layout, model) { scope.launch { model.saveAs(texts.edited, texts.saveTitle) } }
        PageGrid(view.layout, canvas, model, start, Modifier.weight(1f))
    }
    BackLayer(view.navigator) { if (dialog != null) dialog = null else leave() }
    when (dialog) {
        GridDialog.Discard -> {
            DiscardDialog(view.layout, { dialog = null }) {
                dialog = null
                close()
            }
        }

        GridDialog.Merge -> {
            MergeDialog(view.layout, model) { insert ->
                dialog = null
                if (insert) model.insert() else scope.launch { model.cancelInsert() }
            }
        }

        GridDialog.Split -> {
            SplitDialog(view.layout, edits.pages.size, start?.splitText, { dialog = null }) { ranges ->
                dialog = null
                scope.launch { model.split(ranges, texts.stem, texts.saveTitle) }
            }
        }

        null -> {
            Unit
        }
    }
    // Picked files wait in the merge dialog for their order.
    LaunchedEffect(model.pending) { if (model.pending.isNotEmpty() && dialog == null) dialog = GridDialog.Merge }
}

/** Names and dialog titles in the interface language, for the work that runs outside composition. */
private class GridTexts(
    val edited: String,
    val pages: String,
    val stem: String,
    val saveTitle: String,
    val pickTitle: String,
)

private fun applyStart(
    model: PdfPageGridModel,
    start: PageGridStart,
) {
    val pages = model.edits.pages
    start.selected.forEach { position -> pages.getOrNull(position)?.let { model.edits.toggle(it.id) } }
    if (start.insert.isNotEmpty()) model.offer(start.insert)
}

/**
 * Grid bar: `surface`, top bar height plus the status bar inset, a hairline below. Back (asks first when pages
 * changed), "Edit pages" (`pageTitle`) and the page count or "k of n selected" (`number`, `text2`), then undo, turn
 * left (not on a phone: in the menu), turn right, delete and the more menu (select all / none, insert from PDFs,
 * extract, split).
 */
@Composable
private fun GridBar(
    layout: ShellLayout,
    model: PdfPageGridModel,
    texts: GridTexts,
    leave: () -> Unit,
    open: (GridDialog) -> Unit,
) {
    val colors = FaiTheme.colors
    val edits = model.edits
    val target = layout.controlHeight
    val phone = layout == ShellLayout.Phone
    val scope = rememberCoroutineScope()
    val selected = edits.selection.size
    val idle = !model.busy
    val rotateLeft = stringResource(Res.string.grid_rotate_left)
    val rotateRight = stringResource(Res.string.grid_rotate_right)
    val selectAll = stringResource(Res.string.grid_select_all)
    val selectNone = stringResource(Res.string.grid_select_none)
    val insert = stringResource(Res.string.grid_insert)
    val extract = stringResource(Res.string.grid_extract)
    val split = stringResource(Res.string.grid_split)
    val menu =
        buildList {
            if (selected < edits.pages.size) add(MenuItem(selectAll, FaiIcons.squareCheck) { edits.selectAll() })
            if (selected > 0) add(MenuItem(selectNone, FaiIcons.x) { edits.clearSelection() })
            if (phone && selected > 0) {
                add(MenuItem(rotateLeft, FaiIcons.rotateCcw) { edits.rotateSelected(-1) })
                add(MenuItem(rotateRight, FaiIcons.rotateCw) { edits.rotateSelected(1) })
            }
            if (model.canSave && idle) {
                add(MenuItem(insert, FaiIcons.filePlus) { scope.launch { model.pickInserts(texts.pickTitle) } })
                if (selected > 0) {
                    add(
                        MenuItem(extract, FaiIcons.fileOutput) {
                            scope.launch { model.extract(texts.pages, texts.saveTitle) }
                        },
                    )
                }
                add(MenuItem(split, FaiIcons.scissors) { open(GridDialog.Split) })
            }
        }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .fillMaxWidth()
                .height(FaiSize.desktopTopBar - FaiSize.border)
                .padding(horizontal = if (phone) FaiSpace.s4 else FaiSpace.s8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
        ) {
            IconButton(FaiIcons.arrowLeft, stringResource(Res.string.action_back), target, onClick = leave)
            val count = edits.pages.size.toString()
            val status =
                if (selected > 0) {
                    stringResource(Res.string.grid_selected, selected.toString(), count)
                } else {
                    stringResource(Res.string.grid_count, count)
                }
            val title: @Composable () -> Unit = {
                BasicText(
                    stringResource(Res.string.grid_open),
                    style = FaiTheme.type.pageTitle.copy(color = colors.text),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val tally: @Composable () -> Unit = {
                BasicText(
                    status,
                    style = (if (phone) FaiTheme.type.numberSmall else FaiTheme.type.number).copy(color = colors.text2),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // A phone has no room beside the buttons: the count goes under the title.
            if (phone) {
                Column(Modifier.weight(1f).padding(start = FaiSpace.s4)) {
                    title()
                    tally()
                }
            } else {
                Row(
                    Modifier.weight(1f).padding(start = FaiSpace.s4),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
                ) {
                    title()
                    tally()
                }
            }
            val some = selected > 0 && idle
            IconButton(FaiIcons.undo, stringResource(Res.string.grid_undo), target, enabled = edits.canUndo && idle) {
                edits.undo()
            }
            // A phone keeps both turns in the menu: the title "Edit pages" needs the room (TR is longer).
            if (!phone) {
                IconButton(FaiIcons.rotateCcw, rotateLeft, target, enabled = some) { edits.rotateSelected(-1) }
                IconButton(FaiIcons.rotateCw, rotateRight, target, enabled = some) { edits.rotateSelected(1) }
            }
            val delete = stringResource(Res.string.grid_delete)
            IconButton(FaiIcons.trash, delete, target, enabled = edits.canDelete && idle) { edits.deleteSelected() }
            MenuButton(FaiIcons.ellipsisVertical, stringResource(Res.string.grid_more), target, menu)
        }
        Hairline()
    }
}

/**
 * Strip under the bar (`surface`, hairline below): what to do (`small`, `text2`) or the last result (`circle-check`
 * in `pos` for saved files, `circle-alert` in `neg` for a failure), and the primary action "Save as new PDF" at the
 * end (disabled while a file is written or the platform cannot save).
 */
@Composable
private fun GridStrip(
    layout: ShellLayout,
    model: PdfPageGridModel,
    save: () -> Unit,
) {
    val colors = FaiTheme.colors
    val phone = layout == ShellLayout.Phone
    val notice = model.notice
    val noSaving = notice == GridNotice.NoSaving || (notice == null && !model.canSave)
    val text =
        when {
            model.busy -> stringResource(Res.string.grid_working)
            notice is GridNotice.Saved -> stringResource(Res.string.grid_saved, notice.names.joinToString())
            notice is GridNotice.NotOpened -> stringResource(Res.string.grid_not_opened, notice.names.joinToString())
            notice == GridNotice.SaveFailed -> stringResource(Res.string.grid_save_failed)
            noSaving -> stringResource(Res.string.grid_no_saving)
            phone -> stringResource(Res.string.grid_hint_touch)
            else -> stringResource(Res.string.grid_hint_desktop)
        }
    val icon =
        when {
            model.busy -> null
            notice is GridNotice.Saved -> FaiIcons.circleCheck
            notice != null || noSaving -> FaiIcons.circleAlert
            else -> null
        }
    val tint =
        when {
            notice is GridNotice.Saved -> colors.pos
            noSaving -> colors.warn
            else -> colors.neg
        }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = if (phone) FaiSpace.mobilePad else FaiSpace.pagePadX,
                    end = if (phone) FaiSpace.mobilePad else FaiSpace.pagePadX,
                    top = FaiSpace.s8,
                    bottom = FaiSpace.s8,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        ) {
            if (icon != null) FaiIcon(icon, tint, size = FaiSize.iconSmall)
            BasicText(
                text,
                style = FaiTheme.type.small.copy(color = if (icon == null) colors.text2 else colors.text),
                modifier = Modifier.weight(1f),
            )
            val enabled = model.canSave && !model.busy
            val label = stringResource(Res.string.grid_save)
            PrimaryButton(label, FaiIcons.save, layout.controlHeight, save.takeIf { enabled })
        }
        Hairline()
    }
}

/**
 * The grid: `pdfGridThumb` columns (adaptive), gap 8, page padding. One focusable region: arrows move the keyboard
 * position (ring in `primary` while keys drive the app), Space selects, Ctrl + arrows move the selected pages,
 * Delete deletes ([gridKeyFor]). A drag lifts a page (touch: after a long press) and the others make room.
 */
@Composable
private fun PageGrid(
    layout: ShellLayout,
    canvas: PdfViewerState,
    model: PdfPageGridModel,
    start: PageGridStart?,
    modifier: Modifier,
) {
    val edits = model.edits
    val grid = rememberLazyGridState()
    val drag = remember { GridDrag() }
    val focus = remember { FocusRequester() }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(grid, canvas) {
        snapshotFlow {
            val pages = edits.pages
            grid.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                pages.getOrNull(info.index)?.let { TileKey.placeholder(it.page, it.source) }
            }
        }.collect { canvas.gridThumbnails = it }
    }
    LaunchedEffect(edits.cursor) {
        val visible = grid.layoutInfo.visibleItemsInfo
        if (visible.isNotEmpty() && visible.none { it.index == edits.cursor }) grid.animateScrollToItem(edits.cursor)
    }
    // A screenshot's lifted page: placed once the grid has laid out.
    LaunchedEffect(start?.dragging) {
        val begin = start ?: return@LaunchedEffect
        val position = begin.dragging ?: return@LaunchedEffect
        val page = edits.pages.getOrNull(position) ?: return@LaunchedEffect
        val info =
            snapshotFlow { grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == position } }
                .filterNotNull()
                .first()
        val size = Offset(info.size.width.toFloat(), info.size.height.toFloat())
        drag.id = page.id
        drag.grab = Offset(size.x / 2, size.y / 2)
        drag.pointer = info.offset.toOffset() + drag.grab + Offset(size.x * begin.dragBy.x, size.y * begin.dragBy.y)
    }
    val ringVisible = focused && LocalFocusRingVisible.current
    val phone = layout == ShellLayout.Phone
    LazyVerticalGrid(
        GridCells.Adaptive(FaiSize.pdfGridThumb),
        modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .focusable(interactionSource = interaction)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || model.busy) return@onKeyEvent false
                val key = gridKeyFor(event.key, event.isCtrlPressed || event.isMetaPressed, event.isShiftPressed)
                key?.let { edits.apply(it, columnsOf(grid)) }
                key != null
            },
        state = grid,
        contentPadding = PaddingValues(if (phone) FaiSpace.mobilePad else FaiSpace.pagePadX),
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        itemsIndexed(edits.pages, key = { _, page -> page.id }) { index, page ->
            val lifted = drag.id == page.id
            val info = if (lifted) grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == page.id } else null
            val shift = info?.let { drag.pointer - drag.grab - it.offset.toOffset() } ?: Offset.Zero
            GridCell(
                canvas,
                edits,
                page,
                index,
                cursor = ringVisible && index == edits.cursor,
                lifted = lifted,
                modifier =
                    (if (lifted) Modifier.zIndex(1f) else Modifier.animateItem())
                        .graphicsLayer {
                            translationX = shift.x
                            translationY = shift.y
                        }.dragToMove(grid, drag, edits, page.id, longPress = phone),
            )
        }
    }
}

/** Items in the first visible row: the grid's row length for Up / Down. */
private fun columnsOf(grid: LazyGridState): Int {
    val visible = grid.layoutInfo.visibleItemsInfo
    val row = visible.firstOrNull()?.row ?: return 1
    return visible.count { it.row == row }
}

/** Drag to reorder: the page under the pointer makes room for the lifted one; one undo step per drag. */
private fun Modifier.dragToMove(
    grid: LazyGridState,
    drag: GridDrag,
    edits: PdfPageEdits,
    id: Long,
    longPress: Boolean,
): Modifier =
    pointerInput(id, longPress) {
        val onStart: (Offset) -> Unit = { at ->
            val info = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
            if (info != null) {
                edits.startDrag()
                drag.id = id
                drag.grab = at
                drag.pointer = info.offset.toOffset() + at
            }
        }
        val onDrag: (Offset) -> Unit = { delta ->
            if (drag.id == id) {
                drag.pointer += delta
                val visible = grid.layoutInfo.visibleItemsInfo
                val from = visible.firstOrNull { it.key == id }?.index
                val under =
                    visible.firstOrNull { item ->
                        val x = drag.pointer.x - item.offset.x
                        val y = drag.pointer.y - item.offset.y
                        x in 0f..item.size.width.toFloat() && y in 0f..item.size.height.toFloat()
                    }
                if (from != null && under != null && under.index != from) edits.dragTo(from, under.index)
            }
        }
        val onEnd: () -> Unit = {
            drag.id = null
            edits.endDrag()
        }
        if (longPress) {
            detectDragGesturesAfterLongPress(onStart, onEnd, onEnd) { change, delta ->
                change.consume()
                onDrag(delta)
            }
        } else {
            detectDragGestures(onStart, onEnd, onEnd) { change, delta ->
                change.consume()
                onDrag(delta)
            }
        }
    }

/**
 * One page: its thumbnail at the turned aspect on `surface2` with a `border` line (selected: a `primary` line of two
 * hairlines, `primarySoft` behind, a `primary` check badge), the grid position under it (`numberSmall`) and, for a
 * page of an inserted file, that file's name (`small`, `muted`, one line). A lifted page floats with the shadow.
 */
@Composable
private fun GridCell(
    canvas: PdfViewerState,
    edits: PdfPageEdits,
    page: GridPage,
    index: Int,
    cursor: Boolean,
    lifted: Boolean,
    modifier: Modifier,
) {
    val colors = FaiTheme.colors
    val selected = page.id in edits.selection
    val shape = RoundedCornerShape(FaiRadius.control)
    val source = edits.sources[page.source]
    val position = (index + 1).toString()
    val label = stringResource(Res.string.grid_page_label, position, (page.page + 1).toString(), source.name)
    val fill =
        when {
            selected -> colors.primarySoft
            lifted -> colors.surface
            else -> Color.Transparent
        }
    val ring = FaiSize.border * 2
    Column(
        modifier
            .then(if (lifted) Modifier.shadow(FaiSpace.s8, shape) else Modifier)
            .background(fill, shape)
            .then(if (cursor) Modifier.border(ring, colors.primary, shape) else Modifier)
            .focusProperties { canFocus = false }
            .clickable(remember { MutableInteractionSource() }, null, role = Role.Checkbox) { edits.toggle(page.id) }
            .semantics(mergeDescendants = true) {
                contentDescription = label
                this.selected = selected
            }.padding(FaiSpace.s6),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s4),
    ) {
        val size = edits.sizeOf(page)
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio((size.widthPt / size.heightPt).toFloat())
                .background(colors.surface2)
                .border(if (selected) ring else FaiSize.border, if (selected) colors.primary else colors.border),
        ) {
            TurnedThumbnail(canvas, page)
            if (selected) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(FaiSpace.s4)
                        .size(FaiSize.icon)
                        .background(colors.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { FaiIcon(FaiIcons.check, colors.onPrimary, size = FaiSize.iconSmall) }
            }
        }
        BasicText(
            position,
            style = FaiTheme.type.numberSmall.copy(color = if (selected) colors.primaryInk else colors.text2),
            maxLines = 1,
        )
        if (page.source != 0) {
            BasicText(
                source.name,
                style = FaiTheme.type.small.copy(color = colors.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The page's placeholder turned by its quarter turns: drawn at the source aspect, then rotated into the box. */
@Composable
private fun TurnedThumbnail(
    canvas: PdfViewerState,
    page: GridPage,
) {
    val image = canvas.thumbnail(page.page, page.source) ?: return
    BoxWithConstraints(Modifier.fillMaxSize().padding(FaiSize.border), contentAlignment = Alignment.Center) {
        val width = if (page.sideways) maxHeight else maxWidth
        val height = if (page.sideways) maxWidth else maxHeight
        Image(
            image,
            contentDescription = null,
            modifier = Modifier.requiredSize(width, height).graphicsLayer { rotationZ = QUARTER_DEGREES * page.turns },
            contentScale = ContentScale.FillBounds,
            filterQuality = FilterQuality.Low,
        )
    }
}

private const val QUARTER_DEGREES = 90f
