# App Store — Session Log

## App Identity
- Package: `com.mahmuduls.appstore`
- Current Version: `1.5.36` (versionCode=36)
- Increment: +1 per build (changed from +2)

## Drive Config
- Primary folder ID: `1PBrhSIvDk0QrgNS6XeTeA1RDLFPeTqKV`
- API key: configurable in Settings (default: `AIzaSyA4ymjFIbuGVhFsKjxVV46RT-qWqNHNiY4`)
- APK naming: `AppName_packageName_vX.Y.Z.apk`
- Icon naming: `AppName_packageName.png` (same folder)
- Shared folders: added in Settings, each can have `update/` subfolder

## All Changes Made

### Gmail Avatar Refresh
- `AuthViewModel.refreshUserProfile()` was defined but never called, so a changed
  Gmail profile photo stayed stale forever. It now runs on app open (`onResume`)
  and on every store refresh (pull-to-refresh / tab switch), with a 2s debounce
  so the two startup calls don't stack
- `AuthViewModel.profileRevision` is bumped after `reload()`. `FirebaseUser` is the
  same instance after reload, so the existing `currentUser` StateFlow never
  emitted and Compose kept the old `photoUrl`
- The photo is re-downloaded into `filesDir/app_icons/avatar_<uid>.img` via
  `IconCache.prefetch(force = true)` after each reload and shown from that file
  (offline-safe). `IconCache.generation` + a per-generation memory cache key make
  Coil re-read the replaced file instead of serving the old bitmap
- Header and Settings avatars both use the cached file; the fallback letter still
  shows when no photo is available

### Offline App Icons (v1.10.52)
- `util/IconCache.kt`: every app icon is downloaded once and stored in
  `filesDir/app_icons/<packageName>.img` (+ `.src` marker holding the source URL)
- Icons are re-downloaded only when the Drive icon URL changes; a failed
  download keeps the previous icon
- `MainActivity`: new `AppIcon` composable replaces the old `AsyncImage` blocks
  (store, manage apps, downloads, description/self-update dialogs) and renders the
  cached file first, falling back to the Drive URL
- Icons are force-refreshed from Drive on connectivity/app events only: app open
  while online, a finished sync, and the connection coming back (never while a
  sync is running). Offline always renders the cached file.
- Refreshes run in batches of 6 parallel downloads; `IconCache.generation` bumps
  after a round so visible rows re-read the replaced files instead of showing stale
  bitmaps. A 403/unreachable icon leaves the previous cache in place, and if nothing
  is cached the row shows the app's initial letter instead of an empty tile.
- `AuthViewModel.refreshUserProfile()` reloads the Firebase/Google profile on every
  `onResume` (app open); the avatar is re-downloaded once per open into the same
  icon cache (`avatar_user`) and shown from that file, so it also works offline.

### Offline Warning (native bottom bar, same as Meter Manager)
- `MainActivity.kt`: `rememberIsOffline()` watches the default network via
  `ConnectivityManager.registerDefaultNetworkCallback` and re-checks whenever the
  banner enters composition
- `OfflineBanner`: 18dp `WifiOff` icon pinned left + 13sp white centered text,
  `#333333` background (`#3A3A3A` in dark/OLED), 16dp/10dp padding, 8dp elevation,
  hidden when online
- `onLost` re-checks connectivity once the dying network is really gone (800ms);
  at the moment the callback fires the system still reports it as active, which
  used to leave the bar hidden after a live disconnect
- Shown above the bottom nav in `AppStoreApp` and pinned to the bottom of the
  auth screens, so it is visible while signed out too
- `strings.xml`: `offline_warning` = "You're offline. Connect to download or update apps."
- `AndroidManifest.xml`: added `ACCESS_NETWORK_STATE`

### Update Config — root-only, Android-only (v1.10.28)
- `Update.md` now lives ONLY in the root Drive folder (deleted the `Android\Update.md`
  copy). Android subfolder syncs find it via the parent-folder lookup
- `syncDriveFolder` skips Update.md entirely when `platform != "Android"` —
  Windows/Web syncs ignore the config (verified: Windows folder logs `configFile=NONE`)
- `fetchMdContent` retries up to 3× with 700ms backoff — a single transient Drive
  failure no longer silently disables the whole config (was: any failure → empty
  config → all updates stayed ON)
- Added diagnostic logging under tag `UpdateConfig`: folder ID, platform, whether
  Update.md was found (direct vs parent), content length, parsed disabled packages,
  and the final `updateCheck=false` apps
- Verified on emulator (BlueStacks): Manage Apps shows "0 updates available — All
  applications are up to date" after Nova Launcher + Poweramp are listed in Update.md

### Login + Update Config (v1.10.27)
- Google login now shows Google's REAL consent screen: added
  `requestServerAuthCode(default_web_client_id, true)` (forceConsent) — same setup
  as Meter Manager. Removed the fake `GoogleConsentDialog` from all auth screens
- Update.md fix: sync only looked for Update.md inside the synced folder, but the
  Android/Windows shared folders are SUBFOLDERS of the main Drive folder where
  Update.md lives → config was never applied. Sync now falls back to the parent
  folder's Update.md
