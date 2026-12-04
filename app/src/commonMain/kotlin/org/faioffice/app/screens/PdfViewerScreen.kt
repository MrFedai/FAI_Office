/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import org.faioffice.app.files.FilesModel
import org.faioffice.app.pdf.PdfCanvas
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.PdfViewerModel
import org.faioffice.app.pdf.PdfViewerPosition
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.pdf.rememberPdfViewerState
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_back
import org.faioffice.app.resources.action_close
import org.faioffice.app.resources.action_open_other_app
import org.faioffice.app.resources.info_title
import org.faioffice.app.resources.info_unknown
import org.faioffice.app.resources.viewer_more
import org.faioffice.app.resources.viewer_page
import org.faioffice.app.resources.viewer_page_label
import org.faioffice.app.resources.viewer_read_only
import org.faioffice.app.resources.viewer_search_soon
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.MenuButton
import org.faioffice.app.shell.MenuItem
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.core.files.FileRef
import org.faioffice.core.formats.FileFormat
import org.faioffice.engines.pdf.PdfFormType
import org.jetbrains.compose.resources.stringResource
import kotlin.coroutines.CoroutineContext

/** Where the viewer renders its tiles: the engine's own thread plus this context (tests: the scene's thread). */
val LocalPdfRenderContext = staticCompositionLocalOf<CoroutineContext> { Dispatchers.Default }

/** What the viewer screen works with: the file, its model, the shell and the layout. */
internal class ViewerScope(
    val ref: FileRef,
    val files: FilesModel,
    val navigator: ShellNavigator,
    val layout: ShellLayout,
    val model: PdfViewerModel?,
    val name: String,
) {
    val canOpenOther: Boolean get() = files.actions.canOpenInOtherApp

    fun openOther() {
        files.actions.openInOtherApp(ref, FileFormat.Pdf.mimeType)
    }
}

/**
 * The PDF viewer screen (PHASE4_PLAN P4.4, DESIGN.md section 6 "PDF viewer"): the viewer bar (back, file name,
 * "page x / n", search, more menu) over the canvas of P4.3, or the state that stops the pages (opening, password
 * prompt, damaged, unsupported, missing, access lost, unreadable). It takes the whole window: no navigation beside
 * it, the document is the hero. The document stays open in [FilesModel.pdfViewer] while the file is open, so the
 * information page and back keep it; the page, offset, fit and zoom are saved ([rememberSaveable]) and come back
 * after Android process death, when the file is opened again from its reference.
 */
@Composable
fun PdfViewerScreen(
    files: FilesModel,
    navigator: ShellNavigator,
    layout: ShellLayout,
    ref: FileRef,
    modifier: Modifier = Modifier,
) {
    val model = remember(ref) { files.pdfViewer(ref) }
    // The name and the recent entry: read again after process death (no-op when the open request is here).
    LaunchedEffect(ref) { files.ensureOpened(ref) }
    LaunchedEffect(model) { model?.load() }
    val status = model?.status ?: PdfViewStatus.NotAvailable
    if (status == PdfViewStatus.NotAvailable) {
        // No engine here (Web): the information page with "Open in another app" instead.
        LaunchedEffect(Unit) { navigator.replaceView(FileView.Info) }
    }
    val position = rememberSaveable(ref, stateSaver = PdfViewerPosition.Saver) { mutableStateOf(PdfViewerPosition()) }
    val name = files.nameOf(ref) ?: stringResource(Res.string.info_unknown)
    val view = ViewerScope(ref, files, navigator, layout, model, name)
    val ready = status as? PdfViewStatus.Ready
    val renderContext = LocalPdfRenderContext.current
    val canvas = ready?.let { rememberPdfViewerState(it.document, it.pageSizes, renderContext = renderContext) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(canvas) { focus.requestFocus() }
    Column(modifier.fillMaxSize().background(FaiTheme.colors.bg)) {
        ViewerBar(view, status, canvas)
        if (ready?.formType == PdfFormType.XfaWithFallback) ReadOnlyNotice(layout)
        // The shell already keeps the content inside the horizontal safe area; the bottom inset stays under the page.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (canvas != null) {
                KeepPosition(canvas, position)
                // The canvas takes the focus: zoom keys work at once, back keys reach the shell.
                PdfCanvas(canvas, Modifier.fillMaxSize().focusRequester(focus))
            } else {
                // A region, not a control: it holds the focus so the back keys work before the first Tab.
                Box(Modifier.fillMaxSize().focusRequester(focus).focusable()) { ViewerStateCard(view, status) }
            }
        }
    }
}

