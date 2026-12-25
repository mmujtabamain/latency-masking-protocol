#!/bin/sh
# render.sh <recordings folder from the handoff> <voiceover.wav> [out.mp4]
# Needs node, ffmpeg and /usr/bin/chromium. About 5 minutes and 6 GB of memory.
set -eu
rec=$(realpath "$1"); voice=$(realpath "$2"); out=$(realpath -m "${3:-LMP-demo.mp4}")
cd "$(dirname "$0")"
[ -d node_modules/puppeteer-core ] || npm install --no-save --no-package-lock puppeteer-core
frames() { mkdir -p "fr/$1"; ffmpeg -v error -y -i "$rec/$2" -vf "$3" -q:v 3 "fr/$1/%04d.jpg"; }
alice="$rec/minecraft/alice_view__bob_moves_away_from_cyan_box.mov"
frames a minecraft/alice_view__bob_moves_away_from_cyan_box.mov crop=1680:1850:48:90,fps=30
frames b minecraft/bob_view__alice_static.mov crop=1680:1850:114:134,fps=30,scale=-2:1000
frames net netplay/netplay.mp4 crop=1112:884:0:64,fps=30,scale=-2:700
frames obs netplay/observer-netplay.mp4 crop=1112:884:0:64,fps=30,scale=-2:700
frames srv netplay/netplay-server.mp4 crop=1080:1100:10:250,fps=30,scale=-2:700
ffmpeg -v error -y -ss 5 -i "$alice" -frames:v 1 -vf crop=1680:420:48:90 fr/hud.png
rm -rf seg; mkdir seg
# four browsers, each restarted every 220 frames so that memory cannot build up
seq 0 220 7259 | xargs -P 4 -I{} sh -c 'e=$(({}+220)); [ $e -gt 7260 ] && e=7260; node shot.mjs clip {} $e 30 seg/$(printf %05d {}).mp4'
(cd seg && for f in *.mp4; do echo "file '$f'"; done > list.txt)
ffmpeg -v error -y -f concat -safe 0 -i seg/list.txt -i "$voice" -map 0:v -map 1:a -c:v copy -af apad -c:a aac -b:a 192k -t 242 -movflags +faststart "$out"
