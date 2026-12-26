<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="88" height="88" alt="GrabLine logo" />

# GrabLine for Android

**Download on your phone. Send the big ones to your PC.**

Free and open source. No accounts, ads or analytics.

[![Release][release-badge]][releases]
[![CI][ci-badge]][ci]
[![License: AGPL-3.0][license-badge]][license]

**[Download][website] · [Desktop app][desktop] · [Spec](docs/SPEC.md) · [Protocol](docs/PROTOCOL.md) · [Report a bug][issues]**

<img src="docs/screenshots/downloads.png" width="200" alt="Downloads on the phone" />&nbsp;
<img src="docs/screenshots/share.png" width="200" alt="Sharing a link and choosing the PC" />&nbsp;
<img src="docs/screenshots/pc.png" width="200" alt="The PC's downloads, live on the phone" />

</div>

Find it in the built-in browser, paste a link, or share one from any app. Choose
**this phone** or **your PC**. Phone and PC downloads appear in one list, and you can
control both. Without a PC, it is a full download manager on its own.

## Download

Get the APK from the [website][website], which picks the right file for your
phone, or from the [latest release](https://github.com/GrabLine/grabline-android/releases/latest)
with SHA-256 checksums. Android 8 or later. Every release is signed with the same
key, so a new version installs over the old one. Not on F-Droid or Google Play yet.

The app is in beta: all six phases are built (PC remote, phone downloads, video,
moving files between devices, torrents and file servers), and the
[build plan](docs/BUILD_PLAN.md) lists what is still being checked.

## Features

| Area | What you can do |
| --- | --- |
| Built-in browser | Open a page and tap Download on the video or file. Tabs, bookmarks, ad and pop-up blocking. Downloads can use your sign-in, on this phone only. |
| Add a link | Use the share menu, paste, open a magnet link, or pick GrabLine in **Open with** for a link to a file. Two taps or fewer. |
| PC remote | See the PC queue, add links, pause, resume, cancel and retry. |
| Phone downloads | Download files directly. Resume is checked before it continues. Existing files are never overwritten. |
| Video and audio | Pick a quality through yt-dlp and FFmpeg. yt-dlp updates inside the app. |
| Between devices | Send a phone job to the PC, or copy a finished PC file to the phone with a SHA-256 check. |
| Torrents | Magnets and `.torrent` files, file selection, seeding rules, Wi-Fi only on metered networks. |
| File servers | SFTP, FTP, FTPS, WebDAV and S3, with saved accounts whose secrets stay in Android Keystore. |
| Android extras | Home screen widget, Quick Settings tile, start later at a chosen time, and 14 languages. |

## Privacy

There are no accounts, ads, analytics or GrabLine servers. The phone never
listens on a port. It connects out to the PCs you paired, and to the servers
you chose to download from. It never reads cookies or sessions from other apps, and sign-ins in its own browser never leave the phone.
Read the [privacy policy](PRIVACY.md).

## How pairing works

1. On the PC, open **Devices** in GrabLine and click **Pair a phone or PC**. It
   shows a QR code.
2. Scan it with the app. The code carries the PC's addresses, a one-time pairing
   code and the fingerprint of the PC's certificate.
3. The phone checks that fingerprint on every connection and refuses any other
   certificate. Later logins use a device key kept in Android Keystore.

If the camera is denied, type the address and code by hand. Codes work once and
expire after 2 minutes. [docs/PROTOCOL.md](docs/PROTOCOL.md) has the details.

## Build from source

You need JDK 17 and the Android SDK (compileSdk 36, minSdk 26).

```sh
git clone https://github.com/GrabLine/grabline-android.git
cd grabline-android
./gradlew assembleDebug
```

On Windows PowerShell, use `.\gradlew.bat assembleDebug`. Set `sdk.dir` in
`local.properties` if Android Studio has not done it for you.

## Testing

```sh
./gradlew testDebugUnitTest lintDebug
```

Instrumented and Compose UI tests run on an emulator. End-to-end tests against a
real PC listener use `scripts/e2e/run_e2e.py`. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Documentation

- [Product and QA spec](docs/SPEC.md)
- [Phone to PC protocol](docs/PROTOCOL.md)
- [Build plan](docs/BUILD_PLAN.md)
- [Desktop app][desktop] and the [website][website]

## Support and license

[Report a reproducible issue][issues], or [support development on Ko-fi][support].
Report vulnerabilities privately through [the security policy](SECURITY.md).

Licensed under [AGPL-3.0][license].

[website]: https://grabline.github.io/
[desktop]: https://github.com/GrabLine/GrabLine
[issues]: https://github.com/GrabLine/grabline-android/issues
[support]: https://ko-fi.com/zain021xd
[license]: LICENSE
[ci]: https://github.com/GrabLine/grabline-android/actions/workflows/android.yml
[ci-badge]: https://img.shields.io/github/actions/workflow/status/GrabLine/grabline-android/android.yml?branch=main&label=CI
[license-badge]: https://img.shields.io/badge/license-AGPL--3.0-2563EB
[release-badge]: https://img.shields.io/github/v/release/GrabLine/grabline-android?label=download&color=2563EB
[releases]: https://github.com/GrabLine/grabline-android/releases/latest
