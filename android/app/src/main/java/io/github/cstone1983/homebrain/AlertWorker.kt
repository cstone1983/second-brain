package io.github.cstone1983.homebrain

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** Runs [block] with a signed-in API client, or returns null when the app isn't set up or signed in. */
private suspend fun <T> withBackgroundApi(ctx: Context, block: suspend (Api) -> T): T? {
    val prefs = Prefs(ctx)
    if (!prefs.configured) return null
    val auth = AuthManager(ctx, prefs)
    try {
        if (!auth.signedIn) return null
        return block(Api({ prefs.serverUrl }) { force -> auth.token(force) })
    } finally {
        auth.dispose()
    }
}

/** Every few hours, with a connection: fetches the alert list so items added elsewhere (by Claude,
 *  n8n or another phone) ring here too without opening the app. */
class AlertWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        return try {
            withBackgroundApi(applicationContext) { api -> refreshAlerts(applicationContext, api) }
            Result.success()
        } catch (e: SignInRequired) {
            Result.success()  // the app asks for sign-in next time it opens; the stored alerts still ring
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<AlertWorker>(4, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("alerts", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork("alerts")
    }
}

/** "Mark done" on a notification: sent when there is a connection, retried until it goes. */
class DoneWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("entry_id") ?: return Result.success()
        return try {
            withBackgroundApi(applicationContext) { api ->
                api.post("/entries/$id/done")
                try {
                    refreshAlerts(applicationContext, api)
                } catch (e: Exception) {
                    // the next refresh catches up
                }
            }
            Result.success()
        } catch (e: ApiException) {
            Result.success()  // e.g. already done or deleted: nothing to retry
        } catch (e: SignInRequired) {
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun enqueue(ctx: Context, entryId: String) {
            val req = OneTimeWorkRequestBuilder<DoneWorker>()
                .setInputData(workDataOf("entry_id" to entryId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("done-$entryId", ExistingWorkPolicy.KEEP, req)
        }
    }
}
