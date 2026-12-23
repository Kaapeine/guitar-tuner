#!/usr/bin/env python3
"""Film Helper's window: the Mac's half of the tuner app's Film screen.

server.py does the work on its own threads; the window reads its state.
"""
import os
import signal
import subprocess
import sys
import threading
import time
from datetime import datetime
from pathlib import Path

# Apps opened from Finder don't get the shell's PATH, where ffmpeg is.
os.environ["PATH"] = "/opt/homebrew/bin:/usr/local/bin:" + os.environ.get("PATH", "")

import numpy as np
import sounddevice as sd
from PySide6.QtCore import QPointF, QRectF, QSettings, Qt, QTimer
from PySide6.QtGui import QColor, QFont, QFontDatabase, QIcon, QPainter, QPen, QPixmap, QPolygonF
from PySide6.QtWidgets import (QApplication, QComboBox, QFrame, QHBoxLayout, QLabel, QListWidget, QListWidgetItem,
                               QMessageBox, QPushButton, QVBoxLayout, QWidget)

import server
import sync

HERE = Path(__file__).resolve().parent
DEFAULT_INPUT = "BlackHole 2ch"
FLOOR = -60.0  # bottom of the level meter, dB
PHONE_TIMEOUT = 12  # the app checks in every 5 s while its Film screen is open

# The tuner app's design: black, one monospace font, one blue, thin borders.
STYLE = """
* { font-family: 'Space Mono'; font-size: 13px; color: #fff; }
QWidget#window, QMessageBox { background: #000; }
QLabel[role="quiet"] { color: #7D91BE; font-size: 12px; }
QLabel[role="section"] { color: #7D91BE; font-size: 12px; font-weight: bold; }
QLabel#title { font-size: 20px; font-weight: bold; }
QLabel#code { font-size: 40px; font-weight: bold; }
QLabel#status { font-size: 15px; }
QFrame#card { border: 1px solid rgba(255,255,255,0.1); border-radius: 8px; }
QPushButton { background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.2); border-radius: 15px; padding: 6px 16px; }
QPushButton:hover { border-color: #2337FF; }
QPushButton:pressed { background: #2337FF; }
QPushButton:disabled { color: rgba(255,255,255,0.35); border-color: rgba(255,255,255,0.1); }
QComboBox { background: #000; border: 1px solid rgba(255,255,255,0.2); border-radius: 6px; padding: 6px 10px; }
QComboBox:disabled { color: rgba(255,255,255,0.35); }
QComboBox QAbstractItemView { background: #000; border: 1px solid #000D8A; selection-background-color: #2337FF; }
QListWidget { background: #000; border: 1px solid rgba(255,255,255,0.1); border-radius: 8px; outline: 0; padding: 4px; }
QListWidget::item { padding: 8px; border-radius: 6px; }
QListWidget::item:selected { background: #2337FF; }
QScrollBar:vertical { background: #000; width: 8px; }
QScrollBar::handle:vertical { background: rgba(255,255,255,0.2); border-radius: 4px; }
QScrollBar::add-line, QScrollBar::sub-line { height: 0; }
"""


class Level:
    """Listens to the input all the time, so a wrong one shows before a take, not after."""

    def __init__(self):
        self.stream = self.error = None
        self.peak = 0.0

    def open(self, device):
        self.close()
        try:
            self.stream = sd.InputStream(device=device, channels=2, latency="high", callback=self._callback)
            self.stream.start()
            self.error = None
        except (sd.PortAudioError, ValueError) as e:
            self.error = str(e)

    def close(self):
        if self.stream:
            self.stream.close()
        self.stream, self.peak = None, 0.0

    def _callback(self, data, frames, when, status):
        self.peak = max(self.peak, float(np.abs(data).max()))

    def take(self):
        """The loudest since last asked, in dB."""
        peak, self.peak = self.peak, 0.0
        return max(FLOOR, 20 * np.log10(peak)) if peak > 0 else FLOOR


class Meter(QWidget):
    def __init__(self):
        super().__init__()
        self.setFixedHeight(10)
        self.db, self.clipped_at = FLOOR, 0.0

    def show_level(self, db):
        self.db = max(db, self.db - 2.5)  # quick rise, slow fall
        if db >= -0.1:
            self.clipped_at = time.monotonic()
        self.update()

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor(255, 255, 255, 26))
        p.drawRoundedRect(self.rect(), 5, 5)
        width = self.width() * (self.db - FLOOR) / -FLOOR
        if width > 1:
            clipped = self.clipped_at and time.monotonic() - self.clipped_at < 1.5
            p.setBrush(QColor("#E53935" if clipped else "#2337FF"))
            p.drawRoundedRect(QRectF(0, 0, max(width, 10), self.height()), 5, 5)


