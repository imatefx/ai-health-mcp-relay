#!/usr/bin/env bash
# Renders the Play Store listing graphics from the HTML templates in src/:
#   feature-graphic.png        1024x500, opaque 24-bit PNG
#   screenshots/NN-name.png    1080x1920 (9:16) phone screenshots framed with a caption
# Screens come from docs/images (the README screenshots). Captions live in the list below; keep them in step with
# listing.md. No third-party brand names in the images (Play metadata policy); the description may name them as
# compatible clients. Needs Google Chrome (headless) and python3 with Pillow.
#   apps/android/play/render-store-assets.sh
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
chrome="${CHROME:-/Applications/Google Chrome.app/Contents/MacOS/Google Chrome}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

shot() { # url width height out
  "$chrome" --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=1 \
    --allow-file-access-from-files --virtual-time-budget=2000 \
    --window-size="$2,$3" --screenshot="$tmp/shot.png" "$1" >/dev/null 2>&1
  python3 - "$tmp/shot.png" "$4" "$2" "$3" <<'PY'
import sys
from PIL import Image
img = Image.open(sys.argv[1]).convert("RGB")  # Play rejects alpha in feature graphics and screenshots
assert img.size == (int(sys.argv[3]), int(sys.argv[4])), img.size
img.save(sys.argv[2], "PNG", optimize=True)
PY
  echo "wrote ${4#"$here/"}"
}

enc() { python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1]))' "$1"; }

shot "file://$here/src/feature.html" 1024 500 "$here/feature-graphic.png"

rm -f "$here"/screenshots/*.png
n=0
while IFS='|' read -r img theme title sub; do
  [ -n "$img" ] || continue
  n=$((n + 1))
  out="$here/screenshots/$(printf '%02d' "$n")-${img%.png}.png"
  shot "file://$here/src/screenshot.html?img=$(enc "$img")&theme=$theme&title=$(enc "$title")&sub=$(enc "$sub")" \
    1080 1920 "$out"
done <<'LIST'
home-connected.png|dark|Your health data, on call for your AI|Your AI assistant asks, your phone answers
home-not-paired.png|dark|Set up in a few minutes|Pair your phone with your account using a QR or a code
permissions.png|dark|You choose what it can read|Read-only access, one Health Connect data type at a time
pair-with-code.png|dark|Pair with a code or a QR|Or point it at your own self-hosted relay
home-light.png|light|Nothing stored on the server|Every answer is read live on your phone
LIST
