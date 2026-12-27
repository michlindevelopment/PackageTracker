package com.michlind.packagetracker

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.michlind.packagetracker.data.cloudsync.CloudSyncManager
import com.michlind.packagetracker.util.NotificationUtils
import com.michlind.packagetracker.workers.PackageRefreshWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PackageTrackerApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var cloudSync: CloudSyncManager

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        NotificationUtils.createNotificationChannel(this)
        PackageRefreshWorker.schedule(this)
        // Optional Cloud sync: only starts listening for package changes. It
        // does not touch Firebase until the user has signed in and turned
        // sync on, and does nothing at all in a build without a project.
        cloudSync.start()
    }
}
