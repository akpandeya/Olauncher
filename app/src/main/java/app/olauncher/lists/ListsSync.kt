package app.olauncher.lists

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.olauncher.data.Prefs
import app.olauncher.data.store.VikunjaCredentialStore
import java.util.concurrent.TimeUnit

/**
 * Entry point for the lists sync scheduling. A burst of mutations asks for
 * [requestSoon] — unique work appended to the running chain
 * ([ExistingWorkPolicy.APPEND_OR_REPLACE], so a failed or cancelled chain is
 * replaced instead of blocking forever) with the network required and a 30 s
 * backoff; a successful sign-in also starts the [startPeriodic] 30-minute
 * unique run. Everything here is a no-op while no credential and base URL
 * exist, so the screens can keep calling it unconditionally.
 */
object ListsSync {

    const val WORK_NAME = "lists_sync"
    const val PERIODIC_WORK_NAME = "lists_sync_periodic"

    private const val PERIODIC_MINUTES = 30L
    private const val BACKOFF_SECONDS = 30L

    /** The launcher asks on every resume; one ask per minute is plenty. */
    private const val RESUME_THROTTLE_MS = 60L * 1000

    @Volatile
    private var lastResumeRequest = 0L

    /** True when a Vikunja credential and a base URL exist: sync is possible. */
    fun isConfigured(context: Context): Boolean =
        VikunjaCredentialStore(context).isSet() && Prefs(context).vikunjaBaseUrl.isNotBlank()

    /** Asks for one sync run soon. A no-op while the feature is not configured. */
    fun requestSoon(context: Context) {
        if (!isConfigured(context)) return
        val request = OneTimeWorkRequestBuilder<ListsSyncWorker>()
            .setConstraints(networkRequired())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** The 30-minute background sync while signed in; an already-scheduled one is kept. */
    fun startPeriodic(context: Context) {
        if (!isConfigured(context)) return
        val request = PeriodicWorkRequestBuilder<ListsSyncWorker>(PERIODIC_MINUTES, TimeUnit.MINUTES)
            .setConstraints(networkRequired())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** Stops every sync work: the one-shot chain and the periodic run. */
    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        stopPeriodic(context)
    }

    /** Stops the periodic run only (a lapsed token must not keep retrying). */
    fun stopPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
    }

    /**
     * The launcher's own onResume hook: asks for a sync at most once a
     * minute, so coming back to the home screen catches up without a burst
     * of identical runs.
     */
    fun onLauncherResume(context: Context) {
        if (!isConfigured(context)) return
        val now = System.currentTimeMillis()
        if (now - lastResumeRequest < RESUME_THROTTLE_MS) return
        lastResumeRequest = now
        requestSoon(context)
    }

    private fun networkRequired(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()
}
