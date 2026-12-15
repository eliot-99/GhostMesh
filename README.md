# GhostMesh

**Offline. Encrypted. No trace.**

GhostMesh is an Android app for messaging people who are physically near you —
no internet, no servers, no account. Text, photos and voice notes travel
directly between phones over Bluetooth / Wi-Fi Direct (Google Nearby
Connections) and are end-to-end encrypted.

- Website: https://ghostmesh-app.saptarshi0333.workers.dev/
- Docs: https://ghostmesh-app.saptarshi0333.workers.dev/docs.html
- Download: https://ghostmesh-app.saptarshi0333.workers.dev/download/GhostMesh-v1.6.apk
- Developer: Saptarshi Ghosh

## Features

- Personal chat and group chat in one mesh (Nearby Connections `P2P_CLUSTER`)
- End-to-end encryption: ephemeral X25519 handshake per link, HKDF-SHA256,
  AES-256-GCM; per-peer pairwise keys for every message (text/photo/voice), acknowledged, paced, retrying media transfer with delivered status
- Auth-code comparison before accepting a connection
- RAM only: chats, photos, voice and keys are never written to storage
- Photos self-delete 60 seconds after first viewing
- End session = disconnect + full wipe, fresh identity next session
- Screenshot / screen-recording blocked (`FLAG_SECURE`)
- No `INTERNET` permission at all
- Dark cyber neo-brutalism UI, animated vector icons, pure English

## Requirements

- Android 8.0+ (API 26), Google Play services for Nearby Connections
- Bluetooth and Wi-Fi switched on; internet is not used
- Range roughly 10–50 m depending on phones and surroundings

## Repository layout

- `app/` — Android app source (Kotlin, programmatic UI)
- `website/` — landing page + docs (Vite + React + TypeScript + Tailwind)
- `qa/` — Robolectric screenshots
- `build.sh` — manual APK build (aapt2 + Kotlin compiler + d8, no Gradle daemon)
- `tools/` — manifest-merge helpers for the manual build

## Build the APK

Requires the Android SDK (platform 34, build-tools 34.0.0) and a JDK 17.
Point `ANDROID_SDK` / `JAVA_HOME` at them if they are not in the default
locations used by the script, then:

```bash
bash build.sh
# -> dist/GhostMesh-v1.6.apk
```

Nearby Connections AARs are downloaded once into `build/deps/` and merged
manually (resources compiled, manifest entries merged, classes dexed).

## Build the website

```bash
cd website
npm ci
cp ../dist/GhostMesh-v1.6.apk public/download/
npm run build
```

## Security notes

- Every session uses fresh ephemeral keys; there is no long-term identity key.
- AES-GCM tags reject tampered ciphertext.
- Nearby people can see your chosen codename while you advertise/join.
- GhostMesh cannot stop someone photographing a screen with another device.

## License

All rights reserved © 2026 Saptarshi Ghosh.
