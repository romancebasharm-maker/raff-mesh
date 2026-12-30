package app.raff.mesh

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.raff.site.RaffSite
import app.raff.site.Upload

/**
 * Copies the messages written on this phone to the owner's RAFF account once there is internet.
 * Each phone uploads only its own, under their ids, so repeating a request never makes a second copy.
 */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val mesh = RaffMesh.get(applicationContext)
        while (!isStopped) {
            val session = mesh.account.current.value?.session ?: return Result.success()
            val batch = mesh.dao.toUpload(session.accountId, RaffSite.BATCH)
            if (batch.isEmpty()) return Result.success()
            when (val answer = mesh.site.upload(session, batch.map { it.outgoing() })) {
                is Upload.Done -> {
                    mesh.dao.setSynced(answer.saved.toList(), ChatMessage.SAVED)
                    mesh.dao.setSynced(answer.refused.toList(), ChatMessage.REFUSED)
                    if (batch.none { it.id in answer.saved || it.id in answer.refused }) return Result.retry()
                }
                Upload.SignedOut -> {
                    mesh.account.expire(session)
                    return Result.success()
                }
                Upload.TryLater -> return Result.retry()
            }
        }
        return Result.retry()
    }

    companion object {
        fun schedule(context: Context) {
            val work = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            // Replacing a half-finished upload is safe: the site recognises what it already has.
            WorkManager.getInstance(context).enqueueUniqueWork("raff-sync", ExistingWorkPolicy.REPLACE, work)
        }
    }
}
