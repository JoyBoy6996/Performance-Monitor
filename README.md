# FrameScope

A Scene-style FPS meter for Android: live frame rate, frame time, jank and device
telemetry on top of any app - plus session recording, a full stats breakdown and a
modern, responsive Material 3 interface.

FrameScope runs privileged shell commands through a preferred **Shizuku UserService**, with optional support for a local **ADB bridge on `127.0.0.1`** and an internal **token-authenticated loopback daemon** for app communication. Privileged shell access is temporary and depends on the active path (for example, Shizuku must be running).

---

## Features

| Area | What you get |
|---|---|
| **Monitor tab** | Live FPS gauge, frame time, frame-time history graph, CPU / GPU / temperature / battery / RAM / power tiles, live session stats |
| **Overlay tab** | Floating overlay with 5 styles (Pill, Compact, Classic, Detailed, RTSS-style), selectable rows, opacity + scale sliders, graph height, drag to reposition, tap to collapse |
| **Sessions tab** | Recorded sessions with avg / max / min FPS, 1% low, 5% low, smoothness score, jank count, peak temperature, per-second graph, CSV export and share |
| **Tools tab** | Device info, screen test (colour patches + touch trail), top-process monitor, thermal sensor list, battery/power detail, shell console for running commands through available privileged paths |
| **Settings tab** | Connection/status for available shell paths, permission request actions where applicable, banking app protection, sampling interval, smoothness target, theme control |
| **Extras** | Quick settings tile, foreground app detection, auto-hide overlay inside banking apps, per-session CSV/JSON storage |

Data sources: `dumpsys SurfaceFlinger --latency` (true presented-frame timestamps,
so the graph is frame accurate), `dumpsys gfxinfo` as a fallback, `dumpsys battery`,
`dumpsys thermalservice`, `/proc/stat`, `/proc/meminfo`, `/sys` CPU and GPU clocks.

---

## Architecture

FrameScope uses multiple paths for privileged/debug-related telemetry, in order of preference:

- **Shizuku UserService (preferred):** Primary path when Shizuku is running and permission is granted. Commands run in an isolated UserService with verified readiness, per-command execution/cancellation, and lifecycle-aware state (permission, binder, service connection, and command verification tracked separately). Access is temporary while Shizuku is active.
- **Local ADB bridge on `127.0.0.1` (optional fallback):** When configured/enabled, FrameScope may use a local ADB connection to a bridge on the device/localhost for shell-style reads where appropriate. This is optional and may require user setup (for example wireless debugging/ADB pairing flows depending on device/ROM). Availability varies by device and configuration.
- **Token-authenticated loopback daemon:** A local loopback service used for internal communication between app components/daemons, protected by a token so only authorized local clients can connect. It is not a general privilege-escalation mechanism and does not replace Shizuku/ADB paths for privileged reads.

Notes: Android permission grants and privileged/shell access are different. Stopping Shizuku removes Shizuku-based shell access until it is started again.

---

## Setup

1. Install and start [Shizuku](https://shizuku.rikka.app/) using its official guide for your device and Android version (recommended path).
2. Open FrameScope and grant Shizuku permission in **Settings** when prompted.
3. If you use the optional local ADB bridge path, follow the in-app/setup guidance for your device (availability depends on ROM and settings). Otherwise you can use Shizuku only.
4. Wait for the preferred path to connect and verify. A prior successful setup may be remembered, but privileged access is not available when required services (e.g. Shizuku) are stopped.

### Troubleshooting

If privileged features are unavailable, check that Shizuku is running (if used), grant permissions where prompted, and use **Settings → Check status** (wording may vary). FrameScope reports connection/verification state separately for available paths. Restarting required services restores access where applicable; it does not replace Android permission decisions.

---

## Banking App Compatibility

Some banking and security apps check devices for signs of tampering or risky configuration. FrameScope is designed to avoid common red flags:

- No root, no Magisk, no KernelSU, no APatch
- No AccessibilityService and no DeviceAdminReceiver
- No hooking or TLS interception
- Uses standard platform shell access patterns through available paths (Shizuku and/or an optional local ADB bridge) when configured—not a system exploit
- The floating overlay hides itself automatically when a banking, payment, or security app is in the foreground (pre-populated list plus detection of installed banking-like apps)

Note: enabling developer/debugging features (including wireless debugging or related ADB settings) may still be flagged by some banking or security apps regardless of this app’s behavior.

---

## Building

Requirements: JDK 17, Android SDK with platform 35 and build-tools 35.0.0.

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

Run unit tests with `./gradlew testDebugUnitTest`.

---

## Project Layout

```
app/src/main/
├── aidl/com/framescope/monitor/shell/   IShizukuService.aidl interface
├── java/com/framescope/monitor/
│   ├── core/          settings, models, banking app protection
│   ├── shell/         Shizuku UserService implementation, runner, commands, parsers
│   ├── metrics/       FPS sampler, system sampler, session store, engine
│   ├── overlay/       foreground overlay service and overlay widgets
│   ├── recorder/      screen recorder service
│   └── ui/            Compose screens (Monitor, Overlay, Sessions, Tools, Settings)
```

## License

MIT.
