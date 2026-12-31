package com.michlind.packagetracker.ui.assistantsetup

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.michlind.packagetracker.R
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep
import com.michlind.packagetracker.ui.assistant.AssistantAbilitySwitches

/** Everything the onboarding shows. It holds no key, no email and no package. */
data class OnboardingUi(
    val step: AssistantSetupStep,
    val signedIn: Boolean,
    /** The first upload was checked: "Create key" has become "Continue". */
    val ready: Boolean,
    val busy: Boolean,
    val abilities: Set<AssistantAbility>,
    val askBeforeAdding: Boolean,
    val promptCopied: Boolean = false,
    val keyCopied: Boolean = false,
    /** Set while the wait shows an error instead of the progress. */
    val problem: String? = null,
    val leftoverData: Boolean = false,
    val migrated: Boolean = false,
    /** "See the introduction again": the pages are only shown, nothing is created or changed. */
    val preview: Boolean = false,
    /** Signed in before the setup was opened: it has no sign-in page. */
    val signInSkipped: Boolean = false
) {
    val previous: AssistantSetupStep? get() = step.previous(signInSkipped)
    val page: Int get() = if (signInSkipped) step.page - 1 else step.page
    val pageCount: Int get() = if (signInSkipped) AssistantSetupStep.pageCount - 1 else AssistantSetupStep.pageCount
}

class OnboardingActions(
    val onClose: () -> Unit,
    val onBack: () -> Unit,
    /** The main button of the page. */
    val onPrimary: () -> Unit,
    val onSkip: () -> Unit = {},
    val onAbilityChange: (AssistantAbility, Boolean) -> Unit = { _, _ -> },
    val onPackageModeChange: (AssistantPackageMode) -> Unit = {},
    val onCopyPrompt: () -> Unit = {},
    val onCopyKey: () -> Unit = {},
    val onCopyDetails: () -> Unit = {},
    /** The account controls; null hides the entry. */
    val onManage: (() -> Unit)? = null
)

/**
 * "Connect your assistant": four short pages, each one picture, a title, one
 * line and one main button, with the longer explanation behind "Learn more".
 * Stateless, so the real setup, "See the introduction again" and the
 * screenshot tests all draw the same thing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantOnboarding(
    ui: OnboardingUi,
    actions: OnboardingActions,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    var learnMore by rememberSaveable { mutableStateOf(false) }
    val calm = reducedMotion()

    Scaffold(
        topBar = { TopRow(ui, actions) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = { BottomButtons(ui, actions) }
    ) { padding ->
        AnimatedContent(
            targetState = ui.step to (ui.problem != null),
            transitionSpec = {
                if (calm) EnterTransition.None togetherWith ExitTransition.None
                else {
                    val forward = targetState.first.ordinal >= initialState.first.ordinal
                    (fadeIn(tween(260)) + slideInHorizontally(tween(260)) { if (forward) it / 10 else -it / 10 }) togetherWith
                        fadeOut(tween(120))
                }
            },
            label = "onboarding page",
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) { (step, hasProblem) ->
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // A short screen or a large font: a smaller picture leaves the room to the words.
                val art = when {
                    maxHeight < 420.dp -> 88.dp
                    maxHeight < 560.dp -> 120.dp
                    else -> 168.dp
                }
                val pageHeight = maxHeight
                val needsRoom = step == AssistantSetupStep.PERMISSIONS || step == AssistantSetupStep.CONNECT
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        // With room to spare the page sits in the middle, a little above
                        // centre; without, it starts at the top and scrolls.
                        .heightIn(min = pageHeight)
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (ui.leftoverData && actions.onManage != null) {
                        Notice(stringResource(R.string.assistant_leftover_body), stringResource(R.string.assistant_leftover_review), actions.onManage)
                    }
                    Spacer(Modifier.height(if (needsRoom) 4.dp else 24.dp))
                    AssistantIllustration(
                        art = artOf(step, hasProblem),
                        modifier = Modifier.size(if (needsRoom) art * 0.7f else art)
                    )
                    Spacer(Modifier.height(if (needsRoom) 12.dp else 24.dp))
                    Text(
                        text = stringResource(titleOf(step, hasProblem)),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() }
                    )
                    Spacer(Modifier.height(10.dp))
                    when (step) {
                        AssistantSetupStep.WELCOME -> Line(stringResource(R.string.onboarding_welcome_line))
                        AssistantSetupStep.PERMISSIONS -> PermissionsPage(ui, actions)
                        AssistantSetupStep.PREPARING -> PreparingPage(ui.problem)
                        AssistantSetupStep.CONNECT -> ConnectPage(ui, actions)
                        AssistantSetupStep.DONE -> DonePage()
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { learnMore = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.onboarding_learn_more))
                    }
                    // Lifts the page above the exact centre on a tall screen.
                    Spacer(Modifier.height(if (pageHeight > 640.dp) 72.dp else 8.dp))
                }
            }
        }
    }

    if (learnMore) {
        ModalBottomSheet(onDismissRequest = { learnMore = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 32.dp)
            ) {
                Text(
                    text = stringResource(titleOf(ui.step, false)),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(Modifier.height(12.dp))
                Text(text = stringResource(moreOf(ui.step)), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

private fun artOf(step: AssistantSetupStep, problem: Boolean): AssistantArt = when (step) {
    AssistantSetupStep.WELCOME -> AssistantArt.WELCOME
    AssistantSetupStep.PERMISSIONS -> AssistantArt.PERMISSIONS
    AssistantSetupStep.PREPARING -> if (problem) AssistantArt.PROBLEM else AssistantArt.PREPARING
    AssistantSetupStep.CONNECT -> AssistantArt.CONNECT
    AssistantSetupStep.DONE -> AssistantArt.DONE
}

private fun titleOf(step: AssistantSetupStep, problem: Boolean): Int = when (step) {
    AssistantSetupStep.WELCOME -> R.string.onboarding_welcome_title
    AssistantSetupStep.PERMISSIONS -> R.string.onboarding_permissions_title
    AssistantSetupStep.PREPARING ->
        if (problem) R.string.onboarding_problem_title else R.string.onboarding_preparing_title
    AssistantSetupStep.CONNECT -> R.string.onboarding_connect_title
    AssistantSetupStep.DONE -> R.string.onboarding_done_title
}

private fun moreOf(step: AssistantSetupStep): Int = when (step) {
    AssistantSetupStep.WELCOME -> R.string.onboarding_welcome_more
    AssistantSetupStep.PERMISSIONS -> R.string.onboarding_permissions_more
    AssistantSetupStep.PREPARING -> R.string.onboarding_preparing_more
    AssistantSetupStep.CONNECT -> R.string.onboarding_connect_more
    AssistantSetupStep.DONE -> R.string.onboarding_done_more
}

/** Animations are off in the system settings ("Remove animations"). */
@Composable
private fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

