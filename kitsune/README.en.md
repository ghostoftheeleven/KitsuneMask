<h1 align="center">
  <img src="images/banner.svg" width="100%" alt="Kitsune Mask">
</h1>

<p align="center">
  <strong>A Magisk-based Android manager with a built-in Shizuku service</strong>
</p>

<p align="center">
  <a href="https://github.com/ghostoftheeleven/KitsuneMask/releases"><strong>Download&nbsp;APK</strong></a>&emsp;<a href="AVD.md">Installation</a>
  &emsp;<a href="../CHANGELOG.md">Changelog</a>&emsp;<a href="../README.MD">Русский</a>
</p>

> [!WARNING]
> **Use a dedicated Android emulator and keep a clean backup.** Installation and recovery on physical devices are untested. Do not flash this build on a phone.

<p align="center">
  <img src="images/front-en.png" width="32%" alt="Shizuku section in Kitsune Mask">
  <img src="images/theme-en.png" width="32%" alt="Color mode picker in the dark theme">
  <img src="images/zip-en.png" width="32%" alt="Module ZIP inspection result before installation">
</p>

## Features

- **[Shizuku](PACKAGES.md).** Start the service through ADB without root or through Magisk with root. Grant or revoke access under **Service** and review requests and decisions under **History**.
- **Logs.** Search the log and save matching entries to a file. Without Magisk, you see entries from the current Kitsune process. Clearing them hides them in Kitsune and leaves the Android system log intact.
- **Superuser.** Grant root access for a few minutes or until you revoke it. Protect approval with your screen lock or biometrics.
- **[Modules](STATUS.md#совместимость-модулей).** Inspect the ZIP layout before installing a module. Kitsune recognizes legacy resources under `root/`. A valid layout does not guarantee that a module is safe.

## Getting started

1. Create an Android Virtual Device (AVD) and back it up before making changes. The manager supports Android 7 and later.
2. Choose a build from [Releases](https://github.com/ghostoftheeleven/KitsuneMask/releases). Download its APK and `SHA256SUMS`, then [verify the APK](#verify-the-apk).
3. Install the APK on the emulator. Shizuku can run through ADB on the stock image. For root and modules, prepare a [separate ramdisk with Magisk](AVD.md#установка-в-чистый-avd).

<details>
<summary><strong>Start Shizuku over Wi-Fi</strong></summary>

Use the owner profile on Android 11 or later. Connect to a trusted Wi-Fi network and enable Developer options.

1. Open **Shizuku → Service** and tap **Start via Wi-Fi**. Allow notifications and local network access when prompted.
2. In Developer options, turn on **Wireless debugging** and select **Pair device with pairing code**.
3. Keep the dialog open. When Kitsune finds the service, expand its notification, tap **Enter code** and submit the six digits.

Next time, tap **Start via Wi-Fi** again. If wireless debugging is on and Android still trusts Kitsune, the service starts without opening Settings or asking for another code. If discovery fails, tap **More** and follow the [manual pairing guide](PACKAGES.md#запуск-по-wi-fi).

</details>

<details>
<summary><strong>Update and keep your settings</strong></summary>

In **Updates**, tap **Check** → **Download APK** → **Install**. Confirm the update in Android. Keep the app installed and leave its data intact.

The update replaces only the manager. [Update the Magisk core](AVD.md#обновление-поверх-предыдущей-сборки) separately. If Shizuku stops, restart it and grant access to your apps again. The service stores these permissions in memory.

In-place upgrades from the original Kitsune Mask, official Magisk or debug builds are unsupported. [Phone preview](PHONE.md) is a separate diagnostic app. See [manager updates](UPDATES.md) for details.

</details>

## Verify the APK

Run this command in the directory containing the APK and `SHA256SUMS`. Check that the line for **the APK filename** ends in `OK`.

```sh
sha256sum --ignore-missing -c SHA256SUMS
```

<details>
<summary><strong>Signing certificate and full package verification</strong></summary>

The manager's package name is `dev.kitsunemask.manager`. Compare the SHA-256 fingerprint of the signing certificate with the project's fingerprint.

```text
2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f
```

In a trusted checkout, select **the tag matching your download**. Set `APK` to the path of the downloaded file. Run the following command from the repository root with Python, a JDK and the Android SDK Build Tools utilities `aapt2` and `apksigner` on your `PATH`.

```sh
python3 -B kitsune/verify_apk.py --published "$APK"
```

The script checks file size, checksum and certificate against the [release record](release.json). It also checks the package identity, versions and native libraries for all four architectures. No local build is required.

</details>

## Development

[![Build and tests](https://github.com/ghostoftheeleven/KitsuneMask/actions/workflows/kitsune.yml/badge.svg?branch=main)](https://github.com/ghostoftheeleven/KitsuneMask/actions/workflows/kitsune.yml)

For a [local build](BUILD.md), clone `main` with its submodules. To reproduce a release, use its tag or [source archive](BUILD.md#архив-исходников). The detailed guides are in Russian.

- [Test results](QA.md) · [Compatibility](STATUS.md) · [Upstream integration](UPSTREAM.md)
- [Contributing](../CONTRIBUTING.md) · [Report a bug](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose) · [Report a vulnerability privately](../SECURITY.md)

---

An independent continuation of [HuskyDG’s Kitsune Mask](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae), built on [topjohnwu’s Magisk](https://github.com/topjohnwu/Magisk). Thanks to both communities for the code, themes and [fox icon](https://github.com/DamnVinhHung/Magisk/blob/1eecd4b8223a6ccae4006ec2267a44c95b62ecae/app/src/main/res/drawable/ic_magisk.xml).

[GNU GPL v3 or later](../LICENSE) · [Third-party components](THIRD_PARTY.md)
