package com.michlind.packagetracker.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.michlind.packagetracker.R
import com.michlind.packagetracker.data.cloudsync.AssistantActivity
import com.michlind.packagetracker.data.cloudsync.FirebaseCloudStore
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode
import com.michlind.packagetracker.domain.cloudsync.AssistantCommandValidator
import com.michlind.packagetracker.domain.cloudsync.CloudCommandValidator
import com.michlind.packagetracker.util.DateUtils

/*
 * The pieces the setup and the Personal Assistant page share: the switches
 * for what the assistant may do, the approval list and the activity list.
 */

/**
 * What the assistant may do besides reading (which is always on while it is
 * connected and so has no row): the switch for the local courier number, and
 * one choice for adding and updating packages.
 */
@Composable
fun AssistantAbilitySwitches(
    abilities: Set<AssistantAbility>,
    askBeforeAdding: Boolean,
    enabled: Boolean,
    onAbilityChange: (AssistantAbility, Boolean) -> Unit,
    onPackageModeChange: (AssistantPackageMode) -> Unit,
    /** The onboarding's short wording; the page itself explains more. */
    compact: Boolean = false
) {
    AbilityRow(
        title = stringResource(R.string.assistant_write_title),
        description = stringResource(
            if (compact) R.string.assistant_write_short else R.string.assistant_write_description
        ),
        checked = AssistantAbility.SET_LOCAL_TRACKING in abilities,
        enabled = enabled,
        onCheckedChange = { onAbilityChange(AssistantAbility.SET_LOCAL_TRACKING, it) }
    )
    Spacer(Modifier.height(16.dp))
    Text(text = stringResource(R.string.assistant_packages_title), style = MaterialTheme.typography.bodyLarge)
    if (!compact) {
        Text(
            text = stringResource(R.string.assistant_packages_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
        )
    }
    val mode = AssistantPackageMode.of(abilities, askBeforeAdding)
    if (mode == AssistantPackageMode.CUSTOM) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(
                if (AssistantAbility.ADD_PACKAGE in abilities) R.string.assistant_packages_custom_add
                else R.string.assistant_packages_custom_update
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
    Column(modifier = Modifier.selectableGroup()) {
        PackageModeRow(
            AssistantPackageMode.OFF, mode, enabled, onPackageModeChange,
            R.string.assistant_packages_off,
            if (compact) R.string.assistant_packages_off_short else R.string.assistant_packages_off_description
        )
        PackageModeRow(
            AssistantPackageMode.ASK_FIRST, mode, enabled, onPackageModeChange,
            R.string.assistant_packages_ask,
            if (compact) R.string.assistant_packages_ask_short else R.string.assistant_packages_ask_description
        )
        PackageModeRow(
            AssistantPackageMode.AUTOMATIC, mode, enabled, onPackageModeChange,
            R.string.assistant_packages_auto,
            if (compact) R.string.assistant_packages_auto_short else R.string.assistant_packages_auto_description
        )
    }
}

@Composable
private fun PackageModeRow(
    choice: AssistantPackageMode,
    current: AssistantPackageMode,
    enabled: Boolean,
    onChoose: (AssistantPackageMode) -> Unit,
    title: Int,
    description: Int
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = choice == current,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = { onChoose(choice) }
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = choice == current, onClick = null, enabled = enabled)
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(title), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = stringResource(description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        }
    }
}

@Composable
private fun AbilityRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        }
        Spacer(Modifier.size(16.dp))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}

/** The packages that wait for the owner: Approve, Decline, Approve all. */
@Composable
fun AssistantApprovalList(
    waiting: List<AssistantActivity>,
    enabled: Boolean,
    onApprove: (Long) -> Unit,
    onDecline: (Long) -> Unit,
    onApproveAll: () -> Unit
) {
    if (waiting.size > 1) {
        Button(onClick = onApproveAll, enabled = enabled) {
            Text(stringResource(R.string.assistant_approve_all, waiting.size))
        }
        Spacer(Modifier.height(8.dp))
    }
    waiting.forEachIndexed { index, entry ->
        if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        EntryText(entry, detail = entry.summary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onApprove(entry.id) }, enabled = enabled) {
                Text(stringResource(R.string.assistant_approve))
            }
            TextButton(onClick = { onDecline(entry.id) }, enabled = enabled) {
                Text(stringResource(R.string.assistant_decline))
            }
        }
    }
}

