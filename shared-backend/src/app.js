import 'express-async-errors';

import { timingSafeEqual } from 'node:crypto';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import cors from 'cors';
import express from 'express';
import { env } from './config/env.js';
import { runMigrations } from './db/migrate.js';
import { getMailerStatus, logMailerStartup } from './core/services/mailer.js';
import { clearOtps, listOtps } from './core/services/otpLog.js';
import routes from './routes.js';

const app = express();
const startedAt = Date.now();

// Log a secret-free mail summary on every boot/cold start so Render logs make
// misconfiguration obvious (missing key, SMTP key used as API key, etc.).
logMailerStartup();

app.use(
  cors({
    origin(origin, callback) {
      // No Origin header (curl, server-to-server) → allow.
      // "*" in CORS_ALLOWED_ORIGINS → allow every browser origin.
      // Otherwise the origin must be in the allow-list.
      const allowAll = env.corsAllowedOrigins.includes('*');
      if (!origin || allowAll || env.corsAllowedOrigins.includes(origin)) {
        callback(null, true);
      } else {
        callback(null, false);
      }
    },
    methods: ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS'],
  }),
);

const configuredRequestTimeout = Number(process.env.REQUEST_TIMEOUT_MS ?? '45000');
const REQUEST_TIMEOUT_MS =
  Number.isFinite(configuredRequestTimeout) && configuredRequestTimeout > 0
    ? configuredRequestTimeout
    : 45_000;

// Every request gets a hard deadline. A slow provider, database call, or
// third-party API can no longer hold a connection open indefinitely.
app.use((req, res, next) => {
  const timer = setTimeout(() => {
    if (res.headersSent) {
      res.destroy();
      return;
    }
    res.locals.requestTimedOut = true;
    res.status(503).json({
      error: 'request_timeout',
      message: 'The request took too long. Please try again.',
    });
  }, REQUEST_TIMEOUT_MS);
  timer.unref?.();

  const clearTimer = () => clearTimeout(timer);
  res.once('finish', clearTimer);
  res.once('close', clearTimer);
  next();
});

app.use(express.json({ limit: '2mb' }));

app.get('/health', (_req, res) => {
  const mail = getMailerStatus();
  res.status(200).json({
    status: 'ok',
    // Render injects the deployed commit; the app uses this to confirm that the
    // write-through backend (not a stale deploy) is actually serving requests.
    commit: process.env.RENDER_GIT_COMMIT ?? null,
    startedAt,
    uptimeSeconds: Math.round(process.uptime()),
    mail: {
      configuredMode: mail.configuredMode,
      resolvedMode: mail.resolvedMode,
      from: mail.from,
      brevoConfigured: mail.brevoConfigured,
      brevoKeyLooksValid: mail.brevoKeyLooksValid,
      smtpConfigured: mail.smtpConfigured,
    },
  });
});

// ── OTP debug page (temporary while SMTP is being fixed) ──────────────────
// Disabled by default; enable only for local debugging with OTP_PAGE=true.
const otpPageEnabled = (process.env.OTP_PAGE ?? 'false').toLowerCase() === 'true';
const otpPageOpen = !env.isProduction && (process.env.OTP_PAGE_OPEN ?? '').toLowerCase() === 'true';

function otpAuthOk(req) {
  // Open when OTP_PAGE_OPEN=true; otherwise require ?key=<ADMIN_SECRET>
  // (or X-Admin-Secret header) so strangers can't harvest codes.
  if (otpPageOpen) return true;
  const key = req.query.key ?? req.get('x-admin-secret');
  return typeof key === 'string' && safeEqual(key, env.adminSecret);
}

