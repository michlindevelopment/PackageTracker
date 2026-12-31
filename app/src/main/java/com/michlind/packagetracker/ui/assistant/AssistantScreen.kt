package com.michlind.packagetracker.ui.assistant

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.michlind.packagetracker.R
import com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
import com.michlind.packagetracker.ui.assistantsetup.AssistantIntroduction
import com.michlind.packagetracker.ui.assistantsetup.AssistantSetupScreen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.michlind.packagetracker.util.ClipboardUtils
import com.michlind.packagetracker.util.DateUtils
import kotlinx.coroutines.launch

/**
 * "Personal Assistant", opened from the side menu. Until an assistant is
 * connected this is the guided setup; afterwards it is the status page with
 * everything needed to manage or stop the connection.
 */
@Composable
fun AssistantScreen(
    onBack: () -> Unit,
    onOpenPackage: (Long) -> Unit,
    viewModel: AssistantViewModel = hiltViewModel()
) {
    val hasKey by viewModel.assistantConnected.collectAsStateWithLifecycle()
    val setupStep by viewModel.setupStep.collectAsStateWithLifecycle()
    // Connected only once the setup was read to its last screen: someone who
    // left it before copying the details gets back into it.
    val connected = hasKey &&
        setupStep == CloudSyncPreferenceRepository.SETUP_NOT_RUNNING
    // Signed in with no assistant: this opens the account controls from the setup.
    var manage by rememberSaveable { mutableStateOf(false) }
    // "See the introduction again": the pages only, nothing is created or changed.
    var introduction by rememberSaveable { mutableStateOf(false) }

    if (introduction && connected) {
        val abilities by viewModel.abilities.collectAsStateWithLifecycle()
        val askBeforeAdding by viewModel.askBeforeAdding.collectAsStateWithLifecycle()
        val context = LocalContext.current
        AssistantIntroduction(
            abilities = abilities,
            askBeforeAdding = askBeforeAdding,
            onCopyPrompt = {
                val prompt = viewModel.promptForCopy()
                if (prompt != null) ClipboardUtils.copy(context, "Assistant instructions", prompt)
                prompt != null
            },
            onCopyKey = { viewModel.copyKey(context) },
            onClose = { introduction = false }
        )
    } else if (connected || manage) {
        BackHandler(enabled = !connected) { manage = false }
        AssistantStatusScreen(
            onBack = { if (connected) onBack() else manage = false },
            onOpenPackage = onOpenPackage,
            onSetup = { manage = false },
            onIntroduction = { introduction = true },
            viewModel = viewModel
        )
    } else {
        AssistantSetupScreen(onClose = onBack, onManage = { manage = true })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssistantStatusScreen(
    onBack: () -> Unit,
    onOpenPackage: (Long) -> Unit,
    onSetup: () -> Unit,
    onIntroduction: () -> Unit,
    viewModel: AssistantViewModel
) {
    val verified by viewModel.verified.collectAsStateWithLifecycle()
    val problem by viewModel.problem.collectAsStateWithLifecycle()
    var showMenu by remember { mutableStateOf(false) }
    val status by viewModel.status.collectAsStateWithLifecycle()
    val leftoverData by viewModel.leftoverData.collectAsStateWithLifecycle()
    val lastSyncedAt by viewModel.lastSyncedAt.collectAsStateWithLifecycle()
    val backupEnabled by viewModel.backupEnabled.collectAsStateWithLifecycle()
    val lastBackupAt by viewModel.lastBackupAt.collectAsStateWithLifecycle()
    val hasAssistant by viewModel.assistantConnected.collectAsStateWithLifecycle()
    val abilities by viewModel.abilities.collectAsStateWithLifecycle()
    val askBeforeAdding by viewModel.askBeforeAdding.collectAsStateWithLifecycle()
    val activity by viewModel.activity.collectAsStateWithLifecycle()
    val setupStep by viewModel.setupStep.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    // The Activity: Google's account picker is shown on top of it.
    val context = LocalContext.current

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showMessage: (String) -> Unit = { text -> scope.launch { snackbarHostState.showSnackbar(text) } }

    var showDisconnect by remember { mutableStateOf(false) }
    var showReplaceKey by remember { mutableStateOf(false) }
    var showSignOut by remember { mutableStateOf(false) }
    var showDeleteLeftover by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.assistant_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.assistant_back)
                        )
                    }
                },
                actions = {
                    if (hasAssistant && setupStep == CloudSyncPreferenceRepository.SETUP_NOT_RUNNING) {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.assistant_more_options))
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.assistant_intro_again)) },
                                onClick = {
                                    showMenu = false
                                    onIntroduction()
                                }
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            if (!status.available) {
                Text(stringResource(R.string.assistant_unavailable), style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            val account = status.account
            val setupRunning = setupStep != CloudSyncPreferenceRepository.SETUP_NOT_RUNNING

            // --- The assistant ---------------------------------------------
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (hasAssistant) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.SmartToy, contentDescription = null, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.size(16.dp))
                    Column {
                        Text(
                            text = stringResource(
                                if (hasAssistant) R.string.assistant_connected else R.string.assistant_not_connected
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(
                                if (hasAssistant) R.string.assistant_connected_body
                                else R.string.assistant_not_connected_body
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            if (!hasAssistant || setupRunning) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = onSetup, enabled = !busy) {
                    Text(
                        stringResource(
                            if (setupRunning) R.string.assistant_continue_setup else R.string.assistant_connect
                        )
                    )
                }
            }

            // A key whose first upload was never checked (replaced, or from
            // another phone): check it now. Until then nothing can be copied.
            LaunchedEffect(hasAssistant, verified, setupRunning) {
                if (hasAssistant && !verified && !setupRunning) viewModel.ensureVerified()
            }
            if (hasAssistant && !setupRunning && !verified) {
                Spacer(Modifier.height(12.dp))
                val failed = problem
                if (failed == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(12.dp))
                        Text(stringResource(R.string.assistant_preparing), style = MaterialTheme.typography.bodyLarge)
                    }
                } else {
                    val copied = stringResource(R.string.assistant_copied_error)
                    Text(failed.line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::ensureVerified) { Text(stringResource(R.string.onboarding_try_again)) }
                        TextButton(onClick = {
                            ClipboardUtils.copy(context, "Assistant setup error", failed.details)
                            showMessage(copied)
                        }) { Text(stringResource(R.string.assistant_copy_details)) }
                    }
                }
                Faded(stringResource(R.string.assistant_preparing_note))
            }
            if (hasAssistant && !setupRunning && verified) {
                val copiedPrompt = stringResource(R.string.assistant_prompt_copied)
                val copyPrompt = {
                    viewModel.promptForCopy()?.let {
                        ClipboardUtils.copy(context, "Assistant instructions", it)
                        showMessage(copiedPrompt)
                    }
                    Unit
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = copyPrompt) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.assistant_prompt_copy))
                }
                Faded(stringResource(R.string.assistant_prompt_note))
            }

            // --- Account ----------------------------------------------------
            SectionTitle(stringResource(R.string.assistant_section_account))
            if (account == null) {
                Faded(stringResource(R.string.assistant_signed_out))
                Spacer(Modifier.height(8.dp))
                Button(onClick = { viewModel.signIn(context) }, enabled = !busy) {
                    Text(stringResource(R.string.assistant_sign_in))
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = account.email ?: stringResource(R.string.assistant_signed_in_no_email),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { showSignOut = true }, enabled = !busy) {
                        Text(stringResource(R.string.assistant_sign_out))
                    }
                }
                CopyRow(
                    label = stringResource(R.string.assistant_user_id),
                    value = account.uid,
                    context = context,
                    onMessage = showMessage
                )

                // --- Backup -------------------------------------------------
                SectionTitle(stringResource(R.string.backup_section))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = backupEnabled, enabled = !busy, role = Role.Switch, onValueChange = viewModel::setBackupEnabled),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.backup_title), style = MaterialTheme.typography.bodyLarge)
                        Faded(stringResource(if (backupEnabled) R.string.backup_body else R.string.backup_body_off))
                    }
                    Spacer(Modifier.size(12.dp))
                    Switch(checked = backupEnabled, onCheckedChange = null, enabled = !busy)
                }
                if (backupEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.backup_last,
                            DateUtils.relativeTime(lastBackupAt) ?: stringResource(R.string.assistant_never)
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                // --- Sync ---------------------------------------------------
                SectionTitle(stringResource(R.string.assistant_section_sync))
                // No switch and no button: connected means syncing, and it
                // happens with the app's own refresh.
                if (hasAssistant) {
                    Faded(stringResource(R.string.assistant_sync_description))
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(
                                R.string.assistant_last_synced,
                                DateUtils.relativeTime(lastSyncedAt) ?: stringResource(R.string.assistant_never)
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f)
                        )
                        if (status.syncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                    }
                } else {
                    Faded(stringResource(R.string.assistant_sync_off))
                }
                if (leftoverData) {
                    Spacer(Modifier.height(12.dp))
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
                            Text(
                                text = stringResource(R.string.assistant_leftover_body),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            TextButton(onClick = { showDeleteLeftover = true }, enabled = !busy) {
                                Text(stringResource(R.string.assistant_leftover_delete))
                            }
                        }
                    }
                }
                status.lastError?.let { error ->
                    val copied = stringResource(R.string.assistant_copied_error)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.assistant_sync_failed, error),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        status.lastErrorDetails?.let { details ->
                            TextButton(onClick = {
                                ClipboardUtils.copy(context, "Cloud sync error", details)
                                showMessage(copied)
                            }) { Text(stringResource(R.string.assistant_copy_details)) }
                        }
                    }
                }

                // --- Packages that wait for a yes --------------------------------
                val waiting = activity.filter { it.isAwaitingApproval }
                if (waiting.isNotEmpty()) {
                    SectionTitle(stringResource(R.string.assistant_section_approval))
                    AssistantApprovalList(
                        waiting = waiting,
                        enabled = !busy,
                        onApprove = viewModel::approve,
                        onDecline = viewModel::decline,
                        onApproveAll = viewModel::approveAll
                    )
                }

                // --- What the assistant may do ---------------------------------
                if (hasAssistant) {
                    SectionTitle(stringResource(R.string.assistant_section_permissions))
                    AssistantAbilitySwitches(
                        abilities = abilities,
                        askBeforeAdding = askBeforeAdding,
                        enabled = !busy,
                        onAbilityChange = viewModel::setAbility,
                        onPackageModeChange = viewModel::setPackageMode
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (verified) {
                            OutlinedButton(onClick = { viewModel.copyKey(context) }, enabled = !busy) {
                                Text(stringResource(R.string.assistant_copy_key))
                            }
                        }
                        OutlinedButton(onClick = { showReplaceKey = true }, enabled = !busy) {
                            Text(stringResource(R.string.assistant_replace_key))
                        }
                    }
                    Faded(stringResource(R.string.assistant_key_warning))
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { showDisconnect = true }, enabled = !busy) {
                            Text(
                                stringResource(R.string.assistant_disconnect),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                // --- What the assistant did --------------------------------------
                val done = activity.filterNot { it.isAwaitingApproval }
                if (hasAssistant || done.isNotEmpty()) {
                    SectionTitle(stringResource(R.string.assistant_section_activity))
                    AssistantActivityList(
                        entries = done,
                        enabled = !busy,
                        onUndo = viewModel::undo,
                        onOpenPackage = onOpenPackage
                    )
                }
            }
        }
    }

    if (showReplaceKey) {
        AlertDialog(
            onDismissRequest = { showReplaceKey = false },
            title = { Text(stringResource(R.string.assistant_replace_key_question)) },
            text = { Text(stringResource(R.string.assistant_replace_key_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showReplaceKey = false
                    viewModel.replaceKey()
                }) { Text(stringResource(R.string.assistant_replace_key)) }
            },
            dismissButton = {
                TextButton(onClick = { showReplaceKey = false }) { Text(stringResource(R.string.assistant_cancel)) }
            }
        )
    }

    if (showDisconnect) {
        // Starts unticked every time the dialog opens.
        var deleteData by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showDisconnect = false },
            title = { Text(stringResource(R.string.assistant_disconnect_question)) },
            text = {
                Column {
                    Text(stringResource(R.string.assistant_disconnect_body))
                    Spacer(Modifier.height(8.dp))
                    DeleteDataOption(checked = deleteData, onCheckedChange = { deleteData = it })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDisconnect = false
                    viewModel.disconnectAssistant(deleteData)
                }) {
                    Text(
                        stringResource(R.string.assistant_disconnect_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnect = false }) { Text(stringResource(R.string.assistant_cancel)) }
            }
        )
    }

    if (showSignOut) {
        SignOutDialog(
            onConfirm = { deleteData ->
                showSignOut = false
                viewModel.signOut(context, deleteData)
            },
            onDismiss = { showSignOut = false }
        )
    }

    if (showDeleteLeftover) {
        AlertDialog(
            onDismissRequest = { showDeleteLeftover = false },
            title = { Text(stringResource(R.string.assistant_leftover_delete_question)) },
            text = { Text(stringResource(R.string.assistant_leftover_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteLeftover = false
                    viewModel.deleteUploadedData()
                }) {
                    Text(
                        stringResource(R.string.assistant_leftover_delete_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteLeftover = false }) {
                    Text(stringResource(R.string.assistant_cancel))
                }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider()
    Spacer(Modifier.height(16.dp))
    Text(text = text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Faded(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
    )
}

/** "Also delete my uploaded data", unticked unless the owner ticks it, with what that does. */
@Composable
private fun DeleteDataOption(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(stringResource(R.string.assistant_delete_data))
    }
    if (checked) {
        Text(
            stringResource(R.string.assistant_delete_data_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}

/** Confirms signing out, with the offer to delete what was uploaded. */
@Composable
private fun SignOutDialog(
    onConfirm: (deleteData: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var deleteData by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.assistant_sign_out_question)) },
        text = {
            Column {
                Text(stringResource(R.string.assistant_stop_body))
                Spacer(Modifier.height(8.dp))
                DeleteDataOption(checked = deleteData, onCheckedChange = { deleteData = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(deleteData) }) { Text(stringResource(R.string.assistant_sign_out)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.assistant_cancel)) } }
    )
}

@Composable
private fun CopyRow(
    label: String,
    value: String,
    context: Context,
    onMessage: (String) -> Unit,
    sensitive: Boolean = false
) {
    val copied = stringResource(R.string.assistant_copied, label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            )
        }
        IconButton(onClick = {
            ClipboardUtils.copy(context, label, value, sensitive)
            onMessage(copied)
        }) {
            Icon(
                imageVector = Icons.Default.ContentCopy,
                contentDescription = stringResource(R.string.assistant_copy_one, label),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
