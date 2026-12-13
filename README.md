# gdiscover-revanced

ReVanced patch bundle (`.rvp`) that lets you install a **side-by-side, Discover-only clone of the Google App** authenticated via **ReVanced GmsCore (`app.revanced.android.gms`)**, restoring native `-1` Google Discover swipe in third-party launchers (Lawnchair, Nova, etc.) on unrooted Android — **without downgrading the stock Google App, without root, and without Shizuku**.

## Background (Why Google App `17.83.19+` Broke Lawnfeed & Nova Companion)

In Google App `17.83.19`, Google tightened `com.google.android.apps.gsa.nowoverlayservice.DrawerOverlayService.onBind`:

```java
// 17.32.82 (old):
if ((flags & FLAG_SYSTEM) == 0 && (flags & FLAG_DEBUGGABLE) == 0) reject();

// 17.83.19 (new — hardcoded, no feature flag):
boolean isSystem = (flags & (FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) != 0;
boolean isAllowedDebug = (Build.TYPE.equals("userdebug") || Build.TYPE.equals("eng"))
                         && (flags & FLAG_DEBUGGABLE) != 0;
if (!isSystem && !isAllowedDebug) reject();
```

On production unrooted `user` builds, `FLAG_DEBUGGABLE` companions (`Lawnfeed 4`, `Nova Google Companion`) can no longer bind to the stock Google App (see [LawnchairLauncher/lawnfeed#18](https://github.com/LawnchairLauncher/lawnfeed/issues/18)).

### How These Patches Solve It

Your stock `com.google.android.googlequicksearchbox` (`17.83.19+`) stays **100% untouched and auto-updating** for Search, Gemini, Voice, Lens, and Pixel Weather. Alongside it, this bundle patches a Google App APK into `app.revanced.android.googlequicksearchbox` using your existing ReVanced GmsCore installation.

## Included Patches

1. **`Allow third-party launchers`**
   - Patches `DrawerOverlayService.onBind` to set `FLAG_SYSTEM` on the local `ApplicationInfo.flags` copy while keeping `getPackagesForUid(port)` and `Binder.getCallingUid()` checks intact.
   - Works on both `17.32.x` and `17.83+` — no separate Lawnfeed companion APK or `FLAG_DEBUGGABLE` needed.

2. **`GmsCore support`**
   - Options:
     - `gmsCoreVendorGroupId` (default: `app.revanced`)
     - `packageName` (default: `app.revanced.android.googlequicksearchbox`)
     - `discoverOnly` (default: `true` — hides duplicate launcher icons, strips AppWidgets, Voice/Hotword/Assistant/Car/IME services, and Assistant/Search implicit intent filters so the clone stays invisible and never conflicts with stock Google App)
   - Renames `<manifest package>`, all `<permission>` declarations/references, and all `<provider>` authorities to install cleanly alongside stock Google App.
   - Injects `SPOOFED_PACKAGE_NAME`, `SPOOFED_PACKAGE_SIGNATURE`, and `MICROG_PACKAGE_NAME` metadata for `app.revanced.android.gms`.
   - Rewrites GMS package/authority/account-type (`com.google` → `app.revanced`) strings and multiprocess names (`com.google.android.googlequicksearchbox:*`) along with their Java `String.hashCode()` literals.
   - Bypasses `GooglePlayServicesUtilLight.isGooglePlayServicesAvailable`, `GoogleSignatureVerifier`, and the GMS Compliance component-disablement kill-switch.
   - Strips Android 17 (SDK 37)-only XML attributes/refs (`intentMatchingFlags`, `<memory-budget>`, `voice_interaction_service` assist attrs, `values-v37` private color refs) so `aapt2` links cleanly on SDK 35 frameworks.

## Prerequisites

- **ReVanced GmsCore** (`app.revanced.android.gms`) installed and signed into your Google account (the same MicroG used by YouTube ReVanced).
- A **monolithic** (non-split) Google App APK (`com.google.android.googlequicksearchbox`), e.g.:
  - Pulled directly from your device's system partition via `adb pull /product/priv-app/Velvet/Velvet.apk`, or
  - Downloaded as a monolithic `nodpi` / `arm64-v8a` APK from APKMirror.
  - Verified on both `17.32.82.sa.arm64` and `17.83.19.sa.arm64`.

## Usage

### Option 1: ReVanced Manager (`v2.6+`)

**Remote auto-updating source (recommended):**
1. Open **ReVanced Manager → Settings → Patch bundles → `+` → Enter URL**.
2. Paste:
   ```text
   https://raw.githubusercontent.com/itseyesack/gdiscover-revanced/main/patches-bundle.json
   ```
3. Go to **Patcher → Select an app → Storage** and choose your monolithic Google App APK.
4. Ensure **`Allow third-party launchers`** and **`GmsCore support`** are selected, then patch & install.

**Local file import:**
- Download `gdiscover-revanced-x.y.z.rvp` from [Releases](https://github.com/itseyesack/gdiscover-revanced/releases) and import it via **Settings → Patch bundles → `+` → Select from storage**.

> **Memory note:** Google App is ~300 MB with 13–16 DEX files. If your phone runs out of memory patching it inside ReVanced Manager, use `revanced-cli` on desktop below with the exact same `.rvp` bundle.

### Option 2: `revanced-cli` (`v6.0+`) on Desktop (Fastest & Most Reliable)

```bash
java -Xmx8g -jar revanced-cli-6.0.0-all.jar patch \
  -p gdiscover-revanced-1.0.0.rvp -b \
  -o google-discover-microg.apk \
  Velvet.apk

adb install google-discover-microg.apk
```

### Connecting Your Launcher

- **Lawnchair:** Select **Google Discover (MicroG)** (`app.revanced.android.googlequicksearchbox`) under **Home screen → Feed provider** (with **Ignore feed whitelist** enabled if your Lawnchair build doesn't whitelist it yet).
- Any third-party launcher that lets you pick a `com.android.launcher3.WINDOW_OVERLAY` feed provider can bind directly to `app.revanced.android.googlequicksearchbox`.

## Building from Source

Requires **JDK 17+** and **Android SDK** (`ANDROID_HOME` with `build-tools` installed). `revanced-cli` is downloaded automatically on first build (or pass `REVANCED_CLI_JAR=/path/to/revanced-cli-6.0.0-all.jar`).

```bash
./gradlew :patches:buildRvp
```

Output bundle (containing both JVM `.class` files for `revanced-cli` and `classes.dex` for ReVanced Manager):
```text
patches/build/libs/gdiscover-revanced-1.0.0.rvp
```

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE).
