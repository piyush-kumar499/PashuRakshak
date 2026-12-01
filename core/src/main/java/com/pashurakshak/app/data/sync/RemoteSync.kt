package com.pashurakshak.app.data.sync

import android.util.Log
import com.pashurakshak.app.BuildConfig
import com.pashurakshak.app.data.PendingSyncRepository
import com.pashurakshak.app.data.SessionManager
import com.pashurakshak.app.data.cleanRemoteString
import com.pashurakshak.app.data.local.Alert
import com.pashurakshak.app.data.local.Animal
import com.pashurakshak.app.data.local.ReportStatus
import com.pashurakshak.app.data.local.SymptomReport
import com.pashurakshak.app.data.local.Vaccination
import com.pashurakshak.app.di.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicLong

/**
 * Bidirectional sync with shared-backend (Render):
 *  push — local animals / vaccinations / alerts (idempotent upsert by id)
 *  pull — remote reports / animals / vaccinations / alerts → local SQLite
 *
 * Report POSTs stay in SyncWorker (X-App-Key + Firebase token). GETs only need X-App-Key.
 */
object RemoteSync {

    private const val TAG = "RemoteSync"
    private const val ALL_VETS = "all-vets"
    private val baseUrl: String get() = BuildConfig.API_BASE_URL

    /** Coalesce concurrent pullAll() calls so screens don't stack network storms. */
    private val pullMutex = Mutex()
    private var lastPullAt = 0L
    private const val PULL_MIN_INTERVAL_MS = 5_000L

    /**
     * Render's free instance sleeps after ~15 minutes idle and then answers only
     * after a 30–60 s cold start. The previous 8 s/15 s timeouts guaranteed that
     * the first write after a pause ALWAYS failed, which looked like
     * "changes never reach the database". Background calls now wait long enough
     * for the instance to wake up, and the app pre-wakes it on launch.
     */
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 75_000
    private const val RETRY_READ_TIMEOUT_MS = 90_000

    private val lastBackendContactAt = AtomicLong(0L)
    private val warmUpMutex = Mutex()

    /** Last transport/HTTP failure, surfaced by the sync banner. */
    @Volatile
    var lastError: String? = null
        private set

    /** True when the backend rejected the stored session token (HTTP 401). */
    @Volatile
    var lastUnauthorized: Boolean = false
        private set

    private const val KEY_ANIMALS = "animals_since"
    private const val KEY_VACCINATIONS = "vaccinations_since"
    private const val KEY_REPORTS = "reports_since"
    private const val KEY_ALERTS = "alerts_since"

    private fun sinceQuery(since: Long): String = if (since > 0L) "?since=$since" else ""

    private suspend fun rememberCursor(key: String, body: JSONObject) {
        val serverTime = body.optLong("serverTime", 0L)
        if (serverTime > 0L) {
            runCatching { ServiceLocator.syncStateRepository.setLong(key, serverTime) }
        }
    }

    suspend fun syncAll() {
        if (!SessionManager.isLoggedIn) return
        pushPending()
        // A push may make the backend assign a vet or change a status, so pull
        // immediately instead of letting the screen-level throttle skip it.
        pullAll(force = true)
    }

