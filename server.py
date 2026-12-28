"""Async HTTP + WebSocket server + UDP auto-discovery for SwipeCast Pro."""

from __future__ import annotations

import asyncio
import base64
import ctypes
import json
import os
import re
import socket
import struct
import subprocess
import sys
import threading
import time
import uuid
import zlib
from pathlib import Path
from typing import Any, Callable
from urllib.parse import quote

import aiohttp
from aiohttp import WSMsgType, web
from PIL import Image, ImageDraw, ImageGrab

BASE_DIR = Path(__file__).resolve().parent
STATIC_DIR = BASE_DIR / "static"
APK_PATH = BASE_DIR / "apk" / "SwipeCast.apk"
CONTROLLER_APK_PATH = BASE_DIR / "apk" / "OmniPadPro.apk"
CONTROLLER_APK_FALLBACK = BASE_DIR.parent / "omnipad-pro" / "apk" / "OmniPadPro.apk"


def get_lan_ip() -> str:
    """Return the local Wi-Fi/LAN IPv4 address reachable by phones on the same network."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                return ip
    except Exception:
        pass
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip.startswith(("192.168.", "10.", "172.")):
                return ip
    except Exception:
        pass
    return "127.0.0.1"


def get_mac_address(lan_ip: str = "") -> str:
    """Return active LAN adapter MAC address formatted as AA:BB:CC:DD:EE:FF for Wake-on-LAN."""
    if sys.platform == "win32" and lan_ip and not lan_ip.startswith("127."):
        try:
            ip_bytes = socket.inet_aton(lan_ip)
            mac_buf = (ctypes.c_ubyte * 6)()
            mac_len = ctypes.c_ulong(6)
            rc = ctypes.windll.iphlpapi.SendARP(
                int.from_bytes(ip_bytes, "little"), 0, mac_buf, ctypes.byref(mac_len)
            )
            if rc == 0 and mac_len.value == 6:
                return ":".join(f"{b:02X}" for b in mac_buf[:6])
        except Exception:
            pass
    node = uuid.getnode()
    hex_str = f"{node:012X}"
    return ":".join(hex_str[i : i + 2] for i in range(0, 12, 2))


def default_save_dir() -> Path:
    d = Path.home() / "Pictures" / "SwipeCast"
    d.mkdir(parents=True, exist_ok=True)
    return d


def get_current_desktop_name() -> str:
    """Return the active Win32 thread desktop name (e.g. 'Default') for single-instance matching."""
    if sys.platform != "win32":
        return "default"
    try:
        u32 = ctypes.windll.user32
        k32 = ctypes.windll.kernel32
        hd = u32.GetThreadDesktop(k32.GetCurrentThreadId())
        buf = ctypes.create_unicode_buffer(128)
        ln = ctypes.c_uint32(0)
        if u32.GetUserObjectInformationW(hd, 2, buf, ctypes.sizeof(buf), ctypes.byref(ln)):
            return buf.value or "Default"
    except Exception:
        pass
    return "Default"


class SwipeCastServer:
    """Manages HTTP, WebSocket beaming, APK serving, and UDP LAN discovery."""

    def __init__(
        self,
        save_dir: Path | None = None,
        on_item_received: Callable[[dict[str, Any]], None] | None = None,
        on_clients_changed: Callable[[int], None] | None = None,
        on_quit_requested: Callable[[], None] | None = None,
        on_show_requested: Callable[[], None] | None = None,
        is_window_visible: Callable[[], bool] | None = None,
    ) -> None:
        self.save_dir = save_dir or default_save_dir()
        self.save_dir.mkdir(parents=True, exist_ok=True)
        self.auto_save = True
        self.on_item_received = on_item_received
        self.on_clients_changed = on_clients_changed
        self.on_quit_requested = on_quit_requested
        self.on_show_requested = on_show_requested
        self.is_window_visible = is_window_visible

        self._ws_clients: set[web.WebSocketResponse] = set()
        self._ws_client_cids: dict[web.WebSocketResponse, str] = {}
        self._loop: asyncio.AbstractEventLoop | None = None
        self._runner: web.AppRunner | None = None
        self._udp_task: asyncio.Task[None] | None = None
        self._udp_mouse_transport: asyncio.DatagramTransport | None = None
        self._pc_screen_watchers: set[web.WebSocketResponse] = set()
        self._pc_screen_task: asyncio.Task[None] | None = None
        self._pc_screen_hd: bool = False
        self._pc_screen_diag: dict[str, Any] = {"frames_sent": 0, "iters": 0, "last_err": "", "gdi_err": ""}
        self._turbo_uploads: dict[str, dict[str, Any]] = {}
        self._pc_shared_files: dict[str, Path] = {}
        self._rev_connected: bool = False
        self._rev_writer: asyncio.StreamWriter | None = None
        self._rev_screen_on: bool = False
        self._rev_screen_hd: bool = False
        self._rev_screen_task: asyncio.Task[None] | None = None
        self._auto_pair_task: asyncio.Task[None] | None = None
        self.phone_ip: str = ""
        self.port: int = 8899
        self.lan_ip: str = get_lan_ip()
        self.mac_address: str = get_mac_address(self.lan_ip)

    def _notify_clients(self) -> None:
        if self.on_clients_changed:
            count = len(self._ws_clients) + (1 if self._rev_connected else 0)
            self.on_clients_changed(count)

    def set_save_dir(self, path: str | Path) -> None:
        p = Path(path)
        p.mkdir(parents=True, exist_ok=True)
        self.save_dir = p

    @property
    def mobile_url(self) -> str:
        return f"http://{self.lan_ip}:{self.port}"

    @property
    def apk_url(self) -> str:
        return f"http://{self.lan_ip}:{self.port}/install"

    @property
    def has_apk(self) -> bool:
        return APK_PATH.is_file()

    @property
    def controller_apk_file(self) -> Path | None:
        if CONTROLLER_APK_PATH.is_file():
            return CONTROLLER_APK_PATH
        if CONTROLLER_APK_FALLBACK.is_file():
            return CONTROLLER_APK_FALLBACK
        return None

    @property
    def has_controller_apk(self) -> bool:
        return self.controller_apk_file is not None

    @property
    def controller_apk_url(self) -> str:
        return f"http://{self.lan_ip}:{self.port}/controller-install"

    @property
    def phone_pc_setup_url(self) -> str:
        """Best Phone-hosted /pc-install URL (works even when PC firewall or Hotspot AP isolation blocks :8899)."""
        if self.phone_ip:
            return f"http://{self.phone_ip}:8787/pc-install"
        cands = self._get_gateway_candidates(self.lan_ip)
        ip = cands[0] if cands else "192.168.43.1"
        return f"http://{ip}:8787/pc-install"

    def _start_omnipad_if_needed(self) -> None:
        """Auto-start OmniPad Pro PC Bridge alongside SwipeCast if port 50505 is not already listening."""
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
                s.settimeout(0.3)
                if s.connect_ex(("127.0.0.1", 50505)) == 0:
                    return
            omni_dir = BASE_DIR.parent / "omnipad-pro" / "pc-bridge"
            omni_script = omni_dir / "omnipad_server.py"
            if omni_script.is_file():
                import sys as _sys
                py_exe = Path(_sys.executable)
                pyw = py_exe.with_name("pythonw.exe")
                exe = str(pyw if pyw.is_file() else py_exe)
                subprocess.Popen([exe, str(omni_script), "--headless"], creationflags=0x08000000)
        except Exception:
            pass

    async def _handle_omnipad_health(self, request: web.Request) -> web.Response:
        return web.json_response({
            "ok": True,
            "app": "OmniPadPro",
            "pc": socket.gethostname(),
            "ip": self.lan_ip,
            "port": 50505,
            "otaPort": 50507,
        })

    async def _handle_index(self, request: web.Request) -> web.Response:
        html_path = STATIC_DIR / "mobile.html"
        return web.Response(text=html_path.read_text(encoding="utf-8"), content_type="text/html")

    async def _handle_install_page(self, request: web.Request) -> web.Response:
        has_apk = self.has_apk
        size_mb = f"{APK_PATH.stat().st_size / (1024 * 1024):.1f} MB" if has_apk else ""
        apk_btn = (
            f'<a class="btn btn-green" href="/SwipeCast.apk" download="SwipeCast.apk">📲 Download SwipeCast.apk ({size_mb})</a>'
            if has_apk
            else '<div class="note">APK not built yet — use Web Swipe below!</div>'
        )
        html = f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1.0">
<title>Install SwipeCast Pro</title>
<style>
  body{{margin:0;min-height:100dvh;background:radial-gradient(circle at top,#132245,#060a12 65%);color:#eef2ff;font-family:system-ui,sans-serif;display:grid;place-items:center;padding:20px}}
  .card{{max-width:420px;width:100%;background:#10182b;border:1px solid #283a61;border-radius:20px;padding:26px 22px;text-align:center;box-shadow:0 20px 50px rgba(0,0,0,.55)}}
  h1{{margin:0 0 6px;font-size:1.5rem}} p{{color:#94a3b8;font-size:.92rem;line-height:1.5;margin:0 0 20px}}
  .btn{{display:block;text-decoration:none;padding:14px 16px;border-radius:12px;font-weight:800;font-size:1rem;margin-bottom:12px;color:#fff}}
  .btn-green{{background:linear-gradient(135deg,#059669,#10b981);box-shadow:0 8px 24px rgba(16,185,129,.3)}}
  .btn-blue{{background:linear-gradient(135deg,#2563eb,#06b6d4)}}
  .note{{color:#fbbf24;margin-bottom:14px;font-size:.9rem}}
  .steps{{text-align:left;background:#0a101d;border:1px solid #223254;border-radius:12px;padding:12px 14px;font-size:.82rem;color:#cbd5e1;line-height:1.55}}
</style>
</head>
<body>
  <div class="card">
    <h1>⚡ SwipeCast Pro</h1>
    <p>Connected to PC: <strong>{self.lan_ip}:{self.port}</strong></p>
    {apk_btn}
    {"<a class='btn btn-green' href='/OmniPadPro.apk' download='OmniPadPro.apk'>🎮 Download OmniPadPro.apk (PC Game Controller)</a>" if self.has_controller_apk else ""}
    <a class="btn btn-blue" href="/SwipeCastZero.cmd" download="SwipeCastZero.cmd">⚡ Download SwipeCastZero.cmd (Single File — No Zip)</a>
    <a class="btn btn-blue" href="/">⚡ Open Instant Web Swipe</a>
    <div class="steps">
      <strong>Android APK Install Tips:</strong><br>
      1. Download tap karke <strong>Open</strong> karein.<br>
      2. Agar Chrome pooche toh <strong>Allow from this source</strong> ON karein.<br>
      3. App kholte hi PC automatically connect ho jayega (ya QR scan karein)!
    </div>
  </div>
</body>
</html>"""
        return web.Response(
            text=html,
            content_type="text/html",
            headers={"Access-Control-Allow-Origin": "*"},
        )

    async def _handle_apk(self, request: web.Request) -> web.StreamResponse:
        if not APK_PATH.is_file():
            return web.Response(status=404, text="SwipeCast.apk not found.")
        return web.FileResponse(
            APK_PATH,
            headers={
                "Content-Type": "application/vnd.android.package-archive",
                "Content-Disposition": 'attachment; filename="SwipeCast.apk"',
                "Access-Control-Allow-Origin": "*",
            },
        )

    async def _handle_controller_install_page(self, request: web.Request) -> web.Response:
        apk_file = self.controller_apk_file
        has_ctrl = apk_file is not None
        size_kb = f"{apk_file.stat().st_size / 1024:.0f} KB" if has_ctrl else ""
        ctrl_btn = (
            f'<a class="btn btn-green" href="/OmniPadPro.apk" download="OmniPadPro.apk">🎮 Download OmniPadPro.apk ({size_kb})</a>'
            if has_ctrl
            else '<div class="note">OmniPadPro.apk not found on PC!</div>'
        )
        html = f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1.0">
