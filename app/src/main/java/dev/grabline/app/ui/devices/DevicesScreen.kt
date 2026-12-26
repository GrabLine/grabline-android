package dev.grabline.app.ui.devices

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import dev.grabline.app.ui.theme.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import dev.grabline.app.ui.common.BackTopBar
import dev.grabline.app.ui.common.PageTitle
import dev.grabline.app.ui.common.Panel
import dev.grabline.app.ui.common.StateText
import dev.grabline.app.ui.downloads.DownloadIcons
import dev.grabline.app.ui.theme.stateDone
import dev.grabline.app.ui.theme.stateFailed
import dev.grabline.app.ui.theme.statePaused
import dev.grabline.app.ui.theme.stateWaiting
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import dev.grabline.app.ui.theme.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.grabline.app.R
import dev.grabline.app.remote.PcRemote
import dev.grabline.app.remote.protocol.ErrorMessages
import dev.grabline.app.ui.common.localizedEngineMessage

@Composable
fun DevicesRoute(
    remote: PcRemote,
    pairing: PairingController,
    onOpenPc: (pcId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm: DevicesViewModel = viewModel(
        factory = viewModelFactory {
            initializer { DevicesViewModel(remote, pairing, Build.MODEL.orEmpty().ifBlank { "Android phone" }) }
        },
    )
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val prompt = stringResource(R.string.devices_scan_prompt)

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(vm::onScanned)
    }
    fun scan() = scanner.launch(
        ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .setCaptureActivity(ScanActivity::class.java)
            .setPrompt(prompt),
    )
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scan() else vm.onCameraDenied()
    }
    val onPair = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scan()
        else permission.launch(Manifest.permission.CAMERA)
    }

    DevicesScreen(
        state = state,
        onPair = onPair,
        onManual = vm::openManual,
        onOpenPc = onOpenPc,
        onRefresh = vm::refresh,
        onForm = vm::onForm,
        onSubmitManual = vm::submitManual,
        onCloseManual = vm::closeManual,
        onRetryPairing = vm::retryPairing,
        onDismissPairing = vm::dismissPairing,
        modifier = modifier,
    )
}

@Composable
fun DevicesScreen(
    state: DevicesUiState,
    onPair: () -> Unit,
    onManual: () -> Unit = {},
    onOpenPc: (String) -> Unit,
    onRefresh: () -> Unit,
    onForm: (ManualForm) -> Unit,
    onSubmitManual: () -> Unit,
    onCloseManual: () -> Unit,
    onRetryPairing: () -> Unit,
    onDismissPairing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.manualOpen) {
        ManualEntry(state.form, state.cameraDenied, onForm, onSubmitManual, onCloseManual, modifier)
    } else {
        DeviceList(state, onPair, onManual, onOpenPc, onRefresh, modifier)
    }
    state.pairing?.let { PairingDialog(it, onRetryPairing, onDismissPairing) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceList(
    state: DevicesUiState,
    onPair: () -> Unit,
    onManual: () -> Unit,
    onOpenPc: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier,
) {
    val rows = state.rows.orEmpty()
    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { PageTitle(stringResource(R.string.devices_title)) }
            if (state.rows != null && rows.isEmpty()) {
                item {
                    Panel(Modifier.padding(horizontal = 16.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(
                                painterResource(R.drawable.ic_tab_devices), contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp),
                            )
                            Text(
                                stringResource(R.string.devices_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                stringResource(R.string.devices_empty_body),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PairButtons(onPair, onManual)
                        }
                    }
                }
            } else {
                items(rows, key = { it.pcId }) { row ->
                    PcRow(row, onClick = { onOpenPc(row.pcId) }, Modifier.padding(horizontal = 16.dp))
                }
                item { PairButtons(onPair, onManual, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairButtons(onPair: () -> Unit, onManual: () -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PairButton(onPair)
        ManualButton(onManual)
    }
}

@Composable
private fun PairButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cd = stringResource(R.string.devices_pair_cd)
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = cd },
    ) { Text(stringResource(R.string.devices_pair_button)) }
}

/** For a PC whose QR code can't be scanned (glare, a broken camera): type what it shows instead. */
@Composable
private fun ManualButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.manual_title))
    }
}

