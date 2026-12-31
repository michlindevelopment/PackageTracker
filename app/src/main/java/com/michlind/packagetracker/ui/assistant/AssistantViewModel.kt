package com.michlind.packagetracker.ui.assistant

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michlind.packagetracker.data.cloudsync.AssistantActivity
import com.michlind.packagetracker.data.cloudsync.AssistantCommandProcessor
import com.michlind.packagetracker.data.cloudsync.CloudSyncManager
import com.michlind.packagetracker.data.cloudsync.CloudSyncStatus
import com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
import com.michlind.packagetracker.domain.cloudsync.AssistantKey
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantFirstSync
import com.michlind.packagetracker.ui.assistantsetup.FirstSyncProblem
import kotlinx.coroutines.Job
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode
import com.michlind.packagetracker.domain.cloudsync.CloudSyncPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import com.michlind.packagetracker.util.ClipboardUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Backs the "Personal Assistant" page: account, sync and the connected assistant. */
@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val cloudSync: CloudSyncManager,
    private val prefs: CloudSyncPreferenceRepository,
    private val assistantCommands: AssistantCommandProcessor
) : ViewModel() {

    val status: StateFlow<CloudSyncStatus> = cloudSync.status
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
    val lastSyncedAt: StateFlow<Long> = prefs.lastSyncedAt
    val backupEnabled: StateFlow<Boolean> = prefs.backupEnabled
    val lastBackupAt: StateFlow<Long> = prefs.lastBackupAt
    val assistantConnected: StateFlow<Boolean> = prefs.assistantConnected
    /** The abilities that are switched on. */
    val abilities: StateFlow<Set<AssistantAbility>> = combine(
        prefs.allowWrites, prefs.allowAddPackages, prefs.allowUpdateTracking
    ) { _, _, _ -> prefs.abilities() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, prefs.abilities())
    val askBeforeAdding: StateFlow<Boolean> = prefs.askBeforeAdding

    /** What the assistant did lately, newest first. */
    val activity: StateFlow<List<AssistantActivity>> = assistantCommands.activity
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    /** Where "Connect your assistant" was left, or SETUP_NOT_RUNNING. */
    val setupStep: StateFlow<Int> = prefs.setupStep

    private val _busy = MutableStateFlow(false)
    /** A sign-in, a sharing change or a deletion is in flight. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch { cloudSync.refreshAccount() }
    }

    fun clearMessage() { _message.value = null }

    fun setBackupEnabled(value: Boolean) = cloudSync.setBackupEnabled(value)

    /** [activityContext] must be the Activity: the account picker is shown over it. */
    fun signIn(activityContext: Context) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            cloudSync.signIn(activityContext).onFailure { e ->
                // Backing out of the account picker is not an error.
                if (e !is CancellationException) {
                    _message.value = "Sign-in failed: ${AssistantKey.scrub(e.message ?: "unknown error")}"
                }
            }
            _busy.value = false
        }
    }

    /** Signs out; with [deleteData] the uploaded data is deleted first. */
    fun signOut(activityContext: Context, deleteData: Boolean) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            if (deleteData && !deleteCloudData()) {
                // Stay signed in: after signing out the data could no longer be deleted.
                _busy.value = false
                return@launch
            }
            cloudSync.signOut(activityContext)
            _busy.value = false
        }
    }

    /** Deletes what an earlier version uploaded (see [leftoverData]). */
    fun deleteUploadedData() {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            deleteCloudData()
            _busy.value = false
        }
    }

    private suspend fun deleteCloudData(): Boolean =
        cloudSync.deleteCloudData().fold(
            onSuccess = {
                _message.value = "Your uploaded data was deleted."
                true
            },
            onFailure = { e ->
                _message.value = "Couldn't delete your uploaded data: ${AssistantKey.scrub(e.message ?: "unknown error")}"
                false
            }
        )

    /**
     * The instructions to paste to the assistant. They hold no secret. Null
     * until the first upload was checked: an assistant given them earlier
     * would find nothing to read.
     */
    fun promptForCopy(): String? = cloudSync.assistantPrompt()

    /** The first summary was uploaded and read back with the key; until then nothing can be copied. */
    val verified: StateFlow<Boolean> = prefs.assistantVerified

    private val _problem = MutableStateFlow<FirstSyncProblem?>(null)
    /** Why the check of the first upload failed, null while it works or when it passed. */
    val problem: StateFlow<FirstSyncProblem?> = _problem.asStateFlow()

    private var prepareJob: Job? = null

    /**
     * A key whose first upload was never checked (a new key after "Replace
     * key", or one that came from another phone): upload and read it back.
     * Never creates a link; without one it does nothing.
     */
    fun ensureVerified() {
        if (!prefs.assistantConnected.value || prefs.assistantVerified.value) return
        if (prepareJob?.isActive == true) return
        _problem.value = null
        prepareJob = viewModelScope.launch {
            val outcome = cloudSync.prepareAssistant()
            if (outcome is AssistantFirstSync.Outcome.Failed) _problem.value = FirstSyncProblem.of(outcome)
        }
    }

    /** Puts the key on the clipboard, marked as sensitive. It is never shown on screen. */
    fun copyKey(context: Context) {
        viewModelScope.launch {
            // Reading the key decrypts it with the Keystore; keep that off the main thread.
            val key = withContext(Dispatchers.IO) { cloudSync.assistantKey() }
            if (key == null) {
                _message.value = "There is no key on this phone. Refresh your packages once, or replace the key."
            } else {
                ClipboardUtils.copy(context, "Assistant key", key, sensitive = true)
                _message.value = "Copied the key"
            }
        }
    }

    /** Makes a new key; the old one stops working at once. */
    fun replaceKey() {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            cloudSync.replaceAssistantKey()
                .onSuccess { _message.value = "New key created. Copy it and give it to your assistant." }
                .onFailure { e -> _message.value = "Couldn't replace the key: ${AssistantKey.scrub(e.message ?: "unknown error")}" }
            _busy.value = false
        }
    }

    /**
     * Disconnects the assistant; its summary is no longer uploaded. With
     * [deleteData] everything that was uploaded is deleted as well; that
     * deletion disconnects by itself, key first.
     */
    fun disconnectAssistant(deleteData: Boolean) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val result = if (deleteData) cloudSync.deleteCloudData() else cloudSync.disconnectAssistant()
            result
                .onSuccess {
                    _message.value =
                        if (deleteData) "Assistant disconnected and your uploaded data was deleted."
                        else "Assistant disconnected. Its key no longer works."
                }
                .onFailure { e -> _message.value = "Couldn't disconnect: ${AssistantKey.scrub(e.message ?: "unknown error")}" }
            _busy.value = false
        }
    }

    // The switch on the phone and the list in the cloud must agree, so a
    // change that could not be written to the cloud is rolled back.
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

    fun undo(activityId: Long) = act {
        if (!assistantCommands.undo(activityId)) {
            _message.value = "Nothing was undone. If this package is now your AliExpress order, delete it yourself."
        }
    }

    fun approve(activityId: Long) = act {
        if (!assistantCommands.approve(activityId)) _message.value = "Not added. See the list below for the reason."
    }

    fun decline(activityId: Long) = act { assistantCommands.decline(activityId) }

    fun approveAll() = act {
        val added = assistantCommands.approveAll()
        _message.value = if (added == 1) "1 package added." else "$added packages added."
    }

    private fun act(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "That did not work: ${AssistantKey.scrub(e.message ?: "unknown error")}"
            } finally {
                _busy.value = false
            }
        }
    }
}
