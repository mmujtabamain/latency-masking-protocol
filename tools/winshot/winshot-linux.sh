#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
  echo "Usage: $0 <window title regex> <output.png>" >&2
  exit 2
fi

matches=$(timeout 20s xdotool search --sync --onlyvisible --name "$1")
window=${matches%%$'\n'*}
xdotool windowraise "$window"
import -window "$window" "$2"
colors=$(identify -format '%k' "$2")
if [[ $colors -lt 8 ]]; then
  echo "Capture of window $window contains only $colors colors." >&2
  exit 1
fi