/** Starts the canvas where [saved] says and keeps [saved] in step with the reader. */
@Composable
private fun KeepPosition(
    canvas: PdfViewerState,
    saved: MutableState<PdfViewerPosition>,
) {
    LaunchedEffect(canvas) {
        canvas.startAt(saved.value)
        // Before the first layout the canvas reports its default; the start position waits for that layout.
        snapshotFlow { if (canvas.viewportWidth > 0f) canvas.position else null }
            .collect { position -> if (position != null) saved.value = position }
    }
}

/**
 * Viewer bar (DESIGN.md section 6, viewer chrome): `surface`, top bar height plus the status bar inset, a hairline
 * below. Back, the file name (`pageTitle`, one line, ellipsis), "x / n" (`number`, Mono, `text2`; read out as "Page x
 * of n") once the pages show, search (disabled until P4.5) and the more menu (Open in another app, File information).
 */
@Composable
private fun ViewerBar(
    view: ViewerScope,
    status: PdfViewStatus,
    canvas: PdfViewerState?,
) {
    val colors = FaiTheme.colors
    val target = view.layout.controlHeight
    val phone = view.layout == ShellLayout.Phone
    val readable = status !is PdfViewStatus.Missing && status !is PdfViewStatus.PermissionLost
    val openOther = stringResource(Res.string.action_open_other_app)
    val info = stringResource(Res.string.info_title)
    val menu =
        buildList {
            if (view.canOpenOther && readable) add(MenuItem(openOther, FaiIcons.externalLink) { view.openOther() })
            add(MenuItem(info, FaiIcons.info) { view.navigator.showInfo() })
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
            IconButton(FaiIcons.arrowLeft, stringResource(Res.string.action_back), target) { view.navigator.back() }
            BasicText(
                view.name,
                style = FaiTheme.type.pageTitle.copy(color = colors.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = FaiSpace.s4),
            )
            if (canvas != null) PageIndicator(canvas.currentPage + 1, canvas.pageCount)
            IconButton(FaiIcons.search, stringResource(Res.string.viewer_search_soon), target, enabled = false) {}
            MenuButton(FaiIcons.ellipsisVertical, stringResource(Res.string.viewer_more), target, menu)
        }
        Hairline()
    }
}

/** "x / n" in Mono, read out as "Page x of n". */
@Composable
private fun PageIndicator(
    page: Int,
    count: Int,
) {
    val label = stringResource(Res.string.viewer_page_label, page.toString(), count.toString())
    BasicText(
        stringResource(Res.string.viewer_page, page.toString(), count.toString()),
        style = FaiTheme.type.number.copy(color = FaiTheme.colors.text2),
        maxLines = 1,
        modifier = Modifier.padding(horizontal = FaiSpace.s8).semantics { contentDescription = label },
    )
}

/**
 * Read-only notice under the bar for an XFA form with page fallback: the pages show, the form cannot be filled in.
 * `surface` strip with a hairline, `warn` sign and the sentence (`small`, `text2`), ✕ hides it for this file.
 */
@Composable
private fun ReadOnlyNotice(layout: ShellLayout) {
    var hidden by rememberSaveable { mutableStateOf(false) }
    if (hidden) return
    val colors = FaiTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = if (layout == ShellLayout.Phone) FaiSpace.mobilePad else FaiSpace.pagePadX),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        ) {
            FaiIcon(FaiIcons.triangleAlert, colors.warn, size = FaiSize.iconSmall)
            BasicText(
                stringResource(Res.string.viewer_read_only),
                style = FaiTheme.type.small.copy(color = colors.text2),
                modifier = Modifier.weight(1f).padding(vertical = FaiSpace.s8),
            )
            IconButton(FaiIcons.x, stringResource(Res.string.action_close), layout.controlHeight) { hidden = true }
        }
        Hairline()
    }
}