if (otpPageEnabled) {
  app.get('/otp', (req, res) => {
    if (!otpAuthOk(req)) {
      return res
        .status(401)
        .type('text/plain')
        .send('Provide the admin key: /otp?key=<ADMIN_SECRET>');
    }

    const items = listOtps();
    const rows = items
      .map((e) => {
        const when = new Date(e.at).toLocaleString('en-IN', { timeZone: 'Asia/Kolkata' });
        const delivery = e.delivery.sent
          ? `<span class="ok">emailed (${e.delivery.mode})</span>`
          : `<span class="warn">email not sent (${e.delivery.mode})${e.delivery.error ? ` — ${escapeHtml(e.delivery.error)}` : ''}</span>`;
        return `<tr>
          <td class="code">${escapeHtml(e.code)}</td>
          <td>${escapeHtml(e.to)}</td>
          <td>${escapeHtml(e.purpose)}</td>
          <td>${delivery}</td>
          <td>${when}</td>
        </tr>`;
      })
      .join('');

    res.type('html').send(`<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <meta http-equiv="refresh" content="3" />
  <title>PashuRakshak OTP log</title>
  <style>
    body { font-family: system-ui, sans-serif; margin: 2rem; background: #0f1220; color: #e8eaf6; }
    h1 { font-size: 1.25rem; }
    .banner { background: #3d2b00; border: 1px solid #f0a000; color: #ffd666; padding: .75rem 1rem; border-radius: 8px; margin-bottom: 1rem; }
    table { border-collapse: collapse; width: 100%; font-size: .95rem; }
    th, td { border: 1px solid #2a2f4a; padding: .55rem .75rem; text-align: left; }
    th { background: #1a1f38; }
    tr:nth-child(even) { background: #141830; }
    .code { font-family: ui-monospace, monospace; font-size: 1.35rem; letter-spacing: .2em; font-weight: 700; color: #7cffb2; }
    .ok { color: #7cffb2; }
    .warn { color: #ffb86b; }
    .empty { color: #9aa0b8; padding: 1rem 0; }
    form { margin: .5rem 0 1rem; }
    button { background: #2a2f4a; color: #e8eaf6; border: 1px solid #4a507a; border-radius: 6px; padding: .4rem .9rem; cursor: pointer; }
    a { color: #8ab4ff; }
  </style>
</head>
<body>
  <h1>PashuRakshak — OTP log</h1>
  <div class="banner">
    Debug page showing codes for testing while email SMTP is broken.
    Auto-refreshes every 3s. Disable with <code>OTP_PAGE=false</code>.
    Keep this URL secret.
  </div>
  ${
    items.length === 0
      ? '<p class="empty">No OTPs yet. Trigger a registration or login to see codes here.</p>'
      : `<table>
    <thead><tr><th>Code</th><th>Email</th><th>Purpose</th><th>Delivery</th><th>Time (IST)</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`
  }
  <form method="post" action="/otp/clear?key=${encodeURIComponent(req.query.key ?? '')}">
    <button type="submit">Clear log</button>
  </form>
  <p><a href="/otp.json?key=${encodeURIComponent(req.query.key ?? '')}">JSON</a></p>
</body>
</html>`);
  });

  app.get('/otp.json', (req, res) => {
    if (!otpAuthOk(req)) {
      return res.status(401).json({ error: 'unauthorized', message: 'Provide ?key=<ADMIN_SECRET>.' });
    }
    res.status(200).json({ count: listOtps().length, otps: listOtps() });
  });

  app.post('/otp/clear', (req, res) => {
    if (!otpAuthOk(req)) {
      return res.status(401).json({ error: 'unauthorized', message: 'Provide ?key=<ADMIN_SECRET>.' });
    }
    clearOtps();
    res.redirect(303, `/otp?key=${encodeURIComponent(String(req.query.key ?? ''))}`);
  });
}

function safeEqual(left, right) {
  const a = Buffer.from(String(left ?? ''));
  const b = Buffer.from(String(right ?? ''));
  return a.length === b.length && timingSafeEqual(a, b);
}

function escapeHtml(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

app.use('/api/v1', routes);

app.use((_req, res) => {
  res.status(404).json({ error: 'not_found', message: 'Route not found.' });
});

app.use((error, _req, res, next) => {
  if (res.headersSent) return next(error);
  if (error?.type === 'entity.parse.failed') {
    return res.status(400).json({ error: 'invalid_json', message: 'Request body is not valid JSON.' });
  }
  if (res.locals.requestTimedOut) return undefined;
  console.error('[app] unhandled error:', error);
  return res.status(500).json({ error: 'internal_error', message: 'Unexpected server error.' });
});

let server = null;
let shuttingDown = false;

function shutdown(signal) {
  if (shuttingDown) return;
  shuttingDown = true;
  console.log(`[app] received ${signal} — stopping new connections`);
  if (!server) {
    process.exit(0);
    return;
  }
  const forceExit = setTimeout(() => {
    console.error('[app] graceful shutdown timed out');
    process.exit(1);
  }, 10_000);
  forceExit.unref();
  server.close(() => {
    clearTimeout(forceExit);
    console.log('[app] shutdown complete');
    process.exit(0);
  });
  server.closeIdleConnections?.();
}

async function runMigrationsWithRetry() {
  let lastError;
  for (let attempt = 1; attempt <= 3; attempt += 1) {
    try {
      await runMigrations();
      return;
    } catch (error) {
      lastError = error;
      console.error(`[app] migrations failed (attempt ${attempt}/3):`, error?.message ?? error);
      if (attempt < 3) await new Promise((resolve) => setTimeout(resolve, attempt * 2_000));
    }
  }
  throw lastError;
}

async function start() {
  await runMigrationsWithRetry();
  server = app.listen(env.port, () => {
    console.log(`[app] shared-backend listening on http://localhost:${env.port}`);
    console.log(`[app] health check: http://localhost:${env.port}/health`);
  });

  // Keep idle sockets slightly shorter than Render's proxy timeout, and make
  // sure a stalled request cannot occupy the listener forever.
  server.keepAliveTimeout = 65_000;
  server.headersTimeout = 66_000;
  server.requestTimeout = 75_000;
  server.on('error', (error) => {
    console.error('[app] server error:', error);
  });
}

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));

// A background promise (push delivery, cache cleanup, etc.) must not take the
// entire API down. Route-level errors are already handled by
// express-async-errors; this is a final safety net with a visible log.
process.on('unhandledRejection', (reason) => {
  console.error('[process] unhandled rejection:', reason);
});

// Exported for serverless hosts (Vercel's `api/index.js`); they import the
// Express app instead of starting a long-running listener.
export { app };
export default app;

// Only listen when run directly (`npm start`, `node src/app.js`).
const isDirectRun =
  process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);

if (isDirectRun) {
  start().catch((error) => {
    console.error('[app] failed to start:', error);
    process.exit(1);
  });
}
