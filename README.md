# Manga Downloader+

Manga Downloader+ is a browser-based manga chapter downloader with an Android app build. It is designed to help readers save chapters from supported manga, manhua, manhwa, webtoon and comic websites as PDF files or image ZIP archives.

> **Project status:** The Android app is a testing/developer build. Website layouts and anti-bot protections change, so an extractor that works today may need updates later.

## What it does

- Opens supported reading websites inside the Android app.
- Detects chapter image URLs on supported pages and prepares them for download.
- Saves chapters as **PDF** or **ZIP containing the chapter images**.
- Offers three batch-download formats:
  1. **Combined PDF** — puts the selected chapters into one PDF output (large batches may be split to reduce memory use).
  2. **ZIP per chapter** — creates a separate ZIP archive for each selected chapter.
  3. **Separate PDF per chapter** — creates an individual PDF for every selected chapter.
- Runs single-chapter and batch PDF/ZIP jobs through Android WorkManager with persistent image checkpoints and progress notifications.
- Remembers browser tab URLs and the selected tab when the app is reopened.

## Supported websites

The Android build includes extractors for the following sites and reading domains:

- MangaKiss
- MangaKakalot / Manganato
- ReadOPM and several Read... manga sites
- Kiryuu
- WEBTOON
- MangaTown
- FanFox
- WeebCentral
- MangaBall
- MangaBuddy
- MangaGo
- MangaFire
- ToonGod
- Toonily
- ManhuaPlus
- ManhuaUS
- KLZ9

The exact domains and matching rules are maintained in manifest.json and the Scripts/ directory. **Support is not guaranteed for every chapter or every page**: websites may change their HTML, image hosts, access rules or anti-bot systems.

## Android app

The Android application is in the app/ directory.

### Requirements

- Android 10 (API 29) or newer.
- Internet access.
- Allow notifications if you want to see download progress in the notification shade.

### Install a developer build

1. Open the [Developer releases](https://github.com/professor1237/Manga-downloader/releases/tag/developer) page.
2. Download the app-debug.apk asset.
3. Open the APK on your Android device and approve installation when Android asks.
4. Open Manga Downloader+ and navigate to a supported reading website.

Developer APKs are test builds, not Play Store releases. Android may display a warning because the app is installed outside the Play Store.

### Where downloads are saved

The Android app saves completed files in:

**Downloads/Manga Downloader**

### Using chapter downloads

1. Open a supported manga website in the app.
2. Navigate to a chapter or a page that contains the chapter list.
3. Use the downloader controls injected into supported pages.
4. Choose PDF or ZIP for a single chapter, or select chapters and choose one of the batch formats.
5. Keep the app available while the page images are being collected and the file is being generated. The foreground notification helps keep the download service active, but Android may still stop WebView work if it terminates the app process.

## Project layout

| Path | Purpose |
| --- | --- |
| app/ | Native Android application, WebView browser, download bridge and foreground service |
| Scripts/ | Website-specific extractors and downloader interface/template |
| Styles/ | Styles for downloader controls shown on supported pages |
| External/ | Bundled JavaScript libraries used for PDF and ZIP creation |
| functions.js, index.js, option_store.js | Shared downloader and extension logic |
| manifest.json | Browser-extension metadata, permissions and supported content-script matches |
| .github/workflows/android.yml | Android build and Developer APK publishing workflow |

## Build from source

The Android project uses Kotlin, Android Gradle Plugin, Gradle, and Java 17.

### Requirements

- JDK 17
- Android SDK with API 35 and Build Tools 35.0.0
- Gradle 8.9

### Build a debug APK

From the repository root:

~~~bash
gradle assembleDebug
~~~

The build first synchronizes the root Scripts/, Styles/ and External/ assets into the Android app. The APK is generated at:

~~~text
app/build/outputs/apk/debug/app-debug.apk
~~~

The GitHub Actions workflow builds and publishes a debug-signed APK to the rolling [Developer release](https://github.com/professor1237/Manga-downloader/releases/tag/developer) whenever changes are pushed to the android-app branch.

## Development branches

- android-app — active Android app and developer-build work.
- main — separate main branch.

Android-specific development should be made on android-app unless a change is intentionally planned for main.

## Known limitations

- Extractors depend on third-party website structures and may stop working when those sites change.
- Some chapters may fail because of missing images, blocked image hosts, login requirements or anti-bot checks.
- Chapter-list parsing and image URL discovery still run in the WebView. Once a single-chapter or batch job is queued, image transfer and PDF/ZIP generation run in WorkManager independently of the WebView. Very large PDFs can still use substantial memory because the Android PDF renderer assembles a complete chapter (or combined selection) before writing it.
- Tab restoration saves tab URLs and the selected tab; it does not restore every page's scroll position or temporary page state.
- Large downloads can still require substantial memory and storage. For very large selections, download fewer chapters at a time.

## Responsible use

This project is a downloader tool, not a manga hosting service. It does not provide manga chapters itself. Only download content you are authorized to access and save, and follow the applicable website terms and copyright laws in your region.

## Contributing

Bug reports and improvements are welcome. When reporting an extractor issue, include the website domain, the affected chapter/page, what download format you selected, and the error or behavior you observed. Do not include account passwords, session cookies or other private credentials.
