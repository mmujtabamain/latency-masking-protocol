#!/usr/bin/env python3
"""Records the LMP server window and a GUI client on DISPLAY=:1 with burned-in captions.

Scene A: 7 players in one global interest group. Scene B: spatial interest cells.
Needs the GPUI native host (native/build_host.sh), a desktop on :1 (devbench-desktop start),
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


# Positions in the 900x740 server window at x=466 (see shot6.png).
WORLD, NETWORK = (1226, 50), (1307, 50)
CONNECTIONS, INTERESTS = (708, 138), (812, 138)
PROCESSING = (1104, 576)
P1 = (755, 247)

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


scene(9101, False)
begin("seg1.mp4")
time.sleep(0.5)
say("The LMP server window (right) and a GUI client (left). Six adaptive bots move around the world.", 5)
say("World view: every player, a fading trail of where it went, and an arrow per direct-preview grant.", 5)
click(*NETWORK, 0.3)
say("Network view, Connections: the default topology. Every client sits on the server star, labelled with its RTT.", 5.5)
say("Green dotted arrows are direct peer links, one arrow per direction the server granted.", 4.5)
type_into(*PROCESSING, "300")
say("Now the server waits 300 ms before simulating each input, as if it were slow or far away.", 5)
say("Adaptive clients count that wait in their estimate, so direct paths become worth it and new routes open.", 7)
say("On the client, remote players turn green (badge, or marker border off screen): their motion arrives peer to peer.", 6)
click(*P1, 0.3)
say("Clicking a player shows its session in the side panel: mode, server RTT and the routes it has in and out.", 6)
click(*INTERESTS, 0.3)
say("Interests: the second topology. With one global group, every player hangs off the global hub.", 5.5)
type_into(*PROCESSING, "0")

say("Next, the same window with spatial interests: a 5x5 grid of cells.", 3.5)
end()
scene(9102, True)
type_into(*PROCESSING, "300")
time.sleep(5)
click(*NETWORK, 0.3)
click(*INTERESTS, 0.3)
begin("seg2.mp4")
say("Each cell is an interest group. Players publish in their own cell and subscribe to the 3x3 around it.", 6)
say("The processing delay is 300 ms again, so neighbours have opened direct routes.", 4)
say("Grant arrows only join neighbours, and the counts show each cell's publishers and subscribers.", 6)
click(*CONNECTIONS, 0.3)
say("Connections in spatial mode: far-apart players get no direct links at all.", 5)
click(*WORLD, 0.3)
say("Back in the World view, the cells are drawn on the map and the arrows follow the players as they move.", 6)
xdo("mousemove", 1200, 520)
time.sleep(0.3)
for _ in range(12):
    xdo("click", 5)
    time.sleep(0.05)
time.sleep(0.8)
say("Further down the side panel, the activity feed logs grants, transfers between cells and introductions.", 6)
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
