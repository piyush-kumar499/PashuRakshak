# Changelog

All notable changes to the PashuRakshak Android apps (farmer and vet).

## [1.15] - 2026-12-13

### New launcher icons

- **Both apps have a proper icon.** The flat white plus on a green square is
  replaced by a shaded enamel-badge mark that holds up on a home screen.
- **Farmer app:** a gold-rimmed cream shield with a brown cow — cream blaze,
  highlighted horns, brass bell — on a deep forest-green field.
- **Vet app:** the same shield silhouette in silver on deep teal, with a
  stethoscope whose tubing forms a heart, a paw print and a chrome chest piece
  with a medical cross.
- Icons ship as adaptive layers (separate background and foreground bitmaps) for
  API 26+, circular and rounded legacy bitmaps for older launchers, and the
  app-specific splash mark and background colour now match each app.
- No behaviour changed: sync, the offline queue, notifications and the
  monochrome status-bar icon are untouched.

## [1.14] - 2026-12-01

### Deletes now reach the database

- **Deleting an animal with history no longer fails.** The animal, its
  vaccinations, its symptom reports and the rows those reports own (visit
  verifications, government alerts, AI records) are now removed together in one
  backend transaction. Previously the foreign-key constraint made the server
  reject the delete with HTTP 500, so the row disappeared on the phone but came
  back on the next pull.
- **Report deletes have a backend route.** `DELETE /reports/:id` removes the
  report and its dependent rows, and the app queues a durable tombstone so an
  in-flight pull cannot resurrect it.
- **Cascaded deletes are queued too.** Removing an animal locally now queues
  delete markers for its vaccinations and reports as well as the animal, so
  offline deletes are applied in the right order and the next pull skips rows
  that are waiting to be deleted.
- Deletes remain idempotent: a `404` (already removed) is treated as success, so
  a retried delete can never wedge the queue.

## [1.13] - 2026-11-30

### Sync that stops failing silently

- **Expired or rejected sessions now recover instead of retrying forever.**
  Previously a stored token the backend no longer accepted made every background
  push fail while the app carried on with local data, so writes looked saved but
  never reached the database. The app now drops the dead token, explains why, and
  takes the user back to sign-in. Local rows and the pending queue are kept, so
  signing in with the same account flushes everything immediately.
- **A sleeping backend no longer looks like a lost write.** Network calls now wait
  through Render's free-instance cold start (15 s connect / 75 s read, with a second
  attempt up to 90 s on timeouts and 5xx), and the app pre-wakes the backend when it
  starts or returns to the foreground. Failed wake-ups are retried instead of being
  remembered as a success.
- **The sync banner shows the real state.** Pending changes, the last actual error
  (timeout, offline, HTTP status) and tap-to-retry; it clears the moment the queue
  is empty. It is hidden on the sign-in screen.
- **Signing back in pushes immediately** instead of waiting for the next resume,
  and an expired-token restart preserves queued rows for the same account while a
  different account still wipes the previous user's data.
- Report submit still writes the report first (`skipAi`) and then fetches the AI
  advisory for the same popup, so a slow AI response never delays the database.

## [1.12] - 2026-11-30

### Instant, reliable sync

- **Writes now reach the backend immediately.** Adding an animal, recording a
  vaccination, marking an alert read, submitting a report or a vet changing a
  case status updates local storage first and then pushes straight to the
  backend through the app's own fast retry loop — no more waiting up to 15
  minutes for the periodic sync. A failed push keeps the durable local queue
  entry and retries after 5 s, 15 s, 45 s, 2 min and 5 min while the app runs.
- **Report submit is split into a fast write and the AI advisory.** The report
  is written to the database first (`skipAi`), then the existing AI call fetches
  the advisory and shows the same summary popup as before. A slow AI response can
  no longer delay the database write, and both requests are idempotent.
- **Pulls are event-driven.** App start and network reconnect do a full refresh;
  coming back to the foreground, FCM "case updated" pushes and post-write
  refreshes pull only rows changed since the last cursor. The backend now stamps
  every pashu-health row with `updated_at` and accepts `?since=<ms>`.
