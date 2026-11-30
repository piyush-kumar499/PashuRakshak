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
 * pending marker and is retried every few seconds while the app is alive;
 * WorkManager remains the safety net when the process is killed.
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

    /** 2 s → 5 s → 10 s → 20 s → 30 s → 60 s, then every 60 s while alive. */
    private val retryDelaysMs = longArrayOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 60_000L)

    @Volatile
    private var retryJob: Job? = null

    /**
     * True when no authenticated sync can run. An expired token becomes a clean
     * sign-out with a UI signal instead of a silent no-op on every write.
     */
    private fun sessionUnusable(): Boolean {
        if (SessionManager.isLoggedIn) return false
        if (SessionManager.isSessionExpired) {
            SessionManager.invalidateSession()
            SyncStatusHolder.onSessionRejected()
        }
        return true
    }

    /** Result of one push sweep, including the reason it failed. */
    data class PushOutcome(
        val ok: Boolean,
        val error: String? = null,
        /** Backend rejected the session token — retrying cannot fix it. */
        val unauthorized: Boolean = false,
    )

    /** Queue an immediate push of everything still marked pending. */
    fun requestPush() {
        if (sessionUnusable()) return
        pushDirty.set(true)
        if (!pushScheduled.compareAndSet(false, true)) return

        SyncStatusHolder.setSyncing(true)
        scope.launch {
            var outcome = PushOutcome(ok = true)
            try {
                while (pushDirty.getAndSet(false)) {
                    outcome = pushMutex.withLock { pushPendingOnce() }
                    if (!outcome.ok) break
                    retryAttempt.set(0)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "push cycle failed: ${error.message}", error)
                outcome = PushOutcome(ok = false, error = error.message ?: "Sync failed")
            } finally {
                pushScheduled.set(false)
                SyncStatusHolder.setSyncing(false)
            }

            if (outcome.ok) {
                retryAttempt.set(0)
                retryJob?.cancel()
                retryJob = null
                SyncStatusHolder.onPushSucceeded()
                // Clear the "N changes pending" banner immediately instead of
                // waiting for its 30 s poll.
                runCatching { SyncStatusHolder.refreshPendingCount() }
                if (pushDirty.get()) requestPush()
            } else {
                SyncStatusHolder.onPushFailed(outcome.error, outcome.unauthorized)
                runCatching { SyncStatusHolder.refreshPendingCount() }
                if (outcome.unauthorized) {
                    // Retrying a rejected token can never succeed. Force a
                    // re-login instead of looping forever in the background.
                    SessionManager.invalidateSession()
                    SyncStatusHolder.onSessionRejected()
                } else {
                    scheduleRetry(unauthorized = false)
                }
            }
        }
    }

    /** Delta pull (only rows changed since the last cursor), throttled. */
    fun requestPull(force: Boolean = false) {
        if (sessionUnusable()) return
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
        if (sessionUnusable()) return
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

    /**
     * App process start: wake the backend, flush the queue and reconcile once.
     * Waking first matters on Render Free — otherwise the first user write hits
     * a sleeping instance and times out.
     */
    fun onAppStarted() {
        scope.launch {
            runCatching { RemoteSync.warmUp() }
            requestPush()
            requestFullPull()
        }
    }

    /** Activity resumed: wake the backend, flush pending writes, refresh deltas. */
    fun onForeground() {
        if (sessionUnusable()) return
        scope.launch {
            runCatching { RemoteSync.warmUp() }
            requestPush()
            requestPull(force = false)
        }
    }

    /** Connectivity restored: flush and refresh everything with a full pull. */
    fun onNetworkAvailable() {
        requestPush()
        requestFullPull()
    }

    /**
     * Push every pending animal/vaccination/alert and every unsynced report once.
     * Reports are pushed with `skipAi` here — the advisory has its own fast path
     * on submit.
     */
    suspend fun pushPendingOnce(): PushOutcome {
        if (!SessionManager.isLoggedIn) return PushOutcome(ok = true)

        var ok = RemoteSync.pushPending()
        var error = RemoteSync.lastError
        var unauthorized = RemoteSync.lastUnauthorized

        val repository = ServiceLocator.reportRepository
        val pushApi = ServiceLocator.reportPushApi
        for (report in repository.getUnsyncedReports()) {
            when (
                val result = pushApi.pushReport(
                    report,
                    skipAi = true,
                    connectTimeoutMs = 15_000,
                    readTimeoutMs = 75_000,
                )
            ) {
                is ReportPushApi.PushResult.Success ->
                    repository.update(report.copy(synced = true))
                is ReportPushApi.PushResult.Failure -> {
                    ok = false
                    if (error.isNullOrBlank()) error = result.message
                    unauthorized = unauthorized || result.code == 401
                }
            }
        }
        return PushOutcome(ok = ok, error = error, unauthorized = unauthorized)
    }

    /** Pull once (used by the WorkManager safety net). */
    suspend fun pullOnce(force: Boolean = true, delta: Boolean = true): Boolean =
        RemoteSync.pullAll(force = force, delta = delta)

    /**
     * Never give up while the process is alive. A short ladder covers transient
     * drops; after that we keep checking once a minute so a write made right
     * before the app was backgrounded still lands. Auth failures back off to
     * two minutes because only a fresh login can fix them.
     */
    private fun scheduleRetry(unauthorized: Boolean) {
        val attempt = retryAttempt.getAndIncrement()
        val delayMs = if (unauthorized) {
            120_000L
        } else {
            retryDelaysMs[attempt.coerceAtMost(retryDelaysMs.lastIndex)]
        }

        synchronized(this) {
            if (retryJob?.isActive == true) return
            retryJob = scope.launch {
                delay(delayMs)
                retryJob = null
                if (SessionManager.isLoggedIn) requestPush()
            }
        }
    }

    /** Force an immediate retry (used by the banner / "Sync now"). */
    fun retryNow() {
        retryJob?.cancel()
        retryJob = null
        retryAttempt.set(0)
        requestPush()
    }

    /** Drop queued retries after sign-out / local data wipe. */
    fun reset() {
        retryJob?.cancel()
        retryJob = null
        retryAttempt.set(0)
        pushDirty.set(false)
    }
}
