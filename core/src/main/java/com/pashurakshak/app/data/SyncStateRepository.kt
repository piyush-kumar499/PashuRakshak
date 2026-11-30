package com.pashurakshak.app.data

import com.pashurakshak.app.data.local.TursoClient
import com.pashurakshak.app.data.local.string

/**
 * Tiny key/value store for sync cursors (`animals_since`, `reports_since`, ...).
 *
 * The cursor is the server's `serverTime` from the last successful pull, so the
 * next delta pull asks only for rows written after it. A cursor of 0 means
 * "never pulled" and the client requests a full list.
 */
class SyncStateRepository(private val db: TursoClient) {

    suspend fun getLong(key: String): Long =
        db.query("SELECT value FROM sync_state WHERE key = ?", key) { it.string(0) }
            .firstOrNull()
            ?.toLongOrNull()
            ?: 0L

    suspend fun setLong(key: String, value: Long) {
        db.execute(
            """
            INSERT INTO sync_state (key, value) VALUES (?, ?)
            ON CONFLICT(key) DO UPDATE SET value = excluded.value
            """.trimIndent(),
            key,
            value.toString(),
        )
    }

    suspend fun clear() {
        db.execute("DELETE FROM sync_state")
    }
}
