package com.michlind.packagetracker.ui.assistantsetup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.data.cloudsync.CloudSyncManager
import com.michlind.packagetracker.data.cloudsync.CloudSyncStatus
import com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantFirstSync
import com.michlind.packagetracker.domain.cloudsync.AssistantKey
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupProgress
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep
import com.michlind.packagetracker.domain.cloudsync.CloudSyncPolicy
import com.michlind.packagetracker.util.ClipboardUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject

/** Why "Getting your packages ready" stopped: one line for the screen, and the report for "Copy details". */
data class FirstSyncProblem(val line: String, val details: String) {
    companion object {
        fun of(failed: AssistantFirstSync.Outcome.Failed, nowMs: Long = System.currentTimeMillis()) = FirstSyncProblem(
            line = if (failed.timedOut) "It is taking too long. Check your connection and try again."
            else "Your packages could not be uploaded. Check your connection and try again.",
            // No key and no address: the detail is scrubbed where it is made.
            details = listOf(
                "Getting your packages ready failed",
                "Step: ${failed.step.name}",
                "Timed out: ${if (failed.timedOut) "yes" else "no"}",
                "Detail: ${AssistantKey.scrub(failed.detail)}",
                "App version: ${BuildConfig.VERSION_NAME}",
                "Time: ${Instant.ofEpochMilli(nowMs)}"
            ).joinToString("\n")
        )
    }
}

/**
 * Drives "Connect your assistant", the guided setup. The step is saved after
 * every move, so leaving midway and coming back continues where it stopped.
 */