/** What the assistant did lately: what, when, the result, and Undo. */
@Composable
fun AssistantActivityList(
    entries: List<AssistantActivity>,
    enabled: Boolean,
    onUndo: (Long) -> Unit,
    onOpenPackage: (Long) -> Unit
) {
    if (entries.isEmpty()) {
        Text(
            text = stringResource(R.string.assistant_activity_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
        )
        return
    }
    entries.forEachIndexed { index, entry ->
        if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                EntryText(
                    entry,
                    // The last line says why a picture was not added, if one was asked for.
                    detail = listOfNotNull(entry.summary, resultText(entry), entry.photoNote)
                        .filter { it.isNotBlank() }.joinToString("\n")
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                if (entry.canUndo) {
                    TextButton(onClick = { onUndo(entry.id) }, enabled = enabled) {
                        Text(stringResource(R.string.assistant_undo))
                    }
                }
                val packageId = entry.packageId
                if (packageId != null && entry.state == FirebaseCloudStore.STATUS_APPLIED) {
                    TextButton(onClick = { onOpenPackage(packageId) }) {
                        Text(stringResource(R.string.assistant_open_package))
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryText(entry: AssistantActivity, detail: String) {
    Text(
        text = "${whatText(entry)}: ${entry.packageName.ifBlank { stringResource(R.string.assistant_activity_unnamed) }}",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
    Text(
        text = listOf(detail, DateUtils.formatDateTime(entry.createdAt)).filter { it.isNotBlank() }.joinToString("\n"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
    )
}

@Composable
private fun whatText(entry: AssistantActivity): String = stringResource(
    when (entry.type) {
        AssistantCommandValidator.TYPE_ADD_PACKAGE -> R.string.assistant_activity_add
        AssistantCommandValidator.TYPE_UPDATE_TRACKING -> R.string.assistant_activity_update
        CloudCommandValidator.TYPE_SET_LOCAL_TRACKING -> R.string.assistant_activity_local
        else -> R.string.assistant_activity_other
    }
)

@Composable
private fun resultText(entry: AssistantActivity): String = when (entry.state) {
    FirebaseCloudStore.STATUS_APPLIED -> stringResource(
        if (entry.isTakenOver) R.string.assistant_result_taken_over else R.string.assistant_result_applied
    )
    FirebaseCloudStore.STATUS_UNDONE -> stringResource(R.string.assistant_result_undone)
    FirebaseCloudStore.STATUS_AWAITING_APPROVAL -> stringResource(R.string.assistant_result_waiting)
    else -> stringResource(R.string.assistant_result_rejected, reasonText(entry.reason))
}

@Composable
private fun reasonText(reason: String?): String = stringResource(
    when (reason) {
        AssistantCommandValidator.REASON_DUPLICATE -> R.string.assistant_reason_duplicate
        AssistantCommandValidator.REASON_DECLINED -> R.string.assistant_reason_declined
        AssistantCommandValidator.REASON_TRACKING_LOCKED -> R.string.assistant_reason_tracking_locked
        AssistantCommandValidator.REASON_PRICE_LOCKED -> R.string.assistant_reason_price_locked
        AssistantCommandValidator.REASON_PACKAGE_RECEIVED -> R.string.assistant_reason_received
        AssistantCommandValidator.REASON_NOTHING_TO_CHANGE -> R.string.assistant_reason_nothing
        CloudCommandValidator.REASON_UNKNOWN_PACKAGE -> R.string.assistant_reason_unknown_package
        CloudCommandValidator.REASON_SENDER_NOT_ALLOWED -> R.string.assistant_reason_not_allowed
        else -> R.string.assistant_reason_invalid
    }
)
