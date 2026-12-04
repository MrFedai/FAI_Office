/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import org.faioffice.app.pdf.OutlineRow
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_close
import org.faioffice.app.resources.viewer_outline
import org.faioffice.app.resources.viewer_outline_empty_body
import org.faioffice.app.resources.viewer_outline_empty_title
import org.faioffice.app.resources.viewer_thumb_label
import org.faioffice.app.resources.viewer_thumbnails
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.FilterChip
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.activateOnKeys
import org.faioffice.app.shell.focusRing
import org.faioffice.app.shell.rememberInteraction
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.jetbrains.compose.resources.stringResource

/** The viewer's panels (P4.4b): page thumbnails or the outline (contents). */
enum class ViewerPanel { Thumbnails, Outline }

/** Outline levels indented; deeper ones stay at this depth so long titles keep their room. */
private const val MAX_INDENT = 4

/**
 * Panel of the viewer (DESIGN.md section 6, "PDF viewer panels"): a header with the two tabs (Pages, Contents) and
 * ✕, then the thumbnails or the outline. Beside the canvas on wider layouts (side panel), over it on a phone (full
 * page under the bar). [goTo] shows a page; [follow] takes an outline entry (a page or an external address).
 */
@Composable
internal fun ViewerPanelContent(
    view: ViewerScope,
    canvas: PdfViewerState,
    panel: ViewerPanel,
    outline: List<OutlineRow>?,
    select: (ViewerPanel) -> Unit,
    close: () -> Unit,
    goTo: (Int) -> Unit,
    follow: (OutlineRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = FaiTheme.colors
    val height = view.layout.controlHeight
    Column(modifier.background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = FaiSpace.s8, vertical = FaiSpace.s6),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6),
        ) {
            FilterChip(stringResource(Res.string.viewer_thumbnails), panel == ViewerPanel.Thumbnails, height) {
                select(ViewerPanel.Thumbnails)
            }
            FilterChip(stringResource(Res.string.viewer_outline), panel == ViewerPanel.Outline, height) {
                select(ViewerPanel.Outline)
            }
            Spacer(Modifier.weight(1f))
            IconButton(FaiIcons.x, stringResource(Res.string.action_close), height, onClick = close)
        }
        Hairline()
        when (panel) {
            ViewerPanel.Thumbnails -> ThumbnailGrid(canvas, goTo, Modifier.weight(1f))
            ViewerPanel.Outline -> OutlineList(outline, follow, Modifier.weight(1f))
        }
    }
}

/**
 * Page thumbnails in a grid of `pdfThumb` columns (2 in the side panel, 3 to 4 on a phone): each the page's
 * placeholder from the one tile cache ([PdfViewerState.thumbnailPages]: only the shown ones are asked for), paper
 * until it lands, a `border` line (`primary` on the current page, on `primarySoft`), the number below in Mono.
 */
@Composable
private fun ThumbnailGrid(
    canvas: PdfViewerState,
    goTo: (Int) -> Unit,
    modifier: Modifier,
) {
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = canvas.currentPage)
    LaunchedEffect(grid, canvas) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.map { it.index } }
            .collect { canvas.thumbnailPages = it }
    }
    DisposableEffect(canvas) { onDispose { canvas.thumbnailPages = emptyList() } }
    val current = canvas.currentPage
    LazyVerticalGrid(
        GridCells.Adaptive(FaiSize.pdfThumb),
        modifier.fillMaxWidth(),
        state = grid,
        contentPadding = PaddingValues(FaiSpace.s12),
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        itemsIndexed(List(canvas.pageCount) { it }, key = { _, page -> page }) { _, page ->
            Thumbnail(canvas, page, page == current) { goTo(page) }
        }
    }
}

@Composable
private fun Thumbnail(
    canvas: PdfViewerState,
    page: Int,
    current: Boolean,
    onClick: () -> Unit,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    val shape = RoundedCornerShape(FaiRadius.control)
    val label = stringResource(Res.string.viewer_thumb_label, (page + 1).toString())
    val fill =
        when {
            current -> colors.primarySoft
            interaction.hovered -> colors.surface2
            else -> Color.Transparent
        }
    Column(
        Modifier
            .focusRing(interaction, shape)
            .background(fill, shape)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                selected = current
            }.padding(FaiSpace.s6),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s4),
    ) {
        val ratio = (canvas.layout.widthPt(page) / canvas.layout.heightPt(page)).toFloat()
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .background(colors.surface2)
                .border(FaiSize.border, if (current) colors.primary else colors.border),
        ) {
            canvas.thumbnail(page)?.let { image ->
                Image(
                    image,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(FaiSize.border),
                    contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Low,
                )
            }
        }
        BasicText(
            (page + 1).toString(),
            style = FaiTheme.type.numberSmall.copy(color = if (current) colors.primaryInk else colors.text2),
            maxLines = 1,
        )
    }
}

/**
 * The outline as a list: every level shown, indented by `s12` a level (at most [MAX_INDENT]), title in `body` /
 * `text` (top level `button` weight) up to two lines, the page number at the end in Mono `muted`. Empty: the
 * "No contents" state. Null while it loads.
 */
@Composable
private fun OutlineList(
    outline: List<OutlineRow>?,
    follow: (OutlineRow) -> Unit,
    modifier: Modifier,
) {
    when {
        outline == null -> {
            Box(modifier.fillMaxWidth())
        }

        outline.isEmpty() -> {
            OutlineEmpty(modifier)
        }

        else -> {
            LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(FaiSpace.s6)) {
                itemsIndexed(outline) { _, row -> OutlineEntry(row) { follow(row) } }
            }
        }
    }
}

@Composable
private fun OutlineEntry(
    row: OutlineRow,
    onClick: () -> Unit,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    val shape = RoundedCornerShape(FaiRadius.control)
    val style = if (row.depth == 0) FaiTheme.type.button else FaiTheme.type.body
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = FaiSize.control)
            .focusRing(interaction, shape)
            .background(if (interaction.hovered) colors.surface2 else Color.Transparent, shape)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = Role.Button, onClick = onClick)
            .padding(
                start = FaiSpace.s8 + FaiSpace.s12 * minOf(row.depth, MAX_INDENT),
                end = FaiSpace.s8,
                top = FaiSpace.s6,
                bottom = FaiSpace.s6,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        BasicText(
            row.item.title,
            style = style.copy(color = colors.text),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val page = row.item.pageIndex
        if (page != null) {
            BasicText(
                (page + 1).toString(),
                style = FaiTheme.type.numberSmall.copy(color = colors.muted),
                maxLines = 1,
            )
        } else if (row.item.uri != null) {
            FaiIcon(FaiIcons.externalLink, colors.muted, size = FaiSize.iconSmall)
        }
    }
}

/** No outline: the file badge sign in `muted`, "No contents" and where to go instead, centred. */
@Composable
private fun OutlineEmpty(modifier: Modifier) {
    val colors = FaiTheme.colors
    val center = TextAlign.Center
    Column(
        modifier.fillMaxWidth().padding(horizontal = FaiSpace.s16, vertical = FaiSpace.s32),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        FaiIcon(FaiIcons.fileText, colors.muted, size = FaiSize.iconLarge)
        BasicText(
            stringResource(Res.string.viewer_outline_empty_title),
            style = FaiTheme.type.cardTitle.copy(color = colors.text, textAlign = center),
        )
        BasicText(
            stringResource(Res.string.viewer_outline_empty_body),
            style = FaiTheme.type.small.copy(color = colors.text2, textAlign = center),
            modifier = Modifier.widthIn(max = FaiSize.sideNav),
        )
    }
}
