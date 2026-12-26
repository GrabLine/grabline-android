package dev.grabline.app.ui.browser

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.grabline.app.R
import dev.grabline.app.browser.AddressInput
import dev.grabline.app.browser.MediaKind
import dev.grabline.app.ui.downloads.DownloadIcons
import dev.grabline.app.ui.theme.Button
import dev.grabline.app.ui.theme.OutlinedButton

internal data class PageRow(val url: String, val title: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserSheet(@StringRes title: Int, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // No dragging while it still slides open: Material would take the first tap as a drag.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, sheetGesturesEnabled = !sheetState.isAnimationRunning) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Text(
                stringResource(title), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
            )
            content()
        }
    }
}

@Composable
internal fun TabsSheet(controller: BrowserController, onDismiss: () -> Unit) {
    BrowserSheet(R.string.browser_tabs, onDismiss) {
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(controller.tabs, key = { it.id }) { tab ->
                val name = tab.title.ifBlank { if (tab.url.isEmpty()) stringResource(R.string.browser_new_tab) else AddressInput.displayHost(tab.url) }
                val front = tab.id == controller.activeId
                PageLine(
                    name, tab.url, onClick = { controller.select(tab.id); onDismiss() },
                    modifier = Modifier.semantics { selected = front },
                ) {
                    if (front) Icon(DownloadIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = { controller.close(tab.id) }) {
                        Icon(DownloadIcons.Close, contentDescription = stringResource(R.string.browser_close_tab, name))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { controller.newTab(); onDismiss() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.browser_new_tab))
            }
            OutlinedButton(onClick = { controller.closeAll(); onDismiss() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.browser_close_all))
            }
        }
    }
}

/** Bookmarks or history. */
@Composable
internal fun PagesSheet(
    @StringRes title: Int,
    @StringRes empty: Int,
    pages: List<PageRow>,
    onOpen: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    BrowserSheet(title, onDismiss) {
        if (pages.isEmpty()) {
            Text(stringResource(empty), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(16.dp))
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(pages, key = { it.url }) { page ->
                PageLine(page.title, page.url, onClick = { onOpen(page.url) }) {
                    IconButton(onClick = { onRemove(page.url) }) {
                        Icon(DownloadIcons.Delete, contentDescription = stringResource(R.string.browser_remove_page, page.title))
                    }
                }
            }
        }
    }
}

/** The videos and sounds found on the page, best first. */
@Composable
internal fun MediaSheet(controller: BrowserController, tab: BrowserTab, onDismiss: () -> Unit) {
    BrowserSheet(R.string.browser_found_title, onDismiss) {
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(tab.media, key = { it.url }) { item ->
                val kind = stringResource(
                    when (item.kind) {
                        MediaKind.STREAM -> R.string.browser_kind_stream
                        MediaKind.VIDEO -> R.string.browser_kind_video
                        MediaKind.AUDIO -> R.string.browser_kind_audio
                    },
                )
                PageLine("$kind: ${item.name}", item.url, onClick = { onDismiss(); controller.downloadMedia(tab, item) })
            }
        }
        OutlinedButton(
            onClick = { onDismiss(); controller.downloadPage(tab) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.browser_try_page)) }
    }
}