@HiltViewModel
class AssistantSetupViewModel @Inject constructor(
    private val cloudSync: CloudSyncManager,
    private val prefs: CloudSyncPreferenceRepository
) : ViewModel() {

    val status: StateFlow<CloudSyncStatus> = cloudSync.status
    /** The abilities that are switched on. */
    val abilities: StateFlow<Set<AssistantAbility>> = combine(
        prefs.allowWrites, prefs.allowAddPackages, prefs.allowUpdateTracking
    ) { _, _, _ -> prefs.abilities() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, prefs.abilities())
    val askBeforeAdding: StateFlow<Boolean> = prefs.askBeforeAdding

    /** What has really been done, from the live state, not from the saved step. */
    val progress: StateFlow<AssistantSetupProgress> =
        combine(cloudSync.status, prefs.assistantConnected, prefs.assistantVerified) { status, connected, verified ->
            AssistantSetupProgress(
                signedIn = status.account != null,
                assistantConnected = connected,
                verified = verified
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, currentProgress())

    /**
     * Data uploaded by an earlier version, with its "Sync my packages"
     * switch, is still in the cloud although nothing is uploaded any more.
     */
    val leftoverData: StateFlow<Boolean> =
        combine(cloudSync.status, prefs.legacySyncEnabled, prefs.assistantConnected) { status, legacy, connected ->
            CloudSyncPolicy.hasLeftoverData(
                legacySyncEnabled = legacy,
                signedIn = status.account != null,
                hasKey = connected
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // Null until the account has been read, so the first frame is not a wrong step.
    private val _step = MutableStateFlow<AssistantSetupStep?>(null)
    val step: StateFlow<AssistantSetupStep?> = _step.asStateFlow()

    private val _signInSkipped = MutableStateFlow(false)
    /** The user was signed in already when the setup was opened, so it starts at the second page. */
    val signInSkipped: StateFlow<Boolean> = _signInSkipped.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _problem = MutableStateFlow<FirstSyncProblem?>(null)
    /** Set when "Getting your packages ready" failed; null while it works. */
    val problem: StateFlow<FirstSyncProblem?> = _problem.asStateFlow()

    private val _promptCopied = MutableStateFlow(false)
    val promptCopied: StateFlow<Boolean> = _promptCopied.asStateFlow()
    private val _keyCopied = MutableStateFlow(false)
    val keyCopied: StateFlow<Boolean> = _keyCopied.asStateFlow()

    /** The assistant had the old kind of login; the second page says so. */
    val migrated: StateFlow<Boolean> = prefs.migrationNotice

    private var prepareJob: Job? = null

    init {
        viewModelScope.launch {
            cloudSync.refreshAccount()
            val saved = AssistantSetupStep.fromSaved(prefs.setupStep.value)
            _signInSkipped.value = currentProgress().signedIn
            moveTo(currentProgress().openAt(saved))
            // Closed during the wait: check again. The link is there already.
            if (_step.value == AssistantSetupStep.PREPARING) prepare()
            // Signed out or disconnected while the setup is open (from
            // "Account"): fall back to the step that needs redoing. And the
            // wait ends by itself once the check has passed.
            progress.collect { now ->
                val current = _step.value ?: return@collect
                // While the link is being made the wait is ahead of what is done; leave it alone.
                if (current == AssistantSetupStep.PREPARING && prepareJob?.isActive == true && !now.verified) return@collect
                val allowed = now.resumeAt(current)
                if (allowed == current) return@collect
                // Signed out: the sign-in page is needed after all.
                if (allowed == AssistantSetupStep.WELCOME) _signInSkipped.value = false
                // A finished setup is not started again by this.
                if (prefs.setupStep.value == CloudSyncPreferenceRepository.SETUP_NOT_RUNNING) _step.value = allowed
                else moveTo(allowed)
            }
        }
    }

    private fun currentProgress() = AssistantSetupProgress(
        signedIn = cloudSync.status.value.account != null,
        assistantConnected = prefs.assistantConnected.value,
        verified = prefs.assistantVerified.value
    )

    private fun moveTo(step: AssistantSetupStep) {
        prefs.setSetupStep(step.ordinal)
        _step.value = step
    }

    /** Copies the instructions. False (and nothing copied) before the first upload was checked. */
    fun copyPrompt(context: Context) {
        val prompt = cloudSync.assistantPrompt()
        if (prompt == null) {
            _message.value = "Your packages are not ready yet."
            return
        }
        ClipboardUtils.copy(context, "Assistant instructions", prompt)
        _promptCopied.value = true
    }

    /**
     * Puts the key on the clipboard, marked as sensitive. It is never shown
     * on screen and never held in this view model.
     */
    fun copyKey(context: Context) {
        viewModelScope.launch {
            // Reading the key decrypts it with the Keystore; keep that off the main thread.
            val key = withContext(Dispatchers.IO) { cloudSync.assistantKey() }
            if (key == null) {
                _message.value = "Your packages are not ready yet."
            } else {
                ClipboardUtils.copy(context, "Assistant key", key, sensitive = true)
                _keyCopied.value = true
            }
        }
    }

    /** The report of the failed wait, for the clipboard. */
    fun copyDetails(context: Context) {
        val details = _problem.value?.details ?: return
        ClipboardUtils.copy(context, "Assistant setup error", details)
        _message.value = "Copied the details"
    }

    fun back() {
        if (_busy.value) return
        val target = _step.value?.previous(_signInSkipped.value) ?: return
        prepareJob?.cancel()
        _problem.value = null
        moveTo(target)
    }

    /**
     * The main button. [activityContext] must be the Activity: on the first
     * page Google's account picker is shown over it.
     */
    fun primary(activityContext: Context) {
        val now = currentProgress()
        when (_step.value ?: return) {
            AssistantSetupStep.WELCOME ->
                if (now.signedIn) moveTo(AssistantSetupStep.PERMISSIONS) else signIn(activityContext)
            AssistantSetupStep.PERMISSIONS -> when {
                !now.signedIn -> moveTo(AssistantSetupStep.WELCOME)
                // Coming back to this page later: nothing to create or check again.
                now.assistantConnected && now.verified -> moveTo(AssistantSetupStep.CONNECT)
                else -> {
                    // "Create key": the link is made as the first part of the wait.
                    moveTo(AssistantSetupStep.PREPARING)
                    prepare()
                }
            }
            AssistantSetupStep.PREPARING -> prepare()
            AssistantSetupStep.CONNECT -> moveTo(AssistantSetupStep.DONE)
            AssistantSetupStep.DONE -> finish()
        }
    }

    /** "Skip for now": the connection is live already, the page keeps both copy buttons. */
    fun skip() {
        if (_step.value == AssistantSetupStep.CONNECT) moveTo(AssistantSetupStep.DONE)
    }

    /** Link (if there is none), first upload, read back with the key. Then the copy page. */
    private fun prepare() {
        if (prepareJob?.isActive == true) return
        _problem.value = null
        prepareJob = viewModelScope.launch {
            when (val outcome = cloudSync.prepareAssistant()) {
                AssistantFirstSync.Outcome.Ready ->
                    if (_step.value == AssistantSetupStep.PREPARING) moveTo(AssistantSetupStep.CONNECT)
                is AssistantFirstSync.Outcome.Failed -> _problem.value = FirstSyncProblem.of(outcome)
            }
        }
    }

    /** The last screen was read: the setup is over. */
    private fun finish() {
        // A later setup (after a disconnect) starts from the top again.
        prefs.setSetupStep(CloudSyncPreferenceRepository.SETUP_NOT_RUNNING)
        val now = currentProgress()
        _signInSkipped.value = now.signedIn
        _step.value = now.openAt(AssistantSetupStep.WELCOME)
    }

    /**
     * The setup was closed. Once the first upload was checked the connection
     * is live, so leaving from the copy page or the last one loses nothing:
     * the setup counts as finished and the page shows "Connected", with both
     * copy buttons.
     */
    fun closed() {
        val step = _step.value ?: return
        val live = currentProgress().let { it.assistantConnected && it.verified }
        if (live && (step == AssistantSetupStep.CONNECT || step == AssistantSetupStep.DONE)) finish()
    }

    fun clearMessage() { _message.value = null }

    private fun signIn(activityContext: Context) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            cloudSync.signIn(activityContext)
                .onSuccess {
                    if (_step.value == AssistantSetupStep.WELCOME) {
                        moveTo(currentProgress().resumeAt(AssistantSetupStep.PERMISSIONS))
                    }
                }
                .onFailure { e ->
                    if (e !is CancellationException) {
                        _message.value = "Sign-in failed: ${AssistantKey.scrub(e.message ?: "unknown error")}"
                    }
                }
            _busy.value = false
        }
    }

    // The switch on the phone and the list in the cloud must agree, so a
    // change that could not be written to the cloud is rolled back. Before
    // the key exists there is nothing in the cloud yet: the choice is kept on
    // the phone and written into the link when it is created.
    fun setAbility(ability: AssistantAbility, value: Boolean) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            cloudSync.setAbility(ability, value)
                .onFailure { e -> _message.value = "Couldn't save: ${AssistantKey.scrub(e.message ?: "unknown error")}" }
            _busy.value = false
        }
    }

    // "Add and update packages": Off, Ask me first or Automatic.
    fun setPackageMode(mode: AssistantPackageMode) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            cloudSync.setPackageMode(mode)
                .onFailure { e -> _message.value = "Couldn't save: ${AssistantKey.scrub(e.message ?: "unknown error")}" }
            _busy.value = false
        }
    }
}
