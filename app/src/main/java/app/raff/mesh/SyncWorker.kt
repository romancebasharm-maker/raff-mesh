package app.raff.mesh

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.raff.site.Sync
import java.util.concurrent.TimeUnit

/** Exchanges messages with the owner's RAFF account even after Android has closed the app. */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result =
        if (RaffMesh.get(applicationContext).syncNow() == Sync.OFFLINE) Result.retry() else Result.success()

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** As soon as there is internet, and then now and then. */
        fun schedule(context: Context) {
            val manager = WorkManager.getInstance(context)
            manager.enqueueUniqueWork(
                "raff-sync", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequest.Builder(SyncWorker::class.java).setConstraints(online).build(),
            )
            manager.enqueueUniquePeriodicWork(
                "raff-check", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequest.Builder(SyncWorker::class.java, 15, TimeUnit.MINUTES).setConstraints(online).build(),
            )
        }
    }
}
