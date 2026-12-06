# Android app (initial scaffold)

This module is deliberately separate from the browser-extension root. Work is being done on the `android-app` branch; the `main` branch is not modified.

## Build

Open this repository in Android Studio and select the `app` configuration. Use JDK 17 and Android SDK 35.

## Current status

- Native Android WebView browser with JavaScript and DOM storage enabled.
- WebView cookies are read for the requested image URL and passed to Android DownloadManager.
- Download requests can include the page Referer and Cookie headers.
- DownloadManager continues transfers outside the app process and displays its own system download notification.
- ARM64 is supported by default because this app contains no native ABI-specific libraries.

## Not yet implemented

- Port/adaptation of the existing per-site scripts from the extension.
- Chapter discovery UI and batch PDF/ZIP assembly.
- Persistent app-managed queue with aggregate progress, pause/resume/retry controls.
- Site-specific auth flows that require local storage tokens, CSRF values, custom signatures, or JavaScript fetch execution.

The JavaScript bridge currently exposes `MangaDownloader.enqueueImage(url, fileName, referer)`. It is an integration seam, not a completed website extractor. Only call it for URLs obtained from sites the user is authorized to access.
