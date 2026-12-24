#!/usr/bin/env python3
"""Replace a phone video's sound with an Ableton recording of the same take.

usage: sync.py --phone         film on the phone (over adb) and record BlackHole together
       sync.py                 record BlackHole, then ask for the video
       sync.py VIDEO AUDIO     use an existing recording

Finds the time offset by matching note onsets, so both recordings must contain
the same playing. The result is compressed hard; --original keeps the camera's
own picture, about 15 times bigger. Selfie takes made with --phone are mirrored.
"""
import argparse
import hashlib
import queue
import select
import shlex
import shutil
import signal
import subprocess
import sys
import threading
import time
import wave
from pathlib import Path

import numpy as np

RATE = 16000
HOP = 80  # 5 ms per frame
WIN = 512
BANDS = 24
# x265 quality: lower is better and bigger. 28 is ~8 MB a minute at 1080p, VMAF 88. The app sends these names.
QUALITY = {"small": 31, "balanced": 28, "high": 23}
CRF = QUALITY["balanced"]
WEAK = 1.3  # below this confidence, the match may be wrong
TAKES = Path(__file__).resolve().parent / "takes"


class SyncError(Exception):
    """Something the person recording needs to know about."""


def load(path):
    cmd = ["ffmpeg", "-v", "error", "-i", str(path), "-vn", "-ac", "1",
           "-ar", str(RATE), "-f", "f32le", "-"]
    raw = subprocess.run(cmd, check=True, stdout=subprocess.PIPE).stdout
    x = np.frombuffer(raw, np.float32)
    if len(x) < RATE:
        raise SyncError(f"{Path(path).name} has less than 1 s of audio")
    return x


def onsets(x):
    """Per-band rise in log energy, one row per 5 ms frame."""
    freqs = np.fft.rfftfreq(WIN, 1 / RATE)
    edges = np.geomspace(100, 7000, BANDS + 1)
    masks = [(freqs >= lo) & (freqs < hi) for lo, hi in zip(edges, edges[1:])]
    masks = np.array([m for m in masks if m.any()], np.float32)
    frames = np.lib.stride_tricks.sliding_window_view(x, WIN)[::HOP]
    window = np.hanning(WIN).astype(np.float32)
    out = []
    for i in range(0, len(frames), 4096):
        power = np.abs(np.fft.rfft(frames[i:i + 4096] * window)) ** 2
        out.append(power @ masks.T)
    energy = np.concatenate(out)
    level = np.log(energy + 1e-3 * energy.mean(axis=0) + 1e-12)
    rise = np.maximum(level[4:] - level[:-4], 0)
    rise -= rise.mean(axis=0)
    return rise / (rise.std(axis=0) + 1e-9)


def find_offset(video, audio):
    """Seconds into the video at which the audio file starts, and a confidence."""
    n = 1 << (len(video) + len(audio)).bit_length()
    spec = np.fft.rfft(video, n, axis=0) * np.conj(np.fft.rfft(audio, n, axis=0))
    corr = np.fft.irfft(spec.sum(axis=1), n)
    lags = np.arange(n)
    lags[lags >= len(video)] -= n
    best = int(np.argmax(corr))
    elsewhere = np.abs(lags - lags[best]) > 0.1 * RATE / HOP
    return lags[best] * HOP / RATE, corr[best] / max(corr[elsewhere].max(), 1e-9)


