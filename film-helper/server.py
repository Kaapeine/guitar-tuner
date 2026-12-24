#!/usr/bin/env python3
"""The Mac's half of the tuner app's Film screen.

Leave it running while you film. The phone finds it on the Wi-Fi, tells it when
to record BlackHole, then sends the video, which is synced and saved in takes/.
The originals are deleted once a take has synced with a strong match.

usage: server.py [--pair]     --pair forgets paired phones and shows a new code
"""
import argparse
import hashlib
import hmac
import json
import os
import re
import secrets
import signal
import socket
import subprocess
import sys
import threading
import time
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import sync

HERE = Path(__file__).resolve().parent
TOKENS = HERE / ".paired.json"
SERVICE = "_guitartake._tcp"
TAKE_ID = r"\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d"
MAX_SECONDS = 31 * 60  # stop by itself if the phone disappears; the phone stops filming at 30 minutes
MAX_VIDEO = 20 << 30
MAX_TRIES = 5
SURE = 2.0  # sync confidence needed to delete a take's original video and audio


def seconds(path):
    """Length of a video's picture; fails if it can't be read."""
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=duration",
                          "-of", "csv=p=0", str(path)], check=True, capture_output=True, text=True).stdout
    return float(out.strip().strip(","))


def wav_seconds(path):
    with wave.open(str(path), "rb") as f:
        return f.getnframes() / f.getframerate()


def options(body):
    """A take's settings from what the phone sent; anything missing or odd gets the default."""
    try:
        sent = json.loads(body or "{}")
    except ValueError:
        sent = None
    sent = sent if isinstance(sent, dict) else {}
    quality = sent.get("quality")
    return {"quality": quality if isinstance(quality, str) and quality in sync.QUALITY else "balanced",
            "keep": sent.get("keep") is True}


