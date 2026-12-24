# Film Helper

The Mac's half of the tuner's Film screen (debug builds). The phone films you playing while the Mac records
Ableton through [BlackHole](https://github.com/ExistentialAudio/BlackHole); the video then gets Ableton's sound,
lined up by matching note onsets.

## Set up

Needs a Mac with BlackHole 2ch, and `brew install ffmpeg python`. In this folder:

```bash
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
./make_app.sh
```

In Audio MIDI Setup, make a Multi-Output Device of BlackHole and your speakers or interface, and choose it as
Ableton's output, so you can hear yourself too.

## Use

Open `Film Helper.app`, then Film in the tuner app on the same Wi-Fi. The first time, type the code it shows.
The phone has to hear you play, even faintly. Videos are saved in `takes/`; the originals are deleted once a take
has synced with a strong match, unless you turn on Keep originals.

Resolution, quality, frame rate and Keep originals are set on the phone, behind the gear on the Film screen. The
phone sends each take's quality and Keep originals here when it starts filming. A take can be up to 30 minutes.

The connection isn't encrypted: use it on a network you trust.

- `app.py`: the window
- `server.py`: talks to the phone; also runs without the window
- `sync.py`: recording, syncing and compressing; also works by itself on a video and a WAV
- `make_app.sh`: builds the app, which only launches the code here. Rerun it if the folder moves.
