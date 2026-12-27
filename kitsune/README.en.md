<img src="images/kitsune.svg" alt="" width="96" align="right">

# Kitsune Mask · Alpha 3

[Русский](../README.MD) · [Download the APK and checksums](https://github.com/ghostoftheeleven/KitsuneMask/releases/tag/v31.1-kitsune.alpha.3) · [Test report](QA.md) · [Report a bug](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose)

This independent community project brings features of [HuskyDG’s original Kitsune Mask](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae) to the [Magisk v31.1 release](https://github.com/topjohnwu/Magisk/releases/tag/v31.1) by topjohnwu and contributors.

> [!WARNING]
> Use a dedicated Android SDK emulator with a clean backup. **Do not flash this alpha on a phone.** Physical devices and in-place migration from historical Kitsune, official Magisk or debug builds are untested. The different package names do not isolate system data.

<p align="center">
  <img src="images/updater-en.png" alt="Manager updates on Android 12" width="30%">
  <img src="images/guide-en.png" alt="AVD setup with the matching service on Android 12" width="30%">
</p>

## Update the manager

**If you have Alpha 2, install Alpha 3 manually.** [Verify the APK](#verify-and-test) and install it over the previous manager. The manager package is `dev.kitsunemask.manager` with Android version code `3110003`. To update the Magisk core on an emulator, prepare a [matching ramdisk](AVD.md) separately. Its module API code remains `31100`.

Starting with Alpha 3, tap **Check for updates** on the home screen. Kitsune checks this repository’s GitHub Releases, including prereleases. You can also enable **Check at startup**. When an update is available, tap **Download APK**. Kitsune verifies the file size, SHA-256, package name, version and signing certificate. Tap **Install update** and confirm in Android. See [manager updates](UPDATES.md).

## Included

- Kitsune icon and dark and light themes, system colors, English and Russian UI.
- Manual Superuser approval for 1, 5, 10, 20, 30 or 60 minutes or until revoked. New grants require a single verified owner of the app UID. A confirmation expires after 10–60 seconds. Time limits affect future requests. Processes already running keep their permissions.
- Optional screen lock or strong biometrics for sensitive changes. A request without an existing rule is denied. An optional, rate-limited notification takes the owner to the Superuser screen.
- Optional revocation on launch or resume when any package sharing an owner app UID changes. An existing grant can still be effective until the manager checks it.
- Read-only ZIP structure preview and support for selected static media, wallpapers, fonts and themes under `root/<partition>/`. Standard Magisk layout wins conflicts. ZIP inspection cannot prove that a module is safe.
- [Shizuku service](PACKAGES.md). The home screen card runs the service in a separate process: shell (UID 2000, over Wi-Fi debugging or a computer command) or root (UID 0 through Magisk). It supports Shizuku API v13 — `ShizukuBinderWrapper`, `UserService` and `newProcess`. Any Shizuku API app can be approved in the card for 5, 15 or 60 minutes or until revoked/stopped. Grants live only in server memory. The card is available in the owner profile on Android 9 and later.

### Included in Alpha 3

In Alpha 3, the two-client **App access** card is replaced by a **Shizuku service** card. It runs a separate process with shell (UID 2000, via Wi-Fi debugging or a computer command) or root (UID 0 through Magisk) privileges and implements Shizuku API v13: `ShizukuBinderWrapper` transactions, full `UserService` lifecycle and `newProcess`. Any Shizuku API app can request permission, or be pre-approved in the card, for 5, 15 or 60 minutes or until revoked/stopped. Grants live only in server memory. The service survives closing or force-stopping the manager but not a device reboot. `package_access.py` is replaced by [service_command.py](service_command.py) for starting ADB mode from a computer. **ADB diagnostics** moved to Settings. Verified scenarios and limits are listed in [QA.md](QA.md#проверка-службы-shizuku-alpha-3). See [PACKAGES.md](PACKAGES.md) (Russian).

[Phone preview 02](PHONE.md) is a separate diagnostic app with a different package name. It cannot be upgraded to Alpha 2.

The daemon uses Magisk 31.1 permission rules and standard Zygisk. Zygisk defaults to off on API 24 emulators due to boot stalls seen during testing. Saved settings take precedence. MagiskHide, per-process SuList, early mount scripts, System Mode and manager repackaging are absent. See the [compatibility table](STATUS.md).

## Verify and test

1. Download `Kitsune-Mask-31.1-alpha.3.apk` and `SHA256SUMS` from the same release. Run `sha256sum --ignore-missing -c SHA256SUMS` beside the APK and check that its filename is followed by `OK`.
2. With a trusted checkout of `v31.1-kitsune.alpha.3`, JDK and Android SDK Build Tools 37.0.0 on `PATH`, run `python3 -B kitsune/verify_apk.py --published /path/to/your.apk`. This checks the [pinned digest and certificate](release.json), package identity, versions and native components. No local APK build is required.
3. Use a disposable AOSP `x86_64` virtual device. Preserve its clean disk and original SDK ramdisk. The [AVD procedure](AVD.md) covers the test setup and all three states checked by [avd_check.py](avd_check.py). Installing the manager alone leaves the core inactive. For an update, keep the same signing identity and cold boot with a matching ramdisk.
4. To remove the installation, cold boot without the custom ramdisk or snapshots, verify manager-only state, and uninstall the package from Android Settings. Restore the offline AVD backup to remove module data and policies. Verify the stock state again.

**Certificate SHA-256**

```text
2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f
```

The APK contains `x86`, `x86_64`, `arm64-v8a` and `armeabi-v7a` binaries. See the [test report](QA.md) for runtime coverage.

Use a recursive Git clone of `main` for development. To reproduce this release, check out `v31.1-kitsune.alpha.3` with its pinned submodules or use the [source archive](BUILD.md#архив-исходников).

[Build instructions](BUILD.md) · [Upstream integration](UPSTREAM.md) · [Contributing](../CONTRIBUTING.md) · [Security](../SECURITY.md) · [GPL-3.0-or-later](../LICENSE)
