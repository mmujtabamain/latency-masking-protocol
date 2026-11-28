#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
  echo "Usage: $0 <window title regex> <output.png>" >&2
  exit 2
fi

matches=$(timeout 15s xdotool search --sync --onlyvisible --name "$1")
window=${matches%%$'\n'*}
timeout 10s xdotool windowactivate --sync "$window"
read -r x y width height < <(
  xwininfo -id "$window" | awk '
    /Absolute upper-left X:/ { x = $NF }
    /Absolute upper-left Y:/ { y = $NF }
    /^ *Width:/ { width = $NF }
    /^ *Height:/ { height = $NF }
    END { print x, y, width, height }
  '
)
for attempt in {1..14}; do
  sleep 0.35
  import -silent -window root -crop "${width}x${height}+${x}+${y}" +repage "$2"
  colors=$(identify -format '%k' "$2")
  if [[ $colors -ge 8 ]]; then
    exit 0
  fi
done
echo "Capture of window $window at ${width}x${height}+${x}+${y} contains only $colors colors." >&2
exit 1
