# Dual Audio

An Android app for streaming synchronized audio to multiple outputs at the same time — **Wired + Bluetooth**, **Dual Bluetooth**, **3 Devices (Wired + 2× Bluetooth)**, or a **2nd Phone over Wi-Fi Bridge** when your phone's Bluetooth hardware only allows one active stream.

## Features

- **4 Output Modes**
  - **Wired + BT**: Play simultaneously to wired/USB headphones and a Bluetooth headset.
  - **Dual BT**: Route directly to two Bluetooth headsets simultaneously (on phones/LE Audio Auracast stacks that support 2 active Bluetooth streams).
  - **3 Devices**: Wired/USB + 2× Bluetooth outputs at once with independent volume controls.
  - **Wi-Fi Bridge**: Stream 48 kHz 16-bit stereo PCM over local Wi-Fi or mobile hotspot to a 2nd Android phone running Dual Audio (or a browser), with automatic UDP host discovery. Listeners enter the 6-digit PIN shown on the host phone (new for every session). The stream is not encrypted, so use a network you trust.
- **2 Audio Sources**
  - **System Apps**: Capture live playback from apps like YouTube, Spotify, and Apple Music via Android `AudioPlaybackCapture` (`MediaProjection`).
  - **Local Audio File**: Built-in `MediaExtractor` + `MediaCodec` player with **Pause / Resume**, **Seek Bar**, `mm:ss` timer, lock-screen/headset `MediaSession` controls, notification controls, and automatic resume timestamp persistence.
- **Precision Latency Sync**
  - Tactile **Vernier Sync Delay** slider (`0–300 ms`, or `-300 to +300 ms` balance in Dual BT mode) with `±1 ms` / `±10 ms` fine trim.
  - One-tap codec presets (`0 ms`, `40 LL`, `120 AAC`, `180 Hi`).
  - **Ear Sync Ping**: Live synchronized click generator for aligning headphones by ear before starting playback.
  - **Per-Headset Memory**: Automatically saves and restores your calibrated delay for each Bluetooth headset name.
- **Device Audio Scan & Safeguards**
  - Scans your phone's audio/Bluetooth stack (including LE Audio / Auracast capability checks) and recommends the best route.
  - Automatically pauses local file playback if all wired/Bluetooth headphones disconnect.
  - Foreground service (`:audio` process), partial wake lock, battery optimization exemption prompt, permission recovery banner, and **Pocket Mode** screen dimmer.

## Requirements

- Android **10+** (`minSdk = 29`, `targetSdk = 35`, `compileSdk = 37`)
- Android Studio / JDK 17+

## Project Structure

- `app/` — Kotlin + Jetpack Compose Android application (`MainActivity`, `DualAudioService`, `DualAudioScreen`, `LocalAudioPlayer`, `DualOutputDispatcher`, `WifiAudioBridgeServer` / `Client` / `Discovery`, `DeviceCapabilityScanner`, `SpikePlayer`)
- `rust-audio/` — Native Rust DSP/delay core (`libdualaudio_core.so` prebuilt in `app/src/main/jniLibs/`)

## Build & Test

Run unit tests and build debug/release APKs from the project root:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
```

Install the debug APK to a connected device via ADB:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## Releasing an Update

On open, the app checks this repository's latest GitHub release and offers it when its version is higher.

Once only: run `tools\create-signing-key.ps1` to create the signing key, and back up the `DualAudio-signing` folder it makes in your user folder. Android refuses updates signed with any other key.

1. Raise both `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Run `.\gradlew.bat assembleRelease`. The signed file is `app\build\outputs\apk\release\app-release.apk` (`app-release-unsigned.apk` means the key was not found).
3. Publish a GitHub release (not a draft or pre-release) tagged with the same version, e.g. `v1.2.0`, and attach that `.apk`.

## Permissions Used

- `RECORD_AUDIO` & foreground `mediaProjection`: Required by Android's `AudioPlaybackCapture` API to mirror other apps' audio.
- `BLUETOOTH_CONNECT` (Android 12+): Detects connected Bluetooth headsets and applies per-device sync profiles.
- `POST_NOTIFICATIONS` (Android 13+): Displays the persistent media playback notification.
- `INTERNET`: Streams audio and runs local UDP discovery for Wi-Fi Bridge mode (local network/hotspot only), and checks GitHub for app updates.
- `REQUEST_INSTALL_PACKAGES`: Opens Android's install screen for an update the user chose to download.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` & `WAKE_LOCK`: Prevents OEM battery savers from pausing background audio when the screen turns off.
