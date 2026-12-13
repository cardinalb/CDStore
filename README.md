# 💿 CDStore — For the Hundreds of CDs You Definitely, *Probably* Plan to Listen to Someday

> *Because nothing says "I have my life together" quite like owning three slightly different pressings of the same 1997 album, a mysterious scratched disc from a motorway service station, and a jewel case whose hinge snapped the moment you looked at it.*

**CDStore** is a native Android app for cataloging, grading, backing up, and gently confronting the physical CD collection currently holding up your IKEA Billy bookcase.

Built with **Kotlin**, **Jetpack Compose (Material 3)**, **CameraX**, **Google ML Kit**, **Room (FTS4)**, **WorkManager**, and the **MusicBrainz**, **Cover Art Archive**, and optional **Discogs** APIs. No subscriptions, no accounts, no ads, and no judgment about that *Now That's What I Call Music! 44* tucked behind your Radiohead discs.

---

## Why Does This Exist?

Let's be honest about the lifecycle of a physical CD collector:

1. You spot a bargain CD in a charity shop or record store for £2.
2. You squint at it for 45 seconds thinking, *"Do I already own this, or did I just own it in 2006 before Dave borrowed it?"*
3. You buy it anyway.
4. You get home, put it on the shelf, and discover it is now sitting directly next to **the exact same CD**, which still has the price sticker from 2014 on it.
5. You promise yourself you'll listen to your whole collection from A to Z this year, then immediately play the same four albums you always play.

**CDStore** solves steps 1 through 5 (well, mostly 1 through 4—we can't physically force you to listen to that double-disc progressive folk opera you bought on impulse, though our *Rediscover* random spinner will certainly try).

---

## ✨ Features

### 📸 Scanning & Rapid Crate-Digging
- **Barcode Scanner (CameraX + ML Kit):** Point your phone at any UPC/EAN barcode with tap-to-focus, pinch-to-zoom, flashlight toggle, optional audio beep, and manual entry fallback.
- **Batch Shelf Scan:** Scan an entire shelf one CD after another with shared default shelf/condition settings, a review queue for multi-edition matches, and safe Undo (which returns Wishlist promotions back to your Wishlist instead of deleting them).
- **Offline Store-Mode Queue:** No mobile signal in the basement of a record shop? Queue barcodes locally and let `WorkManager` resolve them automatically once you return to civilization.
- **Spine / Catalog # OCR:** For pre-barcode 1980s discs, aim the viewfinder strip at the spine catalog number (e.g., `CDV 2821`, `EK 38112`) to look it up automatically.
- **Duplicate & Wishlist Alerts:** Instantly tells you if you already own a CD (with shelf & grade details) or if you've just stumbled across something on your Wishlist—so you can stop accidentally building a museum of duplicate copies of *Rumours*.

### 🔎 Catalog Lookups & Pressing Nerdery
- **MusicBrainz + Cover Art Archive (Zero Setup):** Free, open metadata lookup with no API key required—pulling multi-disc tracklists, track durations, release dates, countries, labels, catalog numbers, genres, front covers, and extra back/disc/booklet artwork.
- **Optional Discogs Integration:** Paste a free Discogs Personal Access Token (encrypted in Android Keystore via AES-GCM) for catalog fallback, condition-matched market value estimates, collection & wantlist import, and **two-way push** straight to your Discogs collection.
- **Collector-Grade Copy Details:** Track **Goldmine disc & sleeve grades** (`M`, `NM`, `VG+`, `VG`, `G`, `F`, `P`), packaging type (Jewel Case, Digipak, Mini-LP), **matrix/runout** & **IFPI SID codes**, purchase price, store, purchase date, shelf location, tags, and personal notes.
- **FLAC / Digital Rip Tracker:** Record which discs you've actually ripped (`FLAC`, `ALAC`, `WAV`, `MP3`, etc.) and filter by **Unripped** so you can stare guiltily at the remaining 284 discs.

### 🎧 Actually Listening to the Things You Bought
- **Play History, Listening Notes & Streaks:** Log every spin (with an optional note like *"Played on Sunday morning with coffee"* or *"Track 4 still skips"*), undo accidental logs, and track your listening streak.
- **Random Picker & Rediscover Mode:** Can't decide what to play? Spin a random CD from your whole library, your top-rated favourites, or **Rediscover Mode** (specifically targeting discs gathering dust that you haven't played in ages).
- **Overdue Loan Tracker & Reminders:** Record who borrowed your CD and when—complete with optional reminder notifications and a one-tap **Mark Returned** button (looking at you, Dave).
- **Shareable "Now Spinning" & 3×3 Collage Cards:** Generate crisp PNG album-art collages or single-CD *Now Spinning* cards to show friends you definitely still use physical media.

