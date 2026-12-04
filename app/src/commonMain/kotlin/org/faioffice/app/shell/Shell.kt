/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import org.faioffice.app.files.FilesModel
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.dialog_add_folder
import org.faioffice.app.resources.dialog_open_files
import org.faioffice.app.screens.FileInfoScreen
import org.faioffice.app.screens.PdfViewerScreen
import org.faioffice.app.screens.ScreenScope
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.app.theme.ThemeMode
import org.jetbrains.compose.resources.stringResource

/** Content scale and fade at the end of a predictive back gesture (transform + opacity only, TEMEL 6). */
private const val BACK_SCALE = 0.06f
private const val BACK_FADE = 0.2f

/** Alt+Left or Esc: back (desktop and Web). */
fun isBackKey(event: KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown &&
        (event.key == Key.Escape || (event.isAltPressed && event.key == Key.DirectionLeft))

/** Theme state of the shell: the top bar button changes it. */
class ShellTheme(
    val mode: ThemeMode,
    val onChange: (ThemeMode) -> Unit,
)

/**
 * The app shell: top bar, navigation per [ShellLayout] and the current destination. Back: [navigator] (Android
 * wires the system back to it), Alt+Left / Esc here. Focus rings show only after a key press.
 */
@Composable
fun Shell(
    navigator: ShellNavigator,
    theme: ShellTheme,
    touch: Boolean,
    files: FilesModel,
) {
    val keyboardMode = remember { mutableStateOf(false) }
    val openTitle = stringResource(Res.string.dialog_open_files)
    val folderTitle = stringResource(Res.string.dialog_add_folder)
    LaunchedEffect(files, openTitle, folderTitle) { files.actions.setDialogTitles(openTitle, folderTitle) }
    var navCollapsed by remember { mutableStateOf(false) }
    val openedFile = navigator.openedFile
    val viewing = openedFile?.takeIf { navigator.fileView == FileView.Pdf }
    // The viewer's state (page, zoom) per open file: kept while its information page shows, saved for process death.
    val viewerStates = rememberSaveableStateHolder()
    var lastOpened by remember { mutableStateOf(openedFile) }
    LaunchedEffect(openedFile) {
        files.keepViewerOf(openedFile)
        lastOpened?.takeIf { it != openedFile }?.let { viewerStates.removeState(it.serialize()) }
        lastOpened = openedFile
    }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(FaiTheme.colors.bg)
            .shellInput(navigator, keyboardMode)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        val layout = shellLayoutFor(maxWidth, maxHeight, touch)
        val select: (Destination) -> Unit = navigator::navigate
        CompositionLocalProvider(LocalFocusRingVisible provides keyboardMode.value) {
            if (viewing != null) {
                // The viewer takes the whole window (DESIGN.md section 6, PDF viewer): its own bar, no navigation.
                viewerStates.SaveableStateProvider(viewing.serialize()) {
                    PdfViewerScreen(files, navigator, layout, viewing, Modifier.backGesture(navigator))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    TopBar(
                        TopBarState(layout, navigator.current, theme.mode, navCollapsed, openedFile != null),
                        TopBarActions(
                            onThemeChange = theme.onChange,
                            onSettings = { navigator.navigate(Destination.Settings) },
                            onToggleNav = { navCollapsed = !navCollapsed },
                            onBack = { navigator.back() },
                        ),
                    )
                    if (layout == ShellLayout.Phone) {
                        ShellContent(navigator, layout, files, Modifier.weight(1f))
                        BottomBar(navigator.current, select)
                    } else {
                        Row(
                            Modifier
                                .weight(1f)
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                        ) {
                            val rail =
                                layout == ShellLayout.Medium || (layout == ShellLayout.CompactDesktop && navCollapsed)
                            if (rail) NavRail(navigator.current, select) else SideNav(navigator.current, select)
                            VerticalHairline()
                            ShellContent(navigator, layout, files, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/** Back keys, keyboard / pointer mode for the focus rings. */
private fun Modifier.shellInput(
    navigator: ShellNavigator,
    keyboardMode: MutableState<Boolean>,
): Modifier =
    onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown) keyboardMode.value = true
        isBackKey(event) && navigator.back()
    }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) keyboardMode.value = false
            }
        }
    }

/** Scales and fades the content with a predictive back gesture in flight (transform + opacity only). */
private fun Modifier.backGesture(navigator: ShellNavigator): Modifier =
    graphicsLayer {
        val p = navigator.backProgress
        scaleX = 1f - BACK_SCALE * p
        scaleY = 1f - BACK_SCALE * p
        alpha = 1f - BACK_FADE * p
    }

/**
 * Current destination, or the information page of the open file over it. The pane takes focus at start so the back
 * keys work before the first Tab; it draws no ring (it is a region, not a control). Scales and fades with a predictive
 * back gesture. [DestinationScreen] gets the visible page height so an empty state can fill it; each page starts at
 * its top.
 */
@Composable
private fun ShellContent(
    navigator: ShellNavigator,
    layout: ShellLayout,
    files: FilesModel,
    modifier: Modifier,
) {
    val focus = remember { FocusRequester() }
    // At start, and when the information page opens or closes: the focused control left the composition, so the
    // pane takes the focus back and the back keys keep working.
    val opened = navigator.openedFile
    LaunchedEffect(opened) { focus.requestFocus() }
    val phone = layout == ShellLayout.Phone
    val padY = if (phone) FaiSpace.mobilePad else FaiSpace.pagePadY
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .backGesture(navigator)
            .focusRequester(focus)
            .focusable(),
    ) {
        val pageHeight = maxHeight - padY * 2
        key(navigator.current, opened) {
            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (phone) FaiSpace.mobilePad else FaiSpace.pagePadX, vertical = padY),
            ) {
                if (opened != null) {
                    FileInfoScreen(ScreenScope(files, navigator, layout, pageHeight), opened)
                } else {
                    DestinationScreen(navigator.current, layout, pageHeight, files, navigator)
                }
            }
        }
    }
}
