# FileShare (working name)

Offline file sharing for Android: phone-to-phone over a local-only Wi-Fi hotspot with a QR code,
"Share to PC" through any browser, installed-app (APK) sending, and transfer history.
Kotlin + Jetpack Compose, minSdk 26, target/compile SDK 37.

The brand name and package `com.dextral.fileshare` are placeholders. To rename the package, change
`namespace`/`applicationId` in `app/build.gradle.kts` and move the source folders (Android Studio:
right-click package → Refactor → Rename).

## Build

Windows (Git Bash). JDK and SDK are not on PATH, so set them per shell:

```bash
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"
export ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"
./gradlew test            # unit tests (protocol, server/client end-to-end, resume, verify)
./gradlew assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

PowerShell: `$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat assembleDebug`.
`local.properties` (git-ignored) holds `sdk.dir`; Android Studio creates it automatically.

## Test on two phones

1. Install on both: `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`
   (`adb devices` lists serials; adb is in `%LOCALAPPDATA%\Android\Sdk\platform-tools`).
2. Grant permissions when asked (Nearby Wi-Fi devices on Android 13+, Location on 8–12, Camera, Notifications).
   On Android 8–12, Location services must be switched on for the hotspot to start.
3. Phone A: Send → pick files → a QR appears with the hotspot name.
4. Phone B: Receive → scan the QR → accept the system "Connect to device" dialog (Android 10+).
5. Check: progress on both, files in Downloads/FileShare on B, entries in History on both,
   an interstitial test ad after completion (debug builds use Google test ads).
6. Resume: during a large video transfer, walk B out of range or toggle airplane mode briefly;
   the download should continue from where it stopped (retries for ~20 s). Rescanning the same
   QR also resumes partially received files.
7. Fallback: with A's regular hotspot/tethering on (local-only hotspot fails), A should switch to
   "same Wi-Fi" mode if it's on a Wi-Fi network; put B on the same Wi-Fi and scan.
8. Apps: Send → Apps tab → pick an app → B gets `<App>.apk` (split apps arrive as several APKs in
   a sub-folder; installing those needs a split-APK installer, not included in v1).

### Share to PC

Phone: Share to PC → choose files (optional). If the phone is on Wi-Fi, open the shown
`http://<ip>:<port>/?t=<token>` on a computer on the same Wi-Fi. If not, the phone starts a hotspot:
join it from the computer with the shown name/password, then open the address. The page lists
downloads and accepts uploads (saved to Downloads/FileShare).

## Signed release AAB

Never commit a keystore. Create one once and keep it backed up outside the repo:

```bash
"$JAVA_HOME/bin/keytool" -genkeypair -v -keystore ~/keys/fileshare-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

Create `keystore.properties` in the repo root (git-ignored):

```
storeFile=C:/Users/<you>/keys/fileshare-upload.jks
storePassword=...
keyAlias=upload
keyPassword=...
```

Put real monetization IDs in `~/.gradle/gradle.properties` (or pass `-P`), never in the repo:

```
ADMOB_APP_ID=ca-app-pub-xxxxxxxx~yyyyyyyy
ADMOB_BANNER_ID=ca-app-pub-xxxxxxxx/zzzzzzzz
ADMOB_INTERSTITIAL_ID=ca-app-pub-xxxxxxxx/wwwwwwww
IAP_REMOVE_ADS_ID=remove_ads
```

Without them, release builds fall back to Google's test IDs (see the MONETIZATION CONFIG block in
`app/build.gradle.kts`). Then:

```bash
./gradlew bundleRelease   # app/build/outputs/bundle/release/app-release.aab
```

Enroll in Play App Signing and upload that AAB. Create the in-app product `remove_ads`
(one-time, non-consumable) in Play Console → Monetize → Products before testing billing with a
license-tester account on an internal testing track.

## Play Console notes
- Foreground service type `connectedDevice` (Wi-Fi transfer to another device) — declaration text in `store/DATA_SAFETY.md`.
- **Photo and video permissions declaration required:** the app declares `READ_MEDIA_IMAGES`/`READ_MEDIA_VIDEO`
  (plus `READ_MEDIA_VISUAL_USER_SELECTED` for Android 14 partial access). Justification text for Play Console →
  App content → Photo and video permissions is in `store/DATA_SAFETY.md` (file transfer is the core function; the
  picker needs gallery browsing with date/source filters and multi-select, which the one-time photo picker can't do).
  If Play rejects it, fall back to the system photo picker for those two tabs.
- **`REQUEST_INSTALL_PACKAGES` declaration required:** received apps (.apk, or .apks for split apps) are installed
  in-app with a PackageInstaller session after the user taps Install. Justification text is in `store/DATA_SAFETY.md`.
  Without it, split apps sent by FileShare would need a third-party split installer.
- Apps are sent as one file each: `<App>_<version>.apk`, or `<App>_<version>.apks` (uncompressed zip of base + splits
  + `meta.sai_v2.json` + `icon.png`, SAI-compatible) built on the fly while sending.
- "Get FileShare for Android" on the PC page serves FileShare's own APK. A Play install of FileShare is split, so
  that link delivers an .apks, which only FileShare or a split installer can install.
- "Share this app" is its own flow: a public page at `http://<ip>:8080/app` (no token, no PIN; it serves only
  FileShare's APK) over the current Wi-Fi or a hotspot. In hotspot mode the screen shows step 1 (a `WIFI:` QR plus
  the name and password in large text) and step 2 (the link QR plus the short URL). Bluetooth sends
  `FileShare.apk.zip`, which the receiver renames back to `.apk`; Nearby Share and other apps get `FileShare.apk`.
  It always shares **one installable APK**. On a split (Play) install the screen says it can't, so the **Play
  release needs a universal APK path** before this works there: for example, ship a universal APK built from the
  AAB (`bundletool build-apks --mode=universal`) as an asset or download, or keep self-share for sideloaded builds.
  Not solved yet.
- No `MANAGE_EXTERNAL_STORAGE` or `QUERY_ALL_PACKAGES`. Other apps' documents
  (WhatsApp, Telegram, Download sub-folders) come from folders the user grants via the system folder picker.

### Picker limitations (Android rules, not bugs)
- Android 11+: apps can't see other apps' non-media files (PDFs, ZIPs…) through MediaStore. The Docs tab shows
  what MediaStore exposes; everything else needs a granted folder.
- The system folder picker refuses the storage root, the `Download` root and `Android/data|obb` on Android 11+.
  Sub-folders such as `Download/Telegram` or `Android/media/com.whatsapp/...` work.
- Date filters use the date a file was added to the device (`DATE_ADDED`), not when a photo was taken.
- Listing copy: `store/LISTING.md`; privacy policy: `PRIVACY_POLICY.md` (host it at a public URL); design briefs: `store/DESIGN_BRIEFS.md`.

Architecture: `docs/ARCHITECTURE.md`.