class Helper:
    def __init__(self, device, reveal, keep=False):
        self.device, self.reveal, self.keep = device, reveal, keep
        self.lock = threading.Lock()
        self.recorder = self.take = self.timer = None
        self.started = self.last_seen = 0.0  # time.monotonic(): this take, and the phone's last request
        self.results = {}
        self.uploading = set()
        self.tokens = json.loads(TOKENS.read_text()) if TOKENS.exists() else []
        self.code, self.tries = None, 0
        if not self.tokens:
            self.new_code()

    # --- Pairing ---

    def new_code(self):
        self.code, self.tries = f"{secrets.randbelow(10**6):06d}", 0
        print(f"\n  Pairing code: {self.code}   (type it in the app's Film screen)\n", flush=True)

    def pair(self, code):
        """A token for the right code, else None. A few wrong guesses end pairing."""
        with self.lock:
            if self.code is None:
                return None
            if not hmac.compare_digest(self.code.encode(), code.encode()):
                self.tries += 1
                if self.tries >= MAX_TRIES:
                    self.code = None
                    print("Too many wrong codes. Restart with --pair for a new one.", flush=True)
                return None
            self.code = None
            token = secrets.token_hex(32)
            # Only a hash is stored, readable by this user alone.
            self.tokens.append(hashlib.sha256(token.encode()).hexdigest())
            with os.fdopen(os.open(TOKENS, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
                json.dump(self.tokens, f)
            print("Phone paired.", flush=True)
            return token

    def allowed(self, token):
        digest = hashlib.sha256(token.encode()).hexdigest()
        return any(hmac.compare_digest(digest, t) for t in self.tokens)

    # --- Takes ---

    def start(self, settings):
        with self.lock:
            self._finish()  # a take the phone never stopped
            take = time.strftime("%Y-%m-%d_%H-%M-%S")
            while (sync.TAKES / f"{take}.wav").exists():
                time.sleep(0.2)
                take = time.strftime("%Y-%m-%d_%H-%M-%S")
            self.recorder = sync.Recorder(self.device, sync.TAKES / f"{take}.wav")
            # On disk, because the video may arrive after a restart.
            (sync.TAKES / f"{take}.json").write_text(json.dumps(settings))
            self.take, self.started = take, time.monotonic()
            self.timer = threading.Timer(MAX_SECONDS, self.stop, [take])
            self.timer.daemon = True
            self.timer.start()
            print(f"{take}: recording {self.device}", flush=True)
            return take

    def stop(self, take):
        with self.lock:
            if self.take == take:
                self._finish()

    def _finish(self):
        if self.recorder:
            self.timer.cancel()
            self.recorder.stop()
            if self.recorder.dropped:
                print(f"{self.take}: warning, audio was dropped {self.recorder.dropped} times", flush=True)
            print(f"{self.take}: stopped", flush=True)
            self.recorder = self.take = None

    def process(self, take):
        try:
            video, audio = sync.TAKES / f"{take}.mp4", sync.TAKES / f"{take}.wav"
            out = sync.TAKES / f"{take}_synced.mp4"
            saved = sync.TAKES / f"{take}.json"
            settings = options(saved.read_text() if saved.exists() else "")
            sync.check_level(audio, self.device)
            part = sync.TAKES / f"{take}_syncing.mp4"  # so an unfinished file never looks finished
            part.unlink(missing_ok=True)
            offset, confidence = sync.combine(video, audio, part, crf=sync.QUALITY[settings["quality"]])
            length = seconds(video)
            complete = abs(seconds(part) - length) < 0.5
            covered = offset + wav_seconds(audio) > length - 0.5  # else the end is silent
            part.replace(out)
            print(f"{take}: synced, offset {offset:+.3f} s, confidence {confidence:.1f}x\n  {out}", flush=True)
            saved.unlink(missing_ok=True)
            if self.keep or settings["keep"]:
                print(f"{take}: kept the originals, as asked", flush=True)
            elif not (complete and covered):
                print(f"{take}: kept the originals, because the sound or picture ends early", flush=True)
            elif confidence >= SURE:
                video.unlink()
                audio.unlink()
                print(f"{take}: deleted the originals", flush=True)
            else:
                print(f"{take}: kept the originals, because the match wasn't strong enough to be sure", flush=True)
            self.results[take] = {"state": "done", "file": out.name, "weak": bool(confidence < sync.WEAK)}
            if self.reveal:
                subprocess.run(["open", "-R", str(out)])
        except Exception as e:
            message = str(e) if isinstance(e, sync.SyncError) else "The sync failed; see Film Helper's window on the computer."
            print(f"{take}: {e!r}", file=sys.stderr, flush=True)
            self.results[take] = {"state": "error", "message": message}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 30
    helper = None

    def log_message(self, *args):
        pass

    def reply(self, status, **body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        if status >= 400:  # the request body may be unread
            self.send_header("Connection", "close")
            self.close_connection = True
        self.end_headers()
        self.wfile.write(data)

    def length(self):
        n = self.headers.get("Content-Length", "")
        return int(n) if n.isdigit() else 0

    def route(self):
        try:
            if self.command == "POST" and self.path == "/pair":
                token = self.helper.pair(self.rfile.read(min(self.length(), 64)).decode("ascii", "replace"))
                return self.reply(200, token=token) if token else self.reply(403, message="Wrong code")
            if not self.helper.allowed(self.headers.get("Authorization", "").replace("Bearer ", "", 1)):
                return self.reply(401, message="Not paired")
            self.helper.last_seen = time.monotonic()
            if self.command == "GET" and self.path == "/status":
                return self.reply(200, name=socket.gethostname().split(".")[0])
            if self.command == "POST" and self.path == "/takes":
                return self.reply(200, take=self.helper.start(options(self.rfile.read(min(self.length(), 1024)))))
            m = re.fullmatch(rf"/takes/({TAKE_ID})(/stop|/video)?", self.path)
            if m and any((sync.TAKES / f"{m[1]}{end}").exists() for end in (".wav", "_synced.mp4")):
                take, action = m[1], m[2]
                if self.command == "POST" and action == "/stop":
                    self.helper.stop(take)
                    return self.reply(200)
                if self.command == "PUT" and action == "/video":
                    return self.receive(take)
                if self.command == "GET" and not action:
                    return self.reply(200, **self.helper.results.get(take, {"state": "waiting"}))
            self.reply(404, message="The computer doesn't have this take's audio")
        except (ConnectionError, TimeoutError):
            self.close_connection = True
        except Exception as e:
            print(f"error: {e!r}", file=sys.stderr, flush=True)
            self.reply(500, message=f"The computer couldn't do that: {e}")

    do_GET = do_POST = do_PUT = route

    def receive(self, take):
        """Store the video; reply 200 only once a verified copy is on disk."""
        helper = self.helper
        size, want = self.length(), self.headers.get("X-SHA256", "")
        if not 0 < size <= MAX_VIDEO or not re.fullmatch("[0-9a-f]{64}", want):
            return self.reply(400, message="Bad upload")
        with helper.lock:
            if take in helper.uploading:
                return self.reply(409, message="Already receiving this take")
            helper.uploading.add(take)
        video = sync.TAKES / f"{take}.mp4"
        part = sync.TAKES / f"{take}.part"
        try:
            helper.stop(take)  # in case the stop message was lost
            digest, left = hashlib.sha256(), size
            with open(part, "wb") as f:
                while left:
                    chunk = self.rfile.read(min(left, 1 << 20))
                    if not chunk:
                        raise ConnectionError("upload cut off")
                    digest.update(chunk)
                    f.write(chunk)
                    left -= len(chunk)
                f.flush()
                os.fsync(f.fileno())
            if digest.hexdigest() != want:
                return self.reply(422, message="The copy was damaged on the way")
            is_new = not video.exists() and not (sync.TAKES / f"{take}_synced.mp4").exists()  # a resend after a lost reply needn't be synced twice
            if is_new:
                part.replace(video)
                helper.results[take] = {"state": "syncing"}
                threading.Thread(target=helper.process, args=(take,)).start()
            self.reply(200)
        finally:
            part.unlink(missing_ok=True)
            helper.uploading.discard(take)


def listen(helper, port=8765):
    """The server, not yet serving, and the process announcing it on the Wi-Fi."""
    Handler.helper = helper
    server = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    server.daemon_threads = True
    # macOS's own Bonjour tool announces us for as long as it runs.
    bonjour = subprocess.Popen(["dns-sd", "-R", socket.gethostname().split(".")[0], SERVICE, "local", str(port)],
                               stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL)
    return server, bonjour


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--pair", action="store_true", help="forget paired phones and show a new code")
    p.add_argument("-d", "--device", default="BlackHole 2ch", help="input to record")
    p.add_argument("--port", type=int, default=8765)
    p.add_argument("--keep", action="store_true", help="keep every take's original video and audio")
    p.add_argument("--no-reveal", action="store_true", help="don't show finished videos in Finder")
    a = p.parse_args()
    if a.pair:
        TOKENS.unlink(missing_ok=True)
    helper = Helper(a.device, not a.no_reveal, a.keep)
    try:
        server, bonjour = listen(helper, a.port)
    except OSError as e:
        sys.exit(f"Couldn't start ({e.strerror}). Is Film Helper already running?")
    print(f"Ready. Open Film in the tuner app. Takes are saved in {sync.TAKES}\nCtrl-C to quit.", flush=True)
    # Closing the window ends a take as cleanly as Ctrl-C does.
    for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(s, signal.default_int_handler)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print()
    finally:
        bonjour.terminate()
        with helper.lock:
            helper._finish()


if __name__ == "__main__":
    main()
