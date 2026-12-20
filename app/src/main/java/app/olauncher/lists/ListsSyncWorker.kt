package app.olauncher.lists

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.olauncher.data.Prefs
import app.olauncher.data.store.VResult
import app.olauncher.data.store.VikunjaApi
import app.olauncher.data.store.VikunjaCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The [ListsSyncApi] over the real [VikunjaApi]. A thin delegator: the token
 * is only ever passed through, never into WorkManager `Data` or a log.
 */
class VikunjaApiSync(private val api: VikunjaApi) : ListsSyncApi {

    override suspend fun user(token: String): VResult = api.user(token)

    override suspend fun projects(token: String): VResult = api.projects(token)

    override suspend fun createProject(token: String, title: String): VResult =
        api.createProject(token, title)

    override suspend fun tasks(token: String, filter: String): VResult = api.tasks(token, filter)

    override suspend fun getTask(token: String, id: Long): VResult = api.getTask(token, id)

    override suspend fun createTask(
        token: String,
        projectId: Long,
        title: String,
        description: String,
        dueDay: Long?,
        percentDone: Double,
    ): VResult = api.createTask(token, projectId, title, description, dueDay, percentDone)

    override suspend fun updateTask(token: String, id: Long, bodyJson: String): VResult =
        api.updateTask(token, id, bodyJson)

    override suspend fun deleteTask(token: String, id: Long): VResult = api.deleteTask(token, id)
}

/**
 * One lists sync run: the [ListsSyncRunner] with the app's real stores. The
 * credential is read inside the worker; a missing credential or base URL
 * ends the run at once (there is nothing to sync with). The token answers
 * 401: the sign-in is lapsed, the credential is deleted and the periodic
 * work is cancelled — signing in again re-schedules everything.
 *
 * The one-off chain and the periodic run answer to the same
 * [SYNC_LOCK], so two runs can never interleave: a create stamped by one
 * run is seen by the next, and an item can never be created twice.
 */
class ListsSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        return@withContext SYNC_LOCK.withLock {
            runLocked()
        }
    }

    private suspend fun runLocked(): Result {
        val context = applicationContext
        val prefs = Prefs(context)
        val base = prefs.vikunjaBaseUrl
        if (base.isBlank()) return Result.success()
        val credential = VikunjaCredentialStore(context).read()
            ?: return Result.success()
        val runner = ListsSyncRunner(
            api = VikunjaApiSync(VikunjaApi(base)),
            store = ListsStore(context),
            clock = ListsClock { System.currentTimeMillis() },
        )
        return when (
            runner.sync(
                token = credential.token,
                onUnauthorized = {
                    prefs.vikunjaLapsed = true
                    VikunjaCredentialStore(context).clear()
                    ListsSync.stopPeriodic(context)
                },
                onSynced = { now -> prefs.listsLastSync = now },
            )
        ) {
            ListsSyncRunner.Outcome.SYNCED, ListsSyncRunner.Outcome.LAPSED -> Result.success()
            ListsSyncRunner.Outcome.RETRY -> Result.retry()
        }
    }

    companion object {
        /** One lock for every sync run, so one-off and periodic work never overlap. */
        private val SYNC_LOCK = Mutex()
    }
}
