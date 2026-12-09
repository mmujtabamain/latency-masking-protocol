#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
  echo "Usage: $0 <window title regex> <output.png>" >&2
  exit 2
fi

matches=$(timeout 15s xdotool search --sync --onlyvisible --name "$1")
[[ -n "$matches" ]] || { echo "No matching visible window." >&2; exit 1; }
window=${matches%%$'\n'*}
timeout 10s xdotool windowactivate --sync "$window"
read -r x y width height < <(
  timeout 5s xwininfo -id "$window" | awk '
    /Absolute upper-left X:/ { x = $NF }
    /Absolute upper-left Y:/ { y = $NF }
    /^ *Width:/ { width = $NF }
    /^ *Height:/ { height = $NF }
    END { print x, y, width, height }
  '
)
if ! [[ $x =~ ^-?[0-9]+$ && $y =~ ^-?[0-9]+$ && $width =~ ^[1-9][0-9]*$ && $height =~ ^[1-9][0-9]*$ ]]; then
  echo "Invalid window geometry." >&2
  exit 1
fi
root=$(timeout 5s xwininfo -root)
read -r root_width root_height < <(awk '/^ *Width:/ { w = $NF } /^ *Height:/ { h = $NF } END { print w, h }' <<< "$root")
if ! [[ $root_width =~ ^[1-9][0-9]*$ && $root_height =~ ^[1-9][0-9]*$ ]]; then
  echo "Invalid root geometry." >&2
  exit 1
fi
right=$((x + width))
bottom=$((y + height))
(( x >= 0 )) || x=0
(( y >= 0 )) || y=0
(( right <= root_width )) || right=$root_width
(( bottom <= root_height )) || bottom=$root_height
width=$((right - x))
height=$((bottom - y))
if (( width <= 0 || height <= 0 )); then
  echo "Window is outside the desktop." >&2
  exit 1
fi

stage=$(mktemp -d -- "$(dirname -- "$2")/.winshot.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
for attempt in {1..14}; do
  sleep 0.35
  timeout 3s import -silent -window root -crop "${width}x${height}+${x}+${y}" +repage "png:$stage/capture.png"
  colors=$(timeout 3s identify -format '%k' "$stage/capture.png")
  if [[ $colors -ge 8 ]]; then
    mv -fT -- "$stage/capture.png" "$2"
    exit 0
  fi
done
echo "Capture of window $window at ${width}x${height}+${x}+${y} contains only $colors colors." >&2
exit 1
