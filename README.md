# TailRemote (Android)

Fullscreen-Android-Client für [TailRemote](https://tailremote.com) auf dem Mac:
öffnent `https://families-macbook-air.tail8d09ea.ts.net:7443` in einer
WebRTC-fähigen WebView (Remote Desktop über Tailscale).

## Features

- **Auto-Tailscale**: Beim Start prüft die App, ob der TailRemote-Host erreichbar
  ist. Ist Tailscale aus, sendet sie den offiziellen
  `com.tailscale.ipn.CONNECT_VPN`-Broadcast, weckt bei Bedarf die
  Tailscale-App und pollt, bis das Tailnet steht — danach lädt TailRemote.
- **Fullscreen WebView**: WebRTC, Media-Autoplay ohne User-Geste,
  Mikrofon-Freigabe für WebRTC, Keep-Screen-On, Immersive Mode,
  Back-Navigation innerhalb der Session.
- **URL änderbar** (Standard in `MainActivity.DEFAULT_URL`, Override in
  SharedPreferences).
- Kein Tracking, keine Extra-Permissions beyond INTERNET.

## Bauen

```bash
GRADLE_USER_HOME=/tmp/androidbuild/gradlehome \
ANDROID_HOME=/tmp/androidbuild/sdk \
./gradlew :app:assembleRelease
```

APK: `app/build/outputs/apk/release/app-release.apk` (mit Debug-Key signiert).

## Installieren

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

## Hinweis

Der offizielle TailRemote-Client ist ein Web-Viewer (PWA); die native
iOS-/Android-App ist laut tailremote.com/apps noch in Arbeit. Diese App
ist der native Android-Wrapper dafür: Sie kapselt exakt denselben
Web-Client und übernimmt zusätzlich das Tailnet-Verbindungsmanagement.
