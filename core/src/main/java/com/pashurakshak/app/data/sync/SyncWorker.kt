package com.pashurakshak.app.data.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.pashurakshak.app.data.remote.B2UploadService
import com.pashurakshak.app.di.ServiceLocator

/**
 * One sync cycle over the offline queue:
 *  1. upload each report's local photo to B2 (regardless of synced flag, so failures retry)
 *  2. if a just-uploaded report was already synced, re-push to persist the photo URL
 *  3. POST every unsynced report (with remote photo URL) to the backend
 *  4. on success set synced=1; on any failure leave synced=0 for the next cycle
 *  5. also push animals/vaccinations/alerts and pull remote → local
 *
 * Runs only under NetworkType.CONNECTED (enforced by SyncScheduler), so offline
 * devices simply hold the work — no crashes, no failed-call hammering. An empty
 * queue exits immediately with zero network traffic.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!com.pashurakshak.app.data.SessionManager.isLoggedIn) {
            SyncStatusHolder.reset()
            return Result.success()
        }
        SyncStatusHolder.setSyncing(true)
        return try {
            val reportRepository = ServiceLocator.reportRepository
            val b2UploadService = ServiceLocator.b2UploadService
            val reportPushApi = ServiceLocator.reportPushApi

            // Phase 1: upload every report needing a photo (regardless of synced flag).
            val photoQueue = reportRepository.getReportsPendingPhotoUpload()
            val reportsThatGotPhoto = mutableListOf<com.pashurakshak.app.data.local.SymptomReport>()
            for (report in photoQueue) {
                when (b2UploadService.uploadReportPhotos(report)) {
                    is B2UploadService.UploadResult.Success -> {
                        // uploadReportPhotos persisted the joined URLs; reload the row.
                        val refreshed = reportRepository.getById(report.id)
                        if (refreshed != null) reportsThatGotPhoto.add(refreshed)
                    }
                    is B2UploadService.UploadResult.Skipped -> {
                        val allMissing = report.photoLocalPaths.all { !java.io.File(it).exists() }
                        if (allMissing && report.photoLocalPaths.isNotEmpty()) {
                            reportRepository.update(report.copy(photoLocalPath = ""))
                        }
                        // Offline — wait for the next connected cycle.
                    }
                    is B2UploadService.UploadResult.Failure -> {
                        Log.w(TAG, "Photo upload failed for ${report.id}")
                        // Push the report without the photo rather than wedging the queue.
                    }
                }
            }

            // Persist photo URLs for reports that were already synced (and thus already
            // pushed). The advisory already exists, so skip the slow AI call here.
            for (report in reportsThatGotPhoto) {
                if (report.synced) {
                    runCatching { reportPushApi.pushReport(report, skipAi = true) }
                        .onFailure { Log.w(TAG, "Re-push after photo upload failed for ${report.id}: ${it.message}") }
                }
            }

            // Phase 2: push everything still pending — animals, vaccinations,
            // alerts and unsynced reports — through the same fast path the UI uses.
            runCatching { com.pashurakshak.app.data.sync.RemoteSync.warmUp(maxAgeMs = 0L) }
            runCatching { com.pashurakshak.app.data.sync.SyncEngine.pushPendingOnce() }
                .onSuccess { outcome ->
                    if (!outcome.ok) {
                        SyncStatusHolder.onPushFailed(outcome.error, outcome.unauthorized)
                        if (outcome.unauthorized) {
                            com.pashurakshak.app.data.SessionManager.invalidateSession()
                            SyncStatusHolder.onSessionRejected()
                        }
                    }
                }
                .onFailure { Log.w(TAG, "Pending push failed: ${it.message}") }

            // Phase 3: refresh local rows. Delta pull keeps the cycle small; a
            // full pull runs on app start / reconnect to reconcile deletes.
            runCatching {
                com.pashurakshak.app.data.sync.SyncEngine.pullOnce(
                    force = true,
                    delta = true,
                )
            }
            val remaining = reportRepository.countUnsyncedReports() +
                ServiceLocator.pendingSyncRepository.count()
            SyncStatusHolder.onCycleCompleted(remaining = remaining)
            // Success even with leftovers: failures stay queued and are retried by
            // the in-process retry loop / next reconnect, not by hammering
            // WorkManager retries.
            Result.success()
        } catch (error: Throwable) {
            Log.e(TAG, "Sync cycle failed", error)
            val remaining = runCatching {
                ServiceLocator.reportRepository.countUnsyncedReports() +
                    ServiceLocator.pendingSyncRepository.count()
            }.getOrDefault(-1)
            SyncStatusHolder.onCycleCompleted(remaining = remaining.coerceAtLeast(0))
            // Keep the queue untouched; next cycle (15 min or reconnect) retries.
            Result.success()
        } finally {
            SyncStatusHolder.setSyncing(false)
        }
    }

    private companion object {
        const val TAG = "SyncWorker"
    }
}
