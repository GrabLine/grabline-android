@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package dev.grabline.app.ui.downloads

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.input.ImeAction
import dev.grabline.app.ui.common.BrandMark
import dev.grabline.app.ui.common.Panel
import dev.grabline.app.ui.common.StateText
import dev.grabline.app.ui.details.FileActions
import dev.grabline.app.ui.theme.OutlinedButton
import java.text.NumberFormat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import dev.grabline.app.ui.theme.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.grabline.app.R
import dev.grabline.app.data.OutboxItem
import dev.grabline.app.engine.PhoneEngine
import dev.grabline.app.ui.common.HowToDownload
import dev.grabline.app.ui.common.localizeEngineMessage
import dev.grabline.app.ui.common.localizedEngineMessage
import dev.grabline.app.remote.PcRemote
import dev.grabline.app.ui.entry.PasteBox
import dev.grabline.app.ui.theme.MonoNumbers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Downloads tab. [selectedRowKey] highlights the open row in the two-pane layout
 * (see [rowKey]); [onLinksPasted] receives links typed or pasted into the box at the top.
 */
@Composable
fun DownloadsRoute(
    remote: PcRemote,
    onOpenDetails: (deviceId: String, jobId: Long) -> Unit,
    onAddClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLinksPasted: (List<String>) -> Unit = {},
    selectedRowKey: String? = null,
    phone: PhoneEngine? = null,
    onBrowse: (() -> Unit)? = null,
    onSearchWeb: ((String) -> Unit)? = null,
) {
    val vm: DownloadsViewModel = viewModel(
        factory = viewModelFactory { initializer { DownloadsViewModel(remote, createSavedStateHandle(), phone = phone) } },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    DownloadsScreen(
        state = state,
        messages = vm.messages,
        actions = DownloadsActions(
            onOpen = { r -> onOpenDetails(r.pcId ?: PHONE_ID, r.jobId) },
            onRowAction = vm::act,
            onToggleSelect = vm::toggleSelected,
            onSelectionAction = vm::actOnSelection,
            onClearSelection = vm::clearSelection,
            onToggleDevice = vm::toggleDevice,
            onToggleState = vm::toggleState,
            onClearFilters = vm::clearFilters,
            onUndo = vm::undo,
            onRefresh = vm::refresh,
            onDismissFailed = vm::dismissFailed,
            onLinksPasted = onLinksPasted,
            onAddClick = onAddClick,
            onBrowse = onBrowse,
            onSearchWeb = onSearchWeb,
            onSearch = vm::search,
            onAll = vm::actOnAll,
        ),
        selectedRowKey = selectedRowKey,
        modifier = modifier,
    )
}

class DownloadsActions(
    val onOpen: (DownloadRow) -> Unit,
    val onRowAction: (DownloadRow, RowAction) -> Unit,
    val onToggleSelect: (String) -> Unit,
    val onSelectionAction: (RowAction) -> Unit,
    val onClearSelection: () -> Unit,
    val onToggleDevice: (DeviceFilter) -> Unit,
    val onToggleState: (StateFilter) -> Unit,
    val onClearFilters: () -> Unit,
    val onUndo: (Long) -> Unit,
    val onRefresh: () -> Unit,
    val onDismissFailed: (Long) -> Unit,
    val onLinksPasted: (List<String>) -> Unit,
    val onAddClick: () -> Unit,
    val onBrowse: (() -> Unit)? = null,
    val onSearchWeb: ((String) -> Unit)? = null,
    val onSearch: (String) -> Unit = {},
    val onAll: (RowAction) -> Unit = {},
)

@Composable
fun DownloadsScreen(
    state: DownloadsUiState,
    messages: Flow<DownloadMessage>,
    actions: DownloadsActions,
    modifier: Modifier = Modifier,
    selectedRowKey: String? = null,
) {
    val context = LocalContext.current
    val (host, sharedHost) = dev.grabline.app.ui.common.rememberAppSnackbar()
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.action_undo)
    val currentActions by rememberUpdatedState(actions)

    LaunchedEffect(messages) {
        messages.collect { m ->
            scope.launch {
                host.currentSnackbarData?.dismiss()
                when (m) {
                    is DownloadMessage.Error -> host.showSnackbar(localizeEngineMessage(context, m.text))
                    is DownloadMessage.Note -> Unit
                    is DownloadMessage.UndoOffer -> {
                        val res = context.resources
                        val text = when {
                            m.count == 1 && m.action == RowAction.Cancel -> res.getString(R.string.undo_cancelled_one, m.name)
                            m.count == 1 -> res.getString(R.string.undo_removed_one, m.name)
                            m.action == RowAction.Cancel -> res.getQuantityString(R.plurals.undo_cancelled_many, m.count, m.count)
                            else -> res.getQuantityString(R.plurals.undo_removed_many, m.count, m.count)
                        }
                        val result = withTimeoutOrNull(UNDO_MILLIS) {
                            host.showSnackbar(text, undoLabel, duration = SnackbarDuration.Indefinite)
                        }
                        if (result == SnackbarResult.ActionPerformed) currentActions.onUndo(m.id)
                    }
                }
            }
        }
    }

    var searching by rememberSaveable { mutableStateOf(false) }
    fun closeSearch() { searching = false; actions.onSearch("") }
    val noApp = stringResource(R.string.file_no_app)
    val openFile: (DownloadRow) -> Unit = { if (!FileActions.open(context, it.fileUri)) scope.launch { host.showSnackbar(noApp) } }

    BackHandler(enabled = searching && !state.selecting) { closeSearch() }
    BackHandler(enabled = state.selecting) { actions.onClearSelection() }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (state.selecting) {
                SelectionBar(state, actions)
            } else {
                if (searching) SearchBar(state.query, actions.onSearch, ::closeSearch) else Header(state, actions, onSearch = { searching = true })
                if (!searching) PasteBox(
                    onLinks = actions.onLinksPasted,
                    onSearch = actions.onSearchWeb,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
            FilterRow(state, actions)
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = actions.onRefresh,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                DownloadList(state, actions, selectedRowKey, openFile)
            }
        }
        if (!sharedHost) {
            SnackbarHost(host, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
    }
}

@Composable
private fun Header(state: DownloadsUiState, actions: DownloadsActions, onSearch: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark(Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.downloads_title),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (state.totalSpeed > 0) {
                val speed = speedText(context, state.totalSpeed)
                val spoken = stringResource(R.string.downloads_total_speed, speed)
                Text(
                    speed, style = MonoNumbers, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { contentDescription = spoken },
                )
            }
        }
        state.allAction?.let { a ->
            IconButton(onClick = { actions.onAll(a) }) {
                Icon(actionIcon(a), contentDescription = stringResource(if (a == RowAction.Pause) R.string.pc_pause_all else R.string.pc_resume_all))
            }
        }
        if (state.totalRows > 0) {
            IconButton(onClick = onSearch) {
                Icon(DownloadIcons.Search, contentDescription = stringResource(R.string.search_downloads))
            }
        }
    }
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(stringResource(R.string.search_downloads)) },
        singleLine = true,
        leadingIcon = { Icon(DownloadIcons.Search, contentDescription = null) },
        trailingIcon = {
            IconButton(onClick = onClose) { Icon(DownloadIcons.Close, contentDescription = stringResource(R.string.search_close)) }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
    )
}

