package com.michlind.packagetracker.ui.signin

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michlind.packagetracker.data.cloudsync.CloudSyncManager
import com.michlind.packagetracker.data.cloudsync.CloudSyncStatus
import com.michlind.packagetracker.data.cloudsync.SignInResult
import com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
import com.michlind.packagetracker.domain.cloudsync.AssistantKey
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Backs the page the side menu's "Sign in" opens. */
@HiltViewModel
class SignInViewModel @Inject constructor(
    private val cloudSync: CloudSyncManager,
    prefs: CloudSyncPreferenceRepository
) : ViewModel() {

    val status: StateFlow<CloudSyncStatus> = cloudSync.status
    val assistantConnected: StateFlow<Boolean> = prefs.assistantConnected

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _result = MutableStateFlow<SignInResult?>(null)
    /** Set once the sign-in on this page went through. */
    val result: StateFlow<SignInResult?> = _result.asStateFlow()

    init {
        viewModelScope.launch { cloudSync.refreshAccount() }
    }

    fun clearMessage() { _message.value = null }

    /** [activityContext] must be the Activity: the account picker is shown over it. */
    fun signIn(activityContext: Context) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            cloudSync.signIn(activityContext)
                .onSuccess { _result.value = it }
                .onFailure { e ->
                    // Backing out of the account picker is not an error.
                    if (e !is CancellationException) {
                        _message.value = "Sign-in failed: ${AssistantKey.scrub(e.message ?: "unknown error")}"
                    }
                }
            _busy.value = false
        }
    }
}
