<img src="images/kitsune.svg" alt="" width="96" align="right">

# Kitsune Mask · Alpha 4

[Русский](../README.MD) · [Download the APK and checksums](https://github.com/ghostoftheeleven/KitsuneMask/releases/tag/v31.1-kitsune.alpha.4) · [Test report](QA.md) · [Report a bug](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose)

This independent community project brings features of [HuskyDG’s original Kitsune Mask](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae) to the [Magisk v31.1 release](https://github.com/topjohnwu/Magisk/releases/tag/v31.1) by topjohnwu and contributors.

> [!WARNING]
> Use a dedicated Android SDK emulator with a clean backup. **Do not flash this alpha on a phone.** Physical devices and in-place migration from historical Kitsune, official Magisk or debug builds are untested. The different package names do not isolate system data.

<p align="center">
  <img src="images/home-alpha4-en.png" alt="Alpha 4 home screen on Android 17" width="30%">
  <img src="images/guide-en.png" alt="AVD setup with the matching service on Android 12" width="30%">
</p>

## Update the manager

**To upgrade from Alpha 3**, tap **Check for updates** on the home screen, select **Download APK** for Alpha 4, then tap **Install update** after verification. Confirm the update in Android. Both versions use the same package and signing certificate. Keep the existing app and its data in place.

In Alpha 4 the **Updates** card uses the shorter labels **Check** and **Install**. Enable **Check at startup** to check GitHub Releases automatically, including prereleases. See [manager updates](UPDATES.md) for verification and older versions.

The update installs manager `31.1-kitsune.alpha.4` (`dev.kitsunemask.manager`, Android version code `3110004`). To update the Magisk core on an emulator, prepare a [matching ramdisk](AVD.md) separately. Its module API code remains `31100`. You may need to restart the Shizuku service and grant apps access again after updating the manager.

## Included

- Kitsune icon and dark and light themes, system colors, English and Russian UI.
- Manual Superuser approval for 1, 5, 10, 20, 30 or 60 minutes or until revoked. New grants require a single verified owner of the app UID. A confirmation expires after 10–60 seconds. Time limits affect future requests. Processes already running keep their permissions.
- Optional screen lock or strong biometrics for sensitive changes. A request without an existing rule is denied. An optional, rate-limited notification takes the owner to the Superuser screen.
- Optional revocation on launch or resume when any package sharing an owner app UID changes. An existing grant can still be effective until the manager checks it.
- Read-only ZIP structure preview and support for selected static media, wallpapers, fonts and themes under `root/<partition>/`. Standard Magisk layout wins conflicts. ZIP inspection cannot prove that a module is safe.
- [Shizuku service](PACKAGES.md). The home screen card runs the service in a separate process: shell (UID 2000, over Wi-Fi debugging or a computer command) or root (UID 0 through Magisk). It supports Shizuku API v13 — `ShizukuBinderWrapper`, `UserService` and `newProcess`. Any Shizuku API app can be approved in the card for 5, 15 or 60 minutes or until revoked/stopped. Grants live only in server memory. The card is available in the owner profile on Android 9 and later.

### What changed in Alpha 4

The **Updates** card no longer repeats the app name. Tap the running **Shizuku service** heading to see apps and manage access.

On Android 11 or later, tap **Start via Wi-Fi** in the **Shizuku service** card and allow notifications. In Developer options, enable **Wireless debugging** and select **Pair device with pairing code**. Leave the dialog open. When Kitsune detects the pairing service, expand its notification, tap **Enter code** and send the six digits. See [Wi-Fi setup and manual pairing](PACKAGES.md#запуск-по-wi-fi) (Russian).

Alpha 3 introduced the Shizuku service in place of the two-client **App access** card and moved **ADB diagnostics** to Settings. To start ADB mode from a computer, use [service_command.py](service_command.py), which replaced `package_access.py`. See the [test report](QA.md) for coverage and limits.

[Phone preview 02](PHONE.md) is a separate diagnostic app with a different package name. It cannot be upgraded to the main manager.

The daemon uses Magisk 31.1 permission rules and standard Zygisk. Zygisk defaults to off on API 24 emulators due to boot stalls seen during testing. Saved settings take precedence. MagiskHide, per-process SuList, early mount scripts, System Mode and manager repackaging are absent. See the [compatibility table](STATUS.md).

## Verify and test

1. Download `Kitsune-Mask-31.1-alpha.4.apk` and `SHA256SUMS` from the same release. Run `sha256sum --ignore-missing -c SHA256SUMS` beside the APK and check that its filename is followed by `OK`.
2. With a trusted checkout of `v31.1-kitsune.alpha.4`, JDK and Android SDK Build Tools 37.0.0 on `PATH`, run `python3 -B kitsune/verify_apk.py --published /path/to/your.apk`. This checks the [pinned digest and certificate](release.json), package identity, versions and native components. No local APK build is required.
3. Use a disposable AOSP `x86_64` virtual device. Preserve its clean disk and original SDK ramdisk. The [AVD procedure](AVD.md) covers the test setup and all three states checked by [avd_check.py](avd_check.py). Installing the manager alone leaves the core inactive. For an update, keep the same signing identity and cold boot with a matching ramdisk.
4. To remove the installation, cold boot without the custom ramdisk or snapshots, verify manager-only state, and uninstall the package from Android Settings. Restore the offline AVD backup to remove module data and policies. Verify the stock state again.

**Certificate SHA-256**

```text
2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f
```

The APK contains `x86`, `x86_64`, `arm64-v8a` and `armeabi-v7a` binaries. See the [test report](QA.md) for runtime coverage.

Use a recursive Git clone of `main` for development. To reproduce this release, check out `v31.1-kitsune.alpha.4` with its pinned submodules or use the [source archive](BUILD.md#архив-исходников).

[Build instructions](BUILD.md) · [Upstream integration](UPSTREAM.md) · [Contributing](../CONTRIBUTING.md) · [Security](../SECURITY.md) · [GPL-3.0-or-later](../LICENSE)
