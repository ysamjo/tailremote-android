# TailRemote (Android)

Nativer Android-Client für [TailRemote](https://tailremote.com) auf dem Mac
(`https://families-macbook-air.tail8d09ea.ts.net:7443`) — Remote Desktop
über Tailscale mit echtem WebRTC-Stack (kein WebView).

## Nativer Modus (v2)

- **WebRTC-Video**: `io.getstream:stream-webrtc-android:1.3.9`
  (libwebrtc), H264-pref (`preferredCodec: H264`), SCALE_ASPECT_FIT
  SurfaceViewRenderer, Opus-Audio über den Default-ADM (Speaker erzwungen).
- **Signaling**: `GET /api/status` → Primary-Display, `POST /api/offer`
  (SDP + displayID + clientId), Session-Delete via `DELETE /api/sessions/{id}`.
  Auth (Direct-Modus, 6-Zeichen-Code) via `POST /api/auth` + CookieManager.
- **Input-Protokoll** (binäre DataChannel-Frames, LE, u16-Festkomma 0..1):
  `0x01` MOVE, `0x02/03` DOWN/UP, `0x04` WHEEL (Pixel-Modus), `0x05/06`
  KEY DOWN/UP (Web KeyboardEvent.code), `0x07` TEXT, `0x08` MAGNIFY.
  Kanäle: `input` (ordered) + `mouse` (unordered, maxRetransmits 0).
- **Gesten**: Tap = Linksklick, Zwei-Finger-Tap = Rechtsklick,
  1-Finger-Ziehen = Hover-Move, Long-Press+Ziehen = Drag,
  2-Finger-Ziehen = Scrollen.
- **Modifier-Leiste**: ⌘ ⌃ ⌥ ⇧ (latchend, sendet Key-Down/Up),
  Bildschirmtastatur via unsichtbarem IME-Anker → TEXT-Frames,
  Hardware-Tastatur → Web-Codes mit Umlaut-TEXT-Fallback.
- **`video-ready`** nach erstem Frame, `request-keyframe` bei Recovery.
- **Browser-Fallback** (WebView) bleibt als Option im Verbindungs-Overlay.

## Auto-Tailscale

Beim Start prüft die App, ob der TailRemote-Host erreichbar ist. Ist
Tailscale aus, sendet sie den offiziellen
`com.tailscale.ipn.CONNECT_VPN`-Broadcast, weckt bei Bedarf die
Tailscale-App und pollt, bis das Tailnet steht — danach startet die Session.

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
