package com.michlind.packagetracker.domain.cloudsync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Counts changes to the stored packages. The repository bumps it on every
 * write; Cloud sync watches it to know when a fresh snapshot is due. It holds
 * no reference to either side, which keeps the two from depending on each other.
 */
@Singleton
class PackageChangeNotifier @Inject constructor() {
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    fun notifyChanged() {
        _version.update { it + 1 }
    }
}
