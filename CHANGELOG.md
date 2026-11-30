# Changelog

All notable changes to the PashuRakshak Android apps (farmer and vet).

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