@Composable
private fun TopRow(ui: OnboardingUi, actions: OnboardingActions) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(56.dp)
            .padding(horizontal = 4.dp)
    ) {
        val canGoBack = ui.previous != null
        IconButton(
            onClick = if (canGoBack) actions.onBack else actions.onClose,
            enabled = !ui.busy || !canGoBack,
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            if (canGoBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.assistant_setup_back))
            } else {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.assistant_setup_close))
            }
        }
        val page = stringResource(R.string.onboarding_page, ui.page + 1, ui.pageCount)
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .clearAndSetSemantics { contentDescription = page },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(ui.pageCount) { index ->
                val current = index == ui.page
                Box(
                    Modifier
                        .size(width = if (current) 22.dp else 8.dp, height = 8.dp)
                        .background(
                            if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape
                        )
                )
            }
        }
        Row(modifier = Modifier.align(Alignment.CenterEnd)) {
            if (canGoBack) {
                // Leaving midway keeps the place.
                IconButton(onClick = actions.onClose) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.assistant_setup_close))
                }
            } else if (ui.signedIn && !ui.preview && actions.onManage != null) {
                TextButton(onClick = actions.onManage, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.assistant_setup_manage))
                }
            }
        }
    }
}

@Composable
private fun BottomButtons(ui: OnboardingUi, actions: OnboardingActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(top = 8.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val bothCopied = ui.promptCopied && ui.keyCopied
        when (ui.step) {
            AssistantSetupStep.WELCOME ->
                if (ui.signedIn || ui.preview) MainButton(R.string.onboarding_continue, !ui.busy, false, actions.onPrimary)
                else GoogleButton(enabled = !ui.busy, busy = ui.busy, onClick = actions.onPrimary)
            AssistantSetupStep.PERMISSIONS -> MainButton(
                if (ui.ready || ui.preview) R.string.onboarding_continue else R.string.assistant_setup_key_create,
                !ui.busy, ui.busy, actions.onPrimary
            )
            AssistantSetupStep.PREPARING ->
                if (ui.problem != null) {
                    MainButton(R.string.onboarding_try_again, true, false, actions.onPrimary)
                    QuietButton(R.string.assistant_copy_details, actions.onCopyDetails)
                } else {
                    // Nothing to press while it works; the space stays so the page does not jump.
                    Spacer(Modifier.height(52.dp))
                }
            AssistantSetupStep.CONNECT -> {
                MainButton(R.string.onboarding_done, bothCopied || ui.preview, false, actions.onPrimary)
                if (!bothCopied && !ui.preview) QuietButton(R.string.onboarding_skip, actions.onSkip)
            }
            AssistantSetupStep.DONE -> MainButton(R.string.assistant_setup_finish, true, false, actions.onPrimary)
        }
    }
}

