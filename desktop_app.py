"""SwipeCast Pro — Flagship Animated PC Receiver, QR Installer & Screen Mirror."""

from __future__ import annotations

import asyncio
import base64
import ctypes
import io
import math
import os
import re
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any

import qrcode
from PIL import Image
from PySide6.QtCore import (
    QEasingCurve,
    QObject,
    QPointF,
    QPropertyAnimation,
    QRectF,
    QSize,
    Qt,
    QTimer,
    QVariantAnimation,
    Signal,
)
from PySide6.QtGui import (
    QAction,
    QColor,
    QConicalGradient,
    QDragEnterEvent,
    QDropEvent,
    QFont,
    QIcon,
    QImage,
    QLinearGradient,
    QPainter,
    QPainterPath,
    QPen,
    QPixmap,
    QRadialGradient,
)
from PySide6.QtWidgets import (
    QApplication,
    QCheckBox,
    QDialog,
    QFileDialog,
    QFrame,
    QGraphicsOpacityEffect,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QMainWindow,
    QMenu,
    QMessageBox,
    QPushButton,
    QStackedWidget,
    QSystemTrayIcon,
    QVBoxLayout,
    QWidget,
)

from server import SwipeCastServer, get_current_desktop_name

BASE_DIR = Path(__file__).resolve().parent
ICON_PATH = BASE_DIR / "assets" / "swipecast.ico"
LOGO_PATH = BASE_DIR / "assets" / "swipecast.png"

DARK_QSS = """
QMainWindow {
  background-color: #171619;
  color: #f4f4f6;
  font-family: "Segoe UI", sans-serif;
  font-size: 13px;
}
QLabel { color: #f4f4f6; background: transparent; }
QLabel[muted="true"] { color: #a3a0ab; font-size: 12px; }
QCheckBox { color: #e4e4e7; spacing: 8px; font-weight: 600; background: transparent; font-size: 11.5px; }
QCheckBox::indicator { width: 15px; height: 15px; border-radius: 5px; border: 1px solid rgba(255,255,255,0.28); background: rgba(255,255,255,0.08); }
QCheckBox::indicator:checked { background: #d8df54; border-color: #d8df54; }
QFrame#ShellPanel {
  background-color: qlineargradient(x1:0, y1:0, x2:1, y2:1, stop:0 rgba(58, 55, 62, 218), stop:0.55 rgba(44, 41, 46, 224), stop:1 rgba(34, 33, 38, 232));
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 26px;
}
QFrame#ObsidianRail {
  background-color: #121215;
  border: 1px solid rgba(255, 255, 255, 0.08);
  border-radius: 18px;
}
QFrame#BentoCard {
  background-color: qlineargradient(x1:0, y1:0, x2:1, y2:1, stop:0 rgba(255, 255, 255, 0.075), stop:1 rgba(255, 255, 255, 0.03));
  border: 1px solid rgba(255, 255, 255, 0.13);
  border-radius: 22px;
}
QFrame#HeroBentoCard {
  background-color: qlineargradient(x1:0, y1:0, x2:1, y2:1, stop:0 rgba(124, 126, 146, 0.34), stop:0.55 rgba(154, 102, 74, 0.28), stop:1 rgba(72, 62, 68, 0.36));
  border: 1px solid rgba(255, 255, 255, 0.18);
  border-radius: 22px;
}
QFrame#HeroDock {
  background-color: rgba(255, 255, 255, 0.11);
  border: 1px solid rgba(255, 255, 255, 0.20);
  border-radius: 16px;
}
QFrame#NestedGlass {
  background-color: rgba(255, 255, 255, 0.085);
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 18px;
}
QFrame#ToastBanner {
  background-color: rgba(20, 20, 24, 242);
  border: 1px solid rgba(255, 255, 255, 0.24);
  border-radius: 16px;
}
QListWidget {
  background: transparent;
  background-color: transparent;
  border: none;
  color: #f4f4f6;
  outline: none;
}
QListWidget::viewport {
  background: transparent;
  background-color: transparent;
}
QListWidget::item {
  background-color: rgba(255, 255, 255, 0.065);
  border: 1px solid rgba(255, 255, 255, 0.09);
  border-radius: 12px;
  padding: 9px 14px;
  margin-bottom: 6px;
  color: #f4f4f6;
}
QListWidget::item:selected {
  background-color: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(216, 223, 84, 0.45);
  color: #ffffff;
}
"""


def _set_windows_app_id() -> None:
    if sys.platform == "win32":
        try:
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("SwipeCast.Pro.1")
        except Exception:
            pass


def find_scrcpy_tools() -> tuple[str | None, str | None]:
    scrcpy_bin = shutil.which("scrcpy")
    adb_bin = shutil.which("adb")
    winget_pkgs = Path(os.environ.get("LOCALAPPDATA", "")) / "Microsoft" / "WinGet" / "Packages"
    if winget_pkgs.exists():
        if not scrcpy_bin:
            hits = list(winget_pkgs.rglob("scrcpy.exe"))
            if hits:
                scrcpy_bin = str(hits[0])
        if not adb_bin:
            hits = list(winget_pkgs.rglob("adb.exe"))
            if hits:
                adb_bin = str(hits[0])
    return scrcpy_bin, adb_bin


def build_qr_pixmap(url: str, size: int = 192) -> QPixmap:
    """Build a crisp pure-black-on-white QR code with standard quiet zone for reliable camera scanning."""
    qr = qrcode.QRCode(
        version=None,
        error_correction=qrcode.constants.ERROR_CORRECT_M,
        box_size=10,
        border=3,
    )
    qr.add_data(url)
    qr.make(fit=True)
    img: Image.Image = qr.make_image(fill_color="#000000", back_color="#ffffff").convert("RGBA")
    img = img.resize((size, size), Image.Resampling.NEAREST)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return QPixmap.fromImage(QImage.fromData(buf.getvalue(), "PNG"))


class GlowButton(QPushButton):
    """Animated Liquid Glass & High-Contrast White Pill button matching Bento Glassmorphic aesthetic."""

    def __init__(
        self,
        text: str = "",
        accent: str = "#8a5a44",
        accent_end: str = "#5b6180",
        filled: bool = False,
        sweep: bool = False,
        white_pill: bool = False,
        parent: QWidget | None = None,
    ) -> None:
        super().__init__(text, parent)
        self._accent = QColor(accent)
        self._accent_end = QColor(accent_end)
        self._filled = filled
        self._sweep = sweep
        self._white_pill = white_pill
        self._hover = 0.0
        self._press = 0.0
        self._sweep_pos = -0.4

        self._hover_anim = QVariantAnimation(self)
        self._hover_anim.setDuration(180)
        self._hover_anim.setEasingCurve(QEasingCurve.Type.OutCubic)
        self._hover_anim.valueChanged.connect(self._on_hover)

        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setMinimumHeight(32)

    def set_filled(self, filled: bool) -> None:
        self._filled = filled
        self.update()

    def sizeHint(self) -> QSize:  # noqa: N802
        fm = self.fontMetrics()
        return QSize(max(64, fm.horizontalAdvance(self.text()) + 24), max(32, self.minimumHeight()))

    def _on_hover(self, v: float) -> None:
        self._hover = float(v)
        self.update()

    def tick(self) -> None:
        if self._sweep and self.isEnabled():
            self._sweep_pos += 0.024
            if self._sweep_pos > 1.8:
                self._sweep_pos = -0.5
            self.update()

    def enterEvent(self, event) -> None:  # noqa: N802
        self._hover_anim.stop()
        self._hover_anim.setStartValue(self._hover)
        self._hover_anim.setEndValue(1.0)
        self._hover_anim.start()
        super().enterEvent(event)

    def leaveEvent(self, event) -> None:  # noqa: N802
        self._hover_anim.stop()
        self._hover_anim.setStartValue(self._hover)
        self._hover_anim.setEndValue(0.0)
        self._hover_anim.start()
        super().leaveEvent(event)

    def mousePressEvent(self, event) -> None:  # noqa: N802
        self._press = 1.0
        self.update()
        super().mousePressEvent(event)

    def mouseReleaseEvent(self, event) -> None:  # noqa: N802
        self._press = 0.0
        self.update()
        super().mouseReleaseEvent(event)

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        inset = 1.5 + self._press * 1.2
        rect = QRectF(inset, inset, self.width() - inset * 2, self.height() - inset * 2)
        rad = rect.height() / 2.0

        if self._white_pill:
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(255, 255, 255, int(242 + 13 * self._hover)))
            p.drawRoundedRect(rect, rad, rad)
            p.setPen(QColor("#111216"))
            font = p.font()
            font.setBold(True)
            p.setFont(font)
            p.drawText(rect, Qt.AlignmentFlag.AlignCenter, self.text())
            return

        # Caustic glass shadow
        caustic = QRadialGradient(rect.center().x(), rect.bottom(), rect.width() * 0.58)
        ca1 = QColor(self._accent)
        ca1.setAlpha(int((95 if self._filled else 38) + 65 * self._hover))
        ca2 = QColor(self._accent_end)
        ca2.setAlpha(0)
        caustic.setColorAt(0.0, ca1)
        caustic.setColorAt(1.0, ca2)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(caustic)
        p.drawRoundedRect(rect.adjusted(-1, 2, 1, 3), rad, rad)

        clip = QPainterPath()
        clip.addRoundedRect(rect, rad, rad)
        p.setClipPath(clip)

        body = QLinearGradient(rect.left(), rect.top(), rect.right(), rect.bottom())
        top_c = QColor(46, 44, 52, 225) if not self._filled else self._accent.darker(130)
        bot_c = QColor(24, 23, 28, 235) if not self._filled else self._accent_end.darker(125)
        if self._hover > 0.05:
            top_c = top_c.lighter(100 + int(20 * self._hover))
            bot_c = bot_c.lighter(100 + int(22 * self._hover))
        body.setColorAt(0.0, top_c)
        body.setColorAt(1.0, bot_c)
        p.fillRect(rect, body)

        spec_r = QRectF(rect.left() + 4, rect.top() + 1.2, rect.width() - 8, rect.height() * 0.42)
        spec = QLinearGradient(0, spec_r.top(), 0, spec_r.bottom())
        spec.setColorAt(0.0, QColor(255, 255, 255, int(75 + 40 * self._hover)))
        spec.setColorAt(1.0, QColor(255, 255, 255, 0))
        p.setBrush(spec)
        p.drawRoundedRect(spec_r, rad, rad)

        if self._sweep or self._hover > 0.15:
            sx = rect.width() * (self._sweep_pos if self._sweep else 0.5)
            alpha = 65 if self._sweep else int(30 * self._hover)
            sheen = QLinearGradient(sx - 45, 0, sx + 45, rect.height())
            sheen.setColorAt(0.0, QColor(255, 255, 255, 0))
            sheen.setColorAt(0.5, QColor(255, 255, 255, alpha))
            sheen.setColorAt(1.0, QColor(255, 255, 255, 0))
            p.fillRect(rect, sheen)

        p.setClipping(False)
        rim = QLinearGradient(0, rect.top(), 0, rect.bottom())
        rim.setColorAt(0.0, QColor(255, 255, 255, int(110 + 70 * self._hover)))
        rim_bot = QColor(self._accent if self._filled else "#ffffff")
        rim_bot.setAlpha(int((165 if self._filled else 38) + 45 * self._hover))
        rim.setColorAt(1.0, rim_bot)
        p.setPen(QPen(rim, 1.2))
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawRoundedRect(rect, rad, rad)

        p.setPen(QColor("#f5f5f7"))
        font = p.font()
        font.setBold(True)
        p.setFont(font)
        p.drawText(rect, Qt.AlignmentFlag.AlignCenter, self.text())


class FrostedFrame(QFrame):
    """Real QPainter frosted glass container guaranteeing translucent fills & specular rims."""

    def __init__(self, kind: str = "card", radius: float = 20.0, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self._kind = kind
        self._radius = radius

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        r = QRectF(0.75, 0.75, self.width() - 1.5, self.height() - 1.5)
        rad = self._radius

        if self._kind == "rail":
            p.setBrush(QColor(17, 17, 21, 244))
            p.setPen(QPen(QColor(255, 255, 255, 24), 1.0))
            p.drawRoundedRect(r, rad, rad)
            return

        if self._kind == "shell":
            bg = QLinearGradient(0, 0, r.width(), r.height())
            bg.setColorAt(0.0, QColor(58, 55, 64, 198))
            bg.setColorAt(0.55, QColor(42, 40, 46, 208))
            bg.setColorAt(1.0, QColor(30, 29, 34, 218))
            p.setBrush(bg)
            p.setPen(QPen(QColor(255, 255, 255, 38), 1.2))
            p.drawRoundedRect(r, rad, rad)
            return

        if self._kind == "hero":
            bg = QLinearGradient(0, 0, r.width(), r.height())
            bg.setColorAt(0.0, QColor(122, 125, 148, 92))
            bg.setColorAt(0.55, QColor(156, 102, 74, 78))
            bg.setColorAt(1.0, QColor(68, 58, 64, 96))
            p.setBrush(bg)
            rim = QLinearGradient(0, 0, 0, r.height())
            rim.setColorAt(0.0, QColor(255, 255, 255, 64))
            rim.setColorAt(1.0, QColor(255, 255, 255, 26))
            p.setPen(QPen(rim, 1.2))
            p.drawRoundedRect(r, rad, rad)
            return

        if self._kind == "dock":
            bg = QLinearGradient(0, 0, r.width(), r.height())
            bg.setColorAt(0.0, QColor(255, 255, 255, 34))
            bg.setColorAt(1.0, QColor(255, 255, 255, 18))
            p.setBrush(bg)
            p.setPen(QPen(QColor(255, 255, 255, 58), 1.1))
            p.drawRoundedRect(r, rad, rad)
            return

        if self._kind == "nested":
            p.setBrush(QColor(255, 255, 255, 24))
            p.setPen(QPen(QColor(255, 255, 255, 42), 1.1))
            p.drawRoundedRect(r, rad, rad)
            return

        # Default "card"
        bg = QLinearGradient(0, 0, r.width(), r.height())
        bg.setColorAt(0.0, QColor(255, 255, 255, 22))
        bg.setColorAt(1.0, QColor(255, 255, 255, 10))
        p.setBrush(bg)
        rim = QLinearGradient(0, 0, 0, r.height())
        rim.setColorAt(0.0, QColor(255, 255, 255, 46))
        rim.setColorAt(1.0, QColor(255, 255, 255, 20))
        p.setPen(QPen(rim, 1.1))
        p.drawRoundedRect(r, rad, rad)


class GlassBackdropWidget(QWidget):
    """Outer studio canvas with warm bronze & lavender smoky radial lighting (no neon space glare)."""

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, h = self.width(), self.height()
        p.fillRect(0, 0, w, h, QColor("#171619"))

        g_bronze = QRadialGradient(w * 0.42, h * 0.46, max(w, h) * 0.55)
        g_bronze.setColorAt(0.0, QColor(156, 94, 62, 68))
        g_bronze.setColorAt(0.6, QColor(90, 62, 54, 24))
        g_bronze.setColorAt(1.0, QColor(0, 0, 0, 0))
        p.fillRect(0, 0, w, h, g_bronze)

        g_lav = QRadialGradient(w * 0.22, h * 0.28, max(w, h) * 0.48)
        g_lav.setColorAt(0.0, QColor(102, 108, 138, 56))
        g_lav.setColorAt(1.0, QColor(0, 0, 0, 0))
        p.fillRect(0, 0, w, h, g_lav)


class RailIconButton(QPushButton):
    """Minimal vector-drawn icon button inside the left obsidian rail dock."""

    def __init__(self, icon_kind: str, tip: str, checkable: bool = True, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self._kind = icon_kind
        self._hover = False
        self._dot = icon_kind == "bell"
        self.setToolTip(tip)
        self.setCheckable(checkable)
        self.setFixedSize(40, 40)
        self.setCursor(Qt.CursorShape.PointingHandCursor)

    def enterEvent(self, event) -> None:  # noqa: N802
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event) -> None:  # noqa: N802
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        active = self.isChecked()
        r = QRectF(3, 3, self.width() - 6, self.height() - 6)
        if active or self._hover:
            p.setBrush(QColor(255, 255, 255, 34 if active else 18))
            p.setPen(QPen(QColor(255, 255, 255, 55 if active else 22), 1.0))
            p.drawRoundedRect(r, 11.0, 11.0)

        col = QColor("#ffffff" if active else ("#e4e4e7" if self._hover else "#9b99a3"))
        p.setPen(QPen(col, 1.7, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap, Qt.PenJoinStyle.RoundJoin))
        p.setBrush(Qt.BrushStyle.NoBrush)
        cx, cy = self.width() / 2.0, self.height() / 2.0

        if self._kind == "logo":
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor("#ffffff"))
            for dx, dy in ((0, -5.5), (0, 5.5), (-5.5, 0), (5.5, 0)):
                p.drawEllipse(QPointF(cx + dx, cy + dy), 3.6, 3.6)
            return
        if self._kind == "home":
            for bx in (-6, 1):
                for by in (-6, 1):
                    p.drawRoundedRect(QRectF(cx + bx, cy + by, 5, 5), 1.5, 1.5)
        elif self._kind == "swipe":
            p.drawRoundedRect(QRectF(cx - 7, cy - 5, 14, 11), 2.5, 2.5)
            p.drawLine(QPointF(cx, cy + 3), QPointF(cx, cy - 2))
            p.drawLine(QPointF(cx - 3, cy), QPointF(cx, cy - 2))
            p.drawLine(QPointF(cx + 3, cy), QPointF(cx, cy - 2))
        elif self._kind == "mirror":
            p.drawRoundedRect(QRectF(cx - 5, cy - 8, 10, 16), 2.2, 2.2)
            p.drawLine(QPointF(cx - 1.5, cy + 5), QPointF(cx + 1.5, cy + 5))
        elif self._kind == "pair":
            for bx, by in ((-6, -6), (2, -6), (-6, 2)):
                p.drawRect(QRectF(cx + bx, cy + by, 4.2, 4.2))
            p.drawRect(QRectF(cx + 2, cy + 2, 4.2, 4.2))
        elif self._kind == "bell":
            p.drawRoundedRect(QRectF(cx - 5.5, cy - 5.5, 11, 9.5), 4.0, 4.0)
            p.drawLine(QPointF(cx - 7, cy + 4), QPointF(cx + 7, cy + 4))
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor("#f97316"))
            p.drawEllipse(QPointF(cx + 5.5, cy - 5.5), 2.8, 2.8)
        elif self._kind == "gear":
            p.drawEllipse(QPointF(cx, cy), 4.2, 4.2)
            for k in range(6):
                ang = k * math.pi / 3.0
                p.drawLine(
                    QPointF(cx + math.cos(ang) * 5.2, cy + math.sin(ang) * 5.2),
                    QPointF(cx + math.cos(ang) * 7.6, cy + math.sin(ang) * 7.6),
                )


