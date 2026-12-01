# PashuRakshak v1.14

| | |
|---|---|
| Version name | 1.14 |
| Version code | 15 |
| Build date | 2026-12-01 07:47:39 +05:30 |
| Git commit | a61ddb8 (main) |
| Signing key | PashuRakshak release keystore |
| Signing cert SHA-256 | 4c22286b58b4cde8e7fbba742bdf2f6ffdc78c0d4ddd7d1728843d665d276ee4 |

## APKs in this release

Two standalone APKs: one for the farmer app, one for the vet app. Each one
contains every CPU architecture, so there is nothing to choose and nothing else
to download.

| App | File | Size | ABIs inside |
|-----|------|------|-------------|
| farmer | `PashuRakshak-Farmer-v1.14.apk` | 141.3 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |
| vet | `PashuRakshak-Vet-v1.14.apk` | 141.3 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |

## Release notes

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
certutil -hashfile PashuRakshak-Farmer-v1.14.apk SHA256
```

Compare the result with `SHA256SUMS.txt`.