class Phone:
    """Starts and stops the phone's stock camera over adb."""
    DIR = "/sdcard/DCIM/Camera"
    CAMERA = "com.nothing.camera/.activity.VoiceCameraActivity"

    FRONT = ("--ez android.intent.extra.USE_FRONT_CAMERA true "
             "--ez com.google.assistant.extra.USE_FRONT_CAMERA true "
             "--ei android.intent.extras.CAMERA_FACING 1 --ei android.intent.extras.LENS_FACING_FRONT 1")

    def __init__(self, back=False):
        self.lens = "" if back else self.FRONT
        self.adb = shutil.which("adb") or str(Path.home() / "Library/Android/sdk/platform-tools/adb")
        serials = self.connected()
        if not serials:
            for line in self.run("mdns", "services").splitlines():
                if "_adb-tls-connect" in line:
                    self.run("connect", line.split()[-1])
            serials = self.connected()
        if not serials:
            sys.exit("No phone found. Turn on Wireless debugging and check it's on this Wi-Fi.")
        self.serial = serials[0]
        self.name = None

    def run(self, *args):
        return subprocess.run([self.adb, *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True, timeout=30).stdout

    def connected(self):
        rows = [line.split() for line in self.run("devices").splitlines()[1:]]
        return [r[0] for r in rows if len(r) > 1 and r[1] == "device"]

    def shell(self, command):
        return self.run("-s", self.serial, "shell", command)

    def videos(self):
        """{name: size}; unfinished recordings are named .pending-<id>-<name>."""
        rows = [r.split() for r in self.shell(f"cd {self.DIR} && stat -c '%s %n' .pending-*.mp4 VID_*.mp4 2>/dev/null").splitlines()]
        return {r[1]: int(r[0]) for r in rows if len(r) == 2 and r[0].isdigit()}

    def press_shutter(self):
        self.shell("input keyevent 27")

    def start(self):
        before = self.videos()
        self.shell(f"input keyevent WAKEUP; am start -a android.media.action.VIDEO_CAMERA -n {self.CAMERA} {self.lens}")
        time.sleep(3)
        self.press_shutter()
        deadline = time.time() + 10
        while time.time() < deadline:
            for name, size in self.videos().items():
                if name.startswith(".pending-") and size > before.get(name, 0):
                    self.name = name.split("-", 2)[2]
                    return True
            time.sleep(0.3)
        return False

    def finished(self):
        return self.name in self.videos()

    def stop(self):
        if not self.finished():
            self.press_shutter()
        deadline = time.time() + 20
        while not self.finished():
            if time.time() > deadline:
                sys.exit(f"The phone didn't finish {self.name}. Check whether it is still filming.")
            time.sleep(0.3)

    def pull(self, dest):
        """Copy the take to dest, then delete it from the phone if the copy is identical."""
        print("copying the video from the phone...", flush=True)
        subprocess.run([self.adb, "-s", self.serial, "pull", f"{self.DIR}/{self.name}", str(dest)],
                       check=True, stdout=subprocess.DEVNULL)
        digest = hashlib.md5()
        with open(dest, "rb") as f:
            for chunk in iter(lambda: f.read(1 << 20), b""):
                digest.update(chunk)
        remote = f"{self.DIR}/{self.name}"
        if self.shell(f"md5sum {remote}").split()[:1] == [digest.hexdigest()]:
            self.shell(f"rm {remote}")
            print("copy verified, deleted the original from the phone")
        else:
            print("warning: couldn't verify the copy, so the original is still on the phone",
                  file=sys.stderr)
        return dest


def film(phone):
    """Film until Enter, Ctrl-C, SIGTERM or the phone's own stop button."""
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    if not phone.start():
        sys.exit("The phone didn't start filming. Unlock it and try again.")
    print("FILMING. Press Enter here, or stop on the phone, when you're done.", flush=True)
    keyboard = True
    while not stop.is_set() and not phone.finished():
        if keyboard and select.select([sys.stdin], [], [], 0.5)[0]:
            if sys.stdin.readline():
                break
            keyboard = False  # no terminal attached
        elif not keyboard:
            stop.wait(0.5)
    phone.stop()


class Recorder:
    """Records an audio input to a WAV file, from construction until stop()."""

    def __init__(self, device, path):
        # PortAudio, not ffmpeg: ffmpeg's avfoundation input silently drops audio.
        import sounddevice as sd
        self.device, self.path, self.dropped = device, path, 0
        path.parent.mkdir(exist_ok=True)
        rate = int(sd.query_devices(device, "input")["default_samplerate"])
        self.blocks = queue.Queue()
        self.stream = sd.RawInputStream(device=device, channels=2, samplerate=rate, dtype="int24",
                                        latency="high", callback=self._callback)
        self.writer = threading.Thread(target=self._write, args=(rate,))
        self.writer.start()
        try:
            self.stream.start()
        except Exception:
            self.stop()
            raise

    def _callback(self, data, frames, when, status):
        if status:
            self.dropped += 1
        self.blocks.put(bytes(data))

    def _write(self, rate):
        with wave.open(str(self.path), "wb") as f:
            f.setnchannels(2)
            f.setsampwidth(3)
            f.setframerate(rate)
            for block in iter(self.blocks.get, None):
                f.writeframes(block)

    def stop(self):
        self.stream.close()
        self.blocks.put(None)
        self.writer.join()


def check_level(path, device):
    """Peak level in dB; raises if the recording is silent."""
    peak = np.abs(load(path)).max()
    if peak < 1e-3:
        raise SyncError(f"The computer's recording is silent. Check that Ableton's output is {device}, and that "
                        "your terminal is allowed under System Settings > Privacy & Security > Microphone.")
    return 20 * np.log10(peak)


def record(device, phone=None):
    """Record an audio input for the length of a take; returns the WAV path."""
    path = TAKES / time.strftime("%Y-%m-%d_%H-%M-%S.wav")
    recorder = Recorder(device, path)
    try:
        if phone:
            film(phone)
        else:
            input(f"Recording {device}. Film your take, then press Enter to stop. ")
    except (KeyboardInterrupt, EOFError):
        print()
    finally:
        recorder.stop()
    print(f"saved {path}")
    if recorder.dropped:
        print(f"warning: audio was dropped {recorder.dropped} times", file=sys.stderr)
    print(f"peak level {check_level(path, device):.1f} dB")
    return path


def ask_video():
    while True:
        try:
            text = input("Drag the phone video here and press Enter: ").strip()
        except (KeyboardInterrupt, EOFError):
            sys.exit("\nNo video given. The audio take is saved; sync it later with: "
                     "sync.py VIDEO AUDIO")
        try:
            parts = shlex.split(text)  # Terminal escapes spaces in dragged paths
        except ValueError:
            parts = []
        for candidate in [text] + parts[:1]:
            path = Path(candidate).expanduser()
            if candidate and path.is_file():
                return path
        print("No file there, try again.")


def combine(video, audio, out, mirror=False, original=False, crf=CRF):
    """Write video with its sound replaced by audio; returns (offset, confidence)."""
    offset, confidence = find_offset(onsets(load(video)), onsets(load(audio)))
    duration = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of",
         "csv=p=0", str(video)], check=True, capture_output=True, text=True).stdout.strip()
    if offset >= 0:
        shift = f"adelay={round(offset * 1000)}:all=1"
    else:
        shift = f"atrim=start={-offset:.3f},asetpts=PTS-STARTPTS"
    if original and not mirror:
        picture = ["-c:v", "copy"]
    else:
        # Flip the pixels: players and upload sites don't all honour a flip flag.
        picture = [*(["-vf", "hflip"] if mirror else []), "-c:v", "libx265", "-preset", "medium",
                   "-crf", "16" if original else str(crf), "-x265-params", "log-level=error",
                   "-tag:v", "hvc1", "-fps_mode", "passthrough"]
    subprocess.run(
        ["ffmpeg", "-v", "error", "-n", "-i", str(video), "-i", str(audio),
         "-filter_complex", f"[1:a]{shift},apad[a]", "-map", "0:v:0", "-map", "[a]",
         *picture, "-c:a", "aac", "-b:a", "320k" if original else "192k", "-t", duration,
         "-movflags", "+faststart", str(out)], check=True)
    return offset, confidence


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("video", type=Path, nargs="?")
    p.add_argument("audio", type=Path, nargs="?")
    p.add_argument("--phone", action="store_true", help="film on the phone over adb")
    p.add_argument("--back", action="store_true", help="with --phone: use the rear camera, not the selfie one")
    p.add_argument("--mirror", action="store_true", help="flip the picture left-right (default for selfie takes)")
    p.add_argument("--no-mirror", action="store_true", help="leave a selfie take unflipped")
    p.add_argument("--original", action="store_true", help="keep full picture quality (big files)")
    p.add_argument("-d", "--device", default="BlackHole 2ch", help="input to record")
    p.add_argument("-o", "--out", type=Path)
    a = p.parse_args()
    if a.video and not a.audio:
        p.error("give both VIDEO and AUDIO, or neither to record")
    if a.phone:
        if a.video:
            p.error("--phone records a new take, so it takes no files")
        phone = Phone(a.back)
        a.audio = record(a.device, phone)
        a.video = phone.pull(a.audio.with_suffix(".mp4"))
    elif not a.video:
        a.audio = record(a.device)
        a.video = ask_video()
    mirror = (a.mirror or (a.phone and not a.back)) and not a.no_mirror
    out = a.out or a.video.with_name(a.video.stem + "_synced.mp4")
    if out.exists():
        sys.exit(f"{out} already exists")

    print("syncing and compressing...", flush=True)
    offset, confidence = combine(a.video, a.audio, out, mirror, a.original)
    print(f"audio starts {offset:+.3f} s into the video (confidence {confidence:.1f}x)")
    if confidence < WEAK:
        print("warning: weak match, check the sync by eye", file=sys.stderr)
    print(out)


if __name__ == "__main__":
    try:
        main()
    except SyncError as e:
        sys.exit(str(e))