@Composable
private fun SelectionBar(state: DownloadsUiState, actions: DownloadsActions) {
    val rows = state.selectedRows
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = actions.onClearSelection) {
            Icon(DownloadIcons.Close, contentDescription = stringResource(R.string.selection_clear))
        }
        Text(
            pluralStringResource(R.plurals.selected_count, rows.size, rows.size),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        listOf(RowAction.Pause, RowAction.Resume, RowAction.Cancel, RowAction.Remove).forEach { a ->
            IconButton(onClick = { actions.onSelectionAction(a) }, enabled = rows.any { a in it.actions }) {
                Icon(actionIcon(a), contentDescription = actionLabel(a))
            }
        }
    }
}

@Composable
private fun FilterRow(state: DownloadsUiState, actions: DownloadsActions) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item { Chip(stringResource(R.string.chip_all), state.noFilters, actions.onClearFilters) }
        item {
            Chip(
                stringResource(R.string.chip_phone),
                DeviceFilter.Phone in state.devices,
            ) { actions.onToggleDevice(DeviceFilter.Phone) }
        }
        items(state.pcChips, key = { it.pcId }) { pc ->
            val f = DeviceFilter.Pc(pc.pcId)
            Chip(pc.name, f in state.devices) { actions.onToggleDevice(f) }
        }
        item { Chip(counted(R.string.chip_active, state.counts[StateFilter.Active]), StateFilter.Active in state.states) { actions.onToggleState(StateFilter.Active) } }
        item { Chip(counted(R.string.chip_done, state.counts[StateFilter.Done]), StateFilter.Done in state.states) { actions.onToggleState(StateFilter.Done) } }
        item { Chip(counted(R.string.chip_failed, state.counts[StateFilter.Failed]), StateFilter.Failed in state.states) { actions.onToggleState(StateFilter.Failed) } }
    }
}

/** "Active 2": the number says what a tap would show; nothing to show, no number. */
@Composable
private fun counted(@StringRes label: Int, count: Int?): String =
    stringResource(label) + if (count != null && count > 0) " " + NumberFormat.getIntegerInstance().format(count) else ""

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (selected) {
            { Icon(DownloadIcons.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
        } else null,
    )
}

