package com.pashurakshak.app.data.sync

import com.pashurakshak.app.di.ServiceLocator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Shared, app-wide view of the sync queue for the status banner.
 *
 * The banner is deliberately honest: when a write cannot reach the backend it
 * shows the real reason (timeout, HTTP status) instead of silently sitting on
 * "N pending" forever. A doomed retry loop with no visible error was the reason
 * a broken session or a sleeping backend could look like "the app doesn't save".
 */
object SyncStatusHolder {

    data class SyncUiStatus(
        /** Rows that still need to reach the backend (reports + queue). */
        val pendingCount: Int = 0,
        val isSyncing: Boolean = false,
        /** Epoch millis of the last completed, fully successful push cycle. */
        val lastSyncAt: Long? = null,
        /** Human-readable reason the last push cycle failed, if it did. */
        val lastError: String? = null,
        val lastErrorAt: Long? = null,
        /** The backend rejected the stored session token (HTTP 401). */
        val sessionInvalid: Boolean = false,
    )

    private val _status = MutableStateFlow(SyncUiStatus())
    val status: StateFlow<SyncUiStatus> = _status.asStateFlow()

    /** Re-read the pending count from the local queues (safe to call from UI). */
    suspend fun refreshPendingCount() {
        val count = runCatching {
            ServiceLocator.reportRepository.countUnsyncedReports() +
                ServiceLocator.pendingSyncRepository.count()
        }.getOrDefault(_status.value.pendingCount)
        _status.update { it.copy(pendingCount = count) }
    }

    fun setSyncing(syncing: Boolean) {
        _status.update { it.copy(isSyncing = syncing) }
    }

    fun onPushSucceeded() {
        _status.update {
            it.copy(
                isSyncing = false,
                lastSyncAt = System.currentTimeMillis(),
                lastError = null,
                lastErrorAt = null,
                sessionInvalid = false,
            )
        }
    }

    /** A fresh login clears any "session expired" state left from the old token. */
    fun onSignedIn() {
        _status.update {
            it.copy(
                sessionInvalid = false,
                lastError = null,
                lastErrorAt = null,
            )
        }
    }

    fun onPushFailed(message: String?, unauthorized: Boolean) {
        val text = message?.takeIf { it.isNotBlank() }
        _status.update {
            it.copy(
                isSyncing = false,
                lastError = text ?: "Could not reach the server",
                lastErrorAt = System.currentTimeMillis(),
                sessionInvalid = unauthorized || it.sessionInvalid,
            )
        }
    }

    /**
     * The stored session token was rejected. The engine already dropped the
     * credentials; this only keeps the reason visible until the next login.
     */
    fun onSessionRejected() {
        _status.update {
            it.copy(
                isSyncing = false,
                sessionInvalid = true,
                lastError = "Session expired — sign in again",
                lastErrorAt = System.currentTimeMillis(),
            )
        }
    }

    /** Clears queue/status state on sign-out. */
    fun reset() {
        _status.value = SyncUiStatus()
    }

    /** Called by SyncWorker at the end of every cycle with the remaining queue size. */
    fun onCycleCompleted(remaining: Int) {
        _status.update {
            it.copy(
                pendingCount = remaining,
                isSyncing = false,
                lastSyncAt = if (remaining == 0) System.currentTimeMillis() else it.lastSyncAt,
                lastError = if (remaining == 0) null else it.lastError,
                lastErrorAt = if (remaining == 0) null else it.lastErrorAt,
            )
        }
    }
}
