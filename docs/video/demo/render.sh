#!/bin/sh
# Renders the demo film: render.sh <recordings folder from the handoff> <voiceover.wav> [out.mp4]
# Needs node, ffmpeg and /usr/bin/chromium. The recordings and the voiceover are not in the repository.
set -eu
rec=$(realpath "$1"); voice=$(realpath "$2"); out=$(realpath -m "${3:-LMP-demo.mp4}")
cd "$(dirname "$0")"
[ -d node_modules/puppeteer-core ] || npm install --no-save --no-package-lock puppeteer-core
frames() { mkdir -p "fr/$1"; ffmpeg -v error -y -i "$rec/$2" -vf "$3,fps=30,scale=-2:$4" -q:v 3 "fr/$1/%04d.jpg"; }
frames alice minecraft/alice_view__bob_moves_away_from_cyan_box.mov crop=1682:1800:46:130 900
frames bob minecraft/bob_view__alice_static.mov crop=1660:1776:114:172 900
frames net netplay/netplay.mp4 crop=1112:884:0:64 700
frames obs netplay/observer-netplay.mp4 crop=1112:884:0:64 700
frames srv netplay/netplay-server.mp4 crop=1080:1100:10:250 700
rm -rf seg; mkdir seg
# three browsers, each restarted every 300 frames: about 3 GB of memory
seq 0 300 7229 | xargs -P 3 -I{} sh -c 'e=$(({}+300)); [ $e -gt 7230 ] && e=7230; node shot.mjs clip {} $e 30 seg/$(printf %05d {}).mp4'
for f in seg/*.mp4; do echo "file '$f'"; done > seg/list.txt; sed -i "s|seg/||" seg/list.txt
ffmpeg -v error -y -f concat -safe 0 -i seg/list.txt -i "$voice" -i subtitles.srt -map 0:v -map 1:a -map 2:s -c:v copy -af apad -c:a aac -b:a 192k -c:s mov_text -metadata:s:s:0 language=eng -t 241 -movflags +faststart "$out"
