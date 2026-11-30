package com.pashurakshak.app.data.sync

import android.util.Log
import com.pashurakshak.app.data.SessionManager
import com.pashurakshak.app.data.remote.ReportPushApi
import com.pashurakshak.app.di.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process write-through / reconciliation engine.
 *
 * Every local mutation calls [requestPush] right after its local write. That
 * launches a short, coalesced push on the app's own coroutine scope — no
 * WorkManager scheduling, no 15-minute periodic wait. A failed push keeps the
 * pending marker and is retried with a short exponential backoff while the app
 * is alive; WorkManager remains the safety net when the process is killed.
 *
 * Pulls are event-driven too: app start, foreground, network reconnect and FCM
 * `report_updated` messages call [requestPull] / [requestFullPull].
 */
object SyncEngine {

    private const val TAG = "SyncEngine"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pushMutex = Mutex()

    private val pushDirty = AtomicBoolean(false)
    private val pushScheduled = AtomicBoolean(false)
    private val pullScheduled = AtomicBoolean(false)
    private val retryAttempt = AtomicInteger(0)

    /** 5 s → 15 s → 45 s → 2 min → 5 min, then let WorkManager take over. */
    private val retryDelaysMs = longArrayOf(5_000L, 15_000L, 45_000L, 120_000L, 300_000L)

    @Volatile
    private var retryJob: Job? = null

    /** Queue an immediate push of everything still marked pending. */
    fun requestPush() {
        if (!SessionManager.isLoggedIn) return
        pushDirty.set(true)
        if (!pushScheduled.compareAndSet(false, true)) return

        scope.launch {
            var failed = false
            try {
                while (pushDirty.getAndSet(false)) {
                    val ok = pushMutex.withLock { pushPendingOnce() }
                    if (!ok) {
                        failed = true
                        break
                    }
                    retryAttempt.set(0)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "push cycle failed: ${error.message}", error)
                failed = true
            } finally {
                pushScheduled.set(false)
            }

            if (!failed) {
                // Write-through succeeded — clear the "N changes pending" banner
                // now instead of waiting for its 30 s poll.
                runCatching { SyncStatusHolder.refreshPendingCount() }
            }
            if (failed) {
                scheduleRetry()
            } else if (pushDirty.get()) {
                requestPush()
            }
        }
    }

    /** Delta pull (only rows changed since the last cursor), throttled. */
    fun requestPull(force: Boolean = false) {
        if (!SessionManager.isLoggedIn) return
        if (!pullScheduled.compareAndSet(false, true)) return
        scope.launch {
            try {
                RemoteSync.pullAll(force = force, delta = true)
            } catch (error: Throwable) {
                Log.w(TAG, "delta pull failed: ${error.message}", error)
            } finally {
                pullScheduled.set(false)
            }
        }
    }

    /** Full pull — ignores cursors, so a missed delta cannot leave stale rows. */
    fun requestFullPull() {
        if (!SessionManager.isLoggedIn) return
        if (!pullScheduled.compareAndSet(false, true)) return
        scope.launch {
            try {
                RemoteSync.pullAll(force = true, delta = false)
            } catch (error: Throwable) {
                Log.w(TAG, "full pull failed: ${error.message}", error)
            } finally {
                pullScheduled.set(false)
            }
        }
    }

    /** App process start: flush the queue and reconcile everything once. */
    fun onAppStarted() {
        requestPush()
        requestFullPull()
    }

    /** Activity resumed: flush pending writes and refresh deltas. */
    fun onForeground() {
        requestPush()
        requestPull(force = false)
    }

    /** Connectivity restored: flush and refresh everything with a full pull. */
    fun onNetworkAvailable() {
        requestPush()
        requestFullPull()
    }

    /**
     * Push every pending animal/vaccination/alert and every unsynced report once.
     * Reports are pushed with `skipAi` here — the advisory has its own fast path
     * on submit. Returns false if anything failed.
     */
    suspend fun pushPendingOnce(): Boolean {
        if (!SessionManager.isLoggedIn) return true

        var ok = RemoteSync.pushPending()

        val repository = ServiceLocator.reportRepository
        val pushApi = ServiceLocator.reportPushApi
        for (report in repository.getUnsyncedReports()) {
            when (
                pushApi.pushReport(
                    report,
                    skipAi = true,
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 12_000,
                )
            ) {
                is ReportPushApi.PushResult.Success ->
                    repository.update(report.copy(synced = true))
                is ReportPushApi.PushResult.Failure -> ok = false
            }
        }
        return ok
    }

    /** Pull once (used by the WorkManager safety net). */
    suspend fun pullOnce(force: Boolean = true, delta: Boolean = true): Boolean =
        RemoteSync.pullAll(force = force, delta = delta)

    private fun scheduleRetry() {
        val attempt = retryAttempt.get()
        if (attempt >= retryDelaysMs.size) return
        retryAttempt.set(attempt + 1)

        synchronized(this) {
            if (retryJob?.isActive == true) return
            retryJob = scope.launch {
                delay(retryDelaysMs[attempt])
                requestPush()
            }
        }
    }

    /** Drop queued retries after sign-out / local data wipe. */
    fun reset() {
        retryJob?.cancel()
        retryJob = null
        retryAttempt.set(0)
        pushDirty.set(false)
    }
}