@Composable
private fun DownloadList(state: DownloadsUiState, actions: DownloadsActions, selectedRowKey: String?, onOpenFile: (DownloadRow) -> Unit) {
    val context = LocalContext.current
    // Checked again on every resume, since the user may turn notifications on or off in system settings.
    var notificationsOff by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        notificationsOff = !NotificationManagerCompat.from(context).areNotificationsEnabled()
        onPauseOrDispose { }
    }
    // A keyed list keeps the old first row in view, so a new download would land just above
    // the screen. If the old first row was in view, follow the new one. No animation: several links
    // added together would each cut the last one off, and the list would stop halfway.
    val listState = rememberLazyListState()
    val firstKey = state.rows.firstOrNull()?.key
    var shownFirstKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(firstKey) {
        val before = shownFirstKey
        shownFirstKey = firstKey
        if (before != null && firstKey != null && firstKey != before && listState.layoutInfo.visibleItemsInfo.any { it.key == before }) {
            listState.scrollToItem(0)
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (notificationsOff && state.rows.any { it.status in RUNNING }) {
            item(key = "notifyOff") { NotificationsOffBanner() }
        }
        if (state.outboxPending > 0 || state.outboxFailed.isNotEmpty()) {
            item(key = "outbox") { OutboxBanner(state.outboxPending, state.outboxFailed, actions.onDismissFailed) }
        }
        when {
            state.totalRows == 0 -> item(key = "empty") { EmptyState(actions) }
            state.rows.isEmpty() -> item(key = "nomatch") {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    Text(stringResource(R.string.downloads_no_match), style = MaterialTheme.typography.bodyLarge)
                    OutlinedButton(onClick = actions.onClearFilters, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.downloads_clear_filters))
                    }
                }
            }
            else -> items(state.rows, key = { it.key }) { row ->
                DownloadRowItem(
                    row = row,
                    selected = row.key in state.selection,
                    selecting = state.selecting,
                    highlighted = row.key == selectedRowKey,
                    onClick = { if (state.selecting) actions.onToggleSelect(row.key) else actions.onOpen(row) },
                    onLongClick = { actions.onToggleSelect(row.key) },
                    onAction = { actions.onRowAction(row, it) },
                    onOpenFile = { onOpenFile(row) },
                )
            }
        }
    }
}

@Composable
private fun EmptyState(actions: DownloadsActions) {
    HowToDownload(Modifier.padding(vertical = 16.dp), onBrowse = actions.onBrowse)
}

private val RUNNING = setOf(
    RowStatus.Queued, RowStatus.Downloading, RowStatus.Paused,
    RowStatus.WaitingNetwork, RowStatus.WaitingWifi, RowStatus.WaitingCharging,
)

/** Downloads still run without notifications; this says what the user is missing and how to fix it. */
@Composable
private fun NotificationsOffBanner() {
    val context = LocalContext.current
    Panel {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.notify_off_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(stringResource(R.string.notify_off_text), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.notify_off_action)) }
        }
    }
}

@Composable
private fun OutboxBanner(pending: Int, failed: List<OutboxItem>, onDismiss: (Long) -> Unit) {
    Panel {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (pending > 0) {
                Text(
                    stringResource(R.string.outbox_waiting),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(pluralStringResource(R.plurals.outbox_count, pending, pending), style = MaterialTheme.typography.bodyMedium)
            }
            failed.forEach { item ->
                val reason = item.lastError?.takeIf { it.isNotBlank() }?.let { localizedEngineMessage(it) }
                    ?: stringResource(R.string.outbox_failed_generic)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.outbox_failed_item, item.title ?: item.url, reason),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    val desc = stringResource(R.string.outbox_dismiss_description, item.title ?: item.url)
                    TextButton(
                        onClick = { onDismiss(item.id) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = desc },
                    ) { Text(stringResource(R.string.outbox_dismiss)) }
                }
            }
        }
    }
}

