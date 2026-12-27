<img src="images/kitsune.svg" alt="" width="96" align="right">

# Kitsune Mask · Alpha 1

[Русский](../README.MD) · [Download the APK and checksums](https://github.com/ghostoftheeleven/KitsuneMask/releases/tag/v31.1-kitsune.alpha.1) · [Test report](QA.md) · [Report a bug](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose)

This independent community project brings features of [HuskyDG’s original Kitsune Mask](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae) to the [Magisk v31.1 release](https://github.com/topjohnwu/Magisk/releases/tag/v31.1) by topjohnwu and contributors.

> [!WARNING]
> Use a dedicated Android SDK emulator with a clean backup. **Do not flash this alpha on a phone.** Physical devices and in-place migration from historical Kitsune, official Magisk or debug builds are untested. The different package names do not isolate system data.

<p align="center">
  <img src="images/home-en.png" alt="Kitsune Mask home on Android 7" width="30%">
  <img src="images/guide-en.png" alt="AVD setup with the matching service on Android 12" width="30%">
</p>

## Included in Alpha 1

- Kitsune icon and dark and light themes, system colors, English and Russian UI.
- Manual Superuser approval for 10, 20, 30 or 60 minutes or until revoked. A confirmation expires after 10–60 seconds. Time limits affect future requests. Processes already running keep their permissions.
- Optional screen lock or strong biometrics for sensitive changes. A request without an existing rule is denied. An optional, rate-limited notification takes the owner to the Superuser screen.
- Optional revocation on launch or resume when any package sharing an owner app UID changes. An existing grant can still be effective until the manager checks it.
- Read-only ZIP structure preview and support for selected static media, wallpapers, fonts and themes under `root/<partition>/`. Standard Magisk layout wins conflicts. ZIP inspection cannot prove that a module is safe.
- Manual updates from this project’s GitHub Releases. Manager code `3110001` is independent of the Magisk core and module API code `31100`.

The daemon uses Magisk 31.1 permission rules and standard Zygisk. Zygisk defaults to off on API 24 emulators due to boot stalls seen during testing. Saved settings take precedence. MagiskHide, per-process SuList, early mount scripts, System Mode and manager repackaging are absent. See the [compatibility table](STATUS.md).

## Verify and test

1. Download `Kitsune-Mask-31.1-alpha.1.apk` and `SHA256SUMS` from the same release. Run `sha256sum --ignore-missing -c SHA256SUMS` beside the APK and check that its filename is followed by `OK`.
2. With a trusted checkout of the matching tag, JDK and Android SDK Build Tools 37.0.0 on `PATH`, run `python3 -B kitsune/verify_apk.py --published /path/to/your.apk`. This checks the [pinned digest and certificate](release.json), package identity, versions and native components. No local APK build is required.
3. Use a disposable AOSP `x86_64` virtual device. Preserve its clean disk and original SDK ramdisk. The [AVD procedure](AVD.md) covers the test setup and all three states checked by [avd_check.py](avd_check.py). Installing the manager alone leaves the core inactive. For an update, keep the same signing identity and cold boot with a matching ramdisk.
4. To remove the installation, cold boot without the custom ramdisk or snapshots, verify manager-only state, and uninstall the package from Android Settings. Restore the offline AVD backup to remove module data and policies. Verify the stock state again.

**Certificate SHA-256**

```text
2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f
```

The APK contains `x86`, `x86_64`, `arm64-v8a` and `armeabi-v7a` binaries. Runtime coverage is limited to the AOSP `x86_64` emulator images in the test report.

The separate `Kitsune-Mask-31.1-alpha.1-source.tar.gz` release asset includes all eight Git submodules at their pinned commits. Use a recursive Git clone for upstream comparisons and development.

[Build instructions](BUILD.md) · [Upstream integration](UPSTREAM.md) · [Contributing](../CONTRIBUTING.md) · [Security](../SECURITY.md) · [GPL-3.0-or-later](../LICENSE)
