# Agy Accessibility Bridge

A lightweight, ultra-fast Android Accessibility Service bridge that exposes a local loopback HTTP API (`http://127.0.0.1:17321`) so **Antigravity** (or local scripts) can read live screen UI elements and perform taps, text input, scrolling, and navigation in milliseconds — without slow `uiautomator` dumps or repeated screenshot round-trips.

## Installation & Setup
1. Download `agy-accessibility-bridge-v1.0.0.apk` from **GitHub Releases** and install it on your Android device.
2. Open **Agy Bridge** and tap **1. Enable Accessibility Service** -> **Downloaded / Installed apps** -> turn ON **Agy Accessibility Bridge**.
3. (Recommended) Tap **2. Disable Battery Optimization** so Android does not kill the service in the background.
4. Tap **3. Test Bridge** to verify `http://127.0.0.1:17321` responds immediately.

## Local HTTP API (`127.0.0.1:17321`)

All endpoints return JSON and bind strictly to `127.0.0.1` (loopback only).

| Endpoint | Method | Description |
| :--- | :--- | :--- |
| `/health` | `GET` | Service status, active package, window count, display size |
| `/screen` | `GET` | Live UI tree elements with `text`, `desc`, `hint`, `rid`, `bounds`, and `(cx, cy)` center coordinates (`?full=1` for all nodes, `?pkg=...` to filter) |
| `/tap` | `GET/POST` | Tap by `{"text":"..."}`, `{"desc":"..."}`, `{"rid":"..."}`, or `{"x":500,"y":800}` |
| `/type` | `GET/POST` | Focus & set text via `ACTION_SET_TEXT`: `{"text":"hello","send":true}` |
| `/scroll` | `GET/POST` | Swipe/scroll: `{"direction":"down\|up\|left\|right"}` or custom `x1,y1,x2,y2,duration` |
| `/global` | `GET/POST` | System actions: `{"action":"back\|home\|recents\|notifications\|quick_settings\|screenshot"}` |
| `/open` | `GET/POST` | Launch app or deep link: `{"package":"org.telegram.messenger"}` or `{"uri":"tg://resolve?domain=..."}` |
| `/batch` | `POST` | Execute multiple steps (`open`, `sleep`, `tap`, `type`, `scroll`, `global`) in a single HTTP request |

## Example Usage from Antigravity
```bash
# 1. Read live screen buttons & coordinates (~10-30ms)
curl -s http://127.0.0.1:17321/screen

# 2. Tap a button by visible text
curl -s -X POST http://127.0.0.1:17321/tap -d '{"text":"Hermes Agent"}'

# 3. Type a message and tap Send
curl -s -X POST http://127.0.0.1:17321/type -d '{"text":"hello","send":true}'

# 4. Run an entire workflow in one call
curl -s -X POST http://127.0.0.1:17321/batch -d '{
  "steps": [
    {"action": "open", "package": "org.telegram.messenger"},
    {"action": "sleep", "ms": 600},
    {"action": "tap", "text": "Hermes Agent"},
    {"action": "sleep", "ms": 400},
    {"action": "type", "text": "hello", "send": true}
  ]
}'
```

## Build from Source (on Android ARM64 or Linux)
Requires `openjdk-17`, `aapt2`, `d8`, `apksigner`, and `android-34/android.jar`:
```bash
chmod +x build.sh
./build.sh
```