@Composable
private fun PcRow(row: PcRowUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val status = stringResource(row.status.labelRes())
    val cd = stringResource(R.string.devices_row_cd, row.name, status)
    val jobs = if (row.status.isOnline) {
        if (row.activeJobs > 0) pluralStringResource(R.plurals.devices_active_jobs_plural, row.activeJobs, row.activeJobs)
        else stringResource(R.string.devices_no_active)
    } else null
    val version = row.version?.let { stringResource(R.string.devices_version, it) }
    Panel(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { contentDescription = cd }) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(DownloadIcons.Pc, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(row.name, style = MaterialTheme.typography.titleMedium)
                StateText(status, pcStateColor(row.status))
                val extra = listOfNotNull(version, jobs).joinToString(" · ")
                if (extra.isNotEmpty()) {
                    Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun pcStateColor(status: PcStatus): Color = with(MaterialTheme.colorScheme) {
    when (status) {
        PcStatus.Online -> stateDone
        PcStatus.Connecting -> stateWaiting
        PcStatus.Offline -> statePaused
        else -> stateFailed
    }
}

@Composable
private fun PairingDialog(progress: PairingProgress, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val title: String
    val body: String?
    when (progress) {
        PairingProgress.Connecting -> { title = stringResource(R.string.pairing_connecting); body = null }
        PairingProgress.ConfirmOnPc -> {
            title = stringResource(R.string.pairing_confirm_on_pc); body = stringResource(R.string.pairing_confirm_on_pc_body)
        }
        is PairingProgress.Paired -> { title = stringResource(R.string.pairing_success, progress.pcName); body = null }
        is PairingProgress.Failed -> { title = stringResource(R.string.pairing_failed_title); body = localizedEngineMessage(progress.message) }
    }
    val busy = progress is PairingProgress.Connecting || progress is PairingProgress.ConfirmOnPc
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = body?.let { { Text(it) } },
        confirmButton = {
            when {
                progress is PairingProgress.Paired ->
                    TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pairing_done)) }
                progress is PairingProgress.Failed && progress.canRetry ->
                    TextButton(onRetry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pairing_retry)) }
                progress is PairingProgress.Failed ->
                    TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pairing_close)) }
            }
        },
        dismissButton = {
            if (busy || (progress is PairingProgress.Failed && progress.canRetry)) {
                TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pairing_cancel)) }
            }
        },
    )
}

@Composable
private fun ManualEntry(
    form: ManualForm,
    cameraDenied: Boolean,
    onForm: (ManualForm) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        BackTopBar(stringResource(R.string.manual_title), stringResource(R.string.manual_back), onBack)
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(if (cameraDenied) R.string.manual_intro else R.string.manual_intro_steps), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = form.address,
            onValueChange = { onForm(form.copy(address = it)) },
            label = { Text(stringResource(R.string.manual_address)) },
            placeholder = { Text(stringResource(R.string.manual_address_hint)) },
            isError = form.addressError,
            supportingText = if (form.addressError) { { Text(stringResource(R.string.error_bad_address)) } } else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.port,
            onValueChange = { onForm(form.copy(port = it.filter(Char::isDigit).take(5))) },
            label = { Text(stringResource(R.string.manual_port)) },
            isError = form.portError,
            supportingText = if (form.portError) { { Text(stringResource(R.string.manual_port_error)) } } else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.code,
            onValueChange = { onForm(form.copy(code = it.take(24))) },
            label = { Text(stringResource(R.string.manual_code)) },
            placeholder = { Text(stringResource(R.string.manual_code_hint)) },
            isError = form.codeError,
            supportingText = if (form.codeError) { { Text(ErrorMessages.CODE_DOES_NOT_LOOK_RIGHT) } } else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onSubmit, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.manual_submit)) }
        }
    }
}
