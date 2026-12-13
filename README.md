# SwoonNet – network scanner for Android

[![CI](https://github.com/swooningfish/SwoonNet/actions/workflows/ci.yml/badge.svg)](https://github.com/swooningfish/SwoonNet/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/swooningfish/SwoonNet?include_prereleases&label=latest%20release)](https://github.com/swooningfish/SwoonNet/releases/latest)

A Kotlin / Jetpack Compose network scanner for Android, plus an authorized active-testing module:
it discovers devices on your Wi-Fi, identifies them, flags old/vulnerable service versions with
their known CVEs, and includes a set of network troubleshooting and authorized security-testing
tools.

## Download

**[⬇ Download the latest release APK](https://github.com/swooningfish/SwoonNet/releases/latest)**

Every push of a `v*` tag builds a release APK via GitHub Actions and attaches it to a new
[GitHub Release](https://github.com/swooningfish/SwoonNet/releases). It's signed with the debug
key (see [Build](#build)) so it installs straight away — no extra setup needed.

## Screenshots

*Captured from the real app on an Android emulator's isolated virtual network. The Security scan
screenshot targets small local test fixtures (fake old OpenSSH/Apache banners) set up purely to
show genuine CVE output — not a real device or network in either case.*

| Devices | Device detail | Security scan + CVEs | Active test: authorize | Active test: configure |
|---|---|---|---|---|
| <img src="docs/screenshots/devices.jpg" width="180" alt="Devices tab"> | <img src="docs/screenshots/device-detail.jpg" width="180" alt="Device detail with action buttons"> | <img src="docs/screenshots/security-scan.jpg" width="180" alt="Security scan with CVE chips"> | <img src="docs/screenshots/active-test-gate.jpg" width="180" alt="Active test authorization gate"> | <img src="docs/screenshots/active-test-configure.jpg" width="180" alt="Active test configuration"> |

## Features

| Area | What it does |
|---|---|
| **Device discovery** | Sweeps the local subnet (up to a /22, 1022 hosts) with ping and TCP probes, then adds detail from NetBIOS, mDNS/Bonjour, SSDP/UPnP, the ARP table (where Android allows it) and reverse DNS. |
| **Device identification** | Name, IP, MAC, vendor (from a downloadable OUI database), model, Bonjour services, UPnP details, open ports, response time, and a guessed type (router, phone, TV, printer, speaker, camera, NAS, console, smart home…). |
| **Device history** | Remembers every device per network. New devices get a **NEW** badge, devices that are missing show under **Offline**, and you can rename devices and add notes. Each device keeps its IP and name history. |
| **Saved networks** | Lists every network you've scanned. Open one to see its devices even when you're not connected to it. Networks can be renamed or deleted. Two networks with the same subnet and router address are told apart by their Wi-Fi name. |
| **All known devices** | Every MAC address seen on any network, with the networks, IPs and names it has used. A name given to a device with a MAC follows it to every network. |
| **CSV import/export** | Import `mac,name,notes` to name known computers before they're scanned. Export everything (MAC, name, notes, vendor, type, IP history, networks, first/last seen). |
| **Network recap** | One screen with devices online/new/offline, device types, cameras, last speed test, router and device security results, and alert status. |
| **Device security scan** | For one device or all online devices: reads the versions SSH, web, FTP and HTTPS services report and flags known-old or vulnerable ones (old OpenSSH incl. regreSSHion range, Apache 2.4.49/50, end-of-life nginx/IIS/PHP/OpenSSL, Boa, RomPager "Misfortune Cookie", uc-httpd, vsFTPd 2.3.4). Also flags SMBv1, Telnet, network ADB, Redis without a password, Docker API without TLS, HTTP-only logins, old TLS and weak certificates. Matching findings show the **known CVEs** for that version (ID, CVSS, one-line summary, tap through to NVD). This scan still never tries passwords. |
| **CVE display** | Each version-based finding carries a curated, offline list of the well-known CVEs for that product and version. A match means the version is in the affected range, not proof — distributions back-port fixes without changing the banner. |
| **Active test (authorized)** | A separate, opt-in module that actually attempts logins against **one target you explicitly authorize** each run. Tests vendor-default credentials or a custom username/password list against SSH, FTP, Telnet and HTTP Basic auth, rate-limited and attempt-capped, with a Stop button and lockout back-off. Recovered credentials are shown for the session only (reveal on tap) and are never written to the device. Intended for testing your own networks and lab devices or authorized client pentests. It performs authentication attempts only — no exploitation. |
| **Activity log** | An in-session record of every target you authorized and every active test that ran (what, when, how many attempts, whether a credential was found). Recovered passwords are never written to the log. |
| **Find cameras** | ONVIF discovery, an RTSP port check and device classification to find IP cameras and video recorders on the network. |
| **Alerts** | Background scans every 15 min, 30 min, 1 h, 3 h, 6 h, 12 h or 24 h (your choice) with notifications for new devices and for watched devices going offline or coming back. Optional Wi-Fi-only mode. Settings are saved on the phone. |
| **Scan history** | Keeps a log of past scans with device counts and how many were new. |
| **Ping** | Live ping with loss/min/avg/max. |
| **Traceroute** | Hop by hop, with reverse DNS and latency for each hop. |
| **Port scanner** | 80 common services, or any port range. Open web ports can be opened in the browser. |
| **DNS lookup** | A, AAAA, CNAME, MX, NS, TXT, SOA, PTR, SRV against your own DNS server, 1.1.1.1, 8.8.8.8 or 9.9.9.9. |
| **Wake on LAN** | Sends magic packets, with a quick pick list of devices whose MAC is known. |
| **Internet speed test** | Download, upload, ping and jitter against Cloudflare's speed test servers. |
| **Router security check** | Looks for Telnet, FTP, SMB, TR-069, UPnP, an HTTP-only admin page and similar on the gateway. It only reads what's exposed. It never tries to log in. |
| **Network info** | SSID, BSSID, signal, band, Wi-Fi standard, link speed, IP, subnet, gateway, DNS, public IP, ISP/ASN and location. |

## Build

Requirements: JDK 17+ and the Android SDK (API 36). Either open the folder in Android Studio
(it will configure the SDK path for you), or create `local.properties` yourself with a single
`sdk.dir=` line pointing at your Android SDK install.

```powershell
.\gradlew.bat assembleRelease        # app\build\outputs\apk\release\app-release.apk (~1.4 MB)
.\gradlew.bat assembleDebug          # app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat testDebugUnitTest      # parser / subnet / classifier tests
```

To install on a phone with USB debugging enabled, run `adb` (from your Android SDK's
`platform-tools` folder, or on your `PATH`):

```powershell
adb install -r app\build\outputs\apk\release\app-release.apk
```

The release build is signed with the debug key so it installs straight away. Set up your own
signing config before you publish it anywhere.

## Android limitations

These are platform restrictions that affect any non-root Android network scanner.

- **MAC addresses.** Android 10+ blocks apps from reading the ARP table. The app still gets MACs
  from NetBIOS replies (Windows PCs, NAS boxes, Samba), and from the ARP table on older Android
  versions. When there's no MAC, the device is tracked by IP, and vendor lookup isn't possible.
- **Randomized MACs.** Phones use a private MAC per network. These are labelled as *private /
  randomized* because they have no real vendor.
- **Your own phone's MAC** is hidden by Android and always shows as unavailable.
- **Wi-Fi name (SSID)** needs location permission. The Network tab asks for it, and it's not
  used for anything else.
- Devices that block ping *and* have no open probe ports *and* don't announce themselves
  (mDNS/UPnP/NetBIOS) can be missed.

## Known gaps

- **No live vulnerability feed.** The security scan and the CVE list use a curated, built-in
  rule set, so they only know about issues up to this release — not a continuously updated
  database.
- **No cloud backend.** Everything (device history, scan results, settings) lives on the phone;
  there's no account sync between devices or server-side device-recognition database.

## Project layout

```
app/src/main/java/com/xrmx/swoonnet/
  MainActivity.kt        navigation + home scaffold (Devices / Tools / Network tabs)
  AppViewModel.kt        app state, scanning, persistence glue
  model/Device.kt        device model + type classifier
  data/VendorDb.kt       MAC vendor database (downloaded from Wireshark manuf / IEEE)
  data/DeviceStore.kt    remembered devices, names, notes, scan history
  net/DeviceScanner.kt   discovery pipeline
  net/Discovery.kt       mDNS, SSDP/UPnP, NetBIOS, ARP
  net/Probe.kt           host probing, port scanner, port names
  net/Dns.kt             DNS wire-format encoder/decoder
  net/Tools.kt           ping, traceroute, DNS lookup, Wake on LAN, public IP
  net/SpeedTest.kt       speed test
  net/RouterCheck.kt     router security check, Finding/Severity model
  net/SecurityScan.kt    version-based vulnerability rules (VulnRules)
  net/Cve.kt             curated offline CVE database, mapped from product + version
  net/ActiveTest.kt      authorized credential testing (SSH/FTP/Telnet/HTTP Basic)
  ui/tools/ActiveTestScreen.kt  authorization gate, active-test UI, activity log
  ui/                    Compose screens
```