- **Vet status changes notify the farmer.** When a vet changes a case or verifies
  a visit, the backend sends a data push and the farmer's app refreshes that case
  immediately instead of waiting for the next cycle.
- The 15-minute WorkManager job remains as a safety net for when the app process
  is killed, and now reuses the same push/pull code path.

## [1.11] - 2026-11-24

### Visit verification hardening

- **Rotating, short-lived QR codes.** The farmer's report and animal QR codes are
  now re-signed automatically about every 1¾ minutes, and a signed payload is
  only accepted for **2 minutes** after it was generated. The vet app rejects an
  expired code at scan time and shows a live countdown for the code it scanned;
  the backend independently rejects an expired payload, so a photo or screenshot
  of the QR can no longer be replayed later. A vet must re-scan the farmer's
  refreshed code. (Deployments can tune the server window with `QR_TTL_MS`.)
- **Visit coordinates can no longer be typed.** The vet's case screen made
  latitude/longitude editable text fields, which made any distance check trivial
  to bypass. They are now read-only and only filled from a fresh device GPS fix
  (`PRIORITY_HIGH_ACCURACY`). A fix is rejected when it is older than 5 minutes,
  when the OS marks it as a mock location, or when its accuracy is worse than
  ±100 m. The submit button stays disabled until a trustworthy fix is captured.
- The visit submission now surfaces the backend's distinct `qr_expired` error
  instead of a generic failure.

## [1.10] - 2026-11-23

### Install and update fixes

- Debug builds are now signed with the release keystore when it is configured.
  Previously a debug APK (Android Studio "Run", or `assembleDebug`) carried the
  machine-local debug key while published APKs carried the release key. Same
  package name, different signatures, so installing a release APK over a debug
  install failed with "package conflicts with an existing package"
  (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Debug and release builds are now
  interchangeable and update each other normally.
- Version code bumped to 11 so v1.10 installs over v1.9 without a downgrade
  error.

> One-time note: a phone still holding a **debug-signed** build from before this
> release must uninstall that app once. Android cannot replace an installed
> signature, so this applies to any APK installed before v1.10.

## [1.9] - 2026-11-23

### Apps

- Every client now uses the new backend at
  `https://pashurakshak-jvyd.onrender.com`: the Android apps read it through
  `BuildConfig.API_BASE_URL`, the government portal and the vet registration
  site through `VITE_API_BASE_URL`.
- Rebuilt and re-signed farmer and vet release APKs against the new backend.

### Backend and build

- The previous Render service was suspended; a replacement web service was
  deployed from `shared-backend/render.yaml` (same Turso database, so all users,
  cases and registered app keys carried over).
- Node is pinned to LTS 20-22 (`>=20 <23`) so Render no longer picks a
  just-released major version that breaks installs.

## [1.8] - 2026-11-10

### Apps

- Farmer and vet AI chat now keeps conversation history and, for vets, uses the
  selected case as context for answers.
- Sync is more resilient: null fields no longer abort a sync pass and locally
  queued changes are pushed when the connection returns.
- Verified case resolution flow and OTP fixes.
- Backend calls use the deployed Render endpoint.
- Distribution is now one standalone APK per app: every version folder under
  `dist/` contains only `PashuRakshak-Farmer-v<version>.apk` and
  `PashuRakshak-Vet-v<version>.apk`. Each file bundles every CPU architecture,
  so a single file installs on any phone (no per-ABI variants).

### Build and distribution

- Release builds are signed with the project release keystore and the build now
  fails (for `dist` builds) instead of silently falling back to the debug key.
  A debug-signed build cannot be updated by a release-signed one, which is a
  common cause of "App not installed".
- Added `build-dist.bat` / `scripts/build-dist.ps1`: builds both apps, verifies
  the signature and APK contents, and publishes versioned APKs plus
  `SHA256SUMS.txt`, `VERSION_INFO.md` and `metadata.json` under
  `dist/v<version>/`.
- Fixed the build scripts so they find a JDK automatically (Android Studio's
  bundled JBR is used when `JAVA_HOME` is unset or invalid).

## [1.7] - 2026-10-30

- Initial published Android build (versionCode 8) with offline-first farmer and
  vet apps.
