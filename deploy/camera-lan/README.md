# Local camera setup

## First test with the existing router

Keep one DHCP server. Use a visible 2.4 GHz WPA2 network with local client communication enabled. Keep camera internet access blocked for the offline test. If the camera already has a lease, skip pairing. Otherwise show its own original QR in pairing mode if the credentials match. Only use the experimental screenshot importer for a changed SSID or password. A pairing sound alone does not prove connectivity.

Check the router's connected clients and DHCP leases. Reserve the camera address. If there is no lease, check association and DHCP before installing anything else. Avoid resetting a camera with a working stream.

## Linux host

Skip this deployment if Home Assistant is already running. For a new installation use a trusted Linux LAN host with Docker Engine and Compose v2. The host network permits discovery and makes the dashboard reachable on host interfaces. Restrict access to your trusted LAN and keep camera and dashboard ports closed on the WAN.

From this directory run

```sh
docker compose config --quiet
docker compose pull
docker compose up -d
docker compose ps
```

For an offline site, pull the image on a connected machine of the same architecture. Transfer it using removable storage.

```sh
# Connected machine
docker pull ghcr.io/home-assistant/home-assistant:stable
docker save -o ha.tar ghcr.io/home-assistant/home-assistant:stable
# Offline Linux host with Docker and Compose installed
docker load -i ha.tar
docker compose up -d --pull never
```

Initial setup or additional integrations may need temporary internet on the host for dependencies. The camera can stay blocked. The named volume stores credentials and configuration. Keep backups private. Stop with `docker compose down` without the volumes flag.

## Confirm video

1. Visit `http://HOST_LAN_IP:8123` locally and create an owner account. Connect the Home Assistant Companion app to the same address.
2. Under Settings → Devices & services → Add integration choose ONVIF. Select the camera or enter its reserved address and documented ONVIF port. Use a local camera account. Enable an H.264 profile if available.
3. If only a documented RTSP stream is available, choose Generic Camera and enter the stream source and separate credentials. Keep secrets out of Git. Leave the default go2rtc integration enabled.
4. Verify moving video on Wi-Fi with phone mobile data off and WAN disconnected. Power-cycle the camera and repeat. If it has a lease but no accessible local stream, check model-specific activation requirements.
5. With internet on the host, use Home Assistant Cloud or a VPN for remote viewing. For Google Home, configure Google Assistant in Home Assistant, expose only the camera and link the service in Google Home. Test playback on the intended device. Compatibility varies.

[ONVIF](https://www.home-assistant.io/integrations/onvif/) · [Generic Camera](https://www.home-assistant.io/integrations/generic/) · [Google Assistant](https://www.home-assistant.io/integrations/google_assistant/)
