# PashuRakshak v1.15

| | |
|---|---|
| Version name | 1.15 |
| Version code | 16 |
| Build date | 2026-12-13 11:08:47 +05:30 |
| Git commit | 513ed04 (main) |
| Signing key | PashuRakshak release keystore |
| Signing cert SHA-256 | 4c22286b58b4cde8e7fbba742bdf2f6ffdc78c0d4ddd7d1728843d665d276ee4 |

## APKs in this release

Two standalone APKs: one for the farmer app, one for the vet app. Each one
contains every CPU architecture, so there is nothing to choose and nothing else
to download.

| App | File | Size | ABIs inside |
|-----|------|------|-------------|
| farmer | `PashuRakshak-Farmer-v1.15.apk` | 141.8 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |
| vet | `PashuRakshak-Vet-v1.15.apk` | 141.8 MB | arm64-v8a, armeabi-v7a, x86, x86_64 |

## Release notes

### New launcher icons

- **Both apps have a proper icon.** The flat white plus on a green square is
  replaced by a shaded enamel-badge mark that holds up on a home screen.
- **Farmer app:** a gold-rimmed cream shield with a brown cow â€” cream blaze,
  highlighted horns, brass bell â€” on a deep forest-green field.
- **Vet app:** the same shield silhouette in silver on deep teal, with a
  stethoscope whose tubing forms a heart, a paw print and a chrome chest piece
  with a medical cross.
- Icons ship as adaptive layers (separate background and foreground bitmaps) for
  API 26+, circular and rounded legacy bitmaps for older launchers, and the
  app-specific splash mark and background colour now match each app.
- No behaviour changed: sync, the offline queue, notifications and the
  monochrome status-bar icon are untouched.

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
certutil -hashfile PashuRakshak-Farmer-v1.15.apk SHA256
```

Compare the result with `SHA256SUMS.txt`.