def lissajous(size):
    """The tuner's logo, for the Dock."""
    pixmap = QPixmap(size, size)
    pixmap.fill(Qt.GlobalColor.transparent)
    p = QPainter(pixmap)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor("#000"))
    edge = size * 0.09
    p.drawRoundedRect(QRectF(edge, edge, size - 2 * edge, size - 2 * edge), size * 0.18, size * 0.18)
    t = np.linspace(0, 2 * np.pi, 400)
    amp = size * 0.24
    p.setPen(QPen(QColor("#fff"), size * 0.028))
    p.setBrush(Qt.BrushStyle.NoBrush)
    p.drawPolygon(QPolygonF([QPointF(size / 2 + amp * np.cos(3 * a), size / 2 + amp * np.sin(2 * a)) for a in t]))
    p.end()
    return pixmap


def label(text="", role=None, name=None):
    w = QLabel(text)
    w.setWordWrap(True)
    if role:
        w.setProperty("role", role)
    if name:
        w.setObjectName(name)
    return w


class Window(QWidget):
    def __init__(self, helper):
        super().__init__()
        self.helper, self.level, self.shown = helper, Level(), None
        self.settings = QSettings("guitar-video", "Film Helper")
        self.heard = time.monotonic()
        self.setObjectName("window")
        self.setWindowTitle("Film Helper")
        self.resize(480, 640)

        self.lamp, self.phone = QLabel(), label(role="quiet")
        self.lamp.setFixedSize(10, 10)
        self.phone.setWordWrap(False)
        header = QHBoxLayout()
        header.addWidget(label("Film Helper", name="title"), 1)
        header.addWidget(self.lamp)
        header.addWidget(self.phone)

        self.status, self.code, self.hint = label(name="status"), label(name="code"), label(role="quiet")
        self.pair = QPushButton("Pair another phone")
        self.pair.clicked.connect(self.toggle_pairing)
        self.code.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        card = QFrame(objectName="card")
        inside = QVBoxLayout(card)
        inside.setContentsMargins(20, 18, 20, 18)
        inside.setSpacing(8)
        for w in (self.status, self.code, self.hint):
            inside.addWidget(w)
        inside.addWidget(self.pair, 0, Qt.AlignmentFlag.AlignLeft)

        self.inputs, self.meter, self.sound = QComboBox(), Meter(), label(role="quiet")
        names = list(dict.fromkeys(d["name"] for d in sd.query_devices() if d["max_input_channels"] >= 2))
        self.inputs.addItems(names)
        wanted = self.settings.value("input", DEFAULT_INPUT)
        self.inputs.setCurrentIndex(max(0, names.index(wanted) if wanted in names else
                                        names.index(DEFAULT_INPUT) if DEFAULT_INPUT in names else 0))
        self.inputs.currentTextChanged.connect(self.set_input)

        self.takes = QListWidget()
        self.takes.itemDoubleClicked.connect(lambda _: self.open_take())
        self.takes.currentItemChanged.connect(lambda *_: self.update_buttons())
        self.play, self.reveal = QPushButton("Open"), QPushButton("Show in Finder")
        self.play.clicked.connect(self.open_take)
        self.reveal.clicked.connect(lambda: self.open_take("-R"))
        buttons = QHBoxLayout()
        buttons.addWidget(self.play)
        buttons.addWidget(self.reveal)
        buttons.addStretch()

        page = QVBoxLayout(self)
        page.setContentsMargins(24, 20, 24, 20)
        page.setSpacing(10)
        page.addLayout(header)
        page.addWidget(card)
        page.addSpacing(8)
        page.addWidget(label("ABLETON'S SOUND", role="section"))
        page.addWidget(self.inputs)
        page.addWidget(self.meter)
        page.addWidget(self.sound)
        page.addSpacing(8)
        page.addWidget(label("TAKES", role="section"))
        page.addWidget(self.takes, 1)
        page.addLayout(buttons)

        self.set_input(self.inputs.currentText())
        self.fast = QTimer(self, interval=50, timeout=self.show_level)
        self.slow = QTimer(self, interval=200, timeout=self.refresh)
        self.fast.start()
        self.slow.start()
        self.refresh()

    def set_input(self, name):
        self.helper.device = name
        self.settings.setValue("input", name)
        self.heard = time.monotonic()
        self.level.open(name)

    def toggle_pairing(self):
        if self.helper.code and self.helper.tokens:
            self.helper.code = None
        else:
            self.helper.new_code()
        self.refresh()

    def show_level(self):
        db = self.level.take()
        self.meter.show_level(db)
        if db > -55:
            self.heard = time.monotonic()
        name = self.helper.device
        if self.level.error:
            text = f"Can't open {name}: {self.level.error}"
        elif time.monotonic() - self.heard > 3:
            text = f"Silent. Play something: if this doesn't move, check that Ableton outputs to {name}."
        elif self.meter.clipped_at and time.monotonic() - self.meter.clipped_at < 1.5:
            text = "Too loud, it's clipping. Turn Ableton down."
        else:
            text = f"Hearing {name}"
        if text != self.sound.text():
            self.sound.setText(text)

    def refresh(self):
        h = self.helper
        filming = h.take is not None
        connected = filming or (h.last_seen and time.monotonic() - h.last_seen < PHONE_TIMEOUT)
        self.lamp.setStyleSheet(f"background: {'#2337FF' if connected else 'rgba(255,255,255,0.2)'}; border-radius: 5px;")
        self.phone.setText("Phone connected" if connected else "No phone")

        pairing = h.code is not None and not filming
        self.code.setVisible(pairing)
        self.code.setText(f"{h.code[:3]} {h.code[3:]}" if pairing else "")
        self.pair.setVisible(not filming and not (pairing and not h.tokens))
        self.pair.setText("Cancel" if pairing else "Pair another phone" if h.tokens else "New code")
        if filming:
            seconds = int(time.monotonic() - h.started)
            self.status.setText(f"<span style='color:#E53935'>●</span> Recording {seconds // 60}:{seconds % 60:02d}")
            self.hint.setText("Stop on the phone when you're done.")
        elif pairing:
            self.status.setText("Pair your phone")
            self.hint.setText("In the tuner app, open Film and type this code.")
        elif not h.tokens:
            self.status.setText("Pairing stopped")
            self.hint.setText("There were too many wrong codes.")
        elif connected:
            self.status.setText("Ready")
            self.hint.setText("Press record on the phone, and play.")
        else:
            self.status.setText("Waiting for the phone")
            self.hint.setText("Open Film in the tuner app, on the same Wi-Fi.")
        self.inputs.setEnabled(not filming)
        self.show_takes()

    def show_takes(self):
        rows = []
        for take, r in sorted(self.helper.results.copy().items()):
            if r["state"] == "syncing":
                rows.append((take, "Syncing and compressing…", None))
            elif r["state"] == "error":
                rows.append((take, r["message"], None))
        for f in sync.TAKES.glob("*_synced*.mp4"):
            take = f.name.split("_synced")[0]
            weak = self.helper.results.get(take, {}).get("weak")
            note = f"{f.stat().st_size / 1e6:.1f} MB" + (" · weak match, check the sync" if weak else "")
            rows.append((take, note, str(f)))
        rows.sort(reverse=True)
        if rows == self.shown:
            return
        chosen = self.takes.currentItem().data(Qt.ItemDataRole.UserRole) if self.takes.currentItem() else None
        self.shown = rows
        self.takes.clear()
        for take, note, path in rows:
            try:
                when = datetime.strptime(take, "%Y-%m-%d_%H-%M-%S").strftime("%-d %b, %H:%M")
            except ValueError:
                when = take
            item = QListWidgetItem(f"{when}   {note}")
            item.setData(Qt.ItemDataRole.UserRole, path)
            self.takes.addItem(item)
            if path and path == chosen:
                self.takes.setCurrentItem(item)
        self.update_buttons()

    def update_buttons(self):
        item = self.takes.currentItem()
        ready = bool(item and item.data(Qt.ItemDataRole.UserRole))
        self.play.setEnabled(ready)
        self.reveal.setEnabled(ready)

    def open_take(self, *flags):
        item = self.takes.currentItem()
        path = item and item.data(Qt.ItemDataRole.UserRole)
        if path:
            subprocess.run(["open", *[f for f in flags if isinstance(f, str)], path])


def main():
    qt = QApplication(sys.argv)
    qt.setApplicationName("Film Helper")
    for f in (HERE.parent / "app/src/main/res/font").glob("space_mono*.ttf"):  # the tuner's
        QFontDatabase.addApplicationFont(str(f))
    qt.setFont(QFont("Space Mono"))
    qt.setStyleSheet(STYLE)
    qt.setWindowIcon(QIcon(lissajous(512)))
    sync.TAKES.mkdir(exist_ok=True)
    helper = server.Helper(DEFAULT_INPUT, reveal=False)
    try:
        web, bonjour = server.listen(helper)
    except OSError:
        QMessageBox.warning(None, "Film Helper", "Film Helper is already running.")
        return 1
    threading.Thread(target=web.serve_forever, daemon=True).start()
    window = Window(helper)
    window.show()
    window.raise_()
    # The refresh timer gives Python the chance to act on these.
    for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(s, lambda *_: qt.quit())
    try:
        return qt.exec()
    finally:
        # A take being filmed is saved, and one being synced finishes before Python exits.
        bonjour.terminate()
        window.level.close()
        with helper.lock:
            helper._finish()
        web.shutdown()


if __name__ == "__main__":
    sys.exit(main())