class TelemetrySplineWidget(QWidget):
    """Smooth Bezier dual-line Bento activity chart matching 'Active Users right now' card."""

    def __init__(self, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setMinimumHeight(130)
        self._series_a = [22.0, 34.0, 28.0, 44.0, 36.0, 52.0, 40.0]
        self._series_b = [14.0, 22.0, 30.0, 18.0, 40.0, 59.0, 31.0]
        self._badge_txt = "Ready"
        self._phase = 0.0

    def push_sample(self, val: float, badge: str) -> None:
        self._series_b = self._series_b[1:] + [max(8.0, min(68.0, val))]
        self._badge_txt = badge
        self.update()

    def tick(self) -> None:
        self._phase = (self._phase + 0.03) % (2.0 * math.pi)
        self.update()

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, h = float(self.width()), float(self.height())
        if w < 80 or h < 60:
            return
        left_pad, right_pad, top_pad, bot_pad = 30.0, 14.0, 22.0, 22.0
        cw = w - left_pad - right_pad
        ch = h - top_pad - bot_pad

        # Y-axis subtle labels
        p.setPen(QColor("#8e8c96"))
        p.setFont(QFont("Segoe UI", 8))
        for idx, lbl in enumerate(("60", "40", "20", "0")):
            yy = top_pad + (ch * idx) / 3.0
            p.drawText(QRectF(0, yy - 7, 24, 14), Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter, lbl)

        def to_pts(vals: list[float]) -> list[QPointF]:
            n = max(1, len(vals) - 1)
            pts: list[QPointF] = []
            for i, v in enumerate(vals):
                px = left_pad + (cw * i) / n
                py = top_pad + ch * (1.0 - max(0.0, min(68.0, v)) / 68.0)
                if i == len(vals) - 2:
                    py += math.sin(self._phase) * 2.5
                pts.append(QPointF(px, py))
            return pts

        pts_a = to_pts(self._series_a)
        pts_b = to_pts(self._series_b)

        # Highlight vertical glass column under peak point
        hl = pts_b[-2]
        col_r = QRectF(hl.x() - 16, top_pad + 6, 32, ch - 6)
        col_g = QLinearGradient(0, col_r.top(), 0, col_r.bottom())
        col_g.setColorAt(0.0, QColor(255, 255, 255, 38))
        col_g.setColorAt(1.0, QColor(255, 255, 255, 4))
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(col_g)
        p.drawRoundedRect(col_r, 12.0, 12.0)

        def draw_spline(pts: list[QPointF], color: QColor, width: float) -> None:
            path = QPainterPath(pts[0])
            for i in range(len(pts) - 1):
                c1 = QPointF((pts[i].x() + pts[i + 1].x()) * 0.5, pts[i].y())
                c2 = QPointF((pts[i].x() + pts[i + 1].x()) * 0.5, pts[i + 1].y())
                path.cubicTo(c1, c2, pts[i + 1])
            p.setPen(QPen(color, width, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawPath(path)

        draw_spline(pts_a, QColor(240, 240, 245, 195), 1.6)
        draw_spline(pts_b, QColor("#d8df54"), 2.1)

        # Peak dot & dark floating badge pill (like '59')
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor("#d8df54"))
        p.drawEllipse(hl, 4.0, 4.0)
        badge_r = QRectF(hl.x() - 24, max(2.0, hl.y() - 24), 48, 18)
        p.setBrush(QColor("#0c0c0e"))
        p.drawRoundedRect(badge_r, 9.0, 9.0)
        p.setPen(QColor("#f5f5f7"))
        p.setFont(QFont("Segoe UI", 8, QFont.Weight.Bold))
        p.drawText(badge_r, Qt.AlignmentFlag.AlignCenter, self._badge_txt)

        # Bottom labels
        p.setPen(QColor("#8e8c96"))
        p.setFont(QFont("Segoe UI", 8))
        for i, xl in enumerate(("Idle", "Sync", "Link", "Peak")):
            xx = left_pad + (cw * i) / 3.0 - 14
            p.drawText(QRectF(xx, h - 18, 34, 16), Qt.AlignmentFlag.AlignCenter, xl)


class AnimatedQrFrame(QWidget):
    """High-contrast scannable QR container with animated Rose-Gold outer border glow."""

    def __init__(self, qr_size: int = 136, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setFixedSize(qr_size, qr_size)
        self._pix: QPixmap | None = None
        self._angle = 0.0

    def set_qr(self, pix: QPixmap) -> None:
        self._pix = pix
        self.update()

    def tick(self) -> None:
        self._angle = (self._angle + 1.8) % 360.0
        self.update()

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        rect = QRectF(3, 3, self.width() - 6, self.height() - 6)

        conic = QConicalGradient(rect.center(), self._angle)
        conic.setColorAt(0.0, QColor(255, 255, 255, 190))
        conic.setColorAt(0.4, QColor("#d8df54"))
        conic.setColorAt(0.75, QColor("#b4714c"))
        conic.setColorAt(1.0, QColor(255, 255, 255, 190))
        p.setPen(QPen(conic, 2.4))
        p.setBrush(QColor("#ffffff"))
        p.drawRoundedRect(rect, 14.0, 14.0)

        # Keep QR interior 100% pure unobstructed white/black so every phone camera scans instantaneously
        if self._pix:
            px = (self.width() - self._pix.width()) / 2.0
            py = (self.height() - self._pix.height()) / 2.0
            p.drawPixmap(QPointF(px, py), self._pix)


class RadarBeacon(QWidget):
    """Animated pulsing radar beacon indicating live Wi-Fi phone connection."""

    def __init__(self, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setFixedSize(22, 22)
        self._phase = 0.0
        self._connected = False

    def set_connected(self, connected: bool) -> None:
        self._connected = connected
        self.update()

    def tick(self) -> None:
        self._phase = (self._phase + (0.16 if self._connected else 0.09)) % (2.0 * math.pi)
        self.update()

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        cx, cy = self.width() / 2.0, self.height() / 2.0
        base_c = QColor("#10b981" if self._connected else "#fbbf24")
        wave = (math.sin(self._phase) + 1.0) * 0.5
        r = 5.0 + wave * 5.2
        grad = QRadialGradient(cx, cy, r)
        c1 = QColor(base_c)
        c1.setAlpha(int(160 * (1.0 - wave * 0.6)))
        c2 = QColor(base_c)
        c2.setAlpha(0)
        grad.setColorAt(0.0, c1)
        grad.setColorAt(1.0, c2)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(grad)
        p.drawEllipse(QPointF(cx, cy), r, r)
        p.setBrush(base_c)
        p.drawEllipse(QPointF(cx, cy), 4.0, 4.0)


class ProCastStage(QWidget):
    """Pro animated cinema stage with aurora orbs, floating particles, holographic rings, and shockwave."""

    def __init__(self, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setMinimumHeight(210)
        self._pixmap: QPixmap | None = None
        self._text_msg: str | None = None
        self._badge: str = ""
        self._drag_over = False

        self._phase = 0.0
        self._idle_angle = 0.0
        self._reveal = 1.0
        self._shock = -1.0
        self._sheen = -1.0

        self._particles = [(0.15 + i * 0.11, (i * 0.17) % 1.0) for i in range(8)]

        self._reveal_anim = QVariantAnimation(self)
        self._reveal_anim.setDuration(420)
        self._reveal_anim.setEasingCurve(QEasingCurve.Type.OutBack)
        self._reveal_anim.valueChanged.connect(self._on_reveal)

        self._shock_anim = QVariantAnimation(self)
        self._shock_anim.setDuration(720)
        self._shock_anim.setEasingCurve(QEasingCurve.Type.OutCubic)
        self._shock_anim.valueChanged.connect(self._on_shock)
        self._shock_anim.finished.connect(self._end_shock)

    def _on_reveal(self, v: float) -> None:
        self._reveal = float(v)
        self.update()

    def _on_shock(self, v: float) -> None:
        self._shock = float(v)
        self._sheen = float(v)
        self.update()

    def _end_shock(self) -> None:
        self._shock = -1.0
        self._sheen = -1.0
        self.update()

    def tick(self) -> None:
        self._phase = (self._phase + 0.03) % (2.0 * math.pi)
        self._idle_angle = (self._idle_angle + 1.8) % 360.0
        self._particles = [(x, (y - 0.008) % 1.0) for (x, y) in self._particles]
        self.update()

    def set_drag_over(self, val: bool) -> None:
        self._drag_over = val
        self.update()

    def show_pixmap(self, pix: QPixmap, badge: str = "", animate: bool = True) -> None:
        self._pixmap = pix
        self._text_msg = None
        self._badge = badge
        if animate:
            self._reveal_anim.stop()
            self._reveal_anim.setStartValue(0.80)
            self._reveal_anim.setEndValue(1.0)
            self._reveal_anim.start()
            self._shock_anim.stop()
            self._shock_anim.setStartValue(0.0)
            self._shock_anim.setEndValue(1.0)
            self._shock_anim.start()
        else:
            self._reveal = 1.0
            self.update()

    def show_text(self, txt: str, badge: str = "Copied to Clipboard") -> None:
        self._pixmap = None
        self._text_msg = txt
        self._badge = badge
        self._shock_anim.stop()
        self._shock_anim.setStartValue(0.0)
        self._shock_anim.setEndValue(1.0)
        self._shock_anim.start()

    def clear_stage(self) -> None:
        self._pixmap = None
        self._text_msg = None
        self._badge = ""
        self.update()

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform)

        rect = QRectF(1.0, 1.0, self.width() - 2.0, self.height() - 2.0)
        clip = QPainterPath()
        clip.addRoundedRect(rect, 18.0, 18.0)
        p.setClipPath(clip)

        # Transparent warm frosted hero showcase blending cleanly into HeroBentoCard
        bg = QLinearGradient(0, 0, rect.width(), rect.height())
        bg.setColorAt(0.0, QColor(255, 255, 255, 14))
        bg.setColorAt(1.0, QColor(18, 17, 22, 42))
        p.fillRect(rect, bg)

        ox = rect.width() * (0.62 + 0.14 * math.sin(self._phase))
        oy = rect.height() * (0.45 + 0.12 * math.cos(self._phase * 0.8))
        aur = QRadialGradient(ox, oy, rect.width() * 0.50)
        aur.setColorAt(0.0, QColor(188, 118, 78, 52))
        aur.setColorAt(0.65, QColor(115, 119, 144, 24))
        aur.setColorAt(1.0, QColor(0, 0, 0, 0))
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(aur)
        p.drawEllipse(QPointF(ox, oy), rect.width() * 0.50, rect.width() * 0.50)

        cx, cy = rect.center().x(), rect.center().y()

        if self._pixmap is not None:
            dpr = max(1.0, float(self.devicePixelRatioF()))
            avail_w = (rect.width() - 24) * self._reveal * dpr
            avail_h = (rect.height() - 44) * self._reveal * dpr
            scaled = self._pixmap.scaled(
                max(60, int(avail_w)),
                max(60, int(avail_h)),
                Qt.AspectRatioMode.KeepAspectRatio,
                Qt.TransformationMode.SmoothTransformation,
            )
            scaled.setDevicePixelRatio(dpr)
            px = cx - (scaled.width() / dpr) / 2.0
            py = cy - (scaled.height() / dpr) / 2.0
            p.drawPixmap(QPointF(px, py), scaled)
        elif self._text_msg is not None:
            p.setPen(QColor("#f4f4f6"))
            p.setFont(QFont("Segoe UI", 14, QFont.Weight.Bold))
            p.drawText(rect.adjusted(28, 28, -28, -28), Qt.AlignmentFlag.AlignCenter | Qt.TextFlag.TextWordWrap, self._text_msg)
        else:
            # Editorial Hero Showcase matching reference hero card
            p.setPen(QColor(228, 226, 232, 165))
            p.setFont(QFont("Segoe UI", 9, QFont.Weight.DemiBold))
            p.drawText(QRectF(22, 18, rect.width() * 0.65, 20), Qt.AlignmentFlag.AlignLeft, "Instant Studio Hub")

            p.setPen(QColor("#ffffff"))
            p.setFont(QFont("Segoe UI", 22, QFont.Weight.Bold))
            p.drawText(QRectF(22, 42, rect.width() * 0.65, 72), Qt.AlignmentFlag.AlignLeft, "Optimize Your\nMedia Cast")

            p.setPen(QColor("#c7c4ce"))
            p.setFont(QFont("Segoe UI", 10))
            p.drawText(
                QRectF(22, 118, rect.width() * 0.62, 54),
                Qt.AlignmentFlag.AlignLeft | Qt.TextFlag.TextWordWrap,
                "Swipe photos/videos UP from phone, drop files here, or start Wireless Mirror.",
            )

            # Soft glass concentric focus rings on right side
            rcx, rcy = rect.width() * 0.78, rect.height() * 0.50
            for rad_r in (34.0, 56.0, 78.0):
                p.setPen(QPen(QColor(255, 255, 255, 26), 1.2))
                p.setBrush(Qt.BrushStyle.NoBrush)
                p.drawEllipse(QPointF(rcx, rcy), rad_r, rad_r)
            sweep_grad = QConicalGradient(rcx, rcy, self._idle_angle)
            sweep_grad.setColorAt(0.0, QColor(216, 223, 84, 210))
            sweep_grad.setColorAt(0.35, QColor(255, 255, 255, 165))
            sweep_grad.setColorAt(0.7, QColor(255, 255, 255, 0))
            sweep_grad.setColorAt(1.0, QColor(216, 223, 84, 210))
            p.setPen(QPen(sweep_grad, 2.8))
            p.drawEllipse(QPointF(rcx, rcy), 34.0, 34.0)
            p.setPen(QColor("#f5f5f7"))
            p.setFont(QFont("Segoe UI", 18))
            p.drawText(QRectF(rcx - 24, rcy - 24, 48, 48), Qt.AlignmentFlag.AlignCenter, "🚀")

        # Arrival shockwave + soft ivory light sheen
        if 0.0 <= self._shock <= 1.0:
            max_r = max(rect.width(), rect.height()) * 0.65
            sr = 24.0 + max_r * self._shock
            alpha = int(165 * (1.0 - self._shock))
            p.setPen(QPen(QColor(216, 223, 84, alpha), 3.4))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(QPointF(cx, cy), sr, sr)

            sx = rect.width() * (self._sheen * 1.3 - 0.15)
            sheen = QLinearGradient(sx - 90, 0, sx + 90, rect.height())
            sheen.setColorAt(0.0, QColor(255, 255, 255, 0))
            sheen.setColorAt(0.5, QColor(255, 255, 255, int(55 * (1.0 - self._sheen))))
            sheen.setColorAt(1.0, QColor(255, 255, 255, 0))
            p.setPen(Qt.PenStyle.NoPen)
            p.fillRect(rect, sheen)

        if self._badge:
            pill = QRectF(14, rect.height() - 36, min(rect.width() - 28, 460), 26)
            p.setPen(QPen(QColor(255, 255, 255, 45), 1.0))
            p.setBrush(QColor(18, 17, 22, 200))
            p.drawRoundedRect(pill, 13.0, 13.0)
            p.setPen(QColor("#f4f4f6"))
            p.setFont(QFont("Segoe UI", 9, QFont.Weight.Bold))
            p.drawText(pill.adjusted(12, 0, -12, 0), Qt.AlignmentFlag.AlignVCenter, self._badge)

        p.setClipping(False)
        if self._drag_over:
            p.setPen(QPen(QColor("#d8df54"), 1.8))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawRoundedRect(rect, 18.0, 18.0)


def _paint_starship_rocket(
    p: QPainter,
    cx: float,
    cy: float,
    scale: float,
    flame_power: float,
    phase_deg: float,
    smoke_y: float | None = None,
    smoke_spread: float = 0.0,
    smoke_alpha: float = 0.0,
) -> None:
    """Render sleek matte-black Starship Heavy rocket, molten plasma plume & volumetric smoke clouds."""
    # 1. Volumetric billowing smoke shelf at launch base
    if smoke_y is not None and smoke_alpha > 0.02:
        p.save()
        spread = max(45.0, smoke_spread)
        p.setPen(Qt.PenStyle.NoPen)
        # Wide dark charcoal storm clouds (left & right billows)
        dark_puffs = (
            (-0.92, 16.0, 96.0, 42.0, 195),
            (0.92, 16.0, 96.0, 42.0, 195),
            (-0.56, 6.0, 80.0, 40.0, 215),
            (0.56, 6.0, 80.0, 40.0, 215),
            (-0.28, -2.0, 62.0, 34.0, 200),
            (0.28, -2.0, 62.0, 34.0, 200),
            (0.0, 12.0, 118.0, 46.0, 210),
        )
        for dx_k, dy_off, rx, ry, base_a in dark_puffs:
            jitter = math.sin(phase_deg * 0.09 + dx_k * 5.0) * 5.0
            px = cx + dx_k * spread + jitter
            py = smoke_y + dy_off
            cg = QRadialGradient(px, py, rx)
            cg.setColorAt(0.0, QColor(48, 52, 60, int(base_a * smoke_alpha)))
            cg.setColorAt(0.55, QColor(24, 26, 31, int(base_a * 0.72 * smoke_alpha)))
            cg.setColorAt(1.0, QColor(12, 13, 16, 0))
            p.setBrush(cg)
            p.drawEllipse(QPointF(px, py), rx, ry)

        # Warm exhaust-illuminated inner silver/cream-amber smoke billows around plume impact
        lit_puffs = (
            (-0.34, 4.0, 56.0, 30.0, 185),
            (0.34, 4.0, 56.0, 30.0, 185),
            (-0.16, -4.0, 42.0, 24.0, 210),
            (0.16, -4.0, 42.0, 24.0, 210),
            (0.0, 0.0, 50.0, 26.0, 225),
        )
        for dx_k, dy_off, rx, ry, base_a in lit_puffs:
            px = cx + dx_k * spread * 0.72
            py = smoke_y + dy_off
            lg = QRadialGradient(px, py, rx)
            lg.setColorAt(0.0, QColor(255, 222, 165, int(base_a * smoke_alpha)))
            lg.setColorAt(0.45, QColor(168, 152, 136, int(base_a * 0.62 * smoke_alpha)))
            lg.setColorAt(1.0, QColor(40, 38, 44, 0))
            p.setBrush(lg)
            p.drawEllipse(QPointF(px, py), rx, ry)
        p.restore()

    # 2. Rocket body & plasma jet
    p.save()
    p.translate(cx, cy)
    p.scale(scale, scale)

    # Molten white-yellow-amber exhaust plume below twin nozzles
    if flame_power > 0.02:
        flicker = math.sin(phase_deg * 0.65) * 4.5
        f_len = (46.0 + flame_power * 78.0 + flicker)
        noz_y = 44.0

        halo = QRadialGradient(0.0, noz_y + f_len * 0.42, 42.0 + flame_power * 26.0)
        halo.setColorAt(0.0, QColor(255, 232, 148, int(min(220, 140 + flame_power * 75))))
        halo.setColorAt(0.45, QColor(245, 135, 24, int(min(170, 95 + flame_power * 55))))
        halo.setColorAt(1.0, QColor(180, 70, 12, 0))
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(halo)
        p.drawEllipse(QPointF(0.0, noz_y + f_len * 0.42), 34.0 + flame_power * 18.0, f_len * 0.72)

        # Outer golden-orange turbulent exhaust cone
        outer_f = QLinearGradient(0.0, noz_y, 0.0, noz_y + f_len)
        outer_f.setColorAt(0.0, QColor(255, 250, 210, 245))
        outer_f.setColorAt(0.35, QColor(253, 186, 48, 225))
        outer_f.setColorAt(0.78, QColor(234, 88, 12, 155))
        outer_f.setColorAt(1.0, QColor(120, 35, 5, 0))
        p.setBrush(outer_f)
        fp = QPainterPath()
        fp.moveTo(-11.5, noz_y)
        fp.quadTo(-14.0, noz_y + f_len * 0.45, -3.5 + flicker * 0.25, noz_y + f_len)
        fp.lineTo(3.5 - flicker * 0.25, noz_y + f_len)
        fp.quadTo(14.0, noz_y + f_len * 0.45, 11.5, noz_y)
        fp.closeSubpath()
        p.drawPath(fp)

        # Blinding white-hot inner plasma core
        core_len = f_len * 0.72
        core_g = QLinearGradient(0.0, noz_y, 0.0, noz_y + core_len)
        core_g.setColorAt(0.0, QColor(255, 255, 255, 255))
        core_g.setColorAt(0.55, QColor(254, 243, 160, 235))
        core_g.setColorAt(1.0, QColor(245, 158, 11, 0))
        p.setBrush(core_g)
        cp = QPainterPath()
        cp.moveTo(-6.2, noz_y)
        cp.quadTo(-7.2, noz_y + core_len * 0.55, 0.0, noz_y + core_len)
        cp.quadTo(7.2, noz_y + core_len * 0.55, 6.2, noz_y)
        cp.closeSubpath()
        p.drawPath(cp)

    # 3. Swept lower delta landing fins (left & right, dark metallic slate)
    fin_l = QPainterPath()
    fin_l.moveTo(-13.5, 4.0)
    fin_l.lineTo(-30.0, 26.0)
    fin_l.lineTo(-30.0, 48.0)
    fin_l.lineTo(-27.0, 48.0)
    fin_l.lineTo(-26.5, 30.0)
    fin_l.lineTo(-13.0, 28.0)
    fin_l.closeSubpath()
    fin_lg = QLinearGradient(-30.0, 4.0, -13.0, 48.0)
    fin_lg.setColorAt(0.0, QColor("#363a45"))
    fin_lg.setColorAt(0.5, QColor("#181a20"))
    fin_lg.setColorAt(1.0, QColor("#090a0d"))
    p.setPen(QPen(QColor(175, 185, 200, 95), 0.9))
    p.setBrush(fin_lg)
    p.drawPath(fin_l)

    fin_r = QPainterPath()
    fin_r.moveTo(13.5, 4.0)
    fin_r.lineTo(30.0, 26.0)
    fin_r.lineTo(30.0, 48.0)
    fin_r.lineTo(27.0, 48.0)
    fin_r.lineTo(26.5, 30.0)
    fin_r.lineTo(13.0, 28.0)
    fin_r.closeSubpath()
    fin_rg = QLinearGradient(13.0, 4.0, 30.0, 48.0)
    fin_rg.setColorAt(0.0, QColor("#252830"))
    fin_rg.setColorAt(0.6, QColor("#101216"))
    fin_rg.setColorAt(1.0, QColor("#060709"))
    p.setPen(QPen(QColor(120, 128, 142, 75), 0.9))
    p.setBrush(fin_rg)
    p.drawPath(fin_r)

    # 4. Twin bronze/charcoal thruster engine bells
    for bx in (-6.8, 6.8):
        bg = QLinearGradient(bx - 5.5, 36.0, bx + 5.5, 45.0)
        bg.setColorAt(0.0, QColor("#57463a"))
        bg.setColorAt(0.55, QColor("#272320"))
        bg.setColorAt(1.0, QColor("#121010"))
        bell = QPainterPath()
        bell.moveTo(bx - 4.0, 35.0)
        bell.lineTo(bx + 4.0, 35.0)
        bell.lineTo(bx + 5.8, 45.0)
        bell.lineTo(bx - 5.8, 45.0)
        bell.closeSubpath()
        p.setPen(QPen(QColor(251, 146, 60, int(110 + 130 * min(1.0, flame_power))), 1.0))
        p.setBrush(bg)
        p.drawPath(bell)

    # 5. Sleek matte-black cylindrical hull + ogive nosecone
    hull = QPainterPath()
    hull.moveTo(0.0, -66.0)
    hull.quadTo(14.5, -42.0, 14.0, -28.0)
    hull.lineTo(14.0, 36.0)
    hull.lineTo(-14.0, 36.0)
    hull.lineTo(-14.0, -28.0)
    hull.quadTo(-14.5, -42.0, 0.0, -66.0)
    hull.closeSubpath()

    hull_g = QLinearGradient(-14.5, 0.0, 14.5, 0.0)
    hull_g.setColorAt(0.0, QColor("#434856"))
    hull_g.setColorAt(0.18, QColor("#292c34"))
    hull_g.setColorAt(0.55, QColor("#14161b"))
    hull_g.setColorAt(1.0, QColor("#060709"))
    p.setPen(QPen(QColor(190, 200, 218, 85), 1.0))
    p.setBrush(hull_g)
    p.drawPath(hull)

    # Stage ring seam + center dorsal stabilizer blade
    p.setPen(QPen(QColor(115, 125, 142, 110), 1.0))
    p.drawLine(QPointF(-13.8, -28.0), QPointF(13.8, -28.0))
    spine = QPainterPath()
    spine.moveTo(-1.4, -12.0)
    spine.lineTo(1.4, -12.0)
    spine.lineTo(2.0, 48.0)
    spine.lineTo(-2.0, 48.0)
    spine.closeSubpath()
    p.setPen(QPen(QColor(170, 178, 194, 95), 0.7))
    p.setBrush(QColor("#20232b"))
    p.drawPath(spine)

    # Bottom engine heat reflect glow on fins
    if flame_power > 0.1:
        p.setPen(QPen(QColor(253, 186, 116, int(170 * min(1.0, flame_power))), 1.4))
        p.drawLine(QPointF(-13.0, 29.0), QPointF(-26.5, 31.0))
        p.drawLine(QPointF(13.0, 29.0), QPointF(26.5, 31.0))

    p.restore()


class _SwipeCardDeckCanvas(QWidget):
    """Interactive PC File Swipe canvas: grab any file card and swipe UP into the Starship Portal."""

    def __init__(self, on_launch_idx, on_switch_dir, on_files_dropped, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setAcceptDrops(True)
        self.setMinimumHeight(340)
        self._on_launch_idx = on_launch_idx
        self._on_switch_dir = on_switch_dir
        self._on_files_dropped = on_files_dropped

        self._items: list[tuple[Path, QPixmap | None, str]] = []
        self._idx = 0
        self._angle = 0.0
        self._shock = -1.0
        self._armed = False

        self._dragging = False
        self._down_pt = QPointF()
        self._drag_dx = 0.0
        self._drag_dy = 0.0
        self._fly_t = -1.0

        self._fly_anim = QVariantAnimation(self)
        self._fly_anim.setDuration(860)
        self._fly_anim.setEasingCurve(QEasingCurve.Type.Linear)
        self._fly_anim.valueChanged.connect(self._on_fly_step)
        self._fly_anim.finished.connect(self._on_fly_done)

    def set_items(self, items: list[tuple[Path, QPixmap | None, str]], idx: int) -> None:
        self._items = items
        self._idx = idx
        self.update()

    def trigger_launch(self) -> None:
        if not self._items or self._fly_anim.state() == QVariantAnimation.State.Running:
            return
        self._shock = 0.0
        self._fly_t = 0.0
        self._fly_anim.stop()
        self._fly_anim.setStartValue(0.0)
        self._fly_anim.setEndValue(1.0)
        self._fly_anim.start()

    def _on_fly_step(self, v: float) -> None:
        self._fly_t = float(v)
        self._shock = min(1.0, float(v) * 1.15)
        self.update()

    def _on_fly_done(self) -> None:
        launch_idx = self._idx
        was_running = self._fly_t >= 0.0
        self._fly_t = -1.0
        self._drag_dx = 0.0
        self._drag_dy = 0.0
        self._armed = False
        if was_running:
            self._on_launch_idx(launch_idx)
        self.update()

    def tick(self) -> None:
        self._angle = (self._angle + 2.5) % 360.0
        if self._shock >= 0.0:
            self._shock += 0.032
            if self._shock > 1.0:
                self._shock = -1.0
        self.update()

    def dragEnterEvent(self, event: QDragEnterEvent) -> None:  # noqa: N802
        if event.mimeData().hasUrls():
            event.acceptProposedAction()

    def dropEvent(self, event: QDropEvent) -> None:  # noqa: N802
        paths = [Path(u.toLocalFile()) for u in event.mimeData().urls() if Path(u.toLocalFile()).is_file()]
        if paths:
            self._on_files_dropped(paths)

    def mousePressEvent(self, event) -> None:  # noqa: N802
        if event.button() == Qt.MouseButton.LeftButton and self._items and self._fly_anim.state() != QVariantAnimation.State.Running:
            self._dragging = True
            self._down_pt = event.position()
            self._drag_dx = 0.0
            self._drag_dy = 0.0
            self.setCursor(Qt.CursorShape.ClosedHandCursor)
        super().mousePressEvent(event)

    def mouseMoveEvent(self, event) -> None:  # noqa: N802
        if self._dragging:
            d = event.position() - self._down_pt
            self._drag_dx = d.x()
            self._drag_dy = d.y()
            self._armed = self._drag_dy < -65.0
            self.update()
        super().mouseMoveEvent(event)

    def mouseReleaseEvent(self, event) -> None:  # noqa: N802
        if self._dragging:
            self._dragging = False
            self.setCursor(Qt.CursorShape.OpenHandCursor if self._items else Qt.CursorShape.ArrowCursor)
            if self._drag_dy < -65.0:
                self._armed = False
                self.trigger_launch()
            elif self._drag_dx < -70.0:
                self._drag_dx = 0.0
                self._drag_dy = 0.0
                self._on_switch_dir(1)
            elif self._drag_dx > 70.0:
                self._drag_dx = 0.0
                self._drag_dy = 0.0
                self._on_switch_dir(-1)
            else:
                self._drag_dx = 0.0
                self._drag_dy = 0.0
                self._armed = False
                self.update()
        super().mouseReleaseEvent(event)

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform)
        rect = QRectF(1.0, 1.0, self.width() - 2.0, self.height() - 2.0)

        bg = QLinearGradient(0, 0, rect.width(), rect.height())
        if self._fly_t >= 0.0:
            bg.setColorAt(0.0, QColor(14, 15, 20, 245))
            bg.setColorAt(1.0, QColor(6, 7, 10, 250))
        else:
            bg.setColorAt(0.0, QColor(42, 40, 48, 205))
            bg.setColorAt(1.0, QColor(18, 18, 22, 232))
        p.setPen(QPen(QColor("#f59e0b") if self._armed else QColor(255, 255, 255, 34), 1.4))
        p.setBrush(bg)
        p.drawRoundedRect(rect, 22.0, 22.0)

        # Top Starship Portal bar with dedicated left emblem slot (zero text overlap!)
        portal_r = QRectF(22.0, 16.0, rect.width() - 44.0, 74.0)
        p_grad = QLinearGradient(portal_r.left(), portal_r.top(), portal_r.right(), portal_r.bottom())
        p_grad.setColorAt(0.0, QColor(168, 96, 48, 125 if self._armed else 56))
        p_grad.setColorAt(1.0, QColor(78, 84, 112, 115 if self._armed else 48))
        p.setPen(QPen(QColor("#fbbf24") if self._armed else QColor(255, 255, 255, 52), 1.8 if self._armed else 1.2))
        p.setBrush(p_grad)
        p.drawRoundedRect(portal_r, 16.0, 16.0)

        pcx, pcy = portal_r.center().x(), portal_r.center().y()
        badge_cx = portal_r.left() + 34.0
        pr = 20.0
        ring = QConicalGradient(badge_cx, pcy, self._angle)
        ring.setColorAt(0.0, QColor("#fbbf24"))
        ring.setColorAt(0.5, QColor("#ffffff"))
        ring.setColorAt(1.0, QColor("#ea580c"))
        p.setPen(QPen(ring, 2.4))
        p.setBrush(QColor(16, 17, 22, 190))
        p.drawEllipse(QPointF(badge_cx, pcy), pr, pr)
        _paint_starship_rocket(p, badge_cx, pcy + 2.0, 0.24, 0.7 if self._armed else 0.35, self._angle)

        p.setPen(QColor("#fef3c7") if self._armed else QColor("#f5f5f7"))
        p.setFont(QFont("Segoe UI", 12, QFont.Weight.Bold))
        p.drawText(
            portal_r.adjusted(62.0, 0.0, -18.0, 0.0),
            Qt.AlignmentFlag.AlignCenter,
            "IGNITION ARMED — RELEASE FOR STARSHIP LAUNCH!" if self._armed else "GLASS PORTAL — Swipe Card UP to Launch to Phone",
        )

        # Ambient launchpad volumetric smoke & twin Starship ready glow at bottom while armed or launching
        arm_k = max(0.0, min(1.0, -self._drag_dy / 90.0)) if self._dragging else 0.0
        if self._fly_t >= 0.0:
            t = self._fly_t
            # Ignition phase (0..0.24): heavy smoke build & engine thrust; Ascent (0.24..1.0): Starship blasts skyward
            lift_k = 0.0 if t < 0.22 else ((t - 0.22) / 0.78) ** 2.2
            shake_x = math.sin(t * 75.0) * (3.5 * (1.0 - lift_k))
            base_ry = rect.bottom() - 155.0
            ry = base_ry - lift_k * (rect.height() + 90.0)
            r_scale = (1.12 - lift_k * 0.18) * min(1.22, max(0.85, rect.height() / 360.0))
            flame_pwr = min(1.6, 0.75 + t * 2.1)

            p.save()
            clip_p = QPainterPath()
            clip_p.addRoundedRect(rect.adjusted(2, 2, -2, -2), 20.0, 20.0)
            p.setClipPath(clip_p)

            _paint_starship_rocket(
                p,
                pcx + shake_x,
                ry,
                r_scale,
                flame_pwr,
                self._angle,
                smoke_y=rect.bottom() - 40.0,
                smoke_spread=135.0 + t * 220.0,
                smoke_alpha=min(1.0, 0.50 + math.sin(min(1.0, t * 1.15) * math.pi) * 0.75),
            )
            p.restore()
            return

        if not self._items:
            _paint_starship_rocket(
                p,
                rect.center().x(),
                rect.bottom() - 122.0,
                0.76,
                0.35,
                self._angle,
                smoke_y=rect.bottom() - 28.0,
                smoke_spread=118.0,
                smoke_alpha=0.65,
            )
            p.setPen(QColor("#e4e4e7"))
            p.setFont(QFont("Segoe UI", 12, QFont.Weight.Bold))
            p.drawText(
                QRectF(24, 96, rect.width() - 48, rect.height() - 210),
                Qt.AlignmentFlag.AlignCenter | Qt.TextFlag.TextWordWrap,
                "Drag & Drop ANY Photo, Video, Zip, or File here —\nor click '+ Add Files' below, then SWIPE card UP to Launch!",
            )
            return

        path, thumb, sz_txt = self._items[self._idx]
        scale = max(0.24, 1.0 - max(0.0, -self._drag_dy) / 700.0)

        card_w = min(380.0, rect.width() - 80.0) * scale
        card_h = max(165.0, rect.height() - 135.0) * scale
        cx = rect.center().x() + self._drag_dx * 0.7
        cy = 108.0 + (rect.height() - 122.0) * 0.5 + self._drag_dy
        cr = QRectF(cx - card_w / 2.0, cy - card_h / 2.0, card_w, card_h)

        if arm_k > 0.08:
            p.save()
            clip_p = QPainterPath()
            clip_p.addRoundedRect(rect.adjusted(2, 2, -2, -2), 20.0, 20.0)
            p.setClipPath(clip_p)
            _paint_starship_rocket(
                p,
                rect.center().x(),
                rect.bottom() - 74.0 - arm_k * 12.0,
                0.78,
                0.35 + arm_k * 0.95,
                self._angle,
                smoke_y=rect.bottom() - 16.0,
                smoke_spread=95.0 + arm_k * 110.0,
                smoke_alpha=0.35 + arm_k * 0.55,
            )
            p.restore()

        p.save()
        p.setOpacity(max(0.45, 1.0 - arm_k * 0.4))
        p.translate(cx, cy)
        p.rotate(self._drag_dx * 0.025)
        p.translate(-cx, -cy)

        p.setPen(QPen(QColor("#d8df54") if self._armed else QColor(255, 255, 255, 45), 1.6))
        p.setBrush(QColor(34, 32, 38, 235))
        p.drawRoundedRect(cr, 18.0, 18.0)

        if thumb and not thumb.isNull():
            img_r = cr.adjusted(14, 14, -14, -50)
            sc = thumb.scaled(int(max(40, img_r.width())), int(max(40, img_r.height())),
                              Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.SmoothTransformation)
            p.drawPixmap(QPointF(img_r.center().x() - sc.width() / 2.0, img_r.center().y() - sc.height() / 2.0), sc)
        else:
            p.setPen(QColor("#fbbf24"))
            p.setFont(QFont("Segoe UI", 34, QFont.Weight.Bold))
            p.drawText(cr.adjusted(12, 12, -12, -52), Qt.AlignmentFlag.AlignCenter, "📦")

        p.setPen(QColor("#f8fafc"))
        p.setFont(QFont("Segoe UI", 11, QFont.Weight.Bold))
        p.drawText(
            cr.adjusted(12, card_h - 46, -12, -6),
            Qt.AlignmentFlag.AlignCenter | Qt.TextFlag.TextSingleLine,
            f"{self._idx + 1}/{len(self._items)}  •  {path.name} ({sz_txt})",
        )
        p.restore()


class PcSwipeSenderWidget(QWidget):
    """Full interactive PC->Phone Swipe Deck tab matching the mobile Swipe Portal workflow."""

    def __init__(self, on_send_file, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self._on_send_file = on_send_file
        self._deck: list[tuple[Path, QPixmap | None, str]] = []
        self._idx = 0

        lay = QVBoxLayout(self)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(14)

        hdr_card = FrostedFrame("card", 20.0)
        hdr_lay = QHBoxLayout(hdr_card)
        hdr_lay.setContentsMargins(18, 12, 18, 12)
        h_left = QVBoxLayout()
        h_left.setSpacing(2)
        ht = QLabel("PC -> Phone Rocket Deck")
        ht.setStyleSheet("font-size: 16px; font-weight: 700; color: #ffffff;")
        hs = QLabel("Add any photo, video, ZIP, or folder — grab the card and swipe UP into the portal")
        hs.setStyleSheet("font-size: 11.5px; color: #c7c4ce;")
        h_left.addWidget(ht)
        h_left.addWidget(hs)
        hdr_lay.addLayout(h_left, 1)
        self._lbl_deck_count = QLabel("0 queued")
        self._lbl_deck_count.setStyleSheet(
            "font-size: 12px; font-weight: 700; color: #d8df54; "
            "background: rgba(255,255,255,0.09); border: 1px solid rgba(255,255,255,0.16); "
            "border-radius: 12px; padding: 5px 12px;"
        )
        hdr_lay.addWidget(self._lbl_deck_count)
        lay.addWidget(hdr_card)

        stage_card = FrostedFrame("hero", 22.0)
        sc_lay = QVBoxLayout(stage_card)
        sc_lay.setContentsMargins(12, 12, 12, 12)
        sc_lay.setSpacing(10)

        self.canvas = _SwipeCardDeckCanvas(self._launch_at, self._step_dir, self.add_paths, self)
        sc_lay.addWidget(self.canvas, 1)

        dock = FrostedFrame("dock", 16.0)
        row = QHBoxLayout(dock)
        row.setContentsMargins(12, 8, 12, 8)
        row.setSpacing(10)
        btn_add = GlowButton("+ Add Files", "#ffffff", "#ffffff", white_pill=True)
        btn_prev = GlowButton("◀ Prev", "#45434d")
        btn_swipe = GlowButton("🚀 Swipe to Phone", "#8a5a44", "#5b6180", filled=True)
        btn_next = GlowButton("Next ▶", "#45434d")
        btn_all = GlowButton("Launch All", "#3d3b44", "#26252c")

        btn_add.clicked.connect(self._pick_files)
        btn_prev.clicked.connect(lambda: self._step_dir(-1))
        btn_swipe.clicked.connect(self.canvas.trigger_launch)
        btn_next.clicked.connect(lambda: self._step_dir(1))
        btn_all.clicked.connect(self._beam_all)

        for b in (btn_add, btn_prev, btn_swipe, btn_next, btn_all):
            row.addWidget(b, 1)
        sc_lay.addWidget(dock)
        lay.addWidget(stage_card, 1)

    def tick(self) -> None:
        self.canvas.tick()

    def _pick_files(self) -> None:
        files, _ = QFileDialog.getOpenFileNames(self, "Select Any Files, Videos, or Photos to Swipe to Phone")
        if files:
            self.add_paths([Path(f) for f in files])

    def _sync_deck_ui(self) -> None:
        if hasattr(self, "_lbl_deck_count"):
            self._lbl_deck_count.setText(f"{len(self._deck)} queued")
        self.canvas.set_items(self._deck, self._idx)

    def add_paths(self, paths: list[Path]) -> None:
        for p in paths:
            if not p.is_file():
                continue
            sz = p.stat().st_size
            sz_txt = f"{sz / (1024 * 1024):.1f} MB" if sz >= 1024 * 1024 else f"{max(1, sz // 1024)} KB"
            thumb: QPixmap | None = None
            if p.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp", ".bmp"):
                pm = QPixmap(str(p))
                if not pm.isNull():
                    thumb = pm
            self._deck.append((p, thumb, sz_txt))
        if self._deck:
            self._idx = min(self._idx, len(self._deck) - 1)
            self.canvas.setCursor(Qt.CursorShape.OpenHandCursor)
        self._sync_deck_ui()

    def _step_dir(self, delta: int) -> None:
        if not self._deck:
            return
        self._idx = max(0, min(len(self._deck) - 1, self._idx + delta))
        self._sync_deck_ui()

    def _launch_at(self, idx: int) -> None:
        if 0 <= idx < len(self._deck):
            path, _thumb, _sz = self._deck.pop(idx)
            if self._idx >= len(self._deck) and self._idx > 0:
                self._idx = len(self._deck) - 1
            self._sync_deck_ui()
            self._on_send_file(path)

    def _beam_all(self) -> None:
        batch = [p for p, _, _ in self._deck]
        self._deck.clear()
        self._idx = 0
        self._sync_deck_ui()
        for p in batch:
            self._on_send_file(p)


class FullscreenCastWindow(QMainWindow):
    """True borderless fullscreen PC monitor stage for vertical or horizontal phone casting."""

    def __init__(self, on_close_cb) -> None:
        super().__init__()
        self._on_close_cb = on_close_cb
        self.setWindowTitle("SwipeCast Pro — Fullscreen Mirror")
        self.setStyleSheet("background-color: #02040a;")
        self._pixmap: QPixmap | None = None
        self._badge = ""

        central = QWidget()
        self.setCentralWidget(central)
        lay = QVBoxLayout(central)
        lay.setContentsMargins(0, 0, 0, 0)

        self.lbl_video = QLabel("Waiting for live frames...")
        self.lbl_video.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.lbl_video.setStyleSheet("color: #94a3b8; font-size: 16px; background: #02040a;")
        lay.addWidget(self.lbl_video, 1)

        # Floating exit pill at top-right
        self.btn_exit = GlowButton("✕ Exit Fullscreen (Esc)", "#ef4444", "#dc2626", filled=True, parent=self)
        self.btn_exit.clicked.connect(self.close)
        self.btn_exit.adjustSize()

    def update_frame(self, pix: QPixmap, badge: str = "") -> None:
        self._pixmap = pix
        self._badge = badge
        self._render()

    def _render(self) -> None:
        if not self._pixmap:
            return
        dpr = max(1.0, float(self.devicePixelRatioF()))
        scaled = self._pixmap.scaled(
            max(100, int(self.width() * dpr)),
            max(100, int(self.height() * dpr)),
            Qt.AspectRatioMode.KeepAspectRatio,
            Qt.TransformationMode.SmoothTransformation,
        )
        scaled.setDevicePixelRatio(dpr)
        self.lbl_video.setPixmap(scaled)

    def resizeEvent(self, event) -> None:  # noqa: N802
        super().resizeEvent(event)
        self.btn_exit.move(self.width() - self.btn_exit.width() - 20, 18)
        self.btn_exit.raise_()
        self._render()

    def mouseDoubleClickEvent(self, event) -> None:  # noqa: N802
        self.close()

    def keyPressEvent(self, event) -> None:  # noqa: N802
        if event.key() == Qt.Key.Key_Escape:
            self.close()
        super().keyPressEvent(event)

    def _force_quit_window(self) -> None:
        self.close()
        QApplication.quit()

    def closeEvent(self, event) -> None:  # noqa: N802
        if self._on_close_cb:
            self._on_close_cb()
        super().closeEvent(event)


class _LightboxImageCanvas(QWidget):
    """High-DPI interactive image viewport with zoom, rotate, and drag-pan."""

    def __init__(self, pixmap: QPixmap, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self._pix = pixmap
        self._zoom = 1.0
        self._rot = 0
        self._pan = QPointF(0.0, 0.0)
        self._drag_last: QPointF | None = None
        self.setCursor(Qt.CursorShape.OpenHandCursor)

    def adjust_zoom(self, factor: float) -> None:
        self._zoom = max(0.15, min(8.0, self._zoom * factor))
        self.update()

    def reset_view(self) -> None:
        self._zoom = 1.0
        self._rot = 0
        self._pan = QPointF(0.0, 0.0)
        self.update()

    def rotate_90(self) -> None:
        self._rot = (self._rot + 90) % 360
        self.update()

    def wheelEvent(self, event) -> None:  # noqa: N802
        dy = event.angleDelta().y()
        self.adjust_zoom(1.16 if dy > 0 else 0.86)

    def mousePressEvent(self, event) -> None:  # noqa: N802
        if event.button() == Qt.MouseButton.LeftButton:
            self._drag_last = event.position()
            self.setCursor(Qt.CursorShape.ClosedHandCursor)
        super().mousePressEvent(event)

    def mouseMoveEvent(self, event) -> None:  # noqa: N802
        if self._drag_last is not None:
            d = event.position() - self._drag_last
            self._drag_last = event.position()
            self._pan += d
            self.update()
        super().mouseMoveEvent(event)

    def mouseReleaseEvent(self, event) -> None:  # noqa: N802
        self._drag_last = None
        self.setCursor(Qt.CursorShape.OpenHandCursor)
        super().mouseReleaseEvent(event)

    def paintEvent(self, event) -> None:  # noqa: N802
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform)
        p.fillRect(self.rect(), QColor("#0d0d11"))
        if self._pix.isNull():
            return
        pw = self._pix.width() if self._rot in (0, 180) else self._pix.height()
        ph = self._pix.height() if self._rot in (0, 180) else self._pix.width()
        fit = min((self.width() - 32.0) / max(1.0, pw), (self.height() - 32.0) / max(1.0, ph), 1.0)
        sc = fit * self._zoom
        p.translate(self.width() * 0.5 + self._pan.x(), self.height() * 0.5 + self._pan.y())
        p.rotate(self._rot)
        p.scale(sc, sc)
        p.drawPixmap(QPointF(-self._pix.width() * 0.5, -self._pix.height() * 0.5), self._pix)


class ImageLightboxDialog(QDialog):
    """Frosted Bento Image Lightbox that opens received images cleanly without Windows Photos bugs."""

    def __init__(self, pixmap: QPixmap, title: str, file_path: Path | None, raw_bytes: bytes | None, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self._pix = pixmap
        self._path = file_path
        self._bytes = raw_bytes
        self.setWindowTitle(f"SwipeCast Studio Viewer — {title}")
        self.resize(1060, 740)
        self.setStyleSheet("QDialog { background-color: #131318; color: #f4f4f6; }")

        lay = QVBoxLayout(self)
        lay.setContentsMargins(14, 12, 14, 14)
        lay.setSpacing(10)

        top = FrostedFrame("dock", 16.0)
        tl = QHBoxLayout(top)
        tl.setContentsMargins(14, 8, 12, 8)
        tl.setSpacing(8)
        dim_lbl = QLabel(f"🖼️  {title}   •   {pixmap.width()}×{pixmap.height()}")
        dim_lbl.setStyleSheet("font-weight: 700; font-size: 12.5px; color: #f8fafc;")
        tl.addWidget(dim_lbl, 1)

        self.canvas = _LightboxImageCanvas(pixmap, self)
        for label, fn in (
            ("−", lambda: self.canvas.adjust_zoom(0.8)),
            ("Reset", self.canvas.reset_view),
            ("+", lambda: self.canvas.adjust_zoom(1.25)),
            ("↻ Rotate", self.canvas.rotate_90),
            ("📋 Copy", self._copy_img),
            ("💾 Save As", self._save_as),
            ("🌐 Edge", self._open_in_edge),
            ("🎨 Paint", self._open_in_paint),
            ("📂 Folder", self._open_in_explorer),
        ):
            b = GlowButton(label, "#45434d", "#2c2b32")
            b.setMinimumHeight(30)
            b.clicked.connect(fn)
            tl.addWidget(b)
        b_close = GlowButton("✕ Close", "#8a5a44", "#5b6180", filled=True)
        b_close.setMinimumHeight(30)
        b_close.clicked.connect(self.accept)
        tl.addWidget(b_close)
        lay.addWidget(top)

        frame = FrostedFrame("card", 18.0)
        fl = QVBoxLayout(frame)
        fl.setContentsMargins(6, 6, 6, 6)
        fl.addWidget(self.canvas, 1)
        lay.addWidget(frame, 1)

    def _ensure_saved_path(self) -> Path | None:
        if self._path and self._path.exists():
            return self._path
        if self._path and self._bytes:
            self._path.parent.mkdir(parents=True, exist_ok=True)
            self._path.write_bytes(self._bytes)
            return self._path
        return None

    def _copy_img(self) -> None:
        QApplication.clipboard().setPixmap(self._pix)

    def _save_as(self) -> None:
        default = str(self._path) if self._path else "image.png"
        dst, _ = QFileDialog.getSaveFileName(self, "Save Image As", default, "Images (*.png *.jpg *.jpeg *.bmp)")
        if dst:
            if self._bytes:
                Path(dst).write_bytes(self._bytes)
            else:
                self._pix.save(dst)

    def _open_in_edge(self) -> None:
        p = self._ensure_saved_path()
        if not p:
            return
        uri = p.resolve().as_uri()
        for exe in (
            r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
            r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
            r"C:\Program Files\Google\Chrome\Application\chrome.exe",
        ):
            if Path(exe).is_file():
                subprocess.Popen([exe, f"--app={uri}"], creationflags=0x08000000)
                return
        os.startfile(uri)

    def _open_in_paint(self) -> None:
        p = self._ensure_saved_path()
        if p:
            subprocess.Popen(["mspaint.exe", str(p)], creationflags=0x08000000)

    def _open_in_explorer(self) -> None:
        p = self._ensure_saved_path()
        if p:
            subprocess.Popen(["explorer", "/select,", str(p)], creationflags=0x08000000)

    def keyPressEvent(self, event) -> None:  # noqa: N802
        if event.key() == Qt.Key.Key_Escape:
            self.accept()
        super().keyPressEvent(event)


class ToastBanner(QFrame):
    """Floating toast banner with smooth opacity animation."""

    def __init__(self, parent: QWidget) -> None:
        super().__init__(parent)
        self.setObjectName("ToastBanner")
        lay = QHBoxLayout(self)
        lay.setContentsMargins(16, 10, 16, 10)
        self.lbl = QLabel("")
        self.lbl.setStyleSheet("font-weight: 700; color: #6ee7b7;")
        lay.addWidget(self.lbl)

        self._fx = QGraphicsOpacityEffect(self)
        self.setGraphicsEffect(self._fx)
        self._fx.setOpacity(0.0)
        self._anim = QPropertyAnimation(self._fx, b"opacity", self)
        self._anim.setDuration(220)
        self._anim.finished.connect(self._on_fin)
        self._t = QTimer(self)
        self._t.setSingleShot(True)
        self._t.timeout.connect(self._fade_out)
        self.hide()

    def _on_fin(self) -> None:
        if self._fx.opacity() <= 0.01:
            self.hide()

    def show_msg(self, text: str, ms: int = 2800) -> None:
        self.lbl.setText(text)
        self.adjustSize()
        p = self.parentWidget()
        if p:
            self.move(p.width() - self.width() - 24, p.height() - self.height() - 24)
        self.show()
        self.raise_()
        self._anim.stop()
        self._anim.setStartValue(self._fx.opacity())
        self._anim.setEndValue(1.0)
        self._anim.start()
        self._t.start(ms)

    def _fade_out(self) -> None:
        self._anim.stop()
        self._anim.setStartValue(self._fx.opacity())
        self._anim.setEndValue(0.0)
        self._anim.start()


class ServerBridge(QObject):
    item_received = Signal(dict)
    live_frame_ready = Signal()
    clients_changed = Signal(int)
    server_ready = Signal(str)
    quit_requested = Signal()
    show_requested = Signal()


class SwipeCastWindow(QMainWindow):
    """Main PC receiver & screen-mirror control window."""

    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle("SwipeCast Pro — Instant Mobile Cast & Live Screen Mirror")
        self.resize(1250, 840)
        self.setMinimumSize(980, 680)
        self.setAcceptDrops(True)
        if ICON_PATH.exists():
            self.setWindowIcon(QIcon(str(ICON_PATH)))

        self.bridge = ServerBridge()
        self.bridge.item_received.connect(self._on_item_received)
        self.bridge.live_frame_ready.connect(self._on_live_frame_ready)
        self.bridge.clients_changed.connect(self._on_clients_changed)
        self.bridge.server_ready.connect(self._on_server_ready)
        self.bridge.quit_requested.connect(self._force_quit_window)
        self.bridge.show_requested.connect(self._show_from_tray)
        self._really_quit = False
        self._tray_hint_shown = False

        self._live_frame_lock = threading.Lock()
        self._pending_live_frame: dict[str, Any] | None = None
        self._last_qr_ip = ""
        self._ip_check_ticks = 0
        self._recent_pushes: dict[str, float] = {}

        self.server = SwipeCastServer(
            on_item_received=self._dispatch_server_item,
            on_clients_changed=lambda n: self.bridge.clients_changed.emit(n),
            on_quit_requested=lambda: self.bridge.quit_requested.emit(),
            on_show_requested=lambda: self.bridge.show_requested.emit(),
            is_window_visible=lambda: bool(self.isVisible() and not self.isMinimized()),
        )
        self.scrcpy_path, self.adb_path = find_scrcpy_tools()
        self.history: list[dict[str, Any]] = []
        self.current_pixmap: QPixmap | None = None
        self.current_item: dict[str, Any] | None = None
        self._qr_mode = "install"
        self._frame_times: list[float] = []
        self._cast_count = 0
        self._fs_win: FullscreenCastWindow | None = None

        self._build_ui()
        self._setup_tray()
        self._start_server_thread()

        self._anim_timer = QTimer(self)
        self._anim_timer.timeout.connect(self._tick_animations)
        self._anim_timer.start(33)

    def _build_ui(self) -> None:
        central = GlassBackdropWidget()
        self.setCentralWidget(central)
        outer_lay = QHBoxLayout(central)
        outer_lay.setContentsMargins(16, 16, 16, 16)

        shell_panel = FrostedFrame("shell", 26.0)
        shell = QHBoxLayout(shell_panel)
        shell.setContentsMargins(12, 12, 16, 14)
        shell.setSpacing(16)
        outer_lay.addWidget(shell_panel)

        # ==================== SLIM OBSIDIAN ICON RAIL DOCK ====================
        rail = FrostedFrame("rail", 18.0)
        rail.setFixedWidth(56)
        rail_lay = QVBoxLayout(rail)
        rail_lay.setContentsMargins(8, 12, 8, 12)
        rail_lay.setSpacing(10)

        logo_btn = RailIconButton("logo", "SwipeCast Pro Studio", checkable=False)
        logo_btn.clicked.connect(lambda: self._switch_page(0))
        rail_lay.addWidget(logo_btn, 0, Qt.AlignmentFlag.AlignHCenter)
        rail_lay.addSpacing(8)

        self._rail_btns: list[RailIconButton] = []
        nav_defs = [
            ("home", "Studio Dashboard (Overview)"),
            ("swipe", "Swipe Files -> Phone Deck"),
            ("mirror", "Android Control & scrcpy Mirror"),
            ("pair", "QR Pairing & Other PC Setup"),
        ]
        for idx, (ikind, itip) in enumerate(nav_defs):
            rb = RailIconButton(ikind, itip, checkable=True)
            rb.setChecked(idx == 0)
            rb.clicked.connect(lambda _c=False, i=idx: self._switch_page(i))
            self._rail_btns.append(rb)
            rail_lay.addWidget(rb, 0, Qt.AlignmentFlag.AlignHCenter)

        rail_lay.addStretch()

        rb_bell = RailIconButton("bell", "Install on Another PC & Updates", checkable=False)
        rb_bell.clicked.connect(lambda: self._switch_page(3))
        rb_gear = RailIconButton("gear", "Change Save Folder", checkable=False)
        rb_gear.clicked.connect(self._change_save_dir)
        rail_lay.addWidget(rb_bell, 0, Qt.AlignmentFlag.AlignHCenter)
        rail_lay.addWidget(rb_gear, 0, Qt.AlignmentFlag.AlignHCenter)
        shell.addWidget(rail)

        # ==================== RIGHT STUDIO WORKSPACE ====================
        main_w = QWidget()
        main_lay = QVBoxLayout(main_w)
        main_lay.setContentsMargins(2, 4, 2, 2)
        main_lay.setSpacing(14)

        # Top Bento Header (Title left, circular utility pills + beacon right)
        top_hdr = QHBoxLayout()
        top_hdr.setSpacing(10)
        title_lbl = QLabel("SwipeCast Studio")
        title_lbl.setStyleSheet("font-size: 21px; font-weight: 700; color: #f5f5f7; letter-spacing: -0.3px;")
        top_hdr.addWidget(title_lbl)

        self.lbl_conn = QLabel("○ Waiting for phone...")
        self.lbl_conn.setStyleSheet(
            "font-size: 11.5px; font-weight: 700; color: #e2e8f0; "
            "background: rgba(255,255,255,0.08); border: 1px solid rgba(255,255,255,0.14); "
            "border-radius: 12px; padding: 4px 12px;"
        )
        top_hdr.addWidget(self.lbl_conn)
        top_hdr.addStretch()

        self.btn_folder = GlowButton("📁 Folder", "#5b6180", "#3a3842")
        self.btn_folder.clicked.connect(self._open_saved_folder)
        btn_top_send = GlowButton("↗ Send File", "#ffffff", "#ffffff", white_pill=True)
        btn_top_send.clicked.connect(self._send_files_to_phone)
        top_hdr.addWidget(self.btn_folder)
        top_hdr.addWidget(btn_top_send)
        self.beacon = RadarBeacon(self)
        top_hdr.addWidget(self.beacon)
        main_lay.addLayout(top_hdr)

        # Main Page Switcher (kept named self.tabs for drop-in signal compatibility)
        self.tabs = QStackedWidget()

        # ---------- PAGE 0: BENTO DASHBOARD OVERVIEW ----------
        overview_page = QWidget()
        ov_lay = QVBoxLayout(overview_page)
        ov_lay.setContentsMargins(0, 0, 0, 0)
        ov_lay.setSpacing(14)

        top_grid = QHBoxLayout()
        top_grid.setSpacing(14)

        # Top-Left Hero Frosted Bento Card
        hero_card = FrostedFrame("hero", 22.0)
        hero_lay = QVBoxLayout(hero_card)
        hero_lay.setContentsMargins(14, 14, 14, 14)
        hero_lay.setSpacing(10)

        self.stage = ProCastStage(self)
        self.stage.mouseDoubleClickEvent = lambda _ev: self._toggle_fullscreen()
        hero_lay.addWidget(self.stage, 1)

        hero_actions = QHBoxLayout()
        hero_actions.setSpacing(8)
        btn_send_phone = GlowButton("Start Cast ->", "#ffffff", "#ffffff", white_pill=True)
        btn_open_file = GlowButton("Open", "#5b6180", "#3c3a44")
        btn_copy = GlowButton("Copy", "#5b6180", "#3c3a44")
        btn_save_as = GlowButton("Save", "#5b6180", "#3c3a44")
        btn_full = GlowButton("Fullscreen", "#8a5a44", "#5b6180")
        btn_clear = GlowButton("Clear", "#443439", "#2a2024")
        btn_send_phone.clicked.connect(self._send_files_to_phone)
        btn_open_file.clicked.connect(self._open_current_file)
        btn_copy.clicked.connect(self._copy_current_image)
        btn_save_as.clicked.connect(self._save_as_current)
        btn_full.clicked.connect(self._toggle_fullscreen)
        btn_clear.clicked.connect(self._clear_stage)
        for b in (btn_send_phone, btn_open_file, btn_copy, btn_save_as, btn_full, btn_clear):
            hero_actions.addWidget(b)
        hero_actions.addStretch()
        hero_lay.addLayout(hero_actions)

        # Floating Translucent Bottom Metric Bar (exact reference image dock style)
        metric_dock = FrostedFrame("dock", 16.0)
        dock_lay = QHBoxLayout(metric_dock)
        dock_lay.setContentsMargins(14, 9, 12, 9)
        dock_lay.setSpacing(12)

        self.lbl_stat_casts, mc1 = self._make_mini_stat("● Casts", "0", "#93c5fd")
        self.lbl_stat_mode, mc2 = self._make_mini_stat("● Mode", "Idle", "#f9a8d4")
        self.lbl_stat_link, mc3 = self._make_mini_stat("● Link", "Scanning", "#86efac")
        self.lbl_stat_fps, mc4 = self._make_mini_stat("● Stream", "0 FPS", "#fde68a")
        for mc in (mc1, mc2, mc3, mc4):
            dock_lay.addWidget(mc, 1)

        btn_go_stage = GlowButton(">", "#111216", "#111216", filled=True)
        btn_go_stage.setFixedSize(34, 34)
        btn_go_stage.clicked.connect(self._toggle_fullscreen)
        dock_lay.addWidget(btn_go_stage)
        hero_lay.addWidget(metric_dock)

        top_grid.addWidget(hero_card, 58)

        # Top-Right Stacked 2 Bento Cards
        right_col = QVBoxLayout()
        right_col.setSpacing(14)

        # Right Card 1: Live Spline Chart
        chart_card = FrostedFrame("card", 22.0)
        chart_lay = QVBoxLayout(chart_card)
        chart_lay.setContentsMargins(16, 14, 16, 12)
        chart_lay.setSpacing(4)
        ch_hdr = QLabel("Live activity right now")
        ch_hdr.setStyleSheet("font-size: 13px; font-weight: 700; color: #f4f4f6;")
        chart_lay.addWidget(ch_hdr)
        self.telemetry_chart = TelemetrySplineWidget(self)
        chart_lay.addWidget(self.telemetry_chart, 1)
        right_col.addWidget(chart_card, 48)

        # Right Card 2: Quick Pair Split Bento Card (Left stats/controls + Right Nested Glass QR Box)
        pair_card = FrostedFrame("card", 22.0)
        pair_lay = QHBoxLayout(pair_card)
        pair_lay.setContentsMargins(16, 14, 14, 14)
        pair_lay.setSpacing(12)

        pair_left = QVBoxLayout()
        pair_left.setSpacing(6)
        pl_title = QLabel("Quick Pair")
        pl_title.setStyleSheet("font-size: 12.5px; font-weight: 700; color: #e4e4e7;")
        pair_left.addWidget(pl_title)

        self.lbl_pair_big = QLabel("v2.4")
        self.lbl_pair_big.setStyleSheet("font-size: 26px; font-weight: 800; color: #d8df54;")
        pair_left.addWidget(self.lbl_pair_big)

        qr_mode_row = QHBoxLayout()
        qr_mode_row.setSpacing(4)
        self.btn_qr_apk = GlowButton("APK", "#8a5a44", "#5b6180", filled=True)
        self.btn_qr_web = GlowButton("Web", "#3a3842", "#26252c", filled=False)
        self.btn_qr_ctrl = GlowButton("Pad", "#3a3842", "#26252c", filled=False)
        self.btn_qr_apk.clicked.connect(lambda: self._set_qr_mode("install"))
        self.btn_qr_web.clicked.connect(lambda: self._set_qr_mode("web"))
        self.btn_qr_ctrl.clicked.connect(lambda: self._set_qr_mode("controller"))
        for qb in (self.btn_qr_apk, self.btn_qr_web, self.btn_qr_ctrl):
            qb.setMinimumHeight(26)
            qr_mode_row.addWidget(qb, 1)
        pair_left.addLayout(qr_mode_row)

        self.chk_autosave = QCheckBox("Auto-save")
        self.chk_autosave.setChecked(True)
        self.chk_autosave.toggled.connect(lambda v: setattr(self.server, "auto_save", bool(v)))
        pair_left.addWidget(self.chk_autosave)

        btn_copy_url = GlowButton("Copy Link", "#45434d")
        btn_copy_url.setMinimumHeight(28)
        btn_copy_url.clicked.connect(self._copy_qr_url)
        pair_left.addWidget(btn_copy_url)
        pair_lay.addLayout(pair_left, 1)

        nested_qr = FrostedFrame("nested", 18.0)
        nqr_lay = QVBoxLayout(nested_qr)
        nqr_lay.setContentsMargins(10, 10, 10, 8)
        nqr_lay.setSpacing(4)
        self.qr_frame = AnimatedQrFrame(122, self)
        nqr_lay.addWidget(self.qr_frame, 0, Qt.AlignmentFlag.AlignCenter)
        self.lbl_url = QLabel("http://...")
        self.lbl_url.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.lbl_url.setMaximumWidth(140)
        self.lbl_url.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        self.lbl_url.setStyleSheet("font-size: 9.5px; font-weight: 600; color: #c7c4ce;")
        nqr_lay.addWidget(self.lbl_url)
        pair_lay.addWidget(nested_qr)

        right_col.addWidget(pair_card, 52)
        top_grid.addLayout(right_col, 42)
        ov_lay.addLayout(top_grid, 64)

        # Bottom Wide Frosted Table Card ("Recent transfers & media")
        hist_card = FrostedFrame("card", 22.0)
        hc_lay = QVBoxLayout(hist_card)
        hc_lay.setContentsMargins(18, 12, 18, 12)
        hc_lay.setSpacing(8)

        hc_top = QHBoxLayout()
        hist_lbl = QLabel("Your recent transfers in this session")
        hist_lbl.setStyleSheet("font-size: 13.5px; font-weight: 700; color: #f4f4f6;")
        hc_top.addWidget(hist_lbl)
        hc_top.addStretch()
        self.lbl_stage_info = QLabel("Ready to receive media & screen casts")
        self.lbl_stage_info.setStyleSheet("color: #a3a0ab; font-size: 11.5px;")
        hc_top.addWidget(self.lbl_stage_info)
        hc_lay.addLayout(hc_top)

        self.history_list = QListWidget()
        self.history_list.setFrameShape(QFrame.Shape.NoFrame)
        self.history_list.viewport().setAutoFillBackground(False)
        self.history_list.viewport().setStyleSheet("background: transparent;")
        self.history_list.setStyleSheet(
            "QListWidget { background: transparent; border: none; outline: none; color: #f4f4f6; }"
            "QListWidget::item { background-color: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.09); border-radius: 12px; padding: 9px 14px; margin-bottom: 6px; color: #f4f4f6; }"
            "QListWidget::item:selected { background-color: rgba(255,255,255,0.14); border: 1px solid rgba(216,223,84,0.45); color: #ffffff; }"
            "QListWidget::item:hover { background-color: rgba(255,255,255,0.10); }"
        )
        self.history_list.setMaximumHeight(135)
        self.history_list.itemClicked.connect(self._on_history_clicked)
        self.history_list.itemDoubleClicked.connect(self._on_history_double_clicked)
        hc_lay.addWidget(self.history_list)
        ov_lay.addWidget(hist_card, 36)

        self.tabs.addWidget(overview_page)

        # ---------- PAGE 1: PC -> PHONE SWIPE DECK ----------
        self.swipe_sender = PcSwipeSenderWidget(self._push_file_to_phone, self)
        self.tabs.addWidget(self.swipe_sender)

        # ---------- PAGE 2: ANDROID CONTROL & MIRROR (SCRCPY BENTO) ----------
        mirror_tab = QWidget()
        m_outer = QVBoxLayout(mirror_tab)
        m_outer.setContentsMargins(0, 0, 0, 0)
        m_outer.setSpacing(14)

        m_top = QHBoxLayout()
        m_top.setSpacing(14)

        m_hero = FrostedFrame("hero", 22.0)
        mh_lay = QVBoxLayout(m_hero)
        mh_lay.setContentsMargins(22, 20, 22, 18)
        mh_lay.setSpacing(10)

        mh_eyebrow = QLabel("60 FPS HARDWARE MIRROR")
        mh_eyebrow.setStyleSheet("font-size: 10px; font-weight: 700; color: #d8df54; letter-spacing: 0.9px;")
        mh_lay.addWidget(mh_eyebrow)

        m_hdr = QLabel("Android Control & Mirror (scrcpy)")
        m_hdr.setStyleSheet("font-size: 20px; font-weight: 800; color: #ffffff;")
        mh_lay.addWidget(m_hdr)

        m_desc = QLabel(
            "Phone ke SwipeCast app mein bina USB cable ke Wireless Live Mirror available hai.\n"
            "Full PC mouse aur keyboard se phone control karne ke liye USB Debugging ON karke scrcpy launch karein."
        )
        m_desc.setWordWrap(True)
        m_desc.setStyleSheet("color: #d4d1dc; font-size: 12.5px;")
        mh_lay.addWidget(m_desc)

        self.lbl_adb_status = QLabel("Checking connected Android devices...")
        self.lbl_adb_status.setStyleSheet("font-weight: 700; color: #d8df54; font-size: 12.5px;")
        mh_lay.addWidget(self.lbl_adb_status)
        mh_lay.addStretch()

        m_dock = FrostedFrame("dock", 16.0)
        m_btns = QHBoxLayout(m_dock)
        m_btns.setContentsMargins(12, 8, 12, 8)
        m_btns.setSpacing(10)
        self.btn_mirror_usb = GlowButton("Mirror Phone Screen ->", "#ffffff", "#ffffff", white_pill=True)
        self.btn_wifi_pair = GlowButton("Switch to Wireless ADB", "#8a5a44", "#5b6180", filled=True)
        self.btn_refresh_adb = GlowButton("Refresh", "#5b6180")
        self.btn_refresh_adb.clicked.connect(self._refresh_adb_devices)
        self.btn_mirror_usb.clicked.connect(self._launch_scrcpy)
        self.btn_wifi_pair.clicked.connect(self._enable_wireless_adb)
        m_btns.addWidget(self.btn_mirror_usb)
        m_btns.addWidget(self.btn_wifi_pair)
        m_btns.addWidget(self.btn_refresh_adb)
        m_btns.addStretch()
        mh_lay.addWidget(m_dock)
        m_top.addWidget(m_hero, 58)

        m_guide = FrostedFrame("card", 22.0)
        mg_lay = QVBoxLayout(m_guide)
        mg_lay.setContentsMargins(20, 18, 20, 18)
        mg_lay.setSpacing(10)
        mg_title = QLabel("Quick Wireless Setup")
        mg_title.setStyleSheet("font-size: 14.5px; font-weight: 700; color: #ffffff;")
        mg_lay.addWidget(mg_title)
        for num, step_t, step_s in (
            ("01", "Enable USB Debugging", "Developer Options -> USB Debugging ON karein"),
            ("02", "Plug USB Cable Once", "Detected devices mein phone dikhte hi tap Allow"),
            ("03", "Unplug & Mirror Wirelessly", "Wireless ADB click karke cable nikaal dein"),
        ):
            step_box = FrostedFrame("nested", 14.0)
            sb_lay = QHBoxLayout(step_box)
            sb_lay.setContentsMargins(12, 9, 12, 9)
            sb_lay.setSpacing(10)
            n_lbl = QLabel(num)
            n_lbl.setStyleSheet("font-size: 13px; font-weight: 800; color: #d8df54;")
            txt_col = QVBoxLayout()
            txt_col.setSpacing(1)
            st1 = QLabel(step_t)
            st1.setStyleSheet("font-size: 12px; font-weight: 700; color: #ffffff;")
            st2 = QLabel(step_s)
            st2.setStyleSheet("font-size: 11px; color: #c7c4ce;")
            txt_col.addWidget(st1)
            txt_col.addWidget(st2)
            sb_lay.addWidget(n_lbl)
            sb_lay.addLayout(txt_col, 1)
            mg_lay.addWidget(step_box)
        mg_lay.addStretch()
        m_top.addWidget(m_guide, 42)
        m_outer.addLayout(m_top, 55)

        m_dev_card = FrostedFrame("card", 22.0)
        md_lay = QVBoxLayout(m_dev_card)
        md_lay.setContentsMargins(18, 14, 18, 14)
        md_lay.setSpacing(8)
        md_hdr = QLabel("Detected Android Devices (ADB)")
        md_hdr.setStyleSheet("font-size: 13.5px; font-weight: 700; color: #f4f4f6;")
        md_lay.addWidget(md_hdr)

        self.devices_list = QListWidget()
        self.devices_list.setFrameShape(QFrame.Shape.NoFrame)
        self.devices_list.viewport().setAutoFillBackground(False)
        self.devices_list.viewport().setStyleSheet("background: transparent;")
        self.devices_list.setStyleSheet(
            "QListWidget { background: transparent; border: none; outline: none; color: #f4f4f6; }"
            "QListWidget::item { background-color: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.09); border-radius: 12px; padding: 8px 12px; margin-bottom: 5px; color: #f4f4f6; }"
            "QListWidget::item:selected { background-color: rgba(255,255,255,0.14); border: 1px solid rgba(216,223,84,0.45); color: #ffffff; }"
        )
        md_lay.addWidget(self.devices_list, 1)
        m_outer.addWidget(m_dev_card, 45)
        self.tabs.addWidget(mirror_tab)

        # ---------- PAGE 3 (4TH PAGE): SETUP, QR & MULTI-PC BENTO HUB ----------
        pair_page = QWidget()
        p4_lay = QVBoxLayout(pair_page)
        p4_lay.setContentsMargins(0, 0, 0, 0)
        p4_lay.setSpacing(14)

        p4_top = QHBoxLayout()
        p4_top.setSpacing(14)

        # Hero Card: Install on Another PC (1-Click EXE + Copy Link)
        p4_hero = FrostedFrame("hero", 22.0)
        p4h_lay = QVBoxLayout(p4_hero)
        p4h_lay.setContentsMargins(22, 20, 22, 18)
        p4h_lay.setSpacing(10)

        p4_eye = QLabel("MULTI-PC 1-CLICK INSTALLER")
        p4_eye.setStyleSheet("font-size: 10px; font-weight: 700; color: #d8df54; letter-spacing: 0.9px;")
        p4h_lay.addWidget(p4_eye)

        pp_hdr = QLabel("Setup on Phone & Another PC")
        pp_hdr.setStyleSheet("font-size: 20px; font-weight: 800; color: #ffffff;")
        p4h_lay.addWidget(pp_hdr)

        p4_sub = QLabel(
            "Doosre Windows PC ke browser mein neeche diya Phone Hotspot link (sabse reliable, Firewall-free!) ya PC LAN link kholein — SwipeCastPro_Setup.exe automatic download hoga."
        )
        p4_sub.setWordWrap(True)
        p4_sub.setStyleSheet("color: #d4d1dc; font-size: 12px;")
        p4h_lay.addWidget(p4_sub)

        phone_url_box = FrostedFrame("nested", 14.0)
        pub_lay = QVBoxLayout(phone_url_box)
        pub_lay.setContentsMargins(14, 8, 14, 8)
        pub_lay.setSpacing(2)
        pub_t = QLabel("PHONE HOTSPOT DIRECT LINK (Recommended — No Firewall Block)")
        pub_t.setStyleSheet("font-size: 9.5px; font-weight: 700; color: #86efac; letter-spacing: 0.6px;")
        self.lbl_phone_setup_url = QLabel("http://192.168.43.1:8787/pc-install")
        self.lbl_phone_setup_url.setStyleSheet("font-size: 13px; font-weight: 700; color: #d8df54;")
        self.lbl_phone_setup_url.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        pub_lay.addWidget(pub_t)
        pub_lay.addWidget(self.lbl_phone_setup_url)
        p4h_lay.addWidget(phone_url_box)

        url_box = FrostedFrame("nested", 14.0)
        ub_lay = QVBoxLayout(url_box)
        ub_lay.setContentsMargins(14, 8, 14, 8)
        ub_lay.setSpacing(2)
        ub_t = QLabel("THIS PC LAN LINK (Use after Allow Firewall on same Wi-Fi)")
        ub_t.setStyleSheet("font-size: 9.5px; font-weight: 700; color: #93c5fd; letter-spacing: 0.6px;")
        self.lbl_pc_setup_url = QLabel("http://127.0.0.1:8899/pc-setup")
        self.lbl_pc_setup_url.setStyleSheet("font-size: 12.5px; font-weight: 700; color: #f4f4f6;")
        self.lbl_pc_setup_url.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        ub_lay.addWidget(ub_t)
        ub_lay.addWidget(self.lbl_pc_setup_url)
        p4h_lay.addWidget(url_box)
        p4h_lay.addStretch()

        p4_dock = FrostedFrame("dock", 16.0)
        p4d_lay = QHBoxLayout(p4_dock)
        p4d_lay.setContentsMargins(10, 8, 10, 8)
        p4d_lay.setSpacing(8)
        btn_copy_phone_setup = GlowButton("Copy Phone Link", "#ffffff", "#ffffff", white_pill=True)
        btn_copy_phone_setup.clicked.connect(self._copy_phone_setup_url)
        btn_copy_pc_setup = GlowButton("Copy PC Link", "#5b6180")
        btn_copy_pc_setup.clicked.connect(self._copy_pc_setup_url)
        btn_open_setup_browser = GlowButton("Open Browser", "#8a5a44", "#5b6180", filled=True)
        btn_open_setup_browser.clicked.connect(self._open_pc_setup_browser)
        btn_allow_fw = GlowButton("Allow Firewall (8899)", "#3b5249", "#2a3b34")
        btn_allow_fw.clicked.connect(self._allow_firewall_port)
        p4d_lay.addWidget(btn_copy_phone_setup)
        p4d_lay.addWidget(btn_copy_pc_setup)
        p4d_lay.addWidget(btn_open_setup_browser)
        p4d_lay.addWidget(btn_allow_fw)
        p4d_lay.addStretch()
        p4h_lay.addWidget(p4_dock)
        p4_top.addWidget(p4_hero, 54)

        # Right QR Showcase Card
        p4_qr_card = FrostedFrame("card", 22.0)
        pq_lay = QHBoxLayout(p4_qr_card)
        pq_lay.setContentsMargins(20, 18, 18, 18)
        pq_lay.setSpacing(14)

        pq_left = QVBoxLayout()
        pq_left.setSpacing(8)
        pq_t = QLabel("Mobile QR Installer")
        pq_t.setStyleSheet("font-size: 15px; font-weight: 800; color: #ffffff;")
        pq_left.addWidget(pq_t)

        self.lbl_qr_note = QLabel("Phone camera se QR scan karke SwipeCast.apk install karein — open karte hi auto-connect hoga!")
        self.lbl_qr_note.setWordWrap(True)
        self.lbl_qr_note.setStyleSheet("color: #c7c4ce; font-size: 12px;")
        pq_left.addWidget(self.lbl_qr_note)

        pq_modes = QHBoxLayout()
        pq_modes.setSpacing(6)
        b_p4_apk = GlowButton("SwipeCast APK", "#8a5a44", "#5b6180", filled=True)
        b_p4_web = GlowButton("Web Swipe", "#45434d")
        b_p4_ctrl = GlowButton("OmniPad Ctrl", "#45434d")
        b_p4_apk.clicked.connect(lambda: self._set_qr_mode("install"))
        b_p4_web.clicked.connect(lambda: self._set_qr_mode("web"))
        b_p4_ctrl.clicked.connect(lambda: self._set_qr_mode("controller"))
        for qb in (b_p4_apk, b_p4_web, b_p4_ctrl):
            qb.setMinimumHeight(28)
            pq_modes.addWidget(qb, 1)
        pq_left.addLayout(pq_modes)
        pq_left.addStretch()

        b_p4_copy_qr = GlowButton("Copy Active QR Link", "#45434d")
        b_p4_copy_qr.clicked.connect(self._copy_qr_url)
        pq_left.addWidget(b_p4_copy_qr)
        pq_lay.addLayout(pq_left, 1)

        p4_qr_box = FrostedFrame("nested", 18.0)
        p4qb_lay = QVBoxLayout(p4_qr_box)
        p4qb_lay.setContentsMargins(12, 12, 12, 10)
        p4qb_lay.setSpacing(6)
        self.qr_frame_p4 = AnimatedQrFrame(154, self)
        p4qb_lay.addWidget(self.qr_frame_p4, 0, Qt.AlignmentFlag.AlignCenter)
        self.lbl_p4_qr_url = QLabel("http://...")
        self.lbl_p4_qr_url.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.lbl_p4_qr_url.setMaximumWidth(170)
        self.lbl_p4_qr_url.setStyleSheet("font-size: 10px; font-weight: 600; color: #c7c4ce;")
        p4qb_lay.addWidget(self.lbl_p4_qr_url)
        pq_lay.addWidget(p4_qr_box)
        p4_top.addWidget(p4_qr_card, 46)
        p4_lay.addLayout(p4_top, 58)

        # Bottom Row: Storage Bento Card + Network & Auto-Connect Bento Card
        p4_bot = QHBoxLayout()
        p4_bot.setSpacing(14)

        stor_card = FrostedFrame("card", 22.0)
        st_lay = QVBoxLayout(stor_card)
        st_lay.setContentsMargins(20, 16, 20, 16)
        st_lay.setSpacing(8)
        st_h = QLabel("Received Files & Save Directory")
        st_h.setStyleSheet("font-size: 14.5px; font-weight: 700; color: #ffffff;")
        st_lay.addWidget(st_h)
        self.lbl_save_dir_path = QLabel(str(self.server.save_dir))
        self.lbl_save_dir_path.setWordWrap(True)
        self.lbl_save_dir_path.setStyleSheet("font-size: 12px; color: #d8df54; font-weight: 600;")
        st_lay.addWidget(self.lbl_save_dir_path)
        st_lay.addStretch()
        st_btns = QHBoxLayout()
        st_btns.setSpacing(10)
        btn_p4_open_dir = GlowButton("Open Saved Folder", "#ffffff", "#ffffff", white_pill=True)
        btn_p4_open_dir.clicked.connect(self._open_saved_folder)
        self.btn_change_dir = GlowButton("Change Save Folder", "#5b6180")
        self.btn_change_dir.clicked.connect(self._change_save_dir)
        st_btns.addWidget(btn_p4_open_dir)
        st_btns.addWidget(self.btn_change_dir)
        st_btns.addStretch()
        st_lay.addLayout(st_btns)
        p4_bot.addWidget(stor_card, 1)

        net_card = FrostedFrame("card", 22.0)
        nt_lay = QVBoxLayout(net_card)
        nt_lay.setContentsMargins(20, 16, 20, 16)
        nt_lay.setSpacing(8)
        nt_h = QLabel("Auto-Connect Network & Bridges")
        nt_h.setStyleSheet("font-size: 14.5px; font-weight: 700; color: #ffffff;")
        nt_lay.addWidget(nt_h)
        self.lbl_net_diag = QLabel("Initializing network endpoints...")
        self.lbl_net_diag.setWordWrap(True)
        self.lbl_net_diag.setStyleSheet("font-size: 12px; color: #d4d1dc; line-height: 1.4;")
        nt_lay.addWidget(self.lbl_net_diag)
        nt_lay.addStretch()
        net_pills = QHBoxLayout()
        net_pills.setSpacing(8)
        for tag_txt in ("WS Port 8899", "UDP Beacon 8898", "Reverse 8788 Ready", "OmniPad 50505"):
            pill = QLabel(tag_txt)
            pill.setStyleSheet(
                "font-size: 10.5px; font-weight: 700; color: #c7c4ce; "
                "background: rgba(255,255,255,0.07); border: 1px solid rgba(255,255,255,0.12); "
                "border-radius: 10px; padding: 4px 10px;"
            )
            net_pills.addWidget(pill)
        net_pills.addStretch()
        nt_lay.addLayout(net_pills)
        p4_bot.addWidget(net_card, 1)
        p4_lay.addLayout(p4_bot, 42)
        self.tabs.addWidget(pair_page)

        main_lay.addWidget(self.tabs, 1)
        shell.addWidget(main_w, 1)

        self.toast = ToastBanner(self)
        self._update_qr_display()
        self._refresh_adb_devices()

    def _switch_page(self, idx: int) -> None:
        self.tabs.setCurrentIndex(idx)
        for i, rb in enumerate(self._rail_btns):
            rb.setChecked(i == idx)

    def _copy_phone_setup_url(self) -> None:
        url = self.server.phone_pc_setup_url
        QApplication.clipboard().setText(url)
        self.toast.show_msg(f"📋 Copied Phone Link: {url}")

    def _copy_pc_setup_url(self) -> None:
        url = f"http://{self.server.lan_ip}:{self.server.port}/pc-setup"
        QApplication.clipboard().setText(url)
        self.toast.show_msg("📋 PC LAN Setup Link copied!")

    def _allow_firewall_port(self) -> None:
        if sys.platform != "win32":
            return
        cmd = (
            "/c netsh advfirewall firewall delete rule name=\"SwipeCastPro\" >nul 2>&1 & "
            "netsh advfirewall firewall add rule name=\"SwipeCastPro\" dir=in action=allow protocol=TCP localport=8899-8901,50505 profile=any & "
            "netsh advfirewall firewall add rule name=\"SwipeCastPro\" dir=in action=allow protocol=UDP localport=8897,8898,50505 profile=any"
        )
        rc = ctypes.windll.shell32.ShellExecuteW(None, "runas", "cmd.exe", cmd, None, 0)
        if rc > 32:
            self.toast.show_msg("🛡️ Firewall ports (8899/8898/50505) allowed for LAN!")
        else:
            self.toast.show_msg("⚠️ Firewall update cancelled — use Phone Hotspot Link above")

    def _open_pc_setup_browser(self) -> None:
        import webbrowser
        webbrowser.open(f"http://{self.server.lan_ip}:{self.server.port}/pc-setup")

    @staticmethod
    def _make_mini_stat(label: str, val: str, dot_color: str) -> tuple[QLabel, QWidget]:
        box = QWidget()
        lay = QVBoxLayout(box)
        lay.setContentsMargins(4, 2, 4, 2)
        lay.setSpacing(1)
        v = QLabel(val)
        v.setStyleSheet("font-size: 16px; font-weight: 800; color: #ffffff;")
        t = QLabel(label)
        t.setStyleSheet(f"font-size: 10px; font-weight: 700; color: {dot_color};")
        lay.addWidget(v)
        lay.addWidget(t)
        return v, box

    def _tick_animations(self) -> None:
        self.beacon.tick()
        self.qr_frame.tick()
        if hasattr(self, "qr_frame_p4"):
            self.qr_frame_p4.tick()
        self.stage.tick()
        self.swipe_sender.tick()
        self.telemetry_chart.tick()
        self.btn_mirror_usb.tick()
        self._ip_check_ticks += 1
        if self._ip_check_ticks >= 90:
            self._ip_check_ticks = 0
            if self.server.port and self.server.lan_ip and self.server.lan_ip != self._last_qr_ip:
                self._update_qr_display()

    def _start_server_thread(self) -> None:
        self._srv_thread = threading.Thread(target=self._run_loop, daemon=True)
        self._srv_thread.start()

    def _run_loop(self) -> None:
        self._loop = asyncio.new_event_loop()
        asyncio.set_event_loop(self._loop)
        self._loop.run_until_complete(self.server.start_async(8899))
        self.bridge.server_ready.emit(self.server.mobile_url)
        try:
            self._loop.run_forever()
        finally:
            self._loop.run_until_complete(self.server.stop_async())
            self._loop.close()

    def _set_qr_mode(self, mode: str) -> None:
        self._qr_mode = mode
        if self.server.port:
            self._update_qr_display()

    def _copy_qr_url(self) -> None:
        QApplication.clipboard().setText(self.lbl_url.text())
        self.toast.show_msg("📋 Link copied to clipboard!")

    def _update_qr_display(self) -> None:
        self._last_qr_ip = self.server.lan_ip
        mode = self._qr_mode
        if mode == "controller" and self.server.has_controller_apk:
            url = self.server.controller_apk_url
            self.lbl_qr_note.setText("Phone camera se QR scan karke OmniPadPro.apk (PC Game Controller) download & install karein!")
        elif mode == "install" and self.server.has_apk:
            url = self.server.apk_url
            self.lbl_qr_note.setText("Phone camera se QR scan karke SwipeCast.apk install karein — app kholte hi PC auto-connect hoga!")
        else:
            mode = "web"
            url = self.server.mobile_url
            self.lbl_qr_note.setText("Phone browser mein Web Swipe open karne ke liye QR scan karein!")
        self.lbl_url.setText(url)
        self.qr_frame.set_qr(build_qr_pixmap(url, 110))
        if hasattr(self, "qr_frame_p4"):
            self.qr_frame_p4.set_qr(build_qr_pixmap(url, 140))
            self.lbl_p4_qr_url.setText(url)
        if hasattr(self, "lbl_phone_setup_url"):
            self.lbl_phone_setup_url.setText(self.server.phone_pc_setup_url)
        if hasattr(self, "lbl_pc_setup_url"):
            self.lbl_pc_setup_url.setText(f"http://{self.server.lan_ip}:{self.server.port}/pc-setup")
        _vc, apk_ver = self.server._read_apk_version()
        if not self.server._ws_clients and not self.server._rev_connected:
            self.lbl_pair_big.setText(f"v{apk_ver}")
        if hasattr(self, "lbl_net_diag"):
            self.lbl_net_diag.setText(
                f"PC LAN IP: {self.server.lan_ip}  •  Port: {self.server.port}\n"
                f"APK Server: {f'SwipeCast v{apk_ver} Ready' if self.server.has_apk else 'Web Mode'}  •  "
                f"OmniPad APK: {'Ready' if self.server.has_controller_apk else 'Missing'}"
            )
        self.btn_qr_apk.set_filled(mode == "install")
        self.btn_qr_web.set_filled(mode == "web")
        self.btn_qr_ctrl.set_filled(mode == "controller")

    def _on_server_ready(self, _url: str) -> None:
        self._qr_mode = "install" if self.server.has_apk else "web"
        self._update_qr_display()

    def _on_clients_changed(self, count: int) -> None:
        self.beacon.set_connected(count > 0)
        if count > 0:
            self.lbl_conn.setText(f"● {count} Linked")
            self.lbl_conn.setStyleSheet(
                "font-size: 11.5px; font-weight: 700; color: #86efac; "
                "background: rgba(16,185,129,0.16); border: 1px solid rgba(110,231,183,0.35); "
                "border-radius: 12px; padding: 4px 12px;"
            )
            self.lbl_stat_link.setText(f"{count} Active")
            self.lbl_pair_big.setText("Linked")
            self.telemetry_chart.push_sample(54.0, f"{count} Linked")
            self.toast.show_msg("📱 Phone auto-connected!")
        else:
            self.lbl_conn.setText("○ Waiting for phone")
            self.lbl_conn.setStyleSheet(
                "font-size: 11.5px; font-weight: 700; color: #fde68a; "
                "background: rgba(255,255,255,0.08); border: 1px solid rgba(255,255,255,0.14); "
                "border-radius: 12px; padding: 4px 12px;"
            )
            self.lbl_stat_link.setText("Scanning")
            self.lbl_pair_big.setText("Ready")
            self.telemetry_chart.push_sample(18.0, "Ready")

    def _dispatch_server_item(self, item: dict[str, Any]) -> None:
        kind = item.get("kind")
        if kind in ("mouse", "keyboard"):
            return
        if kind == "camera_frame":
            # Coalesce live frames: keep only the newest frame so UI never lags behind
            with self._live_frame_lock:
                should_signal = self._pending_live_frame is None
                self._pending_live_frame = item
            if should_signal:
                self.bridge.live_frame_ready.emit()
            return
        self.bridge.item_received.emit(item)

    def _on_live_frame_ready(self) -> None:
        with self._live_frame_lock:
            item = self._pending_live_frame
            self._pending_live_frame = None
        if item and item.get("bytes"):
            self._render_live_frame(item)

    def _render_live_frame(self, item: dict[str, Any]) -> None:
        img = QImage.fromData(item["bytes"])
        if img.isNull():
            return
        now = time.monotonic()
        self._frame_times = [t for t in self._frame_times if now - t <= 1.0]
        self._frame_times.append(now)
        fps = len(self._frame_times)
        self.current_pixmap = QPixmap.fromImage(img)
        orient = "Landscape" if img.width() > img.height() else "Portrait"
        badge = f"🔴 LIVE PHONE SCREEN  •  {orient} ({img.width()}×{img.height()})  •  {fps} FPS"
        self.stage.show_pixmap(self.current_pixmap, badge, animate=False)
        if self._fs_win is not None:
            self._fs_win.update_frame(self.current_pixmap, badge)
        self.lbl_stage_info.setText(badge)
        self.lbl_stat_mode.setText("Live")
        self.lbl_stat_fps.setText(f"{fps} FPS")
        self.telemetry_chart.push_sample(min(68.0, float(fps) + 12.0), f"{fps} FPS")
        if self.tabs.currentIndex() != 0:
            self._switch_page(0)

    def _on_item_received(self, item: dict[str, Any]) -> None:
        kind = item.get("kind")
        if kind == "camera_frame" and item.get("bytes"):
            self._render_live_frame(item)
            return

        if kind in ("mouse", "keyboard"):
            return

        if kind == "pc_control":
            cmd = item.get("command", "")
            if cmd == "toggle_fullscreen":
                self._toggle_fullscreen()
            else:
                self.toast.show_msg(f"🖥️ Remote Command: {cmd.replace('_', ' ').title()}")
                self.lbl_stage_info.setText(f"🖥️ Remote Command executed: {cmd}")
            return

        if kind == "transfer_progress":
            rec_mb = item.get("received", 0) / (1024 * 1024)
            tot = item.get("total", 0)
            pct = f" ({int(item['received'] * 100 / tot)}%)" if tot > 0 else ""
            tot_txt = f" / {tot / (1024 * 1024):.1f} MB" if tot > 0 else ""
            spd = float(item.get("speed_mbps", 0.0) or 0.0)
            spd_txt = f" • {spd:.1f} MB/s" if spd > 0.05 else ""
            msg = f"📥 Receiving {item['filename']}{pct}: {rec_mb:.1f} MB{tot_txt}{spd_txt}"
            self.stage.show_text(msg, "⚡ TURBO WI-FI STREAMING")
            self.lbl_stage_info.setText(msg)
            self.lbl_stat_mode.setText(f"{spd:.1f} MB/s" if spd > 0.05 else "Streaming File")
            return

        self._cast_count += 1
        self.lbl_stat_casts.setText(str(self._cast_count))
        self.telemetry_chart.push_sample(min(66.0, 28.0 + (self._cast_count % 8) * 5.0), f"{self._cast_count} Casts")
        self.history.insert(0, item)

        if kind == "image":
            raw_bytes = item.get("bytes")
            saved_p = item.get("saved_path")
            if not raw_bytes and saved_p and Path(saved_p).is_file():
                try:
                    raw_bytes = Path(saved_p).read_bytes()
                    item["bytes"] = raw_bytes
                except Exception:
                    raw_bytes = None
            img = QImage.fromData(raw_bytes) if raw_bytes else QImage()
            if img.isNull() and saved_p and Path(saved_p).is_file():
                img = QImage(str(saved_p))
            self.current_item = item
            if not img.isNull():
                self.current_pixmap = QPixmap.fromImage(img)
                size_kb = max(1, (len(raw_bytes) if raw_bytes else item.get("size", 0)) // 1024)
                badge = f"🚀 SWIPED TO PC  •  {item['filename']}  •  {size_kb} KB"
                self.stage.show_pixmap(self.current_pixmap, badge, animate=True)
                self.lbl_stage_info.setText(badge)
                self.lbl_stat_mode.setText("Photo Cast")
                self.history_list.insertItem(0, f"🖼️  {item['filename']}   •   {size_kb} KB   •   Photo Cast")
                self._switch_page(0)
                self.toast.show_msg(f"🚀 Received {item['filename']}!")
            else:
                saved_txt = saved_p or item["filename"]
                self.current_pixmap = None
                self.stage.show_text(f"Image Saved:\n{item['filename']}\n\nSaved to:\n{saved_txt}", "🖼️ IMAGE SAVED")
                self.lbl_stage_info.setText(f"🖼️ Saved {item['filename']}")
                self.history_list.insertItem(0, f"🖼️ {item['filename']} → {saved_txt}")
                self.toast.show_msg(f"🖼️ Saved {item['filename']}!")
        elif kind == "text":
            txt = item.get("text", "")
            QApplication.clipboard().setText(txt)
            self.current_item = item
            self.current_pixmap = None
            self.stage.show_text(txt, "📋 COPIED TO PC CLIPBOARD")
            self.lbl_stage_info.setText("Text copied to PC clipboard!")
            self.lbl_stat_mode.setText("Clipboard Sync")
            self.history_list.insertItem(0, f"📋 {txt[:75]}")
            self.toast.show_msg("📋 Text copied to clipboard!")
        elif kind in ("video", "file"):
            saved = item.get("saved_path") or item["filename"]
            self.current_item = item
            self.current_pixmap = None
            self.stage.show_text(f"Received File:\n{item['filename']}\n\nSaved to:\n{saved}", "📦 FILE SAVED")
            self.lbl_stage_info.setText(f"📦 Saved {item['filename']}")
            self.lbl_stat_mode.setText("File Transfer")
            self.history_list.insertItem(0, f"📦 {item['filename']} → {saved}")
            self.toast.show_msg(f"📦 Received {item['filename']}!")
            if saved and Path(saved).exists() and kind == "video":
                os.startfile(str(saved))

        if self.history_list.count() > 0:
            self.history_list.setCurrentRow(0)

    def _on_history_clicked(self, list_item: QListWidgetItem) -> None:
        row = self.history_list.row(list_item)
        if 0 <= row < len(self.history):
            item = self.history[row]
            if item.get("kind") == "image":
                self.current_item = item
                pm = self._load_item_pixmap(item)
                if pm and not pm.isNull():
                    self.current_pixmap = pm
                    self.stage.show_pixmap(self.current_pixmap, f"🖼️ {item['filename']}", animate=True)
            elif item.get("kind") == "text":
                QApplication.clipboard().setText(item.get("text", ""))
                self.stage.show_text(item.get("text", ""), "📋 COPIED TO PC CLIPBOARD")

    def _on_history_double_clicked(self, list_item: QListWidgetItem) -> None:
        self._on_history_clicked(list_item)
        if self.current_item:
            self._open_current_file()

    @staticmethod
    def _load_item_pixmap(item: dict[str, Any]) -> QPixmap | None:
        raw = item.get("bytes")
        sp = item.get("saved_path")
        if raw:
            img = QImage.fromData(raw)
            if not img.isNull():
                return QPixmap.fromImage(img)
        if sp and Path(sp).is_file():
            img = QImage(str(sp))
            if not img.isNull():
                return QPixmap.fromImage(img)
        return None

    def dragEnterEvent(self, event: QDragEnterEvent) -> None:  # noqa: N802
        if event.mimeData().hasUrls():
            self.stage.set_drag_over(True)
            event.acceptProposedAction()

    def dragLeaveEvent(self, event) -> None:  # noqa: N802
        self.stage.set_drag_over(False)

    def _push_file_to_phone(self, p: Path) -> None:
        if not p.is_file():
            return
        now = time.monotonic()
        dedupe_key = f"{p.resolve()}::{p.stat().st_size}"
        self._recent_pushes = {k: ts for k, ts in self._recent_pushes.items() if now - ts < 1.5}
        if dedupe_key in self._recent_pushes:
            return
        if not self.server._ws_clients:
            if self.server._rev_connected:
                self.toast.show_msg("⚠️ Click 'Allow Firewall (8899)' on Page 4 for PC->Phone Beam!")
            else:
                self.toast.show_msg("⚠️ Connect Phone app first to send files!")
            return
        self._recent_pushes[dedupe_key] = now
        info = self.server.register_pc_file(p)
        self.server.broadcast_to_phones(info)
        sz = info.get("size", 0)
        sz_txt = f"{sz / (1024 * 1024 * 1024):.2f} GB" if sz >= 1024 * 1024 * 1024 else (f"{sz / (1024 * 1024):.1f} MB" if sz >= 1024 * 1024 else f"{max(1, sz // 1024)} KB")
        self.stage.show_text(f"Sending to Phone (High-Speed Stream):\n{p.name}\n\nSize: {sz_txt}", "🚀 STARSHIP PC -> PHONE")
        self.lbl_stage_info.setText(f"📤 Sending {p.name} ({sz_txt}) to Phone")
        self.history_list.insertItem(0, f"📤 Sent -> {p.name} ({sz_txt})")
        self.toast.show_msg(f"🚀 Sending {p.name} ({sz_txt}) to phone!")

    def _send_files_to_phone(self) -> None:
        files, _ = QFileDialog.getOpenFileNames(self, "Select Any File, Video, or Photo to Send to Phone")
        for f in files:
            self._push_file_to_phone(Path(f))

    def dropEvent(self, event: QDropEvent) -> None:  # noqa: N802
        self.stage.set_drag_over(False)
        for u in event.mimeData().urls():
            p = Path(u.toLocalFile())
            if p.is_file():
                self._push_file_to_phone(p)

    def _toggle_fullscreen(self) -> None:
        if self._fs_win is not None:
            self._fs_win.close()
            self._fs_win = None
            return
        self._fs_win = FullscreenCastWindow(self._on_fs_closed)
        if self.current_pixmap:
            self._fs_win.update_frame(self.current_pixmap, self.lbl_stage_info.text())
        self._fs_win.showFullScreen()

    def _on_fs_closed(self) -> None:
        self._fs_win = None

    def _copy_current_image(self) -> None:
        if self.current_pixmap:
            QApplication.clipboard().setPixmap(self.current_pixmap)
            self.toast.show_msg("📋 Image copied to clipboard!")

    def _save_as_current(self) -> None:
        if not self.current_item or not self.current_item.get("bytes"):
            return
        target, _ = QFileDialog.getSaveFileName(
            self, "Save File", str(self.server.save_dir / self.current_item["filename"])
        )
        if target:
            Path(target).write_bytes(self.current_item["bytes"])
            self.toast.show_msg("💾 File saved!")

    def _open_current_file(self) -> None:
        if not self.current_item:
            return
        sp = self.current_item.get("saved_path")
        p = Path(sp) if sp else None
        if (p is None or not p.exists()) and self.current_item.get("bytes"):
            self.server.save_dir.mkdir(parents=True, exist_ok=True)
            p = self.server.save_dir / self.current_item.get("filename", f"cast_{int(time.time())}.png")
            p.write_bytes(self.current_item["bytes"])
            self.current_item["saved_path"] = str(p)

        kind = self.current_item.get("kind", "")
        is_img = kind == "image" or (p is not None and p.suffix.lower() in (".png", ".jpg", ".jpeg", ".bmp", ".gif", ".webp"))
        if is_img:
            pm = self._load_item_pixmap(self.current_item)
            if pm is None and self.current_pixmap and not self.current_pixmap.isNull():
                pm = self.current_pixmap
            if pm is not None and not pm.isNull():
                dlg = ImageLightboxDialog(
                    pm,
                    self.current_item.get("filename", p.name if p else "image.png"),
                    p,
                    self.current_item.get("bytes"),
                    self,
                )
                dlg.exec()
                return

        if p and p.exists():
            try:
                os.startfile(str(p))
            except Exception:
                subprocess.Popen(["explorer", "/select,", str(p)], creationflags=0x08000000)
                self.toast.show_msg("📂 Opened file location in Explorer")

    def _clear_stage(self) -> None:
        self.current_pixmap = None
        self.current_item = None
        self.lbl_stat_mode.setText("Idle Portal")
        self.stage.clear_stage()

    def _open_saved_folder(self) -> None:
        self.server.save_dir.mkdir(parents=True, exist_ok=True)
        os.startfile(str(self.server.save_dir))

    def _change_save_dir(self) -> None:
        chosen = QFileDialog.getExistingDirectory(self, "Select Save Folder", str(self.server.save_dir))
        if chosen:
            self.server.set_save_dir(chosen)
            if hasattr(self, "lbl_save_dir_path"):
                self.lbl_save_dir_path.setText(str(self.server.save_dir))
            self.toast.show_msg("📂 Save folder updated!")

    def _refresh_adb_devices(self) -> None:
        self.devices_list.clear()
        if not self.adb_path:
            self.lbl_adb_status.setText("scrcpy/adb not found.")
            return
        try:
            out = subprocess.check_output([self.adb_path, "devices"], text=True, timeout=4, creationflags=0x08000000)
            lines = [ln.strip() for ln in out.splitlines()[1:] if ln.strip()]
            for ln in lines:
                self.devices_list.addItem(ln)
            if lines:
                self.lbl_adb_status.setText(f"● Found {len(lines)} Android device(s) ready!")
            else:
                self.lbl_adb_status.setText("No USB/ADB device connected — use APK Live Cast Screen or plug in USB.")
        except Exception as exc:
            self.lbl_adb_status.setText(f"ADB check error: {exc}")

    def _launch_scrcpy(self) -> None:
        if not self.scrcpy_path:
            return
        subprocess.Popen(
            [self.scrcpy_path, "--window-title=SwipeCast — 60 FPS Android Mirror", "--stay-awake"],
            creationflags=0x08000000,
        )

    def _enable_wireless_adb(self) -> None:
        if not self.adb_path or not self.scrcpy_path:
            return
        try:
            ip_out = subprocess.check_output(
                [self.adb_path, "shell", "ip", "route"], text=True, timeout=4, creationflags=0x08000000
            )
            m = re.search(r"src\s+(\d+\.\d+\.\d+\.\d+)", ip_out)
            if not m:
                QMessageBox.warning(self, "Wi-Fi IP Not Found", "Connect USB and Wi-Fi on your phone first.")
                return
            phone_ip = m.group(1)
            subprocess.check_call([self.adb_path, "tcpip", "5555"], timeout=5, creationflags=0x08000000)
            subprocess.check_call([self.adb_path, "connect", f"{phone_ip}:5555"], timeout=5, creationflags=0x08000000)
            self._refresh_adb_devices()
            QMessageBox.information(self, "Wireless Ready", f"Connected to {phone_ip}:5555! You can unplug USB now.")
        except Exception as exc:
            QMessageBox.warning(self, "Wireless Setup Error", str(exc))

    def _setup_tray(self) -> None:
        self._tray = None
        if not QSystemTrayIcon.isSystemTrayAvailable():
            return
        icon = QIcon(str(ICON_PATH)) if ICON_PATH.exists() else self.windowIcon()
        tray = QSystemTrayIcon(icon, self)
        tray.setToolTip("SwipeCast Pro — Running in Background")
        menu = QMenu(self)
        act_open = QAction("🖥️ Open SwipeCast Pro", self)
        act_open.triggered.connect(self._show_from_tray)
        act_quit = QAction("⏻ Quit Server & Disconnect", self)
        act_quit.triggered.connect(self._force_quit_window)
        menu.addAction(act_open)
        menu.addSeparator()
        menu.addAction(act_quit)
        tray.setContextMenu(menu)
        tray.activated.connect(
            lambda reason: self._show_from_tray()
            if reason in (QSystemTrayIcon.Trigger, QSystemTrayIcon.DoubleClick)
            else None
        )
        tray.show()
        self._tray = tray

    def _show_from_tray(self) -> None:
        self.setWindowState((self.windowState() & ~Qt.WindowState.WindowMinimized) | Qt.WindowState.WindowActive)
        self.showNormal()
        self.raise_()
        self.activateWindow()
        if not self._anim_timer.isActive():
            self._anim_timer.start(33)
        if sys.platform == "win32":
            try:
                u32 = ctypes.windll.user32
                hwnd = int(self.winId())
                u32.ShowWindow(hwnd, 9)  # SW_RESTORE
                u32.SetWindowPos(hwnd, -1, 0, 0, 0, 0, 0x0003)  # HWND_TOPMOST
                u32.SetWindowPos(hwnd, -2, 0, 0, 0, 0, 0x0003)  # HWND_NOTOPMOST
                u32.SetForegroundWindow(hwnd)
            except Exception:
                pass

    def _force_quit_window(self) -> None:
        self._really_quit = True
        try:
            if getattr(self, "_tray", None):
                self._tray.hide()
        except Exception:
            pass
        self.close()
        QApplication.quit()

    def closeEvent(self, event) -> None:  # noqa: N802
        if not self._really_quit and getattr(self, "_tray", None) and QSystemTrayIcon.isSystemTrayAvailable():
            event.ignore()
            self._anim_timer.stop()
            self.hide()
            if not self._tray_hint_shown:
                self._tray_hint_shown = True
                self._tray.showMessage(
                    "SwipeCast Pro Active in Background",
                    "PC connection chalu hai! Tray icon se wapas open ya Quit kar sakte hain.",
                    QSystemTrayIcon.Information,
                    2500,
                )
            return
        self._anim_timer.stop()
        if hasattr(self, "_loop") and self._loop.is_running():
            self._loop.call_soon_threadsafe(self._loop.stop)
        super().closeEvent(event)


def _acquire_single_instance_or_focus() -> Any:
    """Bring an existing SwipeCast Pro window (even in Tray!) forward without breaking phone connection."""
    if sys.platform != "win32":
        return True
    try:
        u32 = ctypes.windll.user32
        k32 = ctypes.windll.kernel32
        title = "SwipeCast Pro — Instant Mobile Cast & Live Screen Mirror"
        hwnd = u32.FindWindowW(None, title)
        if hwnd and u32.IsWindowVisible(hwnd):
            u32.ShowWindow(hwnd, 9)  # SW_RESTORE
            u32.SetWindowPos(hwnd, -1, 0, 0, 0, 0, 0x0003)
            u32.SetWindowPos(hwnd, -2, 0, 0, 0, 0, 0x0003)
            u32.SetForegroundWindow(hwnd)
            return None

        try:
            u32.AllowSetForegroundWindow(-1)  # ASFW_ANY so tray process can raise window
        except Exception:
            pass

        import json
        import urllib.request
        my_desktop = get_current_desktop_name()
        for port in (8899, 8900):
            try:
                info = json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/api/health", timeout=0.6).read())
                if info.get("desktop") == my_desktop:
                    req = urllib.request.Request(f"http://127.0.0.1:{port}/api/show_local", method="POST")
                    res = urllib.request.urlopen(req, timeout=0.6)
                    if res.status == 200:
                        for _ in range(8):
                            time.sleep(0.05)
                            hwnd = u32.FindWindowW(None, title)
                            if hwnd and u32.IsWindowVisible(hwnd):
                                u32.ShowWindow(hwnd, 9)
                                u32.SetWindowPos(hwnd, -1, 0, 0, 0, 0, 0x0003)
                                u32.SetWindowPos(hwnd, -2, 0, 0, 0, 0, 0x0003)
                                u32.SetForegroundWindow(hwnd)
                                break
                        return None
                else:
                    req = urllib.request.Request(f"http://127.0.0.1:{port}/api/quit_local", method="POST")
                    urllib.request.urlopen(req, timeout=0.6).read()
                    time.sleep(0.45)
            except Exception:
                pass

        # Fallback: replace any stale headless instance lacking /api/show_local
        for port in (8899, 8900):
            try:
                req = urllib.request.Request(f"http://127.0.0.1:{port}/api/quit_local", method="POST")
                urllib.request.urlopen(req, timeout=0.6).read()
                time.sleep(0.45)
            except Exception:
                pass

        handle = k32.CreateMutexW(None, False, "Local\\SwipeCastProSingleInstance")
        if k32.GetLastError() == 183:  # ERROR_ALREADY_EXISTS
            hwnd = u32.FindWindowW(None, title)
            if hwnd:
                u32.ShowWindow(hwnd, 9)
                u32.SetWindowPos(hwnd, -1, 0, 0, 0, 0, 0x0003)
                u32.SetWindowPos(hwnd, -2, 0, 0, 0, 0, 0x0003)
                u32.SetForegroundWindow(hwnd)
            return None
        return handle or True
    except Exception:
        return True


def main() -> None:
    _set_windows_app_id()
    _instance_guard = _acquire_single_instance_or_focus()
    if _instance_guard is None:
        sys.exit(0)
    app = QApplication(sys.argv)
    app.setQuitOnLastWindowClosed(False)
    app.setApplicationName("SwipeCast Pro")
    app.setStyleSheet(DARK_QSS)
    if ICON_PATH.exists():
        app.setWindowIcon(QIcon(str(ICON_PATH)))

    win = SwipeCastWindow()
    win.showNormal()
    if sys.platform == "win32":
        try:
            u32 = ctypes.windll.user32
            hwnd = int(win.winId())
            u32.ShowWindow(hwnd, 9)
            u32.SetWindowPos(hwnd, -1, 0, 0, 0, 0, 0x0003)
            u32.SetWindowPos(hwnd, -2, 0, 0, 0, 0, 0x0003)
            u32.SetForegroundWindow(hwnd)
        except Exception:
            pass
    win.raise_()
    win.activateWindow()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
