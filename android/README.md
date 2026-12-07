# Manga Downloader+ for Android

This is the native Android companion project. It lives alongside (and does not replace) the existing browser extension.

## Build locally

- Android Studio / Android Gradle Plugin 8.7.3
- JDK 17
- Android SDK Platform 35
- Gradle 8.9

Open the repository in Android Studio, sync Gradle, and run the `app` configuration. The GitHub Actions workflow builds `app-debug.apk` on every push to `android-app` and on pull requests.

## Current Android implementation

- Embedded Android WebView browser with JavaScript and DOM storage enabled.
- WebView cookies persist through Android's CookieManager, so normal website login sessions survive app restarts.
- Existing project extraction assets are bundled under `app/src/main/assets/extractor/`: the site adapters, shared chapter/PDF/ZIP logic, PDF-Lib, fflate, and CSS.
- An Android compatibility shim replaces the extension's `chrome.runtime.sendMessage` and `chrome.storage.local` APIs. Cross-origin text/image requests are made natively with the WebView user agent, cookies, and page Referer.
- Chapter-list detection, image URL extraction and chapter selection run in the WebView; native WorkManager workers handle image transfer and PDF/ZIP generation after a job is queued.
- Generated PDF/ZIP files are written to `Downloads/Manga Downloader` using MediaStore.
- Single-chapter PDF/ZIP downloads and all three batch modes are handed to a persistent Room + WorkManager queue. Batch modes 2 and 3 save each chapter output before moving to the next chapter.
- The worker stores image checkpoints in app-private files and publishes completed outputs through MediaStore.
- Native worker progress is reported through a foreground notification. The older foreground-service bridge remains for compatibility.
- No native ABI libraries are used. The generated APK is installable on ARM64 Android devices; the workflow publishes a standard APK.

## Developer release policy

The workflow publishes one rolling prerelease at the tag `developer`. After a successful build on `android-app`, it deletes the previous `developer` release/tag and recreates it at the new commit with the latest APK. The Actions artifact is also retained for 14 days. Pull requests run JavaScript syntax and Android build checks but do not replace the developer release.

## Important validation notes

This is an integration port, not a claim that every supported website is currently verified on Android. Sites may change their markup, block automated requests, require CAPTCHA/Cloudflare challenges, or depend on browser-only APIs. Cross-origin fetch, login-dependent media hosts, long batch jobs, and Android background restrictions need real-device testing. WorkManager is used for native downloads, but the PDF renderer still builds one complete chapter (or the full combined selection) in memory before publishing. Very large chapters and combined PDFs can still exhaust memory. WorkManager jobs currently have no in-app queue/history, pause, or cancel controls. Completed/failed job rows are pruned after 30 days when a new job is queued. Android 16 may apply job-scheduler quota rules to long-running WorkManager work; native user-initiated data-transfer jobs are not implemented yet. Test with sites and content you are authorized to access.
