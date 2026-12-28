# SwipeCast Pro Studio + OmniPad Pro

Wireless Phone ↔ Windows PC File Transfer, Built-in Bento Image Lightbox, 60 FPS Live Mirror, PC Mouse/Keyboard Trackpad, and Universal Game Controller.

## Deploy to Vercel (1 Click)

This repository includes a static Bento Glassmorphic download portal ([`index.html`](index.html)) and [`vercel.json`](vercel.json) so Vercel serves downloadable installers directly with no build step:

- `SwipeCastPro_Setup.exe` — 1-Click Windows 10/11 installer (bundles SwipeCast Pro Studio + OmniPad Pro Bridge)
- `SwipeCastPro_PC.zip` — Portable Windows bundle
- `apk/SwipeCast.apk` — Android app (v2.6)
- `apk/OmniPadPro.apk` — Universal PC Gamepad APK

[![Deploy with Vercel](https://vercel.com/button)](https://vercel.com/new/clone?repository-url=https%3A%2F%2Fgithub.com%2FMadhusudansutradhar99%2Fswipe-cast-)

### Vercel Settings
- **Framework Preset:** `Other`
- **Build Command:** *(leave empty / none)*
- **Output Directory:** `.` (root)

## Run From Source (Windows)

```bash
pip install PySide6 aiohttp qrcode pillow psutil
python desktop_app.py
```

## Features
- **Starship Portal Swipe Cast:** Drag cards up to launch photos, videos, and large files between Mobile and PC with matte-black Starship lift-off graphics.
- **Built-in Image Lightbox Viewer:** Opens received images inside SwipeCast with zoom, rotate, Edge, Paint, and folder actions even if Windows Store Photos fails.
- **Auto-Connect & Reverse Bridge:** Works on Mobile Hotspot and Wi-Fi via WebSocket (`:8899`), UDP Beacon (`:8898`), and outbound Phone Host bridge (`:8787` / `:8788`).
