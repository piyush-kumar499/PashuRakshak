# PashuRakshak v1.12

| | |
|---|---|
| Version name | 1.12 |
| Version code | 13 |
| Build date | 2026-11-30 17:07:04 +05:30 |
| Git commit | 8a56011 (main) |
| Signing key | PashuRakshak release keystore |
| Signing cert SHA-256 | 4c22286b58b4cde8e7fbba742bdf2f6ffdc78c0d4ddd7d1728843d665d276ee4 |

## APKs in this release

Two standalone APKs: one for the farmer app, one for the vet app. Each one
contains every CPU architecture, so there is nothing to choose and nothing else
to download.

| App | File | Size | ABIs inside |
|-----|------|------|-------------|
| farmer | `PashuRakshak-Farmer-v1.12.apk` | 141.3 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |
| vet | `PashuRakshak-Vet-v1.12.apk` | 141.3 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |

## Release notes

### Instant, reliable sync

- **Writes now reach the backend immediately.** Adding an animal, recording a
  vaccination, marking an alert read, submitting a report or a vet changing a
  case status updates local storage first and then pushes straight to the
  backend through the app's own fast retry loop â€” no more waiting up to 15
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

## Install

1. Copy the `.apk` file to the phone (USB, WhatsApp document, Google Drive...).
2. Open it and allow "Install unknown apps" for the app you opened it with.
3. If a previous copy of PashuRakshak is installed with a **different signing
   key** (for example a debug build installed from Android Studio), uninstall
   it first. Updates signed with the same key install straight over the old one.

Never share the app from the phone's "Share app" dialog: that copies the
installed base APK, which can be incomplete. Share this `.apk` file instead.

## Verify the download (optional)

```
certutil -hashfile PashuRakshak-Farmer-v1.12.apk SHA256
```

Compare the result with `SHA256SUMS.txt`.
