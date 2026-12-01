#!/usr/bin/env bash
# Renders the Play Store icon (512x512, full-bleed, opaque 32-bit PNG) from docs/images/logo.svg.
# Play applies its own corner mask, so the tile's rounded corners and rim are dropped and the tile fills the square.
# Needs Google Chrome (headless) and python3 with Pillow (to flatten onto an opaque RGBA canvas).
#   apps/android/play/render-icon.sh
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
svg="$repo/docs/images/logo.svg"
out="$here/icon-512.png"
chrome="${CHROME:-/Applications/Google Chrome.app/Contents/MacOS/Google Chrome}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Square corners on the tile layers; drop the inner rim (it would sit on Play's mask edge).
sed -e 's/ rx="30"//g' -e '/rx="29"/d' "$svg" > "$tmp/icon.svg"
cat > "$tmp/icon.html" <<'HTML'
<!doctype html><html><head><style>html,body{margin:0;background:#094A3B}img{display:block;width:512px;height:512px}</style></head>
<body><img src="icon.svg"></body></html>
HTML

"$chrome" --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=1 \
  --window-size=512,512 --screenshot="$tmp/shot.png" "file://$tmp/icon.html" >/dev/null 2>&1

python3 - "$tmp/shot.png" "$out" <<'PY'
import sys
from PIL import Image
img = Image.open(sys.argv[1]).convert("RGBA")
assert img.size == (512, 512), img.size
img.putalpha(255)  # fully opaque, but keep the alpha channel: Play wants 32-bit PNG
img.save(sys.argv[2], "PNG")
PY
echo "wrote $out"
