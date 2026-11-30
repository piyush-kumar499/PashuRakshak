package com.pashurakshak.app.data

import com.pashurakshak.app.data.local.Alert
import com.pashurakshak.app.data.local.TursoClient
import com.pashurakshak.app.data.local.boolean
import com.pashurakshak.app.data.local.long
import com.pashurakshak.app.data.local.string
import com.pashurakshak.app.data.sync.SyncEngine
import tech.turso.libsql.Row

class AlertRepository(
    private val db: TursoClient,
    private val pendingSync: PendingSyncRepository,
) {

    suspend fun insert(alert: Alert) {
        insertRow(alert)
        pendingSync.enqueueUpsert(PendingSyncRepository.EntityType.ALERT, alert.id)
        SyncEngine.requestPush()
    }

    private suspend fun insertRow(alert: Alert) {
        db.execute(
            "INSERT OR IGNORE INTO alerts (id, recipient_role, recipient_id, message, read, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            alert.id,
            alert.recipientRole,
            alert.recipientId,
            alert.message,
            if (alert.read) 1 else 0,
            alert.createdAt,
        )
    }

    suspend fun getAll(): List<Alert> =
        db.query("SELECT * FROM alerts ORDER BY created_at DESC") { it.toAlert() }

    suspend fun getById(id: String): Alert? =
        db.query("SELECT * FROM alerts WHERE id = ?", id) { it.toAlert() }.firstOrNull()

    suspend fun getForRecipient(recipientRole: String, recipientId: String): List<Alert> =
        db.query(
            "SELECT * FROM alerts WHERE recipient_role = ? AND recipient_id = ? ORDER BY created_at DESC",
            recipientRole,
            recipientId,
        ) { it.toAlert() }

    /** All alerts for a role (e.g. every vet sees high-risk broadcasts). */
    suspend fun getForRole(recipientRole: String): List<Alert> =
        db.query(
            "SELECT * FROM alerts WHERE recipient_role = ? ORDER BY created_at DESC",
            recipientRole,
        ) { it.toAlert() }

    suspend fun update(alert: Alert) {
        db.execute(
            "UPDATE alerts SET recipient_role = ?, recipient_id = ?, message = ?, read = ?, " +
                "created_at = ? WHERE id = ?",
            alert.recipientRole,
            alert.recipientId,
            alert.message,
            if (alert.read) 1 else 0,
            alert.createdAt,
            alert.id,
        )
        pendingSync.enqueueUpsert(PendingSyncRepository.EntityType.ALERT, alert.id)
        SyncEngine.requestPush()
    }

    suspend fun markRead(id: String) {
        db.execute("UPDATE alerts SET read = 1 WHERE id = ?", id)
        pendingSync.enqueueUpsert(PendingSyncRepository.EntityType.ALERT, id)
        SyncEngine.requestPush()
    }

    suspend fun delete(id: String) {
        db.execute("DELETE FROM alerts WHERE id = ?", id)
        pendingSync.enqueueDelete(PendingSyncRepository.EntityType.ALERT, id)
        SyncEngine.requestPush()
    }

    /** Insert-if-missing (remote pull) — never enqueue the pulled row for re-upload. */
    suspend fun insertIfAbsent(alert: Alert) {
        val exists = db.query("SELECT id FROM alerts WHERE id = ?", alert.id) { it[0] }.isNotEmpty()
        if (!exists) {
            runCatching { insertRow(alert) }
        }
    }

    /** Upsert from a remote pull — never clears a locally-read alert. */
    suspend fun upsertFromRemote(alert: Alert) {
        val existing = getById(alert.id)
        if (existing == null) {
            runCatching { insertRow(alert) }
        } else {
            val merged = alert.copy(read = existing.read || alert.read)
            if (existing != merged) {
                runCatching {
                    db.execute(
                        "UPDATE alerts SET recipient_role = ?, recipient_id = ?, message = ?, " +
                            "read = ?, created_at = ? WHERE id = ?",
                        merged.recipientRole,
                        merged.recipientId,
                        merged.message,
                        if (merged.read) 1 else 0,
                        merged.createdAt,
                        merged.id,
                    )
                }
            }
        }
    }

    // Column order must match the alerts CREATE TABLE order (SELECT *).
    private fun Row.toAlert() = Alert(
        id = string(0),
        recipientRole = string(1),
        recipientId = string(2),
        message = string(3),
        read = boolean(4),
        createdAt = long(5),
    )
}
