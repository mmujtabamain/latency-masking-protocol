#!/usr/bin/env python3
"""Records the LMP server window and a GUI client on DISPLAY=:1 with burned-in captions.

Scene A: 7 players in one global interest group. Scene B: spatial interest cells.
Needs the GPUI native host (common/native/build_host.sh), a desktop on :1 (devbench-desktop start),
xdotool and ffmpeg. Coordinates assume a 1366x768 screen with the server window at x=466 (the
window manager's placement here). Writes seg*.mp4, raw.mp4, captions.json and demo.mp4 into
build/demo (or $LMP_DEMO_DIR).
"""
import json
import os
import subprocess
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
S = Path(os.environ.get("LMP_DEMO_DIR", ROOT / "build" / "demo"))
S.mkdir(parents=True, exist_ok=True)
HOME = Path.home()
ENV = dict(os.environ, DISPLAY=":1",
           LD_LIBRARY_PATH=f"{HOME}/sysroot/tools/usr/lib/x86_64-linux-gnu")
XDO = os.environ.get("XDOTOOL", f"{HOME}/sysroot/tools/usr/bin/xdotool")
FONT = "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf"
W, H, BAND = 1366, 768, 84

captions = []
start = None


def xdo(*args):
    subprocess.run([XDO, *map(str, args)], env=ENV, check=False)


def click(x, y, after=1.2):
    xdo("mousemove", x, y)
    time.sleep(0.5)
    xdo("click", 1)
    time.sleep(after)


def type_into(x, y, text):
    click(x, y, 0.3)
    xdo("key", "ctrl+a")
    for _ in range(6):
        xdo("key", "BackSpace")
    xdo("type", "--delay", 180, text)
    time.sleep(0.4)
    xdo("key", "Return")
    time.sleep(0.8)


def say(text, hold):
    t = time.monotonic() - start
    captions.append({"start": t, "end": t + hold, "text": text})
    time.sleep(hold)


def scene(port, spatial):
    subprocess.run([str(ROOT / "tools/demo/scene.sh"), str(port), "6", "1" if spatial else "0"], env=ENV, check=True,
                   stdout=subprocess.DEVNULL)
    time.sleep(7)


segments = []
offset = 0.0
rec = None


def begin(name):
    global rec, start
    rec = subprocess.Popen(["ffmpeg", "-loglevel", "error", "-y", "-f", "x11grab", "-framerate", "20",
                            "-video_size", f"{W}x{H}", "-i", ":1", "-c:v", "libx264", "-preset", "veryfast",
                            "-pix_fmt", "yuv420p", str(S / name)], env=ENV, stdin=subprocess.PIPE)
    time.sleep(0.6)
    start = time.monotonic() - offset
    segments.append(name)


def end():
    global offset
    offset = time.monotonic() - start
    rec.communicate(b"q", timeout=20)


# Positions in the 900x740 server window at x=466 (measured from screenshots of this layout).
WORLD, NETWORK = (1131, 50), (1210, 50)
CONNECTIONS, INTERESTS = (728, 138), (832, 138)
DETAILS = (1303, 49)
CLIENT_DEBUG = (180, 738)
P1 = (774, 228)

os.environ["LMP_CLIENT_ARGS"] = "--random-motion"
ENV["LMP_CLIENT_ARGS"] = "--random-motion"
scene(9101, False)
begin("seg1.mp4")
time.sleep(0.5)
say("The LMP server window (right) and a GUI client started with --random-motion (left), plus six adaptive bots.", 5)
say("World view: players, short trails and a solid line for every direct-preview route.", 4.5)
click(*NETWORK, 0.3)
say("Network view, Connections: every client on the server star, direct peer routes drawn on top.", 5)
say("Small comets run along each route from publisher to recipient: two-way routes have one line per direction.", 6)
click(*P1, 0.3)
say("Clicking a player shows its mode, server RTT and routes in the slim side panel.", 5)
click(*INTERESTS, 0.3)
say("Interests: with one global group every player hangs off the global hub.", 4.5)
click(*DETAILS, 0.3)
say("'Hide details' gives the whole window to the topology.", 4)
click(*DETAILS, 0.3)
click(*CLIENT_DEBUG, 0.3)
say("On the client, Debug unfolds the old controls; each remote square carries a small dot for its update path.", 6)
click(*CLIENT_DEBUG, 0.3)
say("Next, spatial interests: a 5x5 grid of cells.", 3)
end()
scene(9102, True)
click(*NETWORK, 0.3)
click(*INTERESTS, 0.3)
begin("seg2.mp4")
say("Each cell is an interest group: players publish in their cell and subscribe to the 3x3 around it.", 6)
say("Routes only join neighbours, coloured by the group they belong to.", 4.5)
click(*WORLD, 0.3)
say("In the World view the routes follow the players; the feed logs routes opened, moved between cells and closed.", 7)
time.sleep(1)
end()
(S / "list.txt").write_text("".join(f"file '{S / n}'\n" for n in segments))
subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "concat", "-safe", "0", "-i", str(S / "list.txt"),
                "-c", "copy", str(S / "raw.mp4")], check=True)
(S / "captions.json").write_text(json.dumps(captions, indent=1))

# Captions go in a band under the picture.
filters = [f"pad={W}:{H + BAND}:0:0:color=0x0B0B0D"]
for i, c in enumerate(captions):
    path = S / f"cap{i}.txt"
    path.write_text(c["text"])
    filters.append(
        f"drawtext=fontfile={FONT}:textfile={path}:fontcolor=white:fontsize=24:"
        f"x=(w-text_w)/2:y={H}+(({BAND}-text_h)/2):enable='between(t,{c['start']:.2f},{c['end']:.2f})'")
subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(S / "raw.mp4"), "-vf", ",".join(filters),
                "-c:v", "libx264", "-preset", "medium", "-crf", "23", "-pix_fmt", "yuv420p", str(S / "demo.mp4")],
               check=True)
print("wrote", S / "demo.mp4")
