package com.pashurakshak.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pashurakshak.app.data.SessionManager
import com.pashurakshak.app.data.sync.SyncEngine
import com.pashurakshak.app.data.sync.SyncStatusHolder
import kotlinx.coroutines.delay

/**
 * Thin status banner: "X changes saved on this phone" / "Syncing…".
 * Hidden when fully synced.
 *
 * When a write cannot reach the backend the banner says why and offers a tap
 * to retry immediately, so a sleeping backend or an expired session is visible
 * instead of silently swallowing writes.
 */
@Composable
fun SyncStatusBanner(
    modifier: Modifier = Modifier,
) {
    val status by SyncStatusHolder.status.collectAsStateWithLifecycle()

    // The login screen is the only place a signed-out user should be; a
    // "pending" banner there would be noise.
    if (!SessionManager.isLoggedIn) return

    LaunchedEffect(Unit) {
        SyncStatusHolder.refreshPendingCount()
        while (true) {
            delay(30_000)
            SyncStatusHolder.refreshPendingCount()
        }
    }

    val hasPending = status.pendingCount > 0
    val label = when {
        status.sessionInvalid -> "Session expired — sign out and sign in again"
        status.isSyncing && hasPending -> "Syncing ${status.pendingCount} change${plural(status.pendingCount)}…"
        status.isSyncing -> "Syncing…"
        hasPending -> {
            val reason = status.lastError?.let { " — ${short(it)}" }.orEmpty()
            "${status.pendingCount} change${plural(status.pendingCount)} saved on this phone$reason · tap to retry"
        }
        else -> return
    }
    val containerColor = when {
        status.sessionInvalid -> MaterialTheme.colorScheme.errorContainer
        status.lastError != null && hasPending -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when {
        status.sessionInvalid -> MaterialTheme.colorScheme.onErrorContainer
        status.lastError != null && hasPending -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = !status.sessionInvalid) { SyncEngine.retryNow() },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private fun plural(count: Int): String = if (count == 1) "" else "s"

/** Keeps the banner to one readable line even when the server sends a JSON error. */
private fun short(message: String): String {
    val cleaned = message
        .replace(Regex("[{}\"\\r\\n]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    return if (cleaned.length <= 60) cleaned else cleaned.take(57) + "…"
}
