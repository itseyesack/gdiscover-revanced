# gdiscover-revanced

ReVanced patch bundle (`.rvp`) that builds a **side-by-side, Discover-only Google App package** authenticated via **GmsCore / microG**, restoring native `-1` Google Discover swipe in third-party launchers (Lawnchair, Nova, etc.) on unrooted Android — **without downgrading the stock Google App, without root, and without Shizuku**.

## Background

Starting with Google App `17.83.19`, Google tightened `com.google.android.apps.gsa.nowoverlayservice.DrawerOverlayService.onBind` in a way that broke Lawnfeed, Nova Google Companion, and other `FLAG_DEBUGGABLE` bridge apps (see [LawnchairLauncher/lawnfeed#18](https://github.com/LawnchairLauncher/lawnfeed/issues/18)):

```java
// 17.32.82 (old):
if ((flags & FLAG_SYSTEM) == 0 && (flags & FLAG_DEBUGGABLE) == 0) reject();

// 17.83.19 (new — hardcoded, no feature flag):
boolean isSystem = (flags & (FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) != 0;
boolean isAllowedDebug = (Build.TYPE.equals("userdebug") || Build.TYPE.equals("eng"))
                         && (flags & FLAG_DEBUGGABLE) != 0;
if (!isSystem && !isAllowedDebug) reject();
```

On production unrooted `user` builds, `FLAG_DEBUGGABLE` companions can no longer bind to the stock Google App.

### How These Patches Solve It

Your stock `com.google.android.googlequicksearchbox` (`17.83.19+`) stays **100% untouched and auto-updating** for Search, Gemini, Voice, Lens, and Pixel Weather. Alongside it, this bundle produces a dedicated, Discover-only Google App package (`app.revanced.android.googlequicksearchbox` by default) authenticated through GmsCore / microG that third-party launchers can bind to directly.

## Included Patches

1. **`Allow third-party launchers`**
   - Patches `DrawerOverlayService.onBind` to set `FLAG_SYSTEM` on the local `ApplicationInfo.flags` copy while keeping `getPackagesForUid(port)` and `Binder.getCallingUid()` checks intact.
   - Works on both `17.32.x` and `17.83+` — no separate Lawnfeed companion APK or `FLAG_DEBUGGABLE` needed.

2. **`GmsCore support`**
   - Options:
     - `gmsCoreVendorGroupId` (default: `app.revanced`; presets included for `app.revanced` [ReVanced GmsCore](https://github.com/ReVanced/GmsCore), `com.google` [upstream microG GmsCore](https://github.com/microg/GmsCore), and `com.mgoogle`)
     - `packageName` (default: `app.revanced.android.googlequicksearchbox`)
     - `discoverOnly` (default: `true` — hides duplicate launcher icons, strips AppWidgets, Voice/Hotword/Assistant/Car/IME services, and Assistant/Search implicit intent filters so only the Discover overlay runs and nothing conflicts with the stock Google App)
   - Renames `<manifest package>`, all `<permission>` declarations/references, and all `<provider>` authorities when installing side-by-side.
   - Injects `SPOOFED_PACKAGE_NAME`, `SPOOFED_PACKAGE_SIGNATURE`, and `MICROG_PACKAGE_NAME` metadata for ReVanced GmsCore / compatible forks.
   - Rewrites GMS package/authority/account-type strings and multiprocess names (`com.google.android.googlequicksearchbox:*`) along with their Java `String.hashCode()` literals.
   - Bypasses `GooglePlayServicesUtilLight.isGooglePlayServicesAvailable`, `GoogleSignatureVerifier`, and the GMS Compliance component-disablement kill-switch.
   - Strips Android 17 (SDK 37)-only XML attributes/refs (`intentMatchingFlags`, `<memory-budget>`, `voice_interaction_service` assist attrs, `values-v37` private color refs) so `aapt2` links cleanly on SDK 35 frameworks.

3. **`Fix Discover feed pagination`**
   - Enables the `com.google.android.libraries.search.googleapp.device` Phenotype boolean flag `"45619465"` (`true` by default on `17.83+`, `false` in unauthenticated `17.32.x` builds).
   - Preserves stable `topLevelContentId`s so scroll anchor lookup succeeds when paging past Page 1 instead of stalling the bottom spinner or resetting scroll position when scrolling back up.

4. **`Launcher relay for link launches`**
   - On Android 17 QPR2+, relays `http`/`https` card-tap `startActivity` calls over `ILauncherOverlayCallback` (transaction code `30`) so compatible launchers perform the launch under the exempt home-app UID, falling back to direct launch on unsupported launchers or pre-QPR2 Android.

## Prerequisites

- A GmsCore / microG installation signed into your Google account:
  - **[ReVanced GmsCore](https://github.com/ReVanced/GmsCore)** (`app.revanced.android.gms`) — recommended on stock Android alongside Google Play Services (works out of the box with default options).
  - **[microG GmsCore](https://github.com/microg/GmsCore)** (`com.google.android.gms`) — supported on microG ROMs with signature spoofing by setting `gmsCoreVendorGroupId` to `com.google` (and optionally setting `packageName` to `com.google.android.googlequicksearchbox` if not installing side-by-side).
- A **monolithic** (non-split) Google App APK (`com.google.android.googlequicksearchbox`) — verified on both `17.32.82.sa.arm64` and `17.83.19.sa.arm64`. ReVanced Manager will automatically locate the APK on APKMirror when you go to patch it, or you can pull `/product/priv-app/Velvet/Velvet.apk` via `adb`.

## Usage

### Option 1: ReVanced Manager (`v2.6+`)

**Remote auto-updating source (recommended):**
1. Open **ReVanced Manager** → **Patches** tab → tap the **pencil button** (bottom right) → **Add patches**.
2. Select **Enter URL** and press **Next**.
3. Paste:
   ```text
   https://raw.githubusercontent.com/itseyesack/gdiscover-revanced/main/patches-bundle.json
   ```
4. Tap **Add**.
5. Select **Google** (`com.google.android.googlequicksearchbox`) to patch — ReVanced Manager will automatically find the APK on APKMirror for you to download.
6. Ensure **`Allow third-party launchers`**, **`Fix Discover feed pagination`**, **`GmsCore support`**, and **`Launcher relay for link launches`** are selected, then patch & install.

**Local file import:**
- Download `gdiscover-revanced-x.y.z.rvp` from [Releases](https://github.com/itseyesack/gdiscover-revanced/releases) and add it via **Patches** tab → **pencil button** → **Add patches** → **Select from storage**.

### Option 2: `revanced-cli` (`v6.0+`) on Desktop

```bash
java -Xmx8g -jar revanced-cli-6.0.0-all.jar patch \
  -p gdiscover-revanced-1.1.0.rvp -b \
  -o google-discover-microg.apk \
  Velvet.apk

adb install google-discover-microg.apk
```

### Connecting Your Launcher

- **Lawnchair:** Select **Google Discover (MicroG)** (`app.revanced.android.googlequicksearchbox`) under **Home screen → Feed provider** (enable **Ignore feed whitelist** if using a build without [LawnchairLauncher/lawnchair#7694](https://github.com/LawnchairLauncher/lawnchair/pull/7694)).
- Any third-party launcher that lets you pick a `com.android.launcher3.WINDOW_OVERLAY` feed provider can bind directly to `app.revanced.android.googlequicksearchbox`.

## Building from Source

Requires **JDK 17+** and **Android SDK** (`ANDROID_HOME` with `build-tools` installed). `revanced-cli` is downloaded automatically on first build (or pass `REVANCED_CLI_JAR=/path/to/revanced-cli-6.0.0-all.jar`).

```bash
./gradlew :patches:buildRvp
```

Output bundle (containing both JVM `.class` files for `revanced-cli` and `classes.dex` for ReVanced Manager):
```text
patches/build/libs/gdiscover-revanced-1.1.0.rvp
```

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE).
