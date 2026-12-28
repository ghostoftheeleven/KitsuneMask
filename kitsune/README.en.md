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
  <img src="images/alpha7-modules-en.png" width="32%" alt="Two modules selected for disabling">
  <img src="images/alpha7-card-en.png" width="32%" alt="Shizuku access time remaining and recent activity for Canta">
  <img src="images/alpha7-backup-en.png" width="32%" alt="Comparing module versions before restoring settings">
</p>

## Features

| Section | What you can do |
|---|---|
| **Home** | Check the manager and Magisk versions, read **What’s new**, resume an APK download or tap **Device** for diagnostics. |
| **[Shizuku](PACKAGES.md)** | Start the service through ADB or Magisk. Tap an app to see how much time is left, revoke access or review its history. |
| **[Modules](STATUS.md#совместимость-модулей)** | Preview a ZIP without root. With Magisk running, check for conflicts, install a module, disable selected modules and review changes after reboot. |
| **Superuser** | Grant root access for a few minutes or until you revoke it. Protect approval with your screen lock or biometrics. |
| **Logs** | Filter by text, level and time, then review the number of entries before exporting. Without Magisk, you see the Kitsune process log. |
| **Settings** | Search by name or description, compare a backup, save a diagnostic report and configure [update notifications](UPDATES.md). |

## Getting started

1. Create an Android Virtual Device (AVD) and back it up before making changes. The manager supports Android 7 and later.
2. Choose a build from [Releases](https://github.com/ghostoftheeleven/KitsuneMask/releases). Download its APK and `SHA256SUMS`, then [verify the APK](#verify-the-apk).
3. Install the APK on the emulator. Shizuku can run through ADB on the stock image. For root access and module installation, prepare a [separate ramdisk with Magisk](AVD.md#установка-в-чистый-avd).

<details>
<summary><strong>Start Shizuku over Wi-Fi</strong></summary>

Use the owner profile on Android 11 or later. Connect to a trusted Wi-Fi network and enable Developer options.

1. Open **Shizuku → Service → Code in Kitsune → Open settings alongside**. If Android opens Settings full screen, use Recents to put Settings and Kitsune in split screen.
2. In Developer options, turn on **Wireless debugging** and select **Pair device with pairing code**. Keep the pairing dialog open.
3. Enter the six digits in Kitsune and tap **Connect**. Kitsune finds both ports automatically. This method works with notifications turned off.

If split screen is unavailable, allow notifications and start over Wi-Fi. Expand the **Shizuku pairing code** notification to enter the code. To enter the ports manually, tap **More**. On Android 17, automatic discovery requires local network access.

Next time, tap **Start via Wi-Fi**. If wireless debugging is on and Android still trusts Kitsune, the service starts without opening Settings or asking for another code. After a disconnect, reconnect to Wi-Fi and follow the prompt below the service status. To pair again, tap **More → Enter a new code**. [Detailed instructions](PACKAGES.md#запуск-по-wi-fi).

Tap **ⓘ** in **Shizuku** for connection diagnostics. For quick access, add the [Shizuku tile](PACKAGES.md#плитка-быстрых-настроек). On Android 13 and later, tap **Add Quick Settings tile**.

</details>

<details>
<summary><strong>Check a ZIP before installing</strong></summary>

Without root, open **Modules → Check ZIP → Choose ZIP**. With Magisk running, open **Installed** and tap **Choose ZIP** or **+**. Review the author, version, file size and any warnings.

Kitsune checks the archive without running scripts. Matching paths and IDs can reveal possible conflicts. A clean preview cannot guarantee safety or compatibility. [What Kitsune checks](STATUS.md#проверка-zip-и-установка).

</details>

<details>
<summary><strong>Transfer preferences and save a report</strong></summary>

1. Open **Settings → Backup** and tap **Save a copy**. The JSON file contains your language, color mode and startup update preference. With Magisk running, it also lists installed modules and their versions.
2. Tap **Open a backup**, select the preferences you want and tap **Apply selected changes**. When both module lists are available, you can compare versions and see which modules appear on only one side. You can still restore preferences without Magisk. Modules and permissions stay unchanged. The file excludes pairing keys, logs and history.
3. To file a bug report, open **Settings → Diagnostics** and tap **Save report**. The report lists the current Shizuku access count separately from the last recorded event. It excludes app names, network addresses, commands and log contents.

</details>

<details>
<summary><strong>Update and keep your settings</strong></summary>

In **Updates**, tap **Check** → **Download APK** → **Install**. Confirm the update in Android. Keep the app installed and leave its data intact.

In **Settings → Updates**, you can enable **Check at startup** and **Update notifications** independently and view **Update history**. In Alpha 7, a partial APK download appears on **Home** after you reopen the manager. Tap **Resume** to check the release again and download the remaining bytes.

The update replaces only the manager. [Update the Magisk core](AVD.md#обновление-поверх-предыдущей-сборки) separately. If Shizuku stops, start it again. If Kitsune detects an older service, tap **Restart**. You need to grant access to your apps again whenever the service stops.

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

- [Test results](QA.md) · [Alpha 9 plan and Beta criteria](PLAN-ALPHA-9.md) · [Compatibility](STATUS.md) · [Upstream integration](UPSTREAM.md)
- [Contributing](../CONTRIBUTING.md) · [Report a bug](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose) · [Report a vulnerability privately](../SECURITY.md)

---

An independent continuation of [HuskyDG’s Kitsune Mask](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae), built on [topjohnwu’s Magisk](https://github.com/topjohnwu/Magisk). Thanks to both communities for the code, themes and [fox icon](https://github.com/DamnVinhHung/Magisk/blob/1eecd4b8223a6ccae4006ec2267a44c95b62ecae/app/src/main/res/drawable/ic_magisk.xml).

[GNU GPL v3 or later](../LICENSE) · [Third-party components](THIRD_PARTY.md)
