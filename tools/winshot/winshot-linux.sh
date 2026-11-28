#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
  echo "Usage: $0 <window title regex> <output.png>" >&2
  exit 2
fi

matches=$(timeout 20s xdotool search --sync --onlyvisible --name "$1")
window=${matches%%$'\n'*}
timeout 10s xdotool windowactivate --sync "$window"
sleep 0.25
read -r x y width height < <(
  xwininfo -id "$window" | awk '
    /Absolute upper-left X:/ { x = $NF }
    /Absolute upper-left Y:/ { y = $NF }
    /^ *Width:/ { width = $NF }
    /^ *Height:/ { height = $NF }
    END { print x, y, width, height }
  '
)
import -window root -crop "${width}x${height}+${x}+${y}" "$2"
colors=$(identify -format '%k' "$2")
if [[ $colors -lt 8 ]]; then
  echo "Capture of window $window contains only $colors colors." >&2
  exit 1
fi
