package com.michlind.packagetracker.workers

import android.content.Context
import android.util.Log
import com.michlind.packagetracker.data.cloudsync.CloudSyncManager
import kotlinx.coroutines.CancellationException
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.michlind.packagetracker.data.preferences.NotificationPreferenceRepository
import com.michlind.packagetracker.data.repository.SmsRepository
import com.michlind.packagetracker.domain.repository.AUTO_REFRESH_MIN_AGE_MS
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.util.NotificationUtils
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class PackageRefreshWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repository: PackageRepository,
    private val smsRepository: SmsRepository,
    private val notificationPrefs: NotificationPreferenceRepository,
    private val cloudSync: CloudSyncManager
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Cloud sync (optional, a no-op unless an assistant is connected) is
        // part of this refresh: the assistant's requests are applied first,
        // the snapshot is uploaded after. Runs on every hourly pass, changed
        // or not: the reader treats a snapshot older than a few hours as
        // stale. It reports its own failures and must never change the
        // outcome of the refresh.
        try {
            cloudSync.beforeRefresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PackageRefreshWorker", "cloud sync failed", e)
        }
        val result = refreshPackages()
        try {
            // Wait for it: the process may be stopped once this worker returns.
            cloudSync.afterRefresh().join()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PackageRefreshWorker", "cloud sync failed", e)
        }
        return result
    }

    private suspend fun refreshPackages(): Result {
        return try {
            // Skip what the app (or the previous run) looked up recently, so
            // the hourly run doesn't repeat a sync the user just did.
            val staleBefore = System.currentTimeMillis() - AUTO_REFRESH_MIN_AGE_MS
            val eligible = repository.getPackagesEligibleForRefresh()
            val notify = notificationPrefs.enabled.value

            // The courier's pickup SMS can arrive when Cainiao has nothing new,
            // so look for it on every run, not only when a lookup is due.
            // No-op without the SMS plugin.
            runCatching {
                smsRepository.scanForTrackingNumbers(
                    eligible.map { it.trackingNumber } + repository.getActiveLocalTrackingNumbers()
                )
                val moved = repository.applySmsPickupStatus()
                if (notify) eligible.filter { it.id in moved }.forEach { pkg ->
                    val updated = repository.getPackageById(pkg.id)
                    NotificationUtils.sendStatusUpdateNotification(
                        context = applicationContext,
                        packageId = pkg.id,
                        packageName = pkg.name.ifBlank { pkg.trackingNumber },
                        newStatus = updated?.let { com.michlind.packagetracker.domain.cloudsync.AssistantStages.statusLabel(it) } ?: "Updated",
                        photoUri = updated?.photoUri ?: pkg.photoUri
                    )
                }
            }

            val packages = eligible.filter { it.lastUpdated < staleBefore }
            if (packages.isEmpty()) return Result.success()

            // One request for every package, same as the home screen's sync.
            // If Cainiao's bot wall blocks it, the next hourly run tries again.
            repository.refreshTrackingNumbers(packages.map { it.trackingNumber })
                .onSuccess { changes ->
                    packages.forEach { pkg ->
                        if (changes[pkg.id] == true && notify) {
                            val updated = repository.getPackageById(pkg.id)
                            NotificationUtils.sendStatusUpdateNotification(
                                context = applicationContext,
                                packageId = pkg.id,
                                packageName = pkg.name.ifBlank { pkg.trackingNumber },
                                newStatus = updated?.let { com.michlind.packagetracker.domain.cloudsync.AssistantStages.statusLabel(it) } ?: "Updated",
                                photoUri = updated?.photoUri ?: pkg.photoUri
                            )
                        }
                    }
                }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "package_refresh_periodic"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<PackageRefreshWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            // UPDATE policy so changes to the interval propagate to installs
            // that already have the previous schedule registered (KEEP would
            // silently retain the old interval).
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
