# PashuRakshak v1.13

| | |
|---|---|
| Version name | 1.13 |
| Version code | 14 |
| Build date | 2026-11-30 18:26:51 +05:30 |
| Git commit | a6a9b6f (main) |
| Signing key | PashuRakshak release keystore |
| Signing cert SHA-256 | 4c22286b58b4cde8e7fbba742bdf2f6ffdc78c0d4ddd7d1728843d665d276ee4 |

## APKs in this release

Two standalone APKs: one for the farmer app, one for the vet app. Each one
contains every CPU architecture, so there is nothing to choose and nothing else
to download.

| App | File | Size | ABIs inside |
|-----|------|------|-------------|
| farmer | `PashuRakshak-Farmer-v1.13.apk` | 141.3 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |
| vet | `PashuRakshak-Vet-v1.13.apk` | 141.3 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |

## Release notes

Fixes silent sync dead-ends: rejected sessions force re-login and flush queued writes, cold-start timeouts are patient, and the sync banner shows real errors.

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
certutil -hashfile PashuRakshak-Farmer-v1.13.apk SHA256
```

Compare the result with `SHA256SUMS.txt`.
