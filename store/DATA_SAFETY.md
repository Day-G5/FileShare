# Google Play Data Safety and Declarations (draft)

Use this as a worksheet when filling in the Play Console forms. Google's definitions take precedence. Recheck the form against the current Play Console help pages before submitting.

Key Play definitions used below:
- "Collected" means data is transmitted off the device to the developer or a third party. Data that stays on the device and moves only between the user's own devices is generally not "collected."
- "Shared" means transferred to a third party.

## 1. Data collected and shared

FileShare itself collects no personal data. The Google AdMob SDK (ads) collects some data on the device. Answer as follows, following Google's AdMob data-disclosure guidance:

| Data type (Play category) | Collected | Shared | Purpose | Notes |
|---|---|---|---|---|
| Device or other IDs (advertising ID) | Yes | Yes | Advertising or marketing | Collected and shared by AdMob for ad personalization and measurement. Optional and resettable by the user. |
| App interactions | Yes | Yes | Advertising or marketing | Ad interactions as reported by AdMob. |
| App info and performance (diagnostics) | Yes | Yes | Analytics, advertising or marketing | Crash and diagnostic data as Google documents for AdMob. Select only what Google's guidance lists for your AdMob setup. |
| Approximate location | Yes (AdMob, from IP address) | Yes | Advertising or marketing | Do not confuse with the app's own use of location, which is none. |

Data NOT collected by the developer:
- Files and file contents sent between phones (stays on the local network between the user's devices).
- Transfer history (stored only on the device).
- Contacts, messages, photos, videos, audio, documents, installed app list (APK sends are local transfers, not collected).
- Personal info, account info, financial info, health info.

Declare "No" for the developer collecting personal info. Declare the ad SDK data above, because it is collected by a third-party SDK integrated in the app.

Note on the installed-apps feature: sending APKs reads the selected app files on the device to send them to another device locally. Nothing is transmitted off the device to the developer or a third party, so it is not declared as collected. Confirm this reading before submitting.

## 2. Data encrypted in transit

Answer for the data the app collects and transmits off the device: "Yes, all data is encrypted in transit." This is true for the ad SDK traffic, which uses HTTPS.

Explanation for reviewers if asked: local device-to-device transfers use plain HTTP on a private local network. The sender's hotspot or shared Wi-Fi network is local, and the data is not transmitted off the device to the developer or a third party. Each session is protected by a random token and every file is SHA-256 verified. The Data safety form asks about collected data, so the local transfer is not declared as collected. If the team prefers a stronger answer, consider adding TLS with a self-signed certificate pinned by the QR code. This is a recommended improvement, not a Play requirement.

## 3. Data deletion

- Users can clear transfer history inside the app at any time.
- Uninstalling the app removes all app data on the device, including the history database.
- Received files are in Downloads/FileShare. They are user files and are not deleted by uninstalling the app. Say so in the form if asked.
- Developer-side deletion: not applicable, because the developer does not store user data. Advertising data is handled by Google under its own policies, and users can reset or delete their advertising ID in Android settings.

## 4. Account

- Does the app allow account creation? No.
- Does the app provide a way to request account deletion? Not applicable. No accounts exist.

## 5. Play Console declarations

### Foreground service type: connectedDevice

Justification text (for the Foreground service declaration form):

> FileShare uses a foreground service of type connectedDevice to keep a file transfer running while the user switches apps or turns off the screen. The service maintains a local Wi-Fi connection (a hotspot started by the phone, or the shared local Wi-Fi network) between the user's own devices, so that a file transfer or a browser session on a computer can continue until it finishes. The service starts only when the user begins a transfer or opens Share to PC, shows a notification with progress, and stops when the transfer completes or is cancelled. It does not run in the background otherwise.

### Ads declaration

- Does the app contain ads? Yes.
- Ads are shown through Google AdMob. Banner ads on Home and History. Full-screen interstitial after a completed transfer, never during a transfer.
- Google UMP consent is used where required.

### Target audience and content

- Suggested target age group: 13 and over.
- Do not designate the app as primarily directed at children. Do not opt into the Designed for Families program.
- Keep AdMob child-directed treatment set to "no" (not child-directed).

### Permissions declarations

- Declared and used: nearby Wi-Fi devices (Android 13+), location (Android 8 to 12, for hotspots only; the app never reads location), camera (QR scanning), notifications, photos and videos read (READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED), audio read (READ_MEDIA_AUDIO), storage read on Android 12 and below (READ_EXTERNAL_STORAGE), local network (Android 17+), Wi-Fi state and change, wake lock, foreground service, internet, billing.
- **Photo and video permissions declaration (Play Console → App content → Photo and video permissions):** FileShare's core function is transferring the user's files, most often photos and videos, to another phone or a computer. The Photos and Videos tabs show the device gallery in a grid, with date and source filters (Camera, WhatsApp, Screenshots and others) and multi-select across tabs, so the user can send many items quickly and repeatedly. The one-time system photo picker can't provide that browsing and filtering. Files are read only when the user selects them for sending, are sent directly over the local network, and are never uploaded to a server. Android 14+ partial access ("Select photos") is supported.
- **REQUEST_INSTALL_PACKAGES declaration (Play Console → App content → Sensitive app permissions):** sending installed apps between phones is a core feature (Apps tab, "Share this app"). When FileShare receives an app (.apk, or .apks for split apps), the user taps Install and FileShare installs it through a PackageInstaller session; split apps can't be installed by the system package viewer from a single file, so the in-app installer is needed. Installs happen only on the user's explicit tap, after Android's "Install unknown apps" approval for FileShare and the system confirmation dialog. FileShare never downloads or installs apps from the internet and never installs anything in the background.
- Not used: MANAGE_EXTERNAL_STORAGE ("All files access" is not requested; other apps' documents are reached only through folders the user picks in the system folder picker), QUERY_ALL_PACKAGES (installed apps are listed through a `<queries>` launcher intent).
- Check the manifest before submission. If any of the "not used" permissions are present, remove them or justify them.

### Store listing requirements

- Privacy policy URL: the published version of PRIVACY_POLICY.md. Fill in [CONTACT EMAIL] and [DATE] first.
- App access: no login needed; all features are available without an account.
- Ads: declared (see above).
