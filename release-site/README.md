# NotiCare release website

This is a static Android app landing page with privacy-safe screenshots captured from the connected Android device. Its download buttons point directly to the NotiCare 1.0.0 APK and start the download without opening another page. The page includes an interactive screenshot preview, keyboard-accessible screenshot tabs, expandable answers, and scroll controls.

## Preview

Open `index.html` in a browser. The page has no build step or runtime dependencies.
The Privacy section and footer link to the full policy at `https://admin.noticare.site/privacy`.

## Publish

Upload `index.html`, `styles.css`, `script.js`, and `assets/` to the static hosting provider. The APK is hosted as a GitHub Release asset, and the download buttons link directly to that file.

The linked APK is about 174.4 MiB. Its direct download URL is `https://github.com/aaronRegolto/noticare-app/releases/download/v1.0.0/application-fb04a268-87f7-4fda-b2e1-34859f5535e7.apk`.

## Replace the APK for a later release

1. Build and test a new installable Android APK.
2. Keep the Android application ID and signing key consistent with the previous release so users can update without uninstalling.
3. Publish the new APK as an asset on a public GitHub Release.
4. Update all three APK links and the version labels in `index.html` to match the new release asset.
5. Upload the updated site and test the download link.

The APK's current SHA-256 checksum is:

```text
22C48590E5B809FD390FC0B11140F380D55A9556ED8433A1E7EDEDF82D9F9A49
```
