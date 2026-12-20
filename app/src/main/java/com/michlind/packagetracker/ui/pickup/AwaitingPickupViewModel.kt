package com.michlind.packagetracker.ui.pickup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michlind.packagetracker.data.repository.SmsRepository
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.repository.PackageRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AwaitingPickupUiState(
    // True only until the first emission, so the empty state doesn't flash.
    val isLoading: Boolean = true,
    val items: List<PickupItem> = emptyList()
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AwaitingPickupViewModel @Inject constructor(
    repository: PackageRepository,
    private val smsRepository: SmsRepository
) : ViewModel() {

    private val pickupPackages = repository.getActivePackages()
        .map { list -> list.filter { it.status == PackageStatus.AWAITING_PICKUP } }
        .distinctUntilChanged()

    val uiState: StateFlow<AwaitingPickupUiState> = pickupPackages
        .flatMapLatest { packages ->
            val needles = packages.flatMap { it.smsNeedles() }.distinct()
            if (needles.isEmpty()) {
                flowOf(buildPickupItems(packages, emptyList()))
            } else {
                smsRepository.observeForTrackingNumbers(needles)
                    .map { sms -> buildPickupItems(packages, sms) }
            }
        }
        .map { AwaitingPickupUiState(isLoading = false, items = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AwaitingPickupUiState())

    /**
     * Ask the SMS plugin for fresh messages about the parcels on screen, so a
     * pickup SMS that arrived since the last sync shows without a manual
     * refresh. No-op without the plugin.
     */
    fun scanSms() {
        viewModelScope.launch {
            val needles = uiState.value.items
                .flatMap { item -> item.packages.flatMap { it.smsNeedles() } }
                .distinct()
            if (needles.isNotEmpty() && smsRepository.hasPermission()) {
                smsRepository.scanForTrackingNumbers(needles)
            }
        }
    }
}
