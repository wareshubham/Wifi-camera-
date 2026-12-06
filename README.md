# TrueView Connect

Unofficial native Android client for user-owned Wi-Fi cameras supporting ONVIF and RTSP. Android 8.0 (API 26) and newer. Built in Java with Media3 and ZXing.

## Features

- Scan camera QR codes; import RTSP URLs or save identifiers.
- Generate standard Wi-Fi QR codes or documented custom payloads.
- Discover ONVIF cameras on the LAN; authenticate, select a media profile, resolve its RTSP URI.
- View H.264 RTSP streams over TCP, mute audio, use full-screen viewing, and control supported ONVIF PTZ.
- Save multiple cameras with AES-GCM encrypted storage backed by Android Keystore.

## Compatibility

Trueview proprietary TrueCloud provisioning and cloud/P2P streaming are not implemented. Use the official vendor app for first-time provisioning when required; enable local ONVIF or RTSP if supported. Standard Wi-Fi QR generation is not proof of compatibility with Trueview's pairing format. No physical camera has been tested. Use a trusted LAN; HTTP/RTSP traffic may not be encrypted.

## Build and install

In GitHub Actions, select Build Android APK. The workflow runs Java unit tests and builds a debug-signed APK. Download the TrueView-Connect-debug artifact and extract the APK, then install on Android.

Locally: Android SDK 35, JDK 17, Gradle 8.9. Run `gradle testDebugUnitTest assembleDebug`. APK: `app/build/outputs/apk/debug/app-debug.apk`.

This is an independent project, not an official Trueview application.
