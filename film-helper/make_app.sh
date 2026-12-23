#!/bin/zsh
# Builds "Film Helper.app": a launcher for app.py in this folder. Rerun it if the folder moves.
set -e
cd "${0:A:h}"
app="Film Helper.app"; tmp=$(mktemp -d)
rm -rf "$app"; mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$tmp/icon.iconset"
QT_QPA_PLATFORM=offscreen .venv/bin/python - "$tmp/icon.iconset" <<'PY'
import sys, app
from PySide6.QtGui import QGuiApplication
qt = QGuiApplication([])
for s in (16, 32, 128, 256, 512):
    app.lissajous(s).save(f"{sys.argv[1]}/icon_{s}x{s}.png")
    app.lissajous(2 * s).save(f"{sys.argv[1]}/icon_{s}x{s}@2x.png")
PY
iconutil -c icns "$tmp/icon.iconset" -o "$app/Contents/Resources/icon.icns"
cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleName</key><string>Film Helper</string>
<key>CFBundleIdentifier</key><string>com.vathsa.filmhelper</string>
<key>CFBundleExecutable</key><string>film-helper</string>
<key>CFBundleIconFile</key><string>icon</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>1.0</string>
<key>NSHighResolutionCapable</key><true/>
<key>NSMicrophoneUsageDescription</key><string>To record Ableton through BlackHole, which macOS counts as a microphone.</string>
<key>NSLocalNetworkUsageDescription</key><string>To talk to the tuner app on your phone.</string>
</dict></plist>
PLIST
cat > "$app/Contents/MacOS/film-helper" <<RUN
#!/bin/zsh
cd ${(q)PWD} && exec .venv/bin/python app.py >> "\$HOME/Library/Logs/Film Helper.log" 2>&1
RUN
chmod +x "$app/Contents/MacOS/film-helper"
codesign --force -s - "$app"
rm -rf "$tmp"
echo "Built $PWD/$app"