### 🗂️ Organizing, Stats & Library Hygiene
- **Fast Search, Filtering & Grouping:** Instant FTS4 full-text track search, exact genre/tag filtering, 1-tap quick chips (*Unripped*, *Loaned Out*, *4★+*), List / Compact / Grid views, A–Z fast scroller (properly ignoring leading *"The"*, *"A"*, and *"An"* so *The Beatles* aren't trapped under **T**), and collapsible grouping by Artist, Shelf, or Decade.
- **Interactive Stats & Value History:** Explore collection value vs. spend over time, top artists, genres, shelves, conditions, and decades—**tap any bar or KPI card** to jump straight into a filtered view of those CDs.
- **Library Health & Audit:** Spot duplicates (with one-tap smart merge), missing covers/tracklists/prices/shelves, overdue loans, and unripped discs, plus a **Storage & Orphan Media Cleaner** and global **Shelf & Tag Rename/Merge** tool in Settings.
- **Material You Home Screen Widget:** Shows collection stats, a *Spin of the Day* pick with shelf location, rounded cover art, and one-tap **Scan**, **Played!**, and **Spin** buttons.

### 💾 Backups (So You Never Have to Scan 600 CDs Twice)
- **Full ZIP Backup (Zero Setup):** Bundles your entire collection, tracklists, play history, portfolio snapshots, cached covers, and attached photos/screenshots into a single `.zip` archive.
- **Direct Google Drive Sync & Auto-Backup:** Incremental folder sync to `My Drive/CDStore Backup/` with empty-library overwrite protection and **Smart Merge** restore mode.
- **JSON, CSV (including Official Discogs CSV Exports) & Printable PDF Catalog:** Export an insurance-ready PDF catalog with album thumbnails and totals, or import/export lossless JSON and spreadsheets.

---

## 🛠️ Building & Running

### Requirements
- **Android Studio** (Ladybug 2024.2 or newer recommended)
- **JDK 17**
- **Android SDK 35** (`compileSdk = 35`, `minSdk = 26`)

### Command Line (Linux / WSL / macOS)
```bash
export JAVA_HOME=~/Android/jdk-17
export ANDROID_HOME=~/Android/Sdk

# Run all unit tests
./gradlew testDebugUnitTest

# Build ABI-split debug APKs (arm64-v8a, armeabi-v7a, x86_64, universal)
./gradlew assembleDebug

# Build R8-minified release APKs
./gradlew assembleRelease
```

APKs are output to `app/build/outputs/apk/debug/` and `app/build/outputs/apk/release/`. Most modern Android phones (such as Pixel 8 Pro and other 64-bit ARM devices) use `app-arm64-v8a-release.apk`.

### Optional Local Release Signing
To produce signed release APKs locally without committing credentials, create a keystore outside the repo and point to it in your gitignored `local.properties`:
```properties
release.storeFile=/path/to/your-release-keystore.jks
release.storePassword=your-store-password
release.keyAlias=cdstore
release.keyPassword=your-key-password
```

---

## ☁️ Google Drive Direct Sync — One-Time Setup

The **Full ZIP Upload via Google Drive App** and **Save Full ZIP to Drive / Files Picker** options work immediately with **zero setup**.

To also enable direct in-app sync to `My Drive/CDStore Backup/` (and scheduled automatic background backups):

1. Open [Google Cloud Console](https://console.cloud.google.com/) and create or select a free project.
2. Go to **APIs & Services → Library** and enable **Google Drive API**.
3. Go to **APIs & Services → OAuth consent screen**:
   - Choose **External**, set an app name (`CDStore`), and add your Google account under **Test users**.
4. Go to **APIs & Services → Credentials → Create Credentials → OAuth client ID**:
   - Application type: **Android**
   - Package name: `com.cdstore.app`
   - SHA-1 certificate fingerprint from your debug or release signing keystore (`keytool -list -v -keystore ...`).

---

## 🔒 Privacy

Your entire catalog, tracklists, play history, covers, and photos live **100% locally on your device**. CDStore itself includes no analytics, crash-reporting SDKs, ads, or user accounts. Optional Discogs tokens are encrypted using Android Keystore (AES-GCM), network requests validate public HTTPS endpoints, and Google Drive sync only accesses files created by CDStore (`drive.file` scope). On-device barcode and spine-OCR scanning use Google's ML Kit SDK (which runs locally on your device and includes Google's standard ML Kit runtime/transport components).

---

## 📁 Project Structure

```text
app/src/main/java/com/cdstore/app/
├── CdStoreApplication.kt
├── MainActivity.kt
├── data/
│   ├── backup/         # JSON/CSV/ZIP/PDF exporters, Collages, Drive sync & WorkManager workers
│   ├── local/          # Room v8 DB (FTS4), entities, DAOs, encrypted preferences & Keystore cipher
│   ├── media/          # Local cover/photo storage, EXIF handling & image caching
│   ├── remote/         # MusicBrainz, Cover Art Archive & Discogs clients with cancellable OkHttp
│   └── repository/     # CdRepository + CatalogLookup, BackupTransfer & LibraryMaintenance services
├── ui/
│   ├── about/          # About CDStore & build diagnostics screen
│   ├── backup/         # Backup, Restore Mode, Discogs sync & live background enrichment UI
│   ├── collection/     # List/Compact/Grid views, quick chips, grouping, A–Z scroller & multi-select
│   ├── components/     # Reusable artwork, zoomable viewer, cropper, date picker & launch overlay
│   ├── detail/         # Album details, inline copy editing, play history, Now Spinning & Discogs push
│   ├── edit/           # Add/edit CD form with media staging & unsaved-changes guard
│   ├── health/         # Library Health audit, one-tap duplicate merge & bulk fixes
│   ├── navigation/     # Type-safe Navigation Compose routes
│   ├── scanner/        # CameraX + ML Kit barcode, batch, offline queue & Spine OCR scanner
│   ├── search/         # Catalog search with country/decade filters
│   ├── settings/       # Theme, currency, tokens, storage cleaner & Shelf/Tag Manager
│   ├── stats/          # Interactive stats drill-downs, value history chart & 3×3 collage generator
│   └── theme/          # Material 3 Light/Dark & Dynamic Color themes
├── util/               # AppInfo, DateUtils, ExternalLinks, PriceUtils & UrlSafety
└── widget/             # Material You Home Screen Widget ("Spin of the Day")
```

---

## 📄 License

Copyright 2026 Paul Shaw

CDStore's source code is licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) for details.

### Third-Party & Proprietary Components in Compiled APKs
- **Open-source libraries:** CDStore depends on open-source libraries (AndroidX, Jetpack Compose, Kotlin/Kotlinx, Coil, OkHttp/Okio, etc.) primarily under the Apache 2.0, BSD, and MPL 2.0 (OkHttp's Mozilla Public Suffix List) licenses. Complete license notices are bundled into every build and viewable in-app under **About → Open Source Licenses & Notices**.
- **Proprietary Google SDKs:** Compiled APKs also link against and bundle proprietary Google components that are **not** licensed under Apache 2.0 and remain subject to Google's respective terms:
  - **Google ML Kit** (barcode scanning & Latin text recognition) — [ML Kit Terms of Service](https://developers.google.com/ml-kit/terms)
  - **Google Play Services Auth** (optional direct Google Drive sync) — [Android Software Development Kit License](https://developer.android.com/studio/terms.html)
- **External APIs & catalog data:** MusicBrainz, Cover Art Archive, and optional Discogs data are fetched dynamically by the user at runtime and remain subject to their respective data licenses and API Terms of Use (*Data provided by Discogs* when optional Discogs lookups are enabled).

---

*Now go put on a CD you haven't played since 2011. You know the one.*
