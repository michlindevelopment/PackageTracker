package com.michlind.packagetracker.ui.assistantsetup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.michlind.packagetracker.R
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep

/**
 * "Connect your assistant" as a guided setup: the four pages of
 * [AssistantOnboarding], driven by what has really been done. Closing it
 * midway keeps the place.
 */
@Composable
fun AssistantSetupScreen(
    onClose: () -> Unit,
    onManage: () -> Unit,
    viewModel: AssistantSetupViewModel = hiltViewModel()
) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val step by viewModel.step.collectAsStateWithLifecycle()
    val signInSkipped by viewModel.signInSkipped.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val leftoverData by viewModel.leftoverData.collectAsStateWithLifecycle()
    val abilities by viewModel.abilities.collectAsStateWithLifecycle()
    val askBeforeAdding by viewModel.askBeforeAdding.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val migrated by viewModel.migrated.collectAsStateWithLifecycle()
    val problem by viewModel.problem.collectAsStateWithLifecycle()
    val promptCopied by viewModel.promptCopied.collectAsStateWithLifecycle()
    val keyCopied by viewModel.keyCopied.collectAsStateWithLifecycle()
    // The Activity: Google's account picker is shown on top of it.
    val context = LocalContext.current

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    val current = step
    // The system back button goes one page back, like the arrow.
    BackHandler(enabled = current?.previous(signInSkipped) != null) { viewModel.back() }

    when {
        !status.available -> Surface(Modifier.fillMaxSize()) {
            Text(
                text = stringResource(R.string.assistant_setup_unavailable),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(24.dp)
            )
        }
        current == null -> Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        else -> AssistantOnboarding(
            ui = OnboardingUi(
                step = current,
                signedIn = progress.signedIn,
                ready = progress.assistantConnected && progress.verified,
                busy = busy,
                abilities = abilities,
                askBeforeAdding = askBeforeAdding,
                promptCopied = promptCopied,
                keyCopied = keyCopied,
                problem = problem?.line,
                leftoverData = leftoverData,
                migrated = migrated,
                signInSkipped = signInSkipped
            ),
            actions = OnboardingActions(
                onClose = {
                    viewModel.closed()
                    onClose()
                },
                onBack = viewModel::back,
                onPrimary = { viewModel.primary(context) },
                onSkip = viewModel::skip,
                onAbilityChange = viewModel::setAbility,
                onPackageModeChange = viewModel::setPackageMode,
                onCopyPrompt = { viewModel.copyPrompt(context) },
                onCopyKey = { viewModel.copyKey(context) },
                onCopyDetails = { viewModel.copyDetails(context) },
                onManage = onManage
            ),
            snackbarHostState = snackbarHostState
        )
    }
}

/**
 * "See the introduction again": the same four pages for someone who is
 * connected already. Nothing is created, changed or checked; the switches
 * show what is set and cannot be moved here, and the copy cards work as the
 * buttons on the page do.
 */
@Composable
fun AssistantIntroduction(
    abilities: Set<AssistantAbility>,
    askBeforeAdding: Boolean,
    onCopyPrompt: () -> Boolean,
    onCopyKey: () -> Unit,
    onClose: () -> Unit
) {
    val pages = remember { listOf(AssistantSetupStep.WELCOME, AssistantSetupStep.PERMISSIONS, AssistantSetupStep.CONNECT, AssistantSetupStep.DONE) }
    var index by rememberSaveable { mutableStateOf(0) }
    var promptCopied by rememberSaveable { mutableStateOf(false) }
    var keyCopied by rememberSaveable { mutableStateOf(false) }
    BackHandler { if (index > 0) index-- else onClose() }
    AssistantOnboarding(
        ui = OnboardingUi(
            step = pages[index],
            signedIn = true,
            ready = true,
            busy = false,
            abilities = abilities,
            askBeforeAdding = askBeforeAdding,
            promptCopied = promptCopied,
            keyCopied = keyCopied,
            preview = true
        ),
        actions = OnboardingActions(
            onClose = onClose,
            onBack = { if (index > 0) index-- },
            onPrimary = { if (index < pages.lastIndex) index++ else onClose() },
            onCopyPrompt = { if (onCopyPrompt()) promptCopied = true },
            onCopyKey = {
                onCopyKey()
                keyCopied = true
            }
        )
    )
}