@Composable
fun DownloadRowItem(
    row: DownloadRow,
    selected: Boolean,
    selecting: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAction: (RowAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenFile: () -> Unit = {},
) {
    val context = LocalContext.current
    val currentRow by rememberUpdatedState(row)
    val currentOnAction by rememberUpdatedState(onAction)
    val swipe = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            val r = currentRow
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> r.swipeStartAction?.let(currentOnAction)
                SwipeToDismissBoxValue.EndToStart -> r.swipeEndAction?.let(currentOnAction)
                SwipeToDismissBoxValue.Settled -> Unit
            }
            false // the row itself changes through the data; never leave it half-dismissed
        },
    )
    val description = rowDescription(context, row)
    val spoken = rememberThrottled(description, row.status)
    val selectedLabel = stringResource(R.string.row_selected)
    val longClickLabel = stringResource(R.string.row_select_action)
    val labelsByAction = RowAction.entries.associateWith { actionLabelPlain(context, it) }

    SwipeToDismissBox(
        state = swipe,
        modifier = modifier,
        enableDismissFromStartToEnd = !selecting && row.swipeStartAction != null,
        enableDismissFromEndToStart = !selecting && row.swipeEndAction != null,
        backgroundContent = {
            val dir = swipe.dismissDirection
            val a = if (dir == SwipeToDismissBoxValue.StartToEnd) row.swipeStartAction else row.swipeEndAction
            if (a != null && dir != SwipeToDismissBoxValue.Settled) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    horizontalArrangement = if (dir == SwipeToDismissBoxValue.StartToEnd) Arrangement.Start else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(actionIcon(a), contentDescription = null)
                    Text(labelsByAction.getValue(a), modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        },
    ) {
        val container = when {
            selected -> MaterialTheme.colorScheme.secondaryContainer
            highlighted -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surface
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = container),
            border = BorderStroke(1.dp, if (selected || highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = if (row.offline) 0.6f else 1f }
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onLongClickLabel = longClickLabel,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = if (selected) "$selectedLabel, $spoken" else spoken
                    liveRegion = LiveRegionMode.Polite
                    this.selected = selected
                    customActions = row.actions.map { a ->
                        CustomAccessibilityAction(labelsByAction.getValue(a)) { currentOnAction(a); true }
                    }
                },
        ) {
            RowBody(row, selected, if (selecting) null else onAction, onOpenFile)
        }
    }
}

private fun actionLabelPlain(context: android.content.Context, a: RowAction): String = context.getString(
    when (a) {
        RowAction.Pause -> R.string.action_pause
        RowAction.Resume -> R.string.action_resume
        RowAction.Cancel -> R.string.action_cancel
        RowAction.Retry -> R.string.action_retry
        RowAction.Remove -> R.string.action_remove
        RowAction.AllowMobileData -> R.string.action_download_anyway
    },
)

@Composable
private fun RowBody(row: DownloadRow, selected: Boolean, onAction: ((RowAction) -> Unit)? = null, onOpenFile: () -> Unit = {}) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val statusStrings = AndroidStatusStrings(context)
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                if (selected) DownloadIcons.Check else kindIcon(row.kind),
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(row.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    StateText(statusText(row, statusStrings), stateColor(row.status))
                    if (row.status == RowStatus.Done && row.total != null && row.total > 0) {
                        Text(sizeText(context, row.total), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DeviceBadge(row.device)
                }
            }
            if (onAction != null) RowButton(row, onAction, onOpenFile)
        }
        if (row.status == RowStatus.Downloading || row.status == RowStatus.Paused || row.status == RowStatus.Queued || row.waiting) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RowProgress(row, Modifier.weight(1f))
                row.progress?.let { Text(NumberFormat.getPercentInstance().format(it.toDouble()), style = MonoNumbers) }
            }
            // Size, speed and time left, separated by dots: with a plain gap they read as one run of numbers.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val counted = if (row.total != null && row.total > 0) {
                    resources.getString(R.string.size_of, sizeText(context, row.downloaded), sizeText(context, row.total))
                } else {
                    resources.getString(R.string.bytes_counted, sizeText(context, row.downloaded))
                }
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                val extras = listOfNotNull(
                    if (row.status == RowStatus.Downloading && row.speed > 0) speedText(context, row.speed) else null,
                    row.timeLeftSeconds?.let { timeLeftText(context, it) },
                )
                Text(counted, style = MonoNumbers)
                extras.forEach { part ->
                    Text("·", style = MonoNumbers, color = muted, modifier = Modifier.clearAndSetSemantics { })
                    Text(part, style = MonoNumbers, color = muted)
                }
            }
        }
        row.notice?.let {
            Text(localizedEngineMessage(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (row.status == RowStatus.WaitingWifi && onAction != null) {
            TextButton(onClick = { onAction(RowAction.AllowMobileData) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.action_download_anyway))
            }
        }
        if (row.offline) {
            Text(lastSeenText(context, row), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The one thing most wanted from this row, in reach of a thumb: pause, resume, retry, or open the finished file. */
@Composable
private fun RowButton(row: DownloadRow, onAction: (RowAction) -> Unit, onOpenFile: () -> Unit) {
    val action = row.swipeStartAction
    val open = row.isPhone && row.status == RowStatus.Done && row.fileUri != null
    if (action == null && !open) return
    val label = if (action != null) actionLabel(action) else stringResource(R.string.action_open_file)
    IconButton(onClick = { if (action != null) onAction(action) else onOpenFile() }) {
        Icon(if (action != null) actionIcon(action) else DownloadIcons.Open, contentDescription = "$label, ${row.name}")
    }
}