- Update.md data: uncommented entries, fixed Poweramp package
  (app.maxmpz.audioplayer → com.maxmpz.audioplayer), copied Update.md into
  Android\ so already-released apps apply it on next sync

### Build System (Windows machine setup)
- Installed JDK 21 (Temurin) via winget — no JDK existed on the Windows machine
- `settings.gradle.kts`: auto-detects SDK location per OS and fixes `local.properties`
  `sdk.dir` (Linux box uses `~/android-sdk`, Windows uses `%LOCALAPPDATA%\Android\Sdk`)
  — the folder is synced via Google Drive so the old hardcoded Linux path broke Windows builds
- `fixKeystore` task in `app/build.gradle.kts`: validates `debug.keystore` (alias
  `androiddebugkey`, password `android`) and regenerates it with the JDK's keytool if
  missing/corrupt. Runs automatically via `preBuild` — builds self-heal
  Warning: regeneration changes the signing key; old installs need a reinstall
- Removed duplicate launcher icons: default template `ic_launcher*.webp` (tracked, May)
  conflicted with the custom blue PNG icons (Sep 21) and failed `packageDebugResources`
- Debug builds excluded publish tasks on Windows:
  `gradlew :app:assembleDebug -x :app:publishToDrive -x :app:incrementVersion -x :app:releaseToGitHub`
  (publishToDrive/releaseToGitHub target the Linux machine's paths and gh CLI)

### Admin Removed
- Removed admin login/logout, admin edit/delete dialogs, AdminTab
- Removed credentials sync, admin accounts, all admin-related code
- Settings exposes Drive API key, folder IDs, shared folders to all users

### Version System
- `version.properties`: `versionCode=N`, `versionName=1.5.N`
- `incrementVersion` task: adds +1 to versionCode, sets versionName last segment
- `renameApkForUpload`: copies APK as `App Store_com.mahmuduls.appstore_vX.Y.Z.apk`
- `generateManifestJson`: creates `store_manifest.json`
- Build chain: `assembleDebug` → `renameApkForUpload` → `generateManifestJson` → `incrementVersion`

### Icon System
- Drive icon lookup: queries PNG/JPG in same Drive folder, matches by filename key (`AppName_packageName`)
- `AppStoreApplication` class with Coil disk cache (2% storage in `cacheDir/image_cache`)
- Downloads tab shows `AsyncImage` with iconUrl from store app (falls back to download icon)

### Download System
- Downloads write to `{package}_{versionCode}.tmp`, rename to `.apk` on completion
- Failed/cancelled `.tmp` files deleted on cancellation
- Downloads tab scans both `.apk` and `.tmp` files, plus synthetic entries from `downloadStates`
- `downloadedFiles` recomputes on `downloadStates` changes (dynamic updates)
- `yield()` before each `read()` loop for responsive cancellation
- `activeCalls` (ConcurrentHashMap) stores OkHttp `Call` for instant network abort on cancel
- Cancel resets state to `Idle`, deletes `.tmp` file, removes from active jobs/calls
- Auto-install on download complete (no separate Install button needed)
- Existing cached `.apk` detected and installed directly (no re-download)
- Auto-retry failed downloads after 10 minutes

### Notification System
- Init: creates two channels (`app_store_updates`, `app_store_downloads`)
- Update notification: tap opens Manage Apps tab (tab 1)
- Download complete notification: tap opens Downloaded tab (tab 2)
- Download failed notification: tap opens Store tab (tab 0)
- `REQUEST_DELETE_PACKAGES` permission added for Android 14+
- Auto-update notifications default: `true`

### UI Features
- Store tab: long-press installed → uninstall dialog, not-installed → install dialog
- Full-width `Button` in dialog (same style as store install button), no Cancel button
- App icon in dialog title and text
- Manage Apps tab: updates + installed apps with cancel buttons on in-progress downloads
- Downloads tab: progress spinner + cancel for in-progress, install/delete for completed
- Delete All skips apps in `Progress` or `Completed` state
- Dark mode default: `true` (OLED black `#000000`)
- Pull-to-refresh on Store, Manage Apps, Downloads tabs

### Self-Update Detection
- Store tab `hasUpdate`: checks `versionCode > installedVersion && versionName != installedVerName`
- Version display: `v1.5.22 → v1.5.24` (no versionCode suffix)

## Key Files
- `app/build.gradle.kts` — build config, tasks
- `version.properties` — version state
- `app/src/main/AndroidManifest.xml` — permissions, app class
- `app/src/main/java/com/example/MainActivity.kt` — all composables
- `app/src/main/java/com/example/ui/viewmodel/StoreViewModel.kt` — business logic
- `app/src/main/java/com/example/data/repository/AppRepository.kt` — Drive sync
- `app/src/main/java/com/example/util/NotificationHelper.kt` — notifications
- `app/src/main/java/com/example/AppStoreApplication.kt` — Coil disk cache init
- `app/src/main/java/com/example/ui/theme/Color.kt` — OLED palette
- `app/src/main/java/com/example/data/remote/DriveApiService.kt` — Drive API
