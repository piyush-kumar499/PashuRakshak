import { getMessaging } from 'firebase-admin/messaging';
import { db } from '../../db/client.js';
import { ensureFirebase } from './firebaseAdmin.js';

/**
 * Generic push helpers (core — reusable by any module).
 * Looks the user's FCM token(s) up in device_tokens and sends via
 * firebase-admin messaging.
 */

const PUSH_TIMEOUT_MS = 10_000;

function withTimeout(promise, label) {
  let timer;
  const timeout = new Promise((_, reject) => {
    timer = setTimeout(
      () => reject(new Error(`${label} timed out after ${PUSH_TIMEOUT_MS}ms`)),
      PUSH_TIMEOUT_MS,
    );
    timer.unref?.();
  });
  return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
}

/**
 * Sends a push notification to every FCM token registered for [uid].
 * Returns { uid, sent, failureCount } — or { skipped: 'no_tokens' }.
 * Throws if Firebase is not configured; individual token failures are
 * reported in failureCount, not thrown.
 *
 * [data] is delivered alongside the visible notification. The Android client
 * uses `type: 'report_updated'` to pull the changed report immediately instead
 * of waiting for the next periodic sync.
 */
export async function sendPushToUid(uid, title, body, data = {}) {
  ensureFirebase();

  const tokensResult = await db.execute({
    sql: `SELECT fcm_token FROM device_tokens
      WHERE uid = ? AND fcm_token IS NOT NULL AND fcm_token != ''`,
    args: [uid],
  });

  const tokens = tokensResult.rows.map((row) => row.fcm_token);
  if (tokens.length === 0) {
    return { uid, sent: 0, failureCount: 0, skipped: 'no_tokens' };
  }

  // FCM data values must be strings.
  const payloadData = { title, body };
  for (const [key, value] of Object.entries(data)) {
    if (value === undefined || value === null) continue;
    payloadData[key] = String(value);
  }

  const result = await withTimeout(
    getMessaging().sendEachForMulticast({
      notification: { title, body },
      data: payloadData,
      tokens,
    }),
    'FCM send',
  );

  return { uid, sent: result.successCount, failureCount: result.failureCount };
}