<title>Install OmniPad Pro Controller</title>
<style>
  body{{margin:0;min-height:100dvh;background:radial-gradient(circle at top,#132245,#060a12 65%);color:#eef2ff;font-family:system-ui,sans-serif;display:grid;place-items:center;padding:20px}}
  .card{{max-width:420px;width:100%;background:#10182b;border:1px solid #283a61;border-radius:20px;padding:26px 22px;text-align:center;box-shadow:0 20px 50px rgba(0,0,0,.55)}}
  h1{{margin:0 0 6px;font-size:1.5rem;color:#38bdf8}} p{{color:#94a3b8;font-size:.92rem;line-height:1.5;margin:0 0 20px}}
  .btn{{display:block;text-decoration:none;padding:15px 16px;border-radius:12px;font-weight:800;font-size:1rem;margin-bottom:14px;color:#fff}}
  .btn-green{{background:linear-gradient(135deg,#059669,#10b981);box-shadow:0 8px 24px rgba(16,185,129,.35)}}
  .note{{color:#fbbf24;margin-bottom:14px;font-size:.9rem}}
  .steps{{text-align:left;background:#0a101d;border:1px solid #223254;border-radius:12px;padding:12px 14px;font-size:.84rem;color:#cbd5e1;line-height:1.6}}
</style>
</head>
<body>
  <div class="card">
    <h1>🎮 OmniPad Pro</h1>
    <p>Universal PC Game Controller • GTA V • Battlegrounds • Flight Sim • Any New Game<br>PC: <strong>{self.lan_ip}</strong></p>
    {ctrl_btn}
    <div class="steps">
      <strong>Install &amp; Play Steps:</strong><br>
      1. Upar <strong>Download OmniPadPro.apk</strong> tap karke install karein.<br>
      2. PC par <strong>Start_OmniPad_PC.bat</strong> run karein.<br>
      3. Phone aur PC same Wi-Fi/Hotspot par rakhein — app mein PC automatically aa jayega!
    </div>
  </div>
</body>
</html>"""
        return web.Response(
            text=html,
            content_type="text/html",
            headers={"Access-Control-Allow-Origin": "*"},
        )

    async def _handle_controller_apk(self, request: web.Request) -> web.StreamResponse:
        apk_file = self.controller_apk_file
        if apk_file is None:
            return web.Response(status=404, text="OmniPadPro.apk not found.")
        return web.FileResponse(
            apk_file,
            headers={
                "Content-Type": "application/vnd.android.package-archive",
                "Content-Disposition": 'attachment; filename="OmniPadPro.apk"',
            },
        )

    @staticmethod
    def _read_apk_version() -> tuple[int, str]:
        """Read current Android versionCode/versionName from build.gradle for in-app updates."""
        vc, vn = 1, "1.0"
        gradle_path = BASE_DIR / "android-app" / "app" / "build.gradle"
        try:
            txt = gradle_path.read_text(encoding="utf-8", errors="ignore")
            m_vc = re.search(r"\bversionCode\s+(\d+)", txt)
            m_vn = re.search(r'\bversionName\s+"([^"]+)"', txt)
            if m_vc:
                vc = int(m_vc.group(1))
            if m_vn:
                vn = m_vn.group(1)
        except Exception:
            pass
        return vc, vn

    async def _handle_apk_info(self, request: web.Request) -> web.Response:
        """Expose latest APK version metadata so the mobile app offers 1-tap self-updates."""
        avail = APK_PATH.is_file()
        vc, vn = self._read_apk_version()
        st = APK_PATH.stat() if avail else None
        self.lan_ip = get_lan_ip()
        return web.json_response(
            {
                "available": avail,
                "version_code": vc,
                "version_name": vn,
                "size": st.st_size if st else 0,
                "mtime": int(st.st_mtime) if st else 0,
                "url": f"http://{self.lan_ip}:{self.port}/SwipeCast.apk",
            },
            headers={"Access-Control-Allow-Origin": "*"},
        )

    async def _handle_zero_zip(self, request: web.Request) -> web.StreamResponse:
        p = BASE_DIR / "SwipeCastZero.zip"
        if not p.is_file():
            return web.Response(status=404, text="SwipeCastZero.zip not found.")
        return web.FileResponse(
            p,
            headers={
                "Content-Type": "application/zip",
                "Content-Disposition": 'attachment; filename="SwipeCastZero.zip"',
            },
        )

    async def _handle_zero_cmd(self, request: web.Request) -> web.StreamResponse:
        p = BASE_DIR / "SwipeCastZero.cmd"
        if not p.is_file():
            return web.Response(status=404, text="SwipeCastZero.cmd not found.")
        return web.FileResponse(
            p,
            headers={
                "Content-Type": "application/octet-stream",
                "Content-Disposition": 'attachment; filename="SwipeCastZero.cmd"',
            },
        )

    async def _handle_pc_zip(self, request: web.Request) -> web.StreamResponse:
        p = BASE_DIR / "SwipeCastPro_PC.zip"
        if not p.is_file():
            return web.Response(status=404, text="SwipeCastPro_PC.zip not found.")
        return web.FileResponse(
            p,
            headers={
                "Content-Type": "application/zip",
                "Content-Disposition": 'attachment; filename="SwipeCastPro_PC.zip"',
                "Access-Control-Allow-Origin": "*",
            },
        )

    async def _handle_pc_setup_exe(self, request: web.Request) -> web.StreamResponse:
        p = BASE_DIR / "SwipeCastPro_Setup.exe"
        if not p.is_file():
            return web.Response(status=404, text="SwipeCastPro_Setup.exe not found.")
        return web.FileResponse(
            p,
            headers={
                "Content-Type": "application/octet-stream",
                "Content-Disposition": 'attachment; filename="SwipeCastPro_Setup.exe"',
                "Access-Control-Allow-Origin": "*",
            },
        )

    async def _handle_pc_setup_page(self, request: web.Request) -> web.Response:
        html = f"""<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>
<meta name='viewport' content='width=device-width,initial-scale=1'>
<title>Install SwipeCast Pro on This PC</title>
<style>body{{margin:0;min-height:100vh;background:radial-gradient(ellipse at 25% 15%,rgba(217,119,6,.22),transparent 52%),radial-gradient(ellipse at 85% 80%,rgba(56,189,248,.16),transparent 55%),#0c0d12;color:#f1f5f9;font-family:Segoe UI,system-ui,sans-serif;display:grid;place-items:center;padding:24px}}
.card{{max-width:520px;width:100%;background:rgba(24,26,35,.88);border:1px solid rgba(255,255,255,.16);border-radius:24px;padding:30px;text-align:center;box-shadow:0 24px 70px rgba(0,0,0,.65);backdrop-filter:blur(16px)}}
h1{{margin:0 0 8px;font-size:1.55rem;color:#f8fafc}}.sub{{color:#94a3b8;line-height:1.55;margin:0 0 22px;font-size:.95rem}}
.btn{{display:block;text-decoration:none;padding:16px 20px;border-radius:999px;font-weight:700;color:#fff;background:linear-gradient(135deg,#f59e0b,#d97706);border:1px solid rgba(255,255,255,.28);box-shadow:0 10px 30px rgba(245,158,11,.35);margin:14px 0}}
.alt{{display:inline-block;margin-top:8px;color:#7dd3fc;text-decoration:none;font-size:.85rem}}
.badge{{display:inline-block;padding:6px 14px;border-radius:999px;background:rgba(16,185,129,.15);border:1px solid rgba(110,231,183,.35);color:#6ee7b7;font-size:.82rem;font-weight:600;margin-bottom:14px}}</style></head>
<body><div class='card'><div class='badge'>Auto-Downloading Installer...</div>
<h1>SwipeCast Pro + OmniPad Pro</h1>
<p class='sub'>Your 1-click installer <b>SwipeCastPro_Setup.exe</b> is downloading automatically. Just click <b>Open file</b> in your browser bar — no ZIP extraction or manual scripts needed!</p>
<a id='autoDl' class='btn' href='/SwipeCastPro_Setup.exe' download='SwipeCastPro_Setup.exe'>Download &amp; Install SwipeCast Pro (.exe)</a>
<a class='alt' href='/SwipeCastPro_PC.zip' download='SwipeCastPro_PC.zip'>Portable ZIP Fallback</a>
</div><script>setTimeout(function(){{try{{document.getElementById('autoDl').click();}}catch(e){{}}}},350);</script></body></html>"""
        return web.Response(
            text=html,
            content_type="text/html",
            headers={"Access-Control-Allow-Origin": "*"},
        )

    async def _handle_quit_local(self, request: web.Request) -> web.Response:
        """Allow a newly launched visible Desktop window to replace a hidden local instance cleanly."""
        if request.remote not in ("127.0.0.1", "::1"):
            return web.Response(status=403, text="Forbidden")
        if self.on_quit_requested:
            self.on_quit_requested()
        elif self._loop:
            self._loop.call_later(0.05, self._loop.stop)
        return web.json_response({"ok": True})

    async def _handle_show_local(self, request: web.Request) -> web.Response:
        """Restore the hidden/tray Desktop window forward without dropping phone connections."""
        if request.remote not in ("127.0.0.1", "::1"):
            return web.Response(status=403, text="Forbidden")
        if self.on_show_requested:
            self.on_show_requested()
            return web.json_response({"ok": True})
        return web.json_response({"ok": False}, status=404)

    async def _handle_health(self, request: web.Request) -> web.Response:
        vis = None
        if self.is_window_visible:
            try:
                vis = bool(self.is_window_visible())
            except Exception:
                vis = None
        return web.json_response(
            {
                "ok": True,
                "clients": len(self._ws_clients),
                "host": socket.gethostname(),
                "mac": self.mac_address,
                "desktop": get_current_desktop_name(),
                "window_visible": vis,
                "pc_screen": self._pc_screen_diag,
            }
        )

    @staticmethod
    def _tune_tcp_socket(request: web.Request) -> None:
        """Disable Nagle buffering and expand send/receive buffers for zero-lag frames and fast transfers."""
        try:
            sock = request.transport.get_extra_info("socket") if request.transport else None
            if sock is not None:
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 * 1024 * 1024)
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4 * 1024 * 1024)
        except Exception:
            pass

    def register_pc_file(self, path: Path) -> dict[str, Any]:
        """Register a PC file so phones can pull it via multi-stream HTTP Range requests."""
        token = uuid.uuid4().hex[:14]
        self._pc_shared_files[token] = path
        self.lan_ip = get_lan_ip()
        size = path.stat().st_size if path.exists() else 0
        return {
            "kind": "pc_file",
            "token": token,
            "url": f"http://{self.lan_ip}:{self.port}/api/pc_file/{token}",
            "filename": path.name,
            "size": size,
        }

    async def _handle_pc_file_download(self, request: web.Request) -> web.StreamResponse:
        """High-speed zero-copy 4MB chunked file endpoint supporting 2-3+ GB files & HTTP Range."""
        self._tune_tcp_socket(request)
        token = request.match_info.get("token", "")
        path = self._pc_shared_files.get(token)
        if not path or not path.is_file():
            return web.Response(status=404, text="File not found")

        ascii_name = path.name.encode("ascii", "ignore").decode("ascii").replace('"', "") or "file.bin"
        disp = f"attachment; filename=\"{ascii_name}\"; filename*=UTF-8''{quote(path.name)}"
        return web.FileResponse(
            path,
            chunk_size=4 * 1024 * 1024,
            headers={
                "Content-Type": "application/octet-stream",
                "Content-Disposition": disp,
                "Cache-Control": "no-store",
            },
        )

    async def _handle_ws(self, request: web.Request) -> web.WebSocketResponse:
        self._tune_tcp_socket(request)
        ws = web.WebSocketResponse(max_msg_size=128 * 1024 * 1024)
        await ws.prepare(request)
        cid = request.query.get("cid", "").strip()
        if request.remote and not request.remote.startswith(("127.", "::1")):
            self.phone_ip = request.remote
        if cid:
            stale = [old for old, old_cid in list(self._ws_client_cids.items()) if old_cid == cid and old is not ws]
            for old in stale:
                self._ws_clients.discard(old)
                self._ws_client_cids.pop(old, None)
                self._pc_screen_watchers.discard(old)
                try:
                    await old.close()
                except Exception:
                    pass
        self._ws_clients.add(ws)
        if cid:
            self._ws_client_cids[ws] = cid
        self._notify_clients()

        try:
            async for msg in ws:
                if msg.type == WSMsgType.TEXT:
                    try:
                        payload = json.loads(msg.data)
                        await self._process_incoming(payload, ws)
                    except Exception as exc:
                        await ws.send_json({"type": "error", "error": str(exc)})
                elif msg.type == WSMsgType.BINARY:
                    # Fast raw JPEG binary frames for 20+ FPS live screen/camera cast
                    item = {
                        "id": uuid.uuid4().hex[:10],
                        "kind": "camera_frame",
                        "filename": "live_screen.jpg",
                        "timestamp": int(time.time()),
                        "bytes": bytes(msg.data),
                        "size": len(msg.data),
                    }
                    if self.on_item_received:
                        self.on_item_received(item)
                elif msg.type == WSMsgType.ERROR:
                    break
        finally:
            self._ws_clients.discard(ws)
            self._ws_client_cids.pop(ws, None)
            self._pc_screen_watchers.discard(ws)
            self._notify_clients()
        return ws

    def _finalize_image_file(self, out_path: Path, raw_bytes: bytes | None = None) -> tuple[Path, bytes]:
        """Verify/repair received image files so Qt & Windows Photos always open them cleanly."""
        if raw_bytes is None:
            raw_bytes = out_path.read_bytes()
        data = raw_bytes
        final_path = out_path
        ext = out_path.suffix.lower()

        # Detect real image format via magic bytes or Pillow and normalize unsupported/extensionless formats
        try:
            from io import BytesIO
            with Image.open(BytesIO(data)) as pil_img:
                fmt = (pil_img.format or "").upper()
                valid_qt_exts = {"JPEG": ".jpg", "JPG": ".jpg", "PNG": ".png", "GIF": ".gif", "BMP": ".bmp"}
                if fmt in valid_qt_exts:
                    target_ext = valid_qt_exts[fmt]
                    if ext not in (".jpg", ".jpeg", ".png", ".gif", ".bmp"):
                        final_path = out_path.with_suffix(target_ext)
                        out_path.rename(final_path)
                else:
                    # Convert WEBP / HEIF / TIFF / MPO / etc. to universal PNG so Windows Photos & Qt always open it
                    rgb = pil_img.convert("RGBA" if "A" in pil_img.mode else "RGB")
                    buf = BytesIO()
                    rgb.save(buf, format="PNG")
                    data = buf.getvalue()
                    final_path = out_path.with_suffix(".png")
                    final_path.write_bytes(data)
                    if final_path != out_path and out_path.exists():
                        try:
                            out_path.unlink()
                        except Exception:
                            pass
        except Exception:
            if not ext and data[:3] == b"\xff\xd8\xff":
                final_path = out_path.with_suffix(".jpg")
                out_path.rename(final_path)
            elif not ext and data[:8] == b"\x89PNG\r\n\x1a\n":
                final_path = out_path.with_suffix(".png")
                out_path.rename(final_path)
        return final_path, data

    async def _handle_upload_http(self, request: web.Request) -> web.Response:
        data = await request.json()
        item = await self._process_incoming(data, None)
        return web.json_response({"ok": True, "id": item["id"]})

    async def _handle_stream_upload(self, request: web.Request) -> web.Response:
        """High-throughput streaming upload for videos and large files of any size."""
        self._tune_tcp_socket(request)
        raw_name = request.headers.get("X-Filename") or f"video_{int(time.time())}.mp4"
        kind = request.headers.get("X-Kind") or "video"
        total_size = int(request.headers.get("X-File-Size") or 0)
        safe_name = Path(raw_name).name or f"cast_{int(time.time())}.bin"
        ts = int(time.time())
        item_id = uuid.uuid4().hex[:10]
        out_path = self.save_dir / f"{ts}_{safe_name}"

        received = 0
        t0 = time.monotonic()
        last_notify = 0.0
        with out_path.open("wb", buffering=2 * 1024 * 1024) as fh:
            async for chunk in request.content.iter_chunked(1024 * 1024):
                fh.write(chunk)
                received += len(chunk)
                now = time.monotonic()
                if self.on_item_received and (now - last_notify >= 0.25):
                    last_notify = now
                    elapsed = max(0.05, now - t0)
                    mbps = (received / (1024 * 1024)) / elapsed
                    self.on_item_received(
                        {
                            "id": item_id,
                            "kind": "transfer_progress",
                            "filename": safe_name,
                            "received": received,
                            "total": total_size,
                            "speed_mbps": mbps,
                        }
                    )

        item: dict[str, Any] = {
            "id": item_id,
            "kind": kind,
            "filename": safe_name,
            "timestamp": ts,
            "size": received,
            "saved_path": str(out_path),
        }
        if kind == "image" and received <= 35 * 1024 * 1024:
            final_path, img_bytes = await asyncio.to_thread(self._finalize_image_file, out_path, None)
            item["saved_path"] = str(final_path)
            item["filename"] = final_path.name
            item["bytes"] = img_bytes
            item["size"] = len(img_bytes)
        if self.on_item_received:
            self.on_item_received(item)
        return web.json_response({"ok": True, "id": item_id, "size": received})

    async def _handle_turbo_init(self, request: web.Request) -> web.Response:
        """Initialize a 4-stream parallel range upload for max Wi-Fi saturation on huge files."""
        data = await request.json()
        raw_name = str(data.get("filename") or f"file_{int(time.time())}.bin")
        kind = str(data.get("kind") or "file")
        total_size = max(0, int(data.get("size") or 0))
        safe_name = Path(raw_name).name or f"cast_{int(time.time())}.bin"
        ts = int(time.time())
        upload_id = uuid.uuid4().hex[:12]
        out_path = self.save_dir / f"{ts}_{safe_name}"

        with out_path.open("wb") as fh:
            if total_size > 0:
                fh.truncate(total_size)

        fh_rw = out_path.open("r+b", buffering=0)
        self._turbo_uploads[upload_id] = {
            "id": upload_id,
            "kind": kind,
            "filename": safe_name,
            "timestamp": ts,
            "total": total_size,
            "received": 0,
            "t0": time.monotonic(),
            "last_notify": 0.0,
            "path": out_path,
            "fh": fh_rw,
            "lock": threading.Lock(),
        }
        return web.json_response({"ok": True, "upload_id": upload_id})

    async def _handle_turbo_part(self, request: web.Request) -> web.Response:
        """Write an arbitrary byte slice concurrently at its exact file offset."""
        self._tune_tcp_socket(request)
        upload_id = request.headers.get("X-Upload-Id", "")
        meta = self._turbo_uploads.get(upload_id)
        if not meta:
            return web.json_response({"ok": False, "error": "Unknown upload_id"}, status=404)

        offset = max(0, int(request.headers.get("X-Offset") or 0))
        out_path: Path = meta["path"]
        fh_rw = meta.get("fh")
        write_lock: threading.Lock = meta["lock"]
        pos = offset
        part_bytes = 0

        def _pwrite(data: bytes, write_pos: int) -> None:
            with write_lock:
                if fh_rw is not None and not fh_rw.closed:
                    fh_rw.seek(write_pos)
                    fh_rw.write(data)
                else:
                    with out_path.open("r+b", buffering=0) as fh:
                        fh.seek(write_pos)
                        fh.write(data)

        async for chunk in request.content.iter_chunked(1024 * 1024):
            await asyncio.to_thread(_pwrite, chunk, pos)
            clen = len(chunk)
            pos += clen
            part_bytes += clen
            with write_lock:
                meta["received"] += clen
                rec = meta["received"]
                now = time.monotonic()
                notify = self.on_item_received and (now - meta["last_notify"] >= 0.22)
                if notify:
                    meta["last_notify"] = now
                    mbps = (rec / (1024 * 1024)) / max(0.05, now - meta["t0"])
                    self.on_item_received(
                        {
                            "id": upload_id,
                            "kind": "transfer_progress",
                            "filename": meta["filename"],
                            "received": rec,
                            "total": meta["total"],
                            "speed_mbps": mbps,
                        }
                    )

        return web.json_response({"ok": True, "bytes": part_bytes})

    async def _handle_turbo_finish(self, request: web.Request) -> web.Response:
        data = await request.json()
        upload_id = str(data.get("upload_id", ""))
        meta = self._turbo_uploads.pop(upload_id, None)
        if not meta:
            return web.json_response({"ok": False, "error": "Unknown upload_id"}, status=404)
        fh_rw = meta.get("fh")
        if fh_rw is not None:
            with meta["lock"]:
                try:
                    fh_rw.close()
                except Exception:
                    pass
        out_path: Path = meta["path"]
        size = out_path.stat().st_size if out_path.exists() else meta["received"]
        item: dict[str, Any] = {
            "id": upload_id,
            "kind": meta["kind"],
            "filename": meta["filename"],
            "timestamp": meta["timestamp"],
            "size": size,
            "saved_path": str(out_path),
        }
        if meta["kind"] == "image" and size <= 35 * 1024 * 1024:
            final_path, img_bytes = await asyncio.to_thread(self._finalize_image_file, out_path, None)
            item["saved_path"] = str(final_path)
            item["filename"] = final_path.name
            item["bytes"] = img_bytes
            item["size"] = len(img_bytes)
        if self.on_item_received:
            self.on_item_received(item)
        return web.json_response({"ok": True, "id": upload_id, "size": size})

    async def _process_incoming(
        self, payload: dict[str, Any], ws: web.WebSocketResponse | None
    ) -> dict[str, Any]:
        kind = str(payload.get("kind", "image"))
        item_id = uuid.uuid4().hex[:10]
        ts = int(time.time())
        filename = str(payload.get("filename") or f"cast_{ts}_{item_id}.png")
        safe_name = Path(filename).name or f"cast_{ts}.bin"

        item: dict[str, Any] = {
            "id": item_id,
            "kind": kind,
            "filename": safe_name,
            "timestamp": ts,
            "saved_path": None,
        }

        if kind in ("image", "video", "file"):
            b64 = str(payload.get("data_base64", ""))
            if "," in b64:
                b64 = b64.split(",", 1)[1]
            raw = base64.b64decode(b64)
            item["bytes"] = raw
            item["size"] = len(raw)

            if kind == "image":
                out_path = self.save_dir / f"{ts}_{safe_name}"
                out_path.write_bytes(raw)
                final_path, img_bytes = self._finalize_image_file(out_path, raw)
                item["saved_path"] = str(final_path)
                item["filename"] = final_path.name
                item["bytes"] = img_bytes
                item["size"] = len(img_bytes)
            elif self.auto_save or kind in ("video", "file"):
                out_path = self.save_dir / f"{ts}_{safe_name}"
                out_path.write_bytes(raw)
                item["saved_path"] = str(out_path)
        elif kind == "text":
            item["text"] = str(payload.get("text", ""))
        elif kind == "ping":
            if ws is not None:
                await ws.send_json({"type": "pong", "t": payload.get("t", 0)})
            return item
        elif kind == "pc_screen":
            enabled = bool(payload.get("enabled", False))
            self._pc_screen_hd = bool(payload.get("hd", False))
            if ws is not None:
                if enabled:
                    self._pc_screen_watchers.add(ws)
                    self._ensure_pc_screen_task()
                else:
                    self._pc_screen_watchers.discard(ws)
            return item
        elif kind == "pc_control":
            cmd = str(payload.get("command", ""))
            item["command"] = cmd
            self._execute_pc_control(cmd)
        elif kind == "mouse":
            self._execute_mouse(payload)
        elif kind == "keyboard":
            self._execute_keyboard(payload)
        elif kind in ("camera_frame", "screen_frame"):
            b64 = str(payload.get("data_base64", ""))
            if "," in b64:
                b64 = b64.split(",", 1)[1]
            item["kind"] = "camera_frame"
            item["bytes"] = base64.b64decode(b64)
            item["size"] = len(item["bytes"])

        if self.on_item_received:
            self.on_item_received(item)

        if ws is not None and kind not in ("camera_frame", "screen_frame", "mouse", "keyboard"):
            await ws.send_json({"type": "ack", "id": item_id, "kind": kind})
        return item

    @staticmethod
    def _send_vk(vk_code: int) -> None:
        if sys.platform == "win32":
            ctypes.windll.user32.keybd_event(vk_code, 0, 0, 0)
            ctypes.windll.user32.keybd_event(vk_code, 0, 2, 0)

    @staticmethod
    def _send_combo(*vk_codes: int) -> None:
        if sys.platform != "win32" or not vk_codes:
            return
        u32 = ctypes.windll.user32
        for vk in vk_codes:
            u32.keybd_event(vk, 0, 0, 0)
        for vk in reversed(vk_codes):
            u32.keybd_event(vk, 0, 2, 0)

    @staticmethod
    def _send_unicode_text(text: str) -> None:
        """Type Unicode characters into the active Windows window using SendInput."""
        if sys.platform != "win32" or not text:
            return

        class MOUSEINPUT(ctypes.Structure):
            _fields_ = [
                ("dx", ctypes.c_long),
                ("dy", ctypes.c_long),
                ("mouseData", ctypes.c_uint),
                ("dwFlags", ctypes.c_uint),
                ("time", ctypes.c_uint),
                ("dwExtraInfo", ctypes.c_void_p),
            ]

        class KEYBDINPUT(ctypes.Structure):
            _fields_ = [
                ("wVk", ctypes.c_ushort),
                ("wScan", ctypes.c_ushort),
                ("dwFlags", ctypes.c_uint),
                ("time", ctypes.c_uint),
                ("dwExtraInfo", ctypes.c_void_p),
            ]

        class _INPUT_UNION(ctypes.Union):
            _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT)]

        class INPUT(ctypes.Structure):
            _fields_ = [("type", ctypes.c_uint), ("union", _INPUT_UNION)]

        utf16 = text.encode("utf-16-le")
        events: list[INPUT] = []
        for idx in range(0, len(utf16), 2):
            code_unit = int.from_bytes(utf16[idx : idx + 2], "little")
            if code_unit == 10:  # '\n' -> VK_RETURN
                events.append(INPUT(1, _INPUT_UNION(ki=KEYBDINPUT(0x0D, 0, 0, 0, None))))
                events.append(INPUT(1, _INPUT_UNION(ki=KEYBDINPUT(0x0D, 0, 2, 0, None))))
            elif code_unit == 9:  # '\t' -> VK_TAB
                events.append(INPUT(1, _INPUT_UNION(ki=KEYBDINPUT(0x09, 0, 0, 0, None))))
                events.append(INPUT(1, _INPUT_UNION(ki=KEYBDINPUT(0x09, 0, 2, 0, None))))
            elif code_unit != 13:
                events.append(INPUT(1, _INPUT_UNION(ki=KEYBDINPUT(0, code_unit, 0x0004, 0, None))))
                events.append(INPUT(1, _INPUT_UNION(ki=KEYBDINPUT(0, code_unit, 0x0004 | 0x0002, 0, None))))
        if events:
            arr = (INPUT * len(events))(*events)
            ctypes.windll.user32.SendInput(len(events), arr, ctypes.sizeof(INPUT))

    def _execute_mouse(self, payload: dict[str, Any]) -> None:
        """Move, click, drag, scroll (V/H), zoom, or run multi-finger Precision Touchpad gestures."""
        if sys.platform != "win32":
            return
        try:
            u32 = ctypes.windll.user32
            action = str(payload.get("action", "move"))
            if action == "move":
                dx = max(-350, min(350, int(round(float(payload.get("dx", 0))))))
                dy = max(-350, min(350, int(round(float(payload.get("dy", 0))))))
                if dx or dy:
                    u32.mouse_event(0x0001, dx, dy, 0, 0)
            elif action in ("abs_move", "abs_click", "abs_right_click"):
                nx = max(0.0, min(1.0, float(payload.get("nx", 0.5))))
                ny = max(0.0, min(1.0, float(payload.get("ny", 0.5))))
                sw = max(1, u32.GetSystemMetrics(0) - 1)
                sh = max(1, u32.GetSystemMetrics(1) - 1)
                sx = int(round(nx * sw))
                sy = int(round(ny * sh))
                u32.SetCursorPos(sx, sy)
                if action in ("abs_click", "abs_right_click"):
                    down_flag, up_flag = (0x0002, 0x0004) if action == "abs_click" else (0x0008, 0x0010)
                    def _do_abs_click(x=sx, y=sy, df=down_flag, uf=up_flag) -> None:
                        u32.SetCursorPos(x, y)
                        time.sleep(0.010)
                        u32.mouse_event(df, 0, 0, 0, 0)
                        time.sleep(0.018)
                        u32.mouse_event(uf, 0, 0, 0, 0)
                    threading.Thread(target=_do_abs_click, daemon=True).start()
            elif action == "left_click":
                u32.mouse_event(0x0002 | 0x0004, 0, 0, 0, 0)
            elif action == "left_down":
                u32.mouse_event(0x0002, 0, 0, 0, 0)
            elif action == "left_up":
                u32.mouse_event(0x0004, 0, 0, 0, 0)
            elif action == "right_click":
                u32.mouse_event(0x0008 | 0x0010, 0, 0, 0, 0)
            elif action == "middle_click":
                u32.mouse_event(0x0020 | 0x0040, 0, 0, 0, 0)
            elif action == "double_click":
                u32.mouse_event(0x0002 | 0x0004, 0, 0, 0, 0)
                u32.mouse_event(0x0002 | 0x0004, 0, 0, 0, 0)
            elif action == "scroll":
                delta = max(-600, min(600, int(payload.get("delta", 0))))
                hdelta = max(-600, min(600, int(payload.get("hdelta", 0))))
                if delta:
                    u32.mouse_event(0x0800, 0, 0, delta, 0)
                if hdelta:
                    u32.mouse_event(0x1000, 0, 0, hdelta, 0)
            elif action == "zoom":
                delta = max(-300, min(300, int(payload.get("delta", 0))))
                if delta:
                    u32.keybd_event(0x11, 0, 0, 0)  # VK_CONTROL down
                    u32.mouse_event(0x0800, 0, 0, delta, 0)
                    u32.keybd_event(0x11, 0, 2, 0)  # VK_CONTROL up
            elif action == "back":
                self._send_combo(0x12, 0x25)  # Alt+Left
            elif action == "forward":
                self._send_combo(0x12, 0x27)  # Alt+Right
            elif action == "task_view":
                self._send_combo(0x5B, 0x09)  # Win+Tab
            elif action == "show_desktop":
                self._send_combo(0x5B, 0x44)  # Win+D
            elif action == "desktop_prev":
                self._send_combo(0x11, 0x5B, 0x25)  # Ctrl+Win+Left
            elif action == "desktop_next":
                self._send_combo(0x11, 0x5B, 0x27)  # Ctrl+Win+Right
            elif action == "switch_app":
                self._send_combo(0x12, 0x09)  # Alt+Tab
        except Exception:
            pass

    def _execute_keyboard(self, payload: dict[str, Any]) -> None:
        """Type text, navigation keys, or Windows shortcut combos on the active session."""
        if sys.platform != "win32":
            return
        try:
            text = payload.get("text")
            if isinstance(text, str) and text:
                self._send_unicode_text(text)

            combo = str(payload.get("combo", "")).lower()
            combo_map = {
                "ctrl_c": (0x11, 0x43),
                "ctrl_v": (0x11, 0x56),
                "ctrl_x": (0x11, 0x58),
                "ctrl_z": (0x11, 0x5A),
                "ctrl_a": (0x11, 0x41),
                "ctrl_s": (0x11, 0x53),
                "ctrl_w": (0x11, 0x57),
                "ctrl_t": (0x11, 0x54),
                "alt_tab": (0x12, 0x09),
                "alt_f4": (0x12, 0x73),
                "win_d": (0x5B, 0x44),
                "win_tab": (0x5B, 0x09),
            }
            if combo in combo_map:
                self._send_combo(*combo_map[combo])

            key = str(payload.get("key", "")).lower()
            vk_map = {
                "enter": 0x0D,
                "backspace": 0x08,
                "delete": 0x2E,
                "escape": 0x1B,
                "esc": 0x1B,
                "tab": 0x09,
                "space": 0x20,
                "up": 0x26,
                "down": 0x28,
                "left": 0x25,
                "right": 0x27,
                "home": 0x24,
                "end": 0x23,
                "pgup": 0x21,
                "pgdn": 0x22,
                "win": 0x5B,
            }
            if key in vk_map:
                self._send_vk(vk_map[key])
        except Exception:
            pass

    @staticmethod
    def _trigger_windows_sleep() -> None:
        """Put Windows (including S0 Modern Standby systems) cleanly to sleep."""
        if sys.platform != "win32":
            return
        try:
            # Clear any ES_CONTINUOUS wake lock and briefly allow monitor power-down
            ctypes.windll.kernel32.SetThreadExecutionState(0x80000000)
            ok = ctypes.windll.powrprof.SetSuspendState(0, 0, 0)
            if not ok:
                ctypes.windll.user32.SendMessageW(0xFFFF, 0x0112, 0xF170, 2)
                subprocess.Popen(
                    [
                        "powershell",
                        "-NoProfile",
                        "-WindowStyle",
                        "Hidden",
                        "-Command",
                        "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.Application]::SetSuspendState('Suspend',$false,$false)",
                    ],
                    creationflags=0x08000000,
                )
        except Exception:
            pass

    def _execute_pc_control(self, cmd: str) -> None:
        """Execute safe Windows remote control commands sent from the linked phone."""
        if sys.platform != "win32":
            return
        try:
            if cmd == "wake":
                ctypes.windll.kernel32.SetThreadExecutionState(0x00000002 | 0x00000001)
                ctypes.windll.user32.mouse_event(0x0001, 2, 0, 0, 0)
                ctypes.windll.user32.mouse_event(0x0001, -2, 0, 0, 0)
                self._send_vk(0x10)
            elif cmd == "screen_off":
                ctypes.windll.user32.SendMessageW(0xFFFF, 0x0112, 0xF170, 2)
            elif cmd == "lock":
                ctypes.windll.user32.LockWorkStation()
            elif cmd == "sleep":
                threading.Thread(target=self._trigger_windows_sleep, daemon=True).start()
            elif cmd == "shutdown":
                subprocess.Popen(["shutdown", "/s", "/t", "5"])
            elif cmd == "restart":
                subprocess.Popen(["shutdown", "/r", "/t", "5"])
            elif cmd == "cancel_shutdown":
                subprocess.Popen(["shutdown", "/a"])
            elif cmd == "vol_up":
                self._send_vk(0xAF)
            elif cmd == "vol_down":
                self._send_vk(0xAE)
            elif cmd == "vol_mute":
                self._send_vk(0xAD)
            elif cmd == "media_play_pause":
                self._send_vk(0xB3)
        except Exception:
            pass

    def _ensure_pc_screen_task(self) -> None:
        if self._loop and (self._pc_screen_task is None or self._pc_screen_task.done()):
            self._pc_screen_task = asyncio.create_task(self._pc_screen_loop())

    _gdi_cache: dict[str, Any] = {}

    @classmethod
    def _gdi_grab_scaled_raw(
        cls, dst_w: int, dst_h: int, halftone: bool = True
    ) -> tuple[bytes, int, int, int, int] | str | None:
        """Ultra-fast reusable Win32 GDI capture returning raw BGRX bytes + cursor pos (~3-9ms)."""
        if sys.platform != "win32":
            return None
        try:
            u32 = ctypes.windll.user32
            g32 = ctypes.windll.gdi32
            if not cls._gdi_cache.get("_init"):
                g32.CreateCompatibleDC.argtypes = [ctypes.c_void_p]
                g32.CreateCompatibleDC.restype = ctypes.c_void_p
                g32.SelectObject.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
                g32.SelectObject.restype = ctypes.c_void_p
                g32.DeleteObject.argtypes = [ctypes.c_void_p]
                g32.DeleteDC.argtypes = [ctypes.c_void_p]
                g32.SetStretchBltMode.argtypes = [ctypes.c_void_p, ctypes.c_int]
                g32.SetBrushOrgEx.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_void_p]
                g32.StretchBlt.argtypes = [
                    ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                    ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                    ctypes.c_uint32,
                ]
                g32.StretchBlt.restype = ctypes.c_int
                u32.GetDC.argtypes = [ctypes.c_void_p]
                u32.GetDC.restype = ctypes.c_void_p
                u32.ReleaseDC.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
                cls._gdi_cache["_init"] = True

            src_w = max(1, u32.GetSystemMetrics(0))
            src_h = max(1, u32.GetSystemMetrics(1))
            out_w = min(dst_w, src_w)
            out_h = max(1, int(round(src_h * (out_w / src_w))))
            if out_h > dst_h:
                out_h = dst_h
                out_w = max(1, int(round(src_w * (out_h / src_h))))

            c = cls._gdi_cache
            if c.get("w") != out_w or c.get("h") != out_h:
                if c.get("hbmp"):
                    g32.DeleteObject(c["hbmp"])
                if c.get("memdc"):
                    g32.DeleteDC(c["memdc"])

                class BITMAPINFOHEADER(ctypes.Structure):
                    _fields_ = [
                        ("biSize", ctypes.c_uint32),
                        ("biWidth", ctypes.c_long),
                        ("biHeight", ctypes.c_long),
                        ("biPlanes", ctypes.c_uint16),
                        ("biBitCount", ctypes.c_uint16),
                        ("biCompression", ctypes.c_uint32),
                        ("biSizeImage", ctypes.c_uint32),
                        ("biXPelsPerMeter", ctypes.c_long),
                        ("biYPelsPerMeter", ctypes.c_long),
                        ("biClrUsed", ctypes.c_uint32),
                        ("biClrImportant", ctypes.c_uint32),
                    ]

                bmi = BITMAPINFOHEADER()
                bmi.biSize = ctypes.sizeof(BITMAPINFOHEADER)
                bmi.biWidth = out_w
                bmi.biHeight = -out_h
                bmi.biPlanes = 1
                bmi.biBitCount = 32
                bmi.biCompression = 0

                scr = u32.GetDC(None)
                memdc = g32.CreateCompatibleDC(scr)
                bits = ctypes.c_void_p()
                g32.CreateDIBSection.argtypes = [
                    ctypes.c_void_p, ctypes.POINTER(BITMAPINFOHEADER),
                    ctypes.c_uint32, ctypes.POINTER(ctypes.c_void_p),
                    ctypes.c_void_p, ctypes.c_uint32,
                ]
                g32.CreateDIBSection.restype = ctypes.c_void_p
                hbmp = g32.CreateDIBSection(scr, ctypes.byref(bmi), 0, ctypes.byref(bits), None, 0)
                u32.ReleaseDC(None, scr)
                if not memdc or not hbmp or not bits.value:
                    if hbmp:
                        g32.DeleteObject(hbmp)
                    if memdc:
                        g32.DeleteDC(memdc)
                    return None
                g32.SelectObject(memdc, hbmp)
                c.update({"memdc": memdc, "hbmp": hbmp, "bits": bits, "bmi": bmi, "w": out_w, "h": out_h, "mode": -1})

            want_mode = 4 if halftone else 3
            if c.get("mode") != want_mode:
                g32.SetStretchBltMode(c["memdc"], want_mode)
                if want_mode == 4:
                    g32.SetBrushOrgEx(c["memdc"], 0, 0, None)
                c["mode"] = want_mode

            scr = u32.GetDC(None)
            ok = g32.StretchBlt(
                c["memdc"], 0, 0, out_w, out_h,
                scr, 0, 0, src_w, src_h, 0x00CC0020,
            )
            u32.ReleaseDC(None, scr)
            if not ok:
                cls._gdi_cache["gdi_err"] = f"StretchBlt failed err={ctypes.GetLastError()}"
                return None

            raw = ctypes.string_at(c["bits"].value, out_w * out_h * 4)

            class POINT(ctypes.Structure):
                _fields_ = [("x", ctypes.c_long), ("y", ctypes.c_long)]

            pt = POINT()
            cx = cy = -1
            if u32.GetCursorPos(ctypes.byref(pt)):
                cx = int(pt.x * out_w / src_w)
                cy = int(pt.y * out_h / src_h)

            return raw, out_w, out_h, cx, cy
        except Exception as exc:
            cls._gdi_cache["gdi_err"] = repr(exc)
            return None

    @staticmethod
    def _encode_bgrx_jpeg(raw: bytes, w: int, h: int, cx: int, cy: int, quality: int) -> bytes:
        """Encode BGRX buffer + cursor polygon to JPEG using C++ Qt QImage (~35% faster than PIL)."""
        try:
            from PySide6.QtGui import QBrush, QColor, QImage, QPainter, QPen, QPolygon
            from PySide6.QtCore import QBuffer, QByteArray, QIODevice, QPoint

            qi = QImage(raw, w, h, w * 4, QImage.Format_RGB32)
            if 0 <= cx < w and 0 <= cy < h:
                p = QPainter(qi)
                poly = QPolygon([
                    QPoint(cx, cy), QPoint(cx, cy + 16), QPoint(cx + 5, cy + 12),
                    QPoint(cx + 10, cy + 19), QPoint(cx + 13, cy + 17),
                    QPoint(cx + 8, cy + 10), QPoint(cx + 14, cy + 10),
                ])
                p.setBrush(QBrush(QColor(255, 255, 255)))
                p.setPen(QPen(QColor(0, 0, 0), 1))
                p.drawPolygon(poly)
                p.end()
            ba = QByteArray()
            qb = QBuffer(ba)
            qb.open(QIODevice.WriteOnly)
            qi.save(qb, "JPEG", quality)
            return bytes(ba.data())
        except Exception:
            import io as _io

            im = Image.frombuffer("RGB", (w, h), raw, "raw", "BGRX", 0, 1)
            if 0 <= cx < w and 0 <= cy < h:
                draw = ImageDraw.Draw(im)
                poly = [
                    (cx, cy), (cx, cy + 16), (cx + 5, cy + 12),
                    (cx + 10, cy + 19), (cx + 13, cy + 17),
                    (cx + 8, cy + 10), (cx + 14, cy + 10),
                ]
                draw.polygon(poly, fill=(255, 255, 255), outline=(0, 0, 0))
            buf = _io.BytesIO()
            im.save(buf, format="JPEG", quality=quality, subsampling=1, optimize=False)
            return buf.getvalue()

    @classmethod
    def _capture_pc_desktop_jpeg(cls, hd: bool = False) -> bytes | str | None:
        """Consistent HALFTONE capture + fast Qt JPEG encode with CRC idle-skip (zero thrashing)."""
        import io as _io

        try:
            c = cls._gdi_cache
            now_m = time.monotonic()
            want_w, want_h, want_q = (1366, 768, 84) if hd else (1152, 648, 78)

            grabbed = cls._gdi_grab_scaled_raw(want_w, want_h, halftone=True)
            if isinstance(grabbed, tuple):
                raw, out_w, out_h, cx, cy = grabbed
                sig = (zlib.crc32(raw[::257]), cx, cy, out_w, out_h)
                if sig == c.get("last_sig") and (now_m - c.get("last_sent_ts", 0.0)) < 0.45:
                    return "UNCHANGED"
                c["last_sig"] = sig
                c["last_sent_ts"] = now_m
                return cls._encode_bgrx_jpeg(raw, out_w, out_h, cx, cy, want_q)

            # Fallback (headless / non-Win32)
            im = ImageGrab.grab()
            sw, sh = im.size
            if sys.platform == "win32":
                try:
                    class POINT(ctypes.Structure):
                        _fields_ = [("x", ctypes.c_long), ("y", ctypes.c_long)]

                    pt = POINT()
                    if ctypes.windll.user32.GetCursorPos(ctypes.byref(pt)):
                        screen_w = max(1, ctypes.windll.user32.GetSystemMetrics(0))
                        screen_h = max(1, ctypes.windll.user32.GetSystemMetrics(1))
                        cx = int(pt.x * sw / screen_w)
                        cy = int(pt.y * sh / screen_h)
                        if 0 <= cx < sw and 0 <= cy < sh:
                            draw = ImageDraw.Draw(im)
                            poly = [
                                (cx, cy), (cx, cy + 20), (cx + 6, cy + 15),
                                (cx + 12, cy + 24), (cx + 15, cy + 22),
                                (cx + 9, cy + 13), (cx + 16, cy + 13),
                            ]
                            draw.polygon(poly, fill=(255, 255, 255), outline=(0, 0, 0))
                except Exception:
                    pass
            im.thumbnail((1280 if hd else 960, 720 if hd else 540), Image.Resampling.BILINEAR)
            buf = _io.BytesIO()
            im.save(buf, format="JPEG", quality=78 if hd else 72, subsampling=1, optimize=False)
            return buf.getvalue()
        except Exception as exc:
            cls._gdi_cache["cap_err"] = repr(exc)
            return None

    async def _pc_screen_loop(self) -> None:
        """Stream PC desktop frames with overlapped capture+network pipeline and tight backlog drop."""
        pending_cap: asyncio.Task[bytes | str | None] | None = None
        try:
            while self._pc_screen_watchers:
                self._pc_screen_diag["iters"] = self._pc_screen_diag.get("iters", 0) + 1
                ready_clients: list[web.WebSocketResponse] = []
                for client in list(self._pc_screen_watchers):
                    req = getattr(client, "_req", None)
                    tr = getattr(req, "transport", None) if req else None
                    if tr is None or tr.get_write_buffer_size() <= 98304:
                        ready_clients.append(client)
                if not ready_clients:
                    await asyncio.sleep(0.005)
                    continue

                if pending_cap is None:
                    pending_cap = asyncio.create_task(
                        asyncio.to_thread(self._capture_pc_desktop_jpeg, self._pc_screen_hd)
                    )
                res = await pending_cap
                pending_cap = None
                self._pc_screen_diag["gdi_err"] = self._gdi_cache.get("gdi_err", "")
                self._pc_screen_diag["cap_err"] = self._gdi_cache.get("cap_err", "")
                self._pc_screen_diag["last_res"] = (
                    f"bytes:{len(res)}" if isinstance(res, (bytes, bytearray)) else str(res)
                )

                if res == "UNCHANGED":
                    await asyncio.sleep(0.005)
                    continue

                # Pipeline next frame capture concurrently while current frame transmits over Wi-Fi
                if self._pc_screen_watchers:
                    pending_cap = asyncio.create_task(
                        asyncio.to_thread(self._capture_pc_desktop_jpeg, self._pc_screen_hd)
                    )

                if isinstance(res, (bytes, bytearray)) and ready_clients:
                    results = await asyncio.gather(
                        *(c.send_bytes(res) for c in ready_clients),
                        return_exceptions=True,
                    )
                    self._pc_screen_diag["frames_sent"] = self._pc_screen_diag.get("frames_sent", 0) + 1
                    for c, send_res in zip(ready_clients, results):
                        if isinstance(send_res, Exception):
                            self._pc_screen_diag["last_err"] = repr(send_res)
                            self._pc_screen_watchers.discard(c)
                await asyncio.sleep(0.001)
        except asyncio.CancelledError:
            pass
        except Exception as exc:
            self._pc_screen_diag["last_err"] = repr(exc)
        finally:
            if pending_cap and not pending_cap.done():
                pending_cap.cancel()

    def broadcast_to_phones(self, payload: dict[str, Any]) -> None:
        if not self._loop or not self._ws_clients:
            return

        async def _send_all() -> None:
            dead = []
            for client in list(self._ws_clients):
                try:
                    await client.send_json(payload)
                except Exception:
                    dead.append(client)
            for d in dead:
                self._ws_clients.discard(d)

        asyncio.run_coroutine_threadsafe(_send_all(), self._loop)

    async def _udp_beacon_loop(self) -> None:
        """Broadcast PC IP & port on both global and subnet broadcast so Android finds PC immediately."""
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.setblocking(False)
        hostname = socket.gethostname()
        try:
            while True:
                self.lan_ip = get_lan_ip()
                parts = self.lan_ip.split(".")
                targets = ["255.255.255.255"]
                if len(parts) == 4:
                    targets.append(f"{parts[0]}.{parts[1]}.{parts[2]}.255")

                msg = json.dumps(
                    {
                        "app": "SwipeCastPro",
                        "ip": self.lan_ip,
                        "port": self.port,
                        "host": hostname,
                        "mac": self.mac_address,
                    }
                ).encode("utf-8")
                for bcast in targets:
                    try:
                        sock.sendto(msg, (bcast, 8898))
                    except Exception:
                        pass
                await asyncio.sleep(1.2)
        except asyncio.CancelledError:
            pass
        finally:
            sock.close()

    async def start_async(self, preferred_port: int = 8899) -> int:
        self._loop = asyncio.get_running_loop()
        self._start_omnipad_if_needed()
        app = web.Application(client_max_size=128 * 1024 * 1024)
        app.router.add_get("/", self._handle_index)
        app.router.add_get("/install", self._handle_install_page)
        app.router.add_get("/SwipeCast.apk", self._handle_apk)
        app.router.add_get("/controller-install", self._handle_controller_install_page)
        app.router.add_get("/OmniPadPro.apk", self._handle_controller_apk)
        app.router.add_get("/api/apk-info", self._handle_apk_info)
        app.router.add_get("/SwipeCastZero.zip", self._handle_zero_zip)
        app.router.add_get("/SwipeCastZero.cmd", self._handle_zero_cmd)
        app.router.add_get("/pc-setup", self._handle_pc_setup_page)
        app.router.add_get("/pc-install", self._handle_pc_setup_page)
        app.router.add_get("/SwipeCastPro_Setup.exe", self._handle_pc_setup_exe)
        app.router.add_get("/SwipeCastPro_PC.zip", self._handle_pc_zip)
        app.router.add_get("/ws", self._handle_ws)
        app.router.add_get("/api/health", self._handle_health)
        app.router.add_get("/api/omnipad-health", self._handle_omnipad_health)
        app.router.add_post("/api/show_local", self._handle_show_local)
        app.router.add_post("/api/quit_local", self._handle_quit_local)
        app.router.add_get("/api/pc_file/{token}", self._handle_pc_file_download)
        app.router.add_post("/api/cast", self._handle_upload_http)
        app.router.add_post("/api/stream_upload", self._handle_stream_upload)
        app.router.add_post("/api/turbo_init", self._handle_turbo_init)
        app.router.add_post("/api/turbo_part", self._handle_turbo_part)
        app.router.add_post("/api/turbo_finish", self._handle_turbo_finish)

        self._runner = web.AppRunner(app)
        await self._runner.setup()

        for candidate in (preferred_port, 8900, 8901, 0):
            try:
                site = web.TCPSite(self._runner, "0.0.0.0", candidate)
                await site.start()
                sockets = site._server.sockets if site._server else []
                self.port = int(sockets[0].getsockname()[1]) if sockets else candidate
                break
            except OSError:
                continue

        self.lan_ip = get_lan_ip()
        self._udp_task = asyncio.create_task(self._udp_beacon_loop())
        self._auto_pair_task = asyncio.create_task(self._auto_pair_with_phone_loop())
        await self._start_udp_mouse()
        return self.port

    @staticmethod
    def _get_gateway_candidates(lan_ip: str) -> list[str]:
        """Collect Hotspot gateway IPs and local subnet .1 candidates (Phone on Hotspot/Wi-Fi)."""
        cands: list[str] = []
        if sys.platform == "win32":
            try:
                out = subprocess.check_output(
                    ["ipconfig"], creationflags=0x08000000, stderr=subprocess.DEVNULL, timeout=1.5
                ).decode(errors="ignore")
                for m in re.finditer(r"Default Gateway[^\r\n]*?:\s*([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+)", out):
                    g = m.group(1).strip()
                    if g and g != "0.0.0.0" and g not in cands:
                        cands.append(g)
            except Exception:
                pass
        for fallback in ("192.168.43.1", "172.20.10.1"):
            if fallback not in cands:
                cands.append(fallback)
        parts = lan_ip.split(".")
        if len(parts) == 4:
            sub_gw = f"{parts[0]}.{parts[1]}.{parts[2]}.1"
            if sub_gw not in cands:
                cands.append(sub_gw)
        return cands

    async def _probe_phone_ip_list(self, ips: list[str], port: int = 8787) -> str | None:
        async def _probe(ip: str) -> str | None:
            try:
                _, w = await asyncio.wait_for(asyncio.open_connection(ip, port), timeout=0.22)
                w.close()
                try:
                    await w.wait_closed()
                except Exception:
                    pass
                return ip
            except Exception:
                return None

        results = await asyncio.gather(*(_probe(ip) for ip in ips), return_exceptions=True)
        for res in results:
            if isinstance(res, str) and res:
                return res
        return None

    async def _auto_pair_with_phone_loop(self) -> None:
        """Auto-discover Phone (Hotspot or Wi-Fi) and establish direct WS or outbound reverse bridge."""
        await asyncio.sleep(0.4)
        hostname = socket.gethostname()
        scan_tick = 0
        try:
            while True:
                if self._ws_clients:
                    await asyncio.sleep(2.5)
                    continue

                self.lan_ip = get_lan_ip()
                cands = await asyncio.to_thread(self._get_gateway_candidates, self.lan_ip)
                phone_ip = await self._probe_phone_ip_list(cands, 8787)

                # If gateway isn't the phone (e.g. shared home router), fast async /24 scan every other cycle
                if not phone_ip and scan_tick % 2 == 0:
                    parts = self.lan_ip.split(".")
                    if len(parts) == 4 and not self.lan_ip.startswith("127."):
                        pref = f"{parts[0]}.{parts[1]}.{parts[2]}."
                        batch = [f"{pref}{i}" for i in range(1, 255) if f"{pref}{i}" != self.lan_ip and f"{pref}{i}" not in cands]
                        phone_ip = await self._probe_phone_ip_list(batch, 8787)
                scan_tick += 1

                if not phone_ip:
                    await asyncio.sleep(1.8)
                    continue
                self.phone_ip = phone_ip

                # Announce our PC endpoint immediately so Phone connects via fast WS if port 8899 is open
                announced = False
                try:
                    ann_url = (
                        f"http://{phone_ip}:8787/pc-announce?"
                        f"ip={quote(self.lan_ip)}&port={self.port}&host={quote(hostname)}&mac={quote(self.mac_address)}"
                    )
                    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=0.9)) as sess:
                        async with sess.get(ann_url) as resp:
                            if resp.status == 200:
                                announced = True
                except Exception:
                    pass

                if announced:
                    # Wait briefly to see if Phone's direct WebSocket gets through Firewall
                    for _ in range(9):
                        if self._ws_clients:
                            break
                        await asyncio.sleep(0.2)

                if not self._ws_clients:
                    await self._run_reverse_phone_bridge(phone_ip, 8788)

                await asyncio.sleep(1.5)
        except asyncio.CancelledError:
            pass

    async def _rev_download_file(self, url: str, raw_name: str, writer: asyncio.StreamWriter) -> None:
        safe_name = Path(raw_name or "file.bin").name or f"cast_{int(time.time())}.bin"
        ts = int(time.time())
        item_id = uuid.uuid4().hex[:10]
        out_path = self.save_dir / f"{ts}_{safe_name}"
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=120)) as sess:
                async with sess.get(url) as resp:
                    if resp.status != 200:
                        return
                    with out_path.open("wb") as fh:
                        async for chunk in resp.content.iter_chunked(512 * 1024):
                            fh.write(chunk)
            ext = out_path.suffix.lower()
            is_img = ext in (".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".heic", ".heif", "")
            item: dict[str, Any] = {
                "id": item_id,
                "kind": "image" if is_img else ("video" if ext in (".mp4", ".mov", ".mkv", ".avi") else "file"),
                "filename": out_path.name,
                "timestamp": ts,
                "size": out_path.stat().st_size if out_path.exists() else 0,
                "saved_path": str(out_path),
            }
            if item["kind"] == "image" and item["size"] <= 35 * 1024 * 1024:
                final_path, img_bytes = await asyncio.to_thread(self._finalize_image_file, out_path, None)
                item["saved_path"] = str(final_path)
                item["filename"] = final_path.name
                item["bytes"] = img_bytes
                item["size"] = len(img_bytes)
            if self.on_item_received:
                self.on_item_received(item)
            writer.write((json.dumps({"type": "ack", "kind": "file"}) + "\n").encode("utf-8"))
            await writer.drain()
        except Exception:
            pass

    async def _rev_screen_loop(self, writer: asyncio.StreamWriter) -> None:
        try:
            while self._rev_connected and self._rev_screen_on and not writer.is_closing():
                res = await asyncio.to_thread(self._capture_pc_desktop_jpeg, self._rev_screen_hd)
                if isinstance(res, (bytes, bytearray)):
                    b64 = base64.b64encode(bytes(res)).decode("ascii")
                    writer.write((json.dumps({"type": "pc_frame", "data": b64}) + "\n").encode("utf-8"))
                    await writer.drain()
                await asyncio.sleep(0.05)
        except asyncio.CancelledError:
            pass
        except Exception:
            pass

    async def _run_reverse_phone_bridge(self, phone_ip: str, ctrl_port: int = 8788) -> None:
        """Outbound fallback bridge so SwipeCast auto-connects even when Windows Firewall blocks inbound 8899."""
        writer: asyncio.StreamWriter | None = None
        try:
            reader, writer = await asyncio.wait_for(asyncio.open_connection(phone_ip, ctrl_port), timeout=1.5)
            sock = writer.get_extra_info("socket")
            if sock is not None:
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            self._rev_writer = writer
            self._rev_connected = True
            self._rev_screen_on = False
            self._notify_clients()
            hello = json.dumps({"type": "hello", "host": socket.gethostname()}) + "\n"
            writer.write(hello.encode("utf-8"))
            await writer.drain()

            while True:
                if self._ws_clients:
                    # Direct high-speed WebSocket succeeded; hand off gracefully
                    break
                try:
                    raw_line = await asyncio.wait_for(reader.readline(), timeout=1.2)
                except asyncio.TimeoutError:
                    continue
                if not raw_line:
                    break
                line = raw_line.decode("utf-8", errors="ignore").strip()
                if not line:
                    continue
                try:
                    m = json.loads(line)
                except Exception:
                    continue
                kind = str(m.get("kind", ""))
                if kind == "ping":
                    writer.write((json.dumps({"type": "pong", "t": m.get("t", 0)}) + "\n").encode("utf-8"))
                    await writer.drain()
                elif kind == "mouse":
                    self._execute_mouse(m)
                elif kind == "keyboard":
                    self._execute_keyboard(m)
                elif kind == "pc_control":
                    self._execute_pc_control(str(m.get("command", "")))
                elif kind == "pc_screen":
                    self._rev_screen_on = bool(m.get("enabled", False))
                    self._rev_screen_hd = bool(m.get("hd", False))
                    if self._rev_screen_on and (self._rev_screen_task is None or self._rev_screen_task.done()):
                        self._rev_screen_task = asyncio.create_task(self._rev_screen_loop(writer))
                elif kind == "text":
                    txt = str(m.get("text", ""))
                    if self.on_item_received:
                        self.on_item_received({
                            "id": uuid.uuid4().hex[:10],
                            "kind": "text",
                            "filename": "clipboard.txt",
                            "text": txt,
                            "timestamp": int(time.time()),
                            "saved_path": None,
                        })
                    writer.write((json.dumps({"type": "ack", "kind": "text"}) + "\n").encode("utf-8"))
                    await writer.drain()
                elif kind == "download_file":
                    asyncio.create_task(self._rev_download_file(str(m.get("url", "")), str(m.get("filename", "file.bin")), writer))
        except asyncio.CancelledError:
            raise
        except Exception:
            pass
        finally:
            self._rev_screen_on = False
            if self._rev_screen_task and not self._rev_screen_task.done():
                self._rev_screen_task.cancel()
            self._rev_connected = False
            self._rev_writer = None
            if writer is not None:
                try:
                    writer.close()
                except Exception:
                    pass
            self._notify_clients()

    async def _start_udp_mouse(self) -> None:
        """Listen on UDP port 8897 for zero-latency 5-byte binary cursor/scroll packets."""
        if sys.platform != "win32" or not self._loop:
            return
        loop = self._loop

        class _UdpMouseProto(asyncio.DatagramProtocol):
            def datagram_received(self, data: bytes, addr) -> None:
                if len(data) < 5:
                    return
                tag = data[0]
                v1, v2 = struct.unpack_from("!hh", data, 1)
                if tag == 77:  # 'M' move — split larger deltas into 2 micro-steps (4ms) for 120Hz glide
                    if abs(v1) >= 6 or abs(v2) >= 6:
                        h1x, h1y = v1 // 2, v2 // 2
                        h2x, h2y = v1 - h1x, v2 - h1y
                        ctypes.windll.user32.mouse_event(0x0001, h1x, h1y, 0, 0)
                        loop.call_later(0.004, ctypes.windll.user32.mouse_event, 0x0001, h2x, h2y, 0, 0)
                    elif v1 or v2:
                        ctypes.windll.user32.mouse_event(0x0001, v1, v2, 0, 0)
                elif tag == 83:  # 'S' scroll
                    if v1:
                        ctypes.windll.user32.mouse_event(0x0800, 0, 0, v1, 0)
                    if v2:
                        ctypes.windll.user32.mouse_event(0x1000, 0, 0, v2, 0)

        try:
            self._udp_mouse_transport, _ = await self._loop.create_datagram_endpoint(
                _UdpMouseProto, local_addr=("0.0.0.0", 8897)
            )
        except Exception:
            self._udp_mouse_transport = None

    async def stop_async(self) -> None:
        self._pc_screen_watchers.clear()
        self._rev_screen_on = False
        if self._rev_screen_task and not self._rev_screen_task.done():
            self._rev_screen_task.cancel()
        if self._auto_pair_task and not self._auto_pair_task.done():
            self._auto_pair_task.cancel()
            try:
                await self._auto_pair_task
            except asyncio.CancelledError:
                pass
        if self._pc_screen_task and not self._pc_screen_task.done():
            self._pc_screen_task.cancel()
        if self._udp_mouse_transport:
            self._udp_mouse_transport.close()
            self._udp_mouse_transport = None
        if self._udp_task:
            self._udp_task.cancel()
            try:
                await self._udp_task
            except asyncio.CancelledError:
                pass
        for ws in list(self._ws_clients):
            try:
                await ws.close()
            except Exception:
                pass
        self._ws_clients.clear()
        self._ws_client_cids.clear()
        if self._runner:
            await self._runner.cleanup()