@Composable
internal fun MainButton(label: Int, enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
        }
        Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun QuietButton(label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(label)) }
}

/** Google's standard sign-in button: neutral surface, thin outline, the "G" and the fixed wording. */
@Composable
internal fun GoogleButton(enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    val dark = isSystemInDarkTheme()
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(26.dp),
        color = if (dark) Color(0xFF131314) else Color.White,
        contentColor = if (dark) Color(0xFFE3E3E3) else Color(0xFF1F1F1F),
        border = BorderStroke(1.dp, if (dark) Color(0xFF8E918F) else Color(0xFF747775)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Image(painterResource(R.drawable.ic_google_g), contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.onboarding_google),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun Line(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}

/** A fact the user must not miss: an icon and one line, on a tinted strip. */
@Composable
private fun Fact(text: String, lock: Boolean = false) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (lock) Icons.Outlined.Lock else Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, top = 10.dp, end = 6.dp)) {
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
        }
    }
}

@Composable
private fun PermissionsPage(ui: OnboardingUi, actions: OnboardingActions) {
    Fact(stringResource(R.string.onboarding_permissions_fact))
    if (ui.migrated) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.onboarding_permissions_migrated),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(12.dp))
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            AssistantAbilitySwitches(
                abilities = ui.abilities,
                askBeforeAdding = ui.askBeforeAdding,
                enabled = !ui.busy && !ui.preview,
                onAbilityChange = actions.onAbilityChange,
                onPackageModeChange = actions.onPackageModeChange,
                compact = true
            )
        }
    }
}

@Composable
private fun PreparingPage(problem: String?) {
    if (problem != null) {
        Line(problem)
        return
    }
    Line(stringResource(R.string.onboarding_preparing_line))
    Spacer(Modifier.height(20.dp))
    val bar = Modifier
        .fillMaxWidth(0.6f)
        .height(6.dp)
    // A preview or a screenshot cannot wait for an animation that never ends.
    if (LocalInspectionMode.current) LinearProgressIndicator(progress = { 0.6f }, modifier = bar)
    else LinearProgressIndicator(modifier = bar)
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun ConnectPage(ui: OnboardingUi, actions: OnboardingActions) {
    Fact(stringResource(R.string.onboarding_connect_fact), lock = true)
    Spacer(Modifier.height(12.dp))
    CopyCard(
        number = "1",
        title = stringResource(R.string.onboarding_card_prompt),
        line = stringResource(R.string.onboarding_card_prompt_line),
        copied = ui.promptCopied,
        onClick = actions.onCopyPrompt
    )
    Spacer(Modifier.height(10.dp))
    CopyCard(
        number = "2",
        title = stringResource(R.string.onboarding_card_key),
        line = stringResource(R.string.onboarding_card_key_line),
        copied = ui.keyCopied,
        onClick = actions.onCopyKey
    )
}

/** A big card that copies on tap and then shows a check. */
@Composable
private fun CopyCard(number: String, title: String, line: String, copied: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val copyLabel = stringResource(if (copied) R.string.onboarding_copied else R.string.onboarding_copy)
    Surface(
        onClick = onClick,
        color = if (copied) scheme.primaryContainer else scheme.surfaceContainerHigh,
        contentColor = if (copied) scheme.onPrimaryContainer else scheme.onSurface,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(if (copied) Color(0xFF16A34A) else scheme.primary, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (copied) {
                    Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                } else {
                    Text(number, color = scheme.onPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(line, style = MaterialTheme.typography.bodyMedium, color = LocalContentColorFaded())
            }
            Spacer(Modifier.width(8.dp))
            if (copied) {
                Text(copyLabel, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(Icons.Default.ContentCopy, contentDescription = copyLabel, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun LocalContentColorFaded(): Color =
    androidx.compose.material3.LocalContentColor.current.copy(alpha = 0.72f)

@Composable
private fun DonePage() {
    Line(stringResource(R.string.onboarding_done_line))
    Spacer(Modifier.height(14.dp))
    // What to type, shown as the message it will be.
    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
    ) {
        Text(
            text = stringResource(R.string.onboarding_done_question),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
        )
    }
    Spacer(Modifier.height(8.dp))
}

@Suppress("unused")
private val Unused: Dp = 0.dp
