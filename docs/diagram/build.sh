#!/bin/sh
# Rebuilds the architecture diagram files in docs/ from gen.py:
#   architecture.excalidraw  editable source (open at excalidraw.com or the Excalidraw IDE plugin)
#   diagram/architecture.svg vector render of the same layout
#   architecture.png         raster render (via headless Chrome)
#   architecture.pdf         PNG as a one-page PDF (macOS sips)
#   ben1-architecture.pdf    ben1.png + "Architecture" page with the vector diagram
# Needs python3, Google Chrome and macOS sips. Set CHROME to use another Chrome binary.
set -eu
cd "$(dirname "$0")/.."
CHROME=${CHROME:-"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"}

python3 diagram/gen.py architecture.excalidraw diagram/architecture.svg
"$CHROME" --headless=new --disable-gpu --hide-scrollbars --window-size=1660,1220 \
  --screenshot="$PWD/architecture.png" "file://$PWD/diagram/architecture.svg" 2>/dev/null
sips -s format pdf architecture.png --out architecture.pdf >/dev/null
if [ -f ben1.png ]; then
  "$CHROME" --headless=new --disable-gpu --allow-file-access-from-files --no-pdf-header-footer \
    --print-to-pdf="$PWD/ben1-architecture.pdf" "file://$PWD/diagram/ben1-architecture.html" 2>/dev/null
fi
echo "Rebuilt diagram files in $PWD"
