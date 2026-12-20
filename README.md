# TrueView Connect

Unofficial native Android client for user-owned Wi-Fi cameras supporting ONVIF and RTSP. Android 8.0 (API 26) and newer. Built in Java with Media3 and ZXing.

## Features

- Scan camera QR codes; import RTSP URLs or save identifiers.
- Generate standard Wi-Fi QR codes or documented custom payloads.
- Discover ONVIF cameras on the LAN; authenticate, select a media profile, resolve its RTSP URI.
- View H.264 RTSP streams over TCP, mute audio, use full-screen viewing, and control supported ONVIF PTZ.
- Save multiple cameras with AES-GCM encrypted storage backed by Android Keystore.

## Offline setup with a saved TrueCloud QR (experimental)

1. Start with the existing router. If using OpenWrt, enable its DHCP server on a dedicated camera LAN with a visible 2.4 GHz WPA2 SSID. Use only one DHCP server per subnet. No WAN is needed for DHCP. Allow the viewing phone to reach the camera locally.
2. If the original QR already contains these network credentials, show it directly to the camera in pairing mode. Otherwise open Wi-Fi setup, enter the new credentials, and select **Use TrueCloud QR screenshot**. Choose your own original setup screenshot from local storage. Keep both codes private. They contain recoverable credentials.
3. Hold the display 15–25 cm from the camera. Check the router for a new DHCP lease (OpenWrt typically lists leases in /tmp/dhcp.leases). If absent, check Wi-Fi association, pairing mode, WPA2 settings and DHCP. If present, reserve that IP and check that the camera stays connected after restarting.
4. Use ONVIF discovery on the same LAN and supply the camera's local login. If discovery fails, check client isolation and the manufacturer's documented local stream settings. A DHCP lease alone does not establish local video support.
5. For a separate open-source controller, add the camera in Home Assistant via ONVIF with an H.264 profile. For remote access use a VPN or Home Assistant Cloud with an internet uplink. Avoid forwarding camera ports. Google Assistant linking requires internet and a compatible stream. Google Home phone playback is unverified.

The importer accepts only the observed six-field layout. It treats E and P as Base64 SSID and passphrase and preserves l, s, T and L exactly. Their semantics and expiry are unknown. No vendor endpoint change, binding or activation is performed. The screenshot is decoded locally. The original image remains on your device.

## Compatibility

Trueview proprietary TrueCloud provisioning and cloud/P2P streaming are not implemented. Some firmware may still require vendor activation; enable local ONVIF or RTSP if supported. Standard Wi-Fi QR generation is not proof of compatibility with Trueview's pairing format. No physical camera has been tested. Use a trusted LAN; HTTP/RTSP traffic may not be encrypted.

## Build and install

In GitHub Actions, select Build Android APK. The workflow runs Java unit tests and builds a debug-signed APK. Download the TrueView-Connect-debug artifact and extract the APK, then install on Android.

Locally: Android SDK 35, JDK 17, Gradle 8.9. Run `gradle testDebugUnitTest assembleDebug`. APK: `app/build/outputs/apk/debug/app-debug.apk`.

This is an independent project, not an official Trueview application.
