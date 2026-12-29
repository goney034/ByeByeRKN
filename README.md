<p align="center">
  <img src="art/readme.webp" width="240" alt="ByeByeRKN">
</p>

<h1 align="center">ByeByeRKN</h1>

<p align="center">
  English · <a href="README.fa.md">فارسی</a> · <a href="README.ru.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/alexus282/ByeByeRKN/releases/latest"><img src="https://img.shields.io/github/v/release/alexus282/ByeByeRKN?color=blue" alt="release"></a>
  <a href="https://github.com/alexus282/ByeByeRKN/releases"><img src="https://img.shields.io/github/downloads/alexus282/ByeByeRKN/total?color=brightgreen" alt="downloads"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/alexus282/ByeByeRKN?color=orange" alt="license"></a>
  <a href="https://github.com/alexus282/ByeByeRKN"><img src="https://img.shields.io/github/languages/code-size/alexus282/ByeByeRKN?color=blue" alt="code size"></a>
</p>

An Android client for Cloudflare WARP using the AmneziaWG protocol. One button handles everything: the app registers
with WARP, picks a server and connection settings, and reconnects automatically after a failure or a network change.

**Status: beta.** Tested on a Galaxy S24 running Android 16. Requires Android 8.0 or later.

[Telegram channel](https://t.me/ByeByeRKN_android)

**Latest release — 0.2.4 Beta.** [Download the APK](https://github.com/alexus282/ByeByeRKN/releases/download/v0.2.4/ByeByeRKN-0.2.4.apk) · [Release notes](https://github.com/alexus282/ByeByeRKN/releases/tag/v0.2.4)

<p align="center">
  <img src="art/home-en.png" width="31%" alt="Home screen with Quick Connect enabled">
  <img src="art/connected-en.png" width="31%" alt="WARP connection with response time and live transfer speeds">
  <img src="art/settings-en.png" width="31%" alt="Settings for the Telegram proxy and VPN sharing">
</p>

## Features

- Automatic selection of the address, port, protocol settings and MTU. Working routes are remembered separately for each network.
- The home screen shows live download and upload speeds and a colour indicator for HTTPS response time through the VPN.
- The app remembers the MASQUE server address and server name (SNI) that worked on each network.
- **Apps** keeps search results visible above the keyboard. Scroll or select an app to dismiss the keyboard.
- **Quick Connect** on the home screen skips the exit region and Telegram checks for a faster connection.
- **Telegram proxy** in Settings is experimental and can be enabled for any WARP exit region. On supported ARM devices, the app selects an MTProxy and can switch to a backup when the current one stops responding.
- The main button animates immediately when you disconnect. If WARP registration fails, the app suggests trying another network.
- Automatic recovery: if traffic stops flowing, the app switches to another route.
- Split tunnelling: all apps, all except selected apps, or only selected apps.
- Quick Settings tile, Android always-on VPN, and automatic startup after a reboot or an app update.
- Export configs for AmneziaWG and AmneziaVPN, or import your own config.
- Russian, English and Persian interfaces. On Android 13 and later, choose the app language in Settings.
  On older versions, the app follows the system language.
- Help with background operation: remove battery restrictions and open autostart settings on Xiaomi, Huawei,
  OPPO, vivo and other phones that stop apps in the background.
- Optional WARP+ key. Without a key, the app uses free WARP.
- WARP addresses and disguise sites can be updated without releasing a new app version (see below).
- **Settings → Share the VPN** can start the VPN and a Wi-Fi hotspot. Join the network using the details shown in the app.
  On the other device, set the manual HTTP proxy to the phone address shown in ByeByeRKN and port `8080`.
  Only TCP traffic from apps that use the proxy goes through the VPN. SOCKS5, USB and Bluetooth tethering are also supported.
- Android TV: launcher icon, remote control navigation and a layout for wide screens.

## Installation

Download the APK from the [latest release](https://github.com/alexus282/ByeByeRKN/releases/latest) and install it.
If you already use ByeByeRKN, install the new APK over your current version to keep your settings.
Starting with 0.2.4, use **Settings → Check for updates** to download future releases in the app.
ByeByeRKN checks the package, version and signing certificate before Android asks you to confirm installation.
Installing an update briefly disconnects the VPN.

For automatic updates, add this repository's URL to [Obtainium](https://github.com/ImranR98/Obtainium).

Verify the APK using its signing certificate fingerprint (`apksigner verify --print-certs`):

```text
SHA-256: 5420f6aa3f30ada56368925223eb26e65be4393e088c4178dd183e4ccfd140da
```

## Limitations

- You cannot choose the exit country or city: Cloudflare determines them.
- Registration uses an undocumented Cloudflare API that may change or stop working.
  Once registered, the app does not need this API to connect.
- The app cannot connect on networks that only allow access to an approved list of addresses. It will show a warning.

## Network requests

The app has no servers of its own, analytics or ads. All data is stored on the device and excluded from backups.
Apart from the tunnel itself, the app makes these network requests:

- Cloudflare API: register a WARP account and, when MASQUE is first needed, a separate device.
  Keys are generated on the phone; private keys never leave it.
- The app uses WARP servers and `1.1.1.1/cdn-cgi/trace` to check routes and measure response time.
- If the search ends without a verified route, the app can try `1.0.0.1/cdn-cgi/trace` on a tunnel that completed a handshake.
  If that check is inconclusive, `connectivitycheck.gstatic.com/generate_204` tests internet access only.
- Telegram data centres are checked in standard mode.
- The app checks GitHub for updates on launch at most once a day or when you request a check. It downloads the APK only when you choose to.
- `raw.githubusercontent.com`: download the signed address catalog and its signature, with a daily update interval.
  If the download or verification fails, the app keeps its existing catalog.
- With the Telegram proxy enabled, the app fetches a public MTProxy list from GitHub, caches it for 24 hours and tests candidates through WARP. Telegram traffic may pass through the selected public proxy.

## Building

Requires JDK 17 and Android SDK platform 36. Neither the NDK nor Go is needed: prebuilt native libraries are included
in the repository. Go 1.26+ is only needed to rebuild the MASQUE core (`sh masque/build.sh`).
Set the SDK path using `ANDROID_HOME` or `sdk.dir` in `local.properties`.

```bash
./gradlew assembleDebug
```

```bash
./gradlew testDebugUnitTest
```

The live test registers with WARP and checks servers from the current network:

```bash
DOSTUP_LIVE=1 ./gradlew testDebugUnitTest --tests "*LiveWarpTest*"
```

Android tools may fail if your user profile path contains Cyrillic characters. In that case, set `GRADLE_USER_HOME`
and `ANDROID_USER_HOME` to paths containing only Latin characters.

For a signed release build, place `keystore.properties` in the project root. This file and the signing key are not committed:

```properties
storeFile=keystore/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## Releasing a version

1. Increase `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Set the repository in `gradle.properties`: `releasesRepo=owner/repo`. Otherwise, update checks are disabled.
3. Run `./gradlew assembleRelease` and create a release tagged `vX.Y.Z`, attaching the APK and its SHA-256 hash.
4. Do not mark the release as a pre-release: GitHub will not treat it as the latest release, so the app will not find it.
   Put “beta” in the release title instead.

Keep the signing key and `applicationId` unchanged so existing installations can update.

## Updating addresses without an app release

The app checks [`catalog/warp.json`](catalog/warp.json) in the `main` branch on a daily interval. It accepts a catalog
only if `catalog/warp.json.sig` verifies against the key built into the app and `version` is higher than the current one.
Otherwise, it keeps its existing catalog. To publish an update:

1. Edit `catalog/warp.json` and increase `version`.
2. Sign it with `sh catalog/sign.sh`. This requires the private key `keystore/catalog-signing.pem`, which is not stored
   in Git. Keep it alongside the APK signing key.
3. Push both files to `main`. Run `EndpointCatalogTest` before pushing to verify the signature.

## How it works

1. **Registration** (`warp/WarpApi.kt`): `POST reg` and `PATCH reg/{id}`, as in the official client.
2. **Server selection** (`probe/`): AmneziaWG initial packets and real WireGuard handshakes are sent to WARP addresses
   in parallel. This identifies responding address, port and parameter combinations in a few seconds without starting a VPN.
3. **Protocol settings** (`awg/`): different AmneziaWG initial packets (QUIC per RFC 9001, STUN, DNS, SIP and others)
   are tried in turn. The server remains standard WireGuard, so only client-side settings change.
4. **Route quality**. The app checks WARP, the exit region and Telegram separately. Quick Connect skips the last two checks.
   If a fallback confirms internet access alone, the app warns that WARP is unverified. Response times on the home screen
   do not affect route selection.
5. **MASQUE** supports HTTP/3 and HTTP/2 over TCP. ByeByeRKN registers a separate WARP device and can retry a working
   address and server name before scanning again. The core is based on [usque](https://github.com/Diniboy1123/usque).
   See [the MASQUE build notes](masque/README.md).
6. **Session monitoring** (`vpn/StallDetector.kt`, `vpn/NetworkWatcher.kt`): the app watches tunnel counters and checks
   suspected failures with a real request. A network change or recovery triggers a new handshake immediately.
   If no route works, searches are retried with increasing delays. Automatic searches are postponed if the phone overheats.
7. **Background operation**: the VPN runs as a foreground service with a persistent notification and starts automatically
   after a reboot or an update if it was previously enabled (`vpn/BootReceiver.kt`).

Headless debugging, available in debug builds only:

```bash
adb shell am broadcast -a com.dostup.app.DEBUG -p com.dostup.app --es cmd connect
```

Commands: `connect`, `disconnect`, `failover`, `survey`, `diagnose`. Logs:

```bash
adb logcat -s Dostup/Vpn:I Dostup/Net:I Dostup/Diag:I Dostup/Update:I
```

## Icons

Sources are in `art/`: `icon-source.webp` for the app icon and `splash-source.webp` for the splash screen.
Rebuild from the project root with `python art/make_icon.py` (requires Pillow). The tile and notification use the
monochrome `drawable/ic_tile` because Android requires a monochrome icon there.

## The `tunnel` module

The Java part of `tunnel` comes from [amneziawg-android](https://github.com/amnezia-vpn/amneziawg-android)
(tag `v3.1.20260814`), and `libwg-go.so` comes from the APK of that same official release. Changes from upstream:

- Removed the root backend (`AwgQuickBackend`, `RootShell`, `ToolsInstaller`).
- `GoBackend.setState`: changing the config does not stop VpnService; otherwise a delayed `onDestroy` would shut down
  the newly started tunnel.
- `GoBackend`: added `protectSocket`, `closeTunnelKeepService`, `stopIdleService` and foreground service operation.
- `GoBackend`: `establishForeignTunnel`, `releaseForeignTunnel` and `protectFd` expose the VPN interface to the MASQUE
  core. Interface setup is shared in `configureBuilder` so both cores use the same configuration.
- `GoBackend.setState`: if the new config fails to start, the previous one is not restored: it is the route the app just rejected.
- Manifest: the `specialUse` foreground service type and its required permissions.

Modified sections in `GoBackend.java` are marked with `Dostup:` comments.

## License

[Apache-2.0](LICENSE). Third-party components and prebuilt library hashes are listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

The project is provided as is, without any warranties. Users are responsible for complying with the laws of their country.

This project is not affiliated with Cloudflare, Inc., Amnezia or WireGuard. Cloudflare and WARP are trademarks of
Cloudflare, Inc. WireGuard is a registered trademark of Jason A. Donenfeld.
