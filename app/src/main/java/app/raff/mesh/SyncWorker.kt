package app.raff.mesh

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sends messages to RAFF's site once there is internet. Off until SYNC_URL is set: the site has no
 * endpoint for this yet. Both phones may upload the same message, so the server must treat `id` as unique.
 */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val dao = RaffMesh.get(applicationContext).dao
        while (true) {
            val batch = dao.unsynced()
            if (batch.isEmpty()) return Result.success()
            val json = JSONObject().put("messages", JSONArray(batch.map {
                JSONObject().put("id", it.id).put("peer", it.peer).put("mine", it.mine).put("text", it.text).put("sent_at", it.sentAt)
            }))
            val http = URL(BuildConfig.SYNC_URL).openConnection() as HttpURLConnection
            try {
                http.requestMethod = "POST"
                http.connectTimeout = 15_000
                http.readTimeout = 15_000
                http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                http.outputStream.use { it.write(json.toString().encodeToByteArray()) }
                if (http.responseCode !in 200..299) return Result.retry()
                dao.markSynced(batch.map { it.row })
            } catch (_: IOException) {
                return Result.retry()
            } finally {
                http.disconnect()
            }
        }
    }

    companion object {
        fun schedule(context: Context) {
            if (BuildConfig.SYNC_URL.isEmpty()) return
            val work = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("raff-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
        }
    }
}