    /**
     * Wake a sleeping Render instance before the user needs it.
     *
     * Called when the app opens/returns to the foreground. The request has a
     * long read timeout, so it also succeeds (slowly) on a cold instance, and
     * the next real write is served by an already-warm process.
     *
     * Returns true when the backend answered. Throttled by [maxAgeMs] so rapid
     * foreground/background switching does not spam the network.
     */
    suspend fun warmUp(maxAgeMs: Long = 3 * 60 * 1000L): Boolean = warmUpMutex.withLock {
        val now = System.currentTimeMillis()
        val last = lastBackendContactAt.get()
        if (last > 0L && now - last < maxAgeMs) return@withLock true
        withContext(Dispatchers.IO) {
            try {
                val connection = open(
                    "$baseUrl/health",
                    "GET",
                    CONNECT_TIMEOUT_MS,
                    RETRY_READ_TIMEOUT_MS,
                )
                try {
                    val code = connection.responseCode
                    if (code in 200..299) {
                        lastBackendContactAt.set(System.currentTimeMillis())
                        true
                    } else {
                        // Do not treat a failed wake-up as "recently contacted";
                        // the next launch/foreground should try again right away.
                        lastBackendContactAt.set(0L)
                        false
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (error: Exception) {
                lastBackendContactAt.set(0L)
                Log.w(TAG, "Backend warm-up failed: ${error.message}")
                false
            }
        }
    }

    suspend fun pushAnimal(animal: Animal): Boolean {
        val pushed = withContext(Dispatchers.IO) {
            postJson(
                "/api/v1/pashu-health/animals",
                JSONObject()
                    .put("id", animal.id)
                    .put("owner_farmer_id", animal.ownerFarmerId)
                    .put("species", animal.species)
                    .put("name", animal.name)
                    .put("qr_code_id", animal.qrCodeId)
                    .put("created_at", animal.createdAt),
            )
        }
        if (pushed && ServiceLocator.animalRepository.getById(animal.id) == animal) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.ANIMAL,
                animal.id,
            )
        }
        return pushed
    }

    suspend fun pushVaccination(vaccination: Vaccination): Boolean {
        val pushed = withContext(Dispatchers.IO) {
            postJson(
                "/api/v1/pashu-health/vaccinations",
                JSONObject()
                    .put("id", vaccination.id)
                    .put("animal_id", vaccination.animalId)
                    .put("vaccine_name", vaccination.vaccineName)
                    .put("date_given", vaccination.dateGiven)
                    .put("next_due", vaccination.nextDue),
            )
        }
        if (pushed &&
            ServiceLocator.vaccinationRepository.getById(vaccination.id) == vaccination
        ) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.VACCINATION,
                vaccination.id,
            )
        }
        return pushed
    }

    suspend fun pushVaccinationDelete(id: String): Boolean {
        val deleted = withContext(Dispatchers.IO) {
            deleteJson("/api/v1/pashu-health/vaccinations/$id")
        }
        if (deleted) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.VACCINATION,
                id,
            )
        }
        return deleted
    }

    suspend fun pushAnimalDelete(id: String): Boolean {
        val deleted = withContext(Dispatchers.IO) {
            deleteJson("/api/v1/pashu-health/animals/$id")
        }
        if (deleted) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.ANIMAL,
                id,
            )
        }
        return deleted
    }

    suspend fun pushReportDelete(id: String): Boolean {
        val deleted = withContext(Dispatchers.IO) {
            deleteJson("/api/v1/pashu-health/reports/$id")
        }
        if (deleted) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.REPORT,
                id,
            )
        }
        return deleted
    }

    private fun deleteJson(path: String): Boolean {
        if (baseUrl.isBlank() || !SessionManager.isLoggedIn) return false
        return requestWithRetry("DELETE", path, null)
    }

    suspend fun pushAlert(alert: Alert): Boolean {
        val pushed = withContext(Dispatchers.IO) {
            postJson(
                "/api/v1/pashu-health/alerts",
                JSONObject()
                    .put("id", alert.id)
                    .put("recipientRole", alert.recipientRole)
                    .put("recipientId", alert.recipientId)
                    .put("message", alert.message)
                    .put("read", alert.read)
                    .put("createdAt", alert.createdAt),
            )
        }
        if (pushed && ServiceLocator.alertRepository.getById(alert.id) == alert) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.ALERT,
                alert.id,
            )
        }
        return pushed
    }

    suspend fun pushAlertDelete(id: String): Boolean {
        val deleted = withContext(Dispatchers.IO) {
            deleteJson("/api/v1/pashu-health/alerts/$id")
        }
        if (deleted) {
            ServiceLocator.pendingSyncRepository.remove(
                PendingSyncRepository.EntityType.ALERT,
                id,
            )
        }
        return deleted
    }

    /**
     * Push every queued local change once. Returns false when at least one
     * write failed, so the caller can schedule a fast retry.
     */
    suspend fun pushPending(): Boolean {
        val uid = SessionManager.uid ?: return false
        val role = SessionManager.role ?: return false
        val pending = ServiceLocator.pendingSyncRepository
        val animals = ServiceLocator.animalRepository
        val vaccinations = ServiceLocator.vaccinationRepository
        val alerts = ServiceLocator.alertRepository
        var allOk = true

        lastError = null
        lastUnauthorized = false

        for (item in pending.get(PendingSyncRepository.EntityType.ANIMAL)) {
            val ok = when (item.operation) {
                PendingSyncRepository.Operation.DELETE -> {
                    pushAnimalDelete(item.entityId)
                }
                PendingSyncRepository.Operation.UPSERT -> {
                    val animal = animals.getById(item.entityId)
                    if (animal == null ||
                        (role != SessionManager.Role.VET && animal.ownerFarmerId != uid)
                    ) {
                        pending.remove(PendingSyncRepository.EntityType.ANIMAL, item.entityId)
                        true
                    } else {
                        pushAnimal(animal)
                    }
                }
            }
            allOk = ok && allOk
        }

        val ownAnimalIds = runCatching {
            animals.getAll()
                .filter { role == SessionManager.Role.VET || it.ownerFarmerId == uid }
                .map { it.id }
                .toSet()
        }.getOrDefault(emptySet())

        for (item in pending.get(PendingSyncRepository.EntityType.VACCINATION)) {
            val ok = when (item.operation) {
                PendingSyncRepository.Operation.DELETE -> {
                    pushVaccinationDelete(item.entityId)
                }
                PendingSyncRepository.Operation.UPSERT -> {
                    val vaccination = vaccinations.getById(item.entityId)
                    if (vaccination == null ||
                        (role != SessionManager.Role.VET && vaccination.animalId !in ownAnimalIds)
                    ) {
                        pending.remove(
                            PendingSyncRepository.EntityType.VACCINATION,
                            item.entityId,
                        )
                        true
                    } else {
                        pushVaccination(vaccination)
                    }
                }
            }
            allOk = ok && allOk
        }

        for (item in pending.get(PendingSyncRepository.EntityType.ALERT)) {
            val ok = when (item.operation) {
                PendingSyncRepository.Operation.DELETE -> {
                    pushAlertDelete(item.entityId)
                }
                PendingSyncRepository.Operation.UPSERT -> {
                    val alert = alerts.getById(item.entityId)
                    if (alert == null) {
                        pending.remove(PendingSyncRepository.EntityType.ALERT, item.entityId)
                        true
                    } else {
                        pushAlert(alert)
                    }
                }
            }
            allOk = ok && allOk
        }

        for (item in pending.get(PendingSyncRepository.EntityType.REPORT)) {
            val ok = when (item.operation) {
                PendingSyncRepository.Operation.DELETE -> {
                    pushReportDelete(item.entityId)
                }
                PendingSyncRepository.Operation.UPSERT -> {
                    // Reports are uploaded through their `synced` flag, so an
                    // upsert marker here would be a stray. Drop it instead of
                    // wedging the queue.
                    pending.remove(PendingSyncRepository.EntityType.REPORT, item.entityId)
                    true
                }
            }
            allOk = ok && allOk
        }

        return allOk
    }

    /**
     * Pull remote → local. Animals first (FK), then vaccinations/reports/alerts in parallel.
     * Concurrent callers within [PULL_MIN_INTERVAL_MS] share the in-flight pull.
     *
     * [force] bypasses the throttle (user-initiated refresh, reconnect, FCM).
     * [delta] asks only for rows written after the last cursor; a full pull
     * (delta = false) is used on app start / reconnect so a missed or stale
     * cursor cannot leave the device with outdated rows.
     *
     * Returns true when at least one collection was refreshed successfully.
     */
    suspend fun pullAll(force: Boolean = false, delta: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            pullMutex.withLock {
                val now = System.currentTimeMillis()
                if (!force && now - lastPullAt < PULL_MIN_INTERVAL_MS) return@withLock false

                val state = ServiceLocator.syncStateRepository
                val animalsSince = if (delta) state.getLong(KEY_ANIMALS) else 0L
                val vaccinationsSince = if (delta) state.getLong(KEY_VACCINATIONS) else 0L
                val reportsSince = if (delta) state.getLong(KEY_REPORTS) else 0L
                val alertsSince = if (delta) state.getLong(KEY_ALERTS) else 0L

                val animalsSucceeded = pullAnimals(animalsSince)
                val othersSucceeded = coroutineScope {
                    val vaccinations = async { pullVaccinations(vaccinationsSince) }
                    val reports = async { pullReports(reportsSince) }
                    val alerts = async { pullAlerts(alertsSince) }
                    listOf(vaccinations.await(), reports.await(), alerts.await())
                }
                val anySuccess = animalsSucceeded || othersSucceeded.any { it }
                // A failed pull must not suppress the next attempt for 5 seconds.
                if (anySuccess) {
                    lastPullAt = System.currentTimeMillis()
                }
                anySuccess
            }
        }

    private suspend fun pullAnimals(since: Long): Boolean {
        val body = getJson("/api/v1/pashu-health/animals${sinceQuery(since)}") ?: return false
        val array = body.optJSONArray("animals") ?: JSONArray()
        val animals = ServiceLocator.animalRepository
        val uid = SessionManager.uid ?: return false
        val isVet = SessionManager.role == SessionManager.Role.VET
        for (i in 0 until array.length()) {
            val row = array.getJSONObject(i)
            val id = row.optString("id")
            if (id.isBlank() || (!isVet && row.optString("owner_farmer_id") != uid)) continue
            if (ServiceLocator.pendingSyncRepository.hasPending(
                    PendingSyncRepository.EntityType.ANIMAL,
                    id,
                )
            ) {
                continue
            }
            runCatching {
                animals.upsertFromRemote(
                    Animal(
                        id = id,
                        ownerFarmerId = row.optCleanString("owner_farmer_id").orEmpty(),
                        species = row.optCleanString("species").orEmpty(),
                        name = row.optCleanString("name").orEmpty(),
                        qrCodeId = row.optCleanString("qr_code_id").orEmpty(),
                        createdAt = row.optLong("created_at", System.currentTimeMillis()),
                    ),
                )
            }.onFailure { Log.w(TAG, "animal pull row failed: ${it.message}") }
        }
        rememberCursor(KEY_ANIMALS, body)
        return true
    }

    private suspend fun pullVaccinations(since: Long): Boolean {
        val body = getJson("/api/v1/pashu-health/vaccinations${sinceQuery(since)}") ?: return false
        val array = body.optJSONArray("vaccinations") ?: JSONArray()
        val repo = ServiceLocator.vaccinationRepository
        val isVet = SessionManager.role == SessionManager.Role.VET
        val ownedAnimalIds = if (isVet) {
            emptySet()
        } else {
            runCatching { ServiceLocator.animalRepository.getAll().map { it.id }.toSet() }
                .getOrDefault(emptySet())
        }
        for (i in 0 until array.length()) {
            val row = array.getJSONObject(i)
            val id = row.optString("id")
            if (id.isBlank() || (!isVet && row.optString("animal_id") !in ownedAnimalIds)) continue
            if (ServiceLocator.pendingSyncRepository.hasPending(
                    PendingSyncRepository.EntityType.VACCINATION,
                    id,
                )
            ) {
                continue
            }
            runCatching {
                repo.upsertFromRemote(
                    Vaccination(
                        id = id,
                        animalId = row.optCleanString("animal_id").orEmpty(),
                        vaccineName = row.optCleanString("vaccine_name").orEmpty(),
                        dateGiven = row.optLong("date_given"),
                        nextDue = row.optLong("next_due"),
                    ),
                )
            }.onFailure { Log.w(TAG, "vaccination pull row failed: ${it.message}") }
        }
        rememberCursor(KEY_VACCINATIONS, body)
        return true
    }

    private suspend fun pullReports(since: Long): Boolean {
        val body = getJson("/api/v1/pashu-health/reports${sinceQuery(since)}") ?: return false
        val array = body.optJSONArray("reports") ?: JSONArray()
        val repo = ServiceLocator.reportRepository
        val uid = SessionManager.uid ?: return false
        val isVet = SessionManager.role == SessionManager.Role.VET
        for (i in 0 until array.length()) {
            val row = array.getJSONObject(i)
            val id = row.optCleanString("id").orEmpty()
            val animalId = row.optCleanString("animal_id").orEmpty()
            if (id.isBlank() || animalId.isBlank()) continue
            if (ServiceLocator.pendingSyncRepository.hasPending(
                    PendingSyncRepository.EntityType.REPORT,
                    id,
                )
            ) {
                continue
            }
            if (!isVet && row.optString("farmer_id") != uid) continue
            runCatching {
                val symptomsJson = row.optCleanString("symptoms") ?: "[]"
                val symptomsList = runCatching {
                    JSONArray(symptomsJson).let { arr ->
                        (0 until arr.length()).map { arr.getString(it) }
                    }
                }.getOrDefault(emptyList())
                val breakdownJson = row.optCleanString("risk_breakdown") ?: "{}"
                val breakdown = runCatching {
                    val breakdownObj = JSONObject(breakdownJson)
                    val keys = breakdownObj.keys()
                    mutableMapOf<String, Int>().apply {
                        while (keys.hasNext()) {
                            val key = keys.next()
                            put(key, breakdownObj.getInt(key))
                        }
                    }
                }.getOrDefault(mutableMapOf())
                // Legacy reports have no report QR. Falling back to the animal QR
                // keeps vet scan verification working; inventing a random QR here
                // makes every scan mismatch.
                val animalQr = ServiceLocator.animalRepository.getById(animalId)?.qrCodeId
                repo.upsertFromRemote(
                    SymptomReport(
                        id = id,
                        animalId = animalId,
                        farmerId = row.optCleanString("farmer_id").orEmpty(),
                        symptoms = symptomsList,
                        photoLocalPath = "",
                        photoRemoteUrl = row.optCleanString("photo_remote_url"),
                        latitude = row.optDouble("latitude", 0.0),
                        longitude = row.optDouble("longitude", 0.0),
                        riskScore = row.optInt("risk_score", 0),
                        riskBreakdown = breakdown,
                        status = runCatching {
                            ReportStatus.fromDbValue(row.optString("status", "reported"))
                        }.getOrDefault(ReportStatus.REPORTED),
                        synced = true,
                        createdAt = row.optLong("created_at", System.currentTimeMillis()),
                        village = row.optCleanString("village"),
                        aiAdvisory = row.optCleanString("ai_advisory")
                            ?: row.optCleanString("aiAdvisory"),
                        vetAssessment = row.optCleanString("vet_assessment"),
                        assignedVetId = row.optCleanString("assigned_vet_id"),
                        qrCodeId = row.optCleanString("qr_code_id")
                            ?: cleanRemoteString(animalQr).orEmpty(),
                        diseaseDescription = row.optCleanString("disease_description"),
                        qrVerified = row.optBoolean("qrVerified", false) ||
                            row.optInt("qr_verified", 0) != 0,
                        verifiedAt = row.optLong("verifiedAt", 0L).takeIf { it > 0L }
                            ?: row.optLong("verified_at", 0L).takeIf { it > 0L },
                        verifiedBy = row.optCleanString("verified_by"),
                        resolvedAt = row.optLong("resolvedAt", 0L).takeIf { it > 0L }
                            ?: row.optLong("resolved_at", 0L).takeIf { it > 0L },
                        resolvedBy = row.optCleanString("resolved_by"),
                        resolutionNote = row.optCleanString("resolution_note"),
                    ),
                )
            }.onFailure { Log.w(TAG, "report pull row failed: ${it.message}") }
        }
        rememberCursor(KEY_REPORTS, body)
        return true
    }

    private suspend fun pullAlerts(since: Long): Boolean {
        val body = getJson("/api/v1/pashu-health/alerts${sinceQuery(since)}") ?: return false
        val array = body.optJSONArray("alerts") ?: JSONArray()
        val repo = ServiceLocator.alertRepository
        val uid = SessionManager.uid ?: return false
        val role = SessionManager.role ?: return false
        val roleValue = if (role == SessionManager.Role.VET) "vet" else "farmer"
        for (i in 0 until array.length()) {
            val row = array.getJSONObject(i)
            val id = row.optString("id")
            val recipientRole = row.optCleanString("recipient_role").orEmpty()
            val recipientId = row.optCleanString("recipient_id").orEmpty()
            val recipientMatches = recipientRole.equals(roleValue, ignoreCase = true) &&
                (recipientId == uid || (role == SessionManager.Role.VET && recipientId == ALL_VETS))
            if (id.isBlank() || !recipientMatches) continue
            if (ServiceLocator.pendingSyncRepository.hasPending(
                    PendingSyncRepository.EntityType.ALERT,
                    id,
                )
            ) {
                continue
            }
            runCatching {
                repo.upsertFromRemote(
                    Alert(
                        id = id,
                        recipientRole = recipientRole,
                        recipientId = recipientId,
                        message = row.optCleanString("message").orEmpty(),
                        read = row.optInt("read", 0) != 0,
                        createdAt = row.optLong("created_at", System.currentTimeMillis()),
                    ),
                )
            }.onFailure { Log.w(TAG, "alert pull row failed: ${it.message}") }
        }
        rememberCursor(KEY_ALERTS, body)
        return true
    }

    private fun JSONObject.optCleanString(key: String): String? =
        cleanRemoteString(optString(key))

    private fun getJson(path: String): JSONObject? {
        if (baseUrl.isBlank() || !SessionManager.isLoggedIn) return null
        return try {
            val connection = open("$baseUrl$path", "GET", CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
            connection.applyAuth()
            val body = readJson(connection)
            lastBackendContactAt.set(System.currentTimeMillis())
            body
        } catch (error: Exception) {
            recordFailure(error)
            Log.w(TAG, "GET $path failed: ${error.message}")
            null
        }
    }

    private fun postJson(path: String, payload: JSONObject): Boolean {
        if (baseUrl.isBlank() || !SessionManager.isLoggedIn) return false
        return requestWithRetry("POST", path, payload)
    }

    /**
     * Runs a write with two increasingly patient attempts.
     *
     * Attempt 1 uses the normal timeout. If it fails on a transport error or a
     * 5xx (typical Render cold start / flaky mobile data), attempt 2 waits up
     * to [RETRY_READ_TIMEOUT_MS] — the request sits in Render's proxy queue
     * while the instance boots and then completes. The call is already on a
     * background dispatcher, so the user never waits on this.
     *
     * 4xx answers are definitive (bad token, validation) and are not retried;
     * they are recorded so the banner can show the real cause.
     */
    private fun requestWithRetry(
        method: String,
        path: String,
        payload: JSONObject?,
    ): Boolean {
        var lastFailure: Exception? = null
        for (attempt in 0..1) {
            try {
                val connection = open(
                    "$baseUrl$path",
                    method,
                    CONNECT_TIMEOUT_MS,
                    if (attempt == 0) READ_TIMEOUT_MS else RETRY_READ_TIMEOUT_MS,
                )
                try {
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.applyAuth()
                    if (method == "POST" && payload != null) {
                        connection.setRequestProperty(
                            "Idempotency-Key",
                            payload.optString("id") + ":" +
                                payload.toString().hashCode().toString(16),
                        )
                    }
                    connection.doOutput = true
                    connection.outputStream.use {
                        it.write((payload?.toString() ?: "{}").toByteArray(Charsets.UTF_8))
                    }
                    readJson(connection)
                    lastBackendContactAt.set(System.currentTimeMillis())
                    return true
                } finally {
                    connection.disconnect()
                }
            } catch (error: Exception) {
                lastFailure = error
                // A 404 on delete means the row is already gone; treat as done.
                if (method == "DELETE" && error.message?.contains("HTTP 404") == true) {
                    lastBackendContactAt.set(System.currentTimeMillis())
                    return true
                }
                recordFailure(error)
                if (!isRetryable(error) || attempt == 1) break
                Log.w(TAG, "$method $path failed; retrying: ${error.message}")
                runCatching { Thread.sleep(1_500L) }
            }
        }
        Log.w(TAG, "$method $path failed: ${lastFailure?.message}")
        return false
    }

    private fun isRetryable(error: Exception): Boolean {
        if (error is SocketTimeoutException || error is UnknownHostException) return true
        val message = error.message.orEmpty()
        // Retry server-side failures and throttling; never retry auth/validation.
        return message.contains("HTTP 5") ||
            message.contains("HTTP 408") ||
            message.contains("HTTP 429")
    }

    private fun recordFailure(error: Exception) {
        lastError = when (error) {
            is SocketTimeoutException -> "Server did not answer in time"
            is UnknownHostException -> "No internet connection"
            else -> error.message?.take(180) ?: "Network error"
        }
        lastUnauthorized = lastUnauthorized ||
            error.message?.contains("HTTP 401") == true
        if (lastUnauthorized) {
            // A rejected token fails every call, including pulls. Drop it now so
            // the user is sent to sign in instead of staring at stale data.
            SessionManager.invalidateSession()
            SyncStatusHolder.onSessionRejected()
        }
    }

    private fun HttpURLConnection.applyAuth() {
        setRequestProperty("X-App-Key", BuildConfig.APP_API_KEY)
        SessionManager.sessionToken?.let { setRequestProperty("Authorization", "Bearer $it") }
    }

    private fun open(
        rawUrl: String,
        method: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): HttpURLConnection {
        val connection = URL(rawUrl).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = false
        return connection
    }

    private fun readJson(connection: HttpURLConnection): JSONObject {
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IOException("HTTP $code: $text")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }
}
