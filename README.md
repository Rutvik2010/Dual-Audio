# Dual Audio

An Android app for streaming synchronized audio to multiple outputs at the same time — **Wired + Bluetooth**, **Dual Bluetooth**, **3 Devices (Wired + 2× Bluetooth)**, or a **2nd Phone over Wi-Fi Bridge** when your phone's Bluetooth hardware only allows one active stream.

## Features

The app has three tabs: **Listen**, **Two phones** and **Settings**.

- **Listen together on one phone**
  - Shows who is connected and picks the right route by itself: wired + Bluetooth, two Bluetooth pairs (on phones that support it), or all three. Settings → *Where the sound goes* overrides it.
  - Each listener has their own volume, a mute button and a **Test** sound that shows which pair is which.
  - Plays sound from other apps (Android `AudioPlaybackCapture`) or an audio file, with pause, seek and lock-screen controls.
- **Two phones**
  - The other phone scans a **QR code** and listens in its browser, or joins from this app with the 6-digit code. Works over the same Wi-Fi or a hotspot.
  - The code is new for every session. The stream is not encrypted, so use a network you trust.
- **Match the timing**
  - *Find it for me* plays clicks and asks which side you hear first, until both sides line up. You can also set the wait by hand (`0–300 ms`, or `-300 to +300 ms` for two Bluetooth pairs).
  - Remembered for each Bluetooth headset.
- **While it plays**
  - **Sleep timer** that also pauses the music app, and a **dim screen** that ignores pocket taps.
  - Pauses for phone calls, and pauses a file when every headphone disconnects.
- Light and dark theme, following the phone.

## Requirements

- Android **10+** (`minSdk = 29`, `targetSdk = 35`, `compileSdk = 37`)
- Android Studio / JDK 17+

## Project Structure

- `app/` — Kotlin + Jetpack Compose Android application (`MainActivity`, `DualAudioService`, `ui/` screens, `LocalAudioPlayer`, `DualOutputDispatcher`, `WifiAudioBridgeServer` / `Client` / `Discovery`, `DeviceCapabilityScanner`, `SpikePlayer`)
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
