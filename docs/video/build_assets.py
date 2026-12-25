#!/usr/bin/env python3
"""Draws the SVG asset catalog for the LMP explainer video.

    python3 docs/video/build_assets.py     writes assets/<group>/<name>.svg and catalog.svg

Flat, outline-free shapes in the netplay palette. Moving parts are <g> elements with an id
(<asset>-<part>) and a data-pivot="x,y" to rotate or scale them around.
"""
import json, math, os, re, shutil

BG, SURF, SURF2, INK, MUTED, FAINT, STAR = "#0B0B0D", "#18181B", "#232328", "#F4F4F5", "#A1A1AA", "#71717A", "#3F3F46"
BLUE, GREEN, AMBER, VIOLET, RED, CYAN = "#60A5FA", "#34D399", "#FBBF24", "#A78BFA", "#F87171", "#22D3EE"
NAVY, NAVY2, WHITE = "#1E293B", "#334155", "#FFFFFF"
FONT = 'font-family="Arial, Helvetica, sans-serif" font-weight="700"'

ASSETS = []            # (group, name, w, h, body, use)
def add(group, name, w, h, body, use): ASSETS.append((group, name, w, h, body, use))

def r(x, y, w, h, f, rx=0, e=""): return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{rx}" fill="{f}" {e}/>'
def c(x, y, q, f, e=""): return f'<circle cx="{x}" cy="{y}" r="{q}" fill="{f}" {e}/>'
def el(x, y, a, b, f, e=""): return f'<ellipse cx="{x}" cy="{y}" rx="{a}" ry="{b}" fill="{f}" {e}/>'
def p(d, f, e=""): return f'<path d="{d}" fill="{f}" {e}/>'
def ln(d, s, w, e=""): return f'<path d="{d}" fill="none" stroke="{s}" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round" {e}/>'
def t(x, y, s, size, f, e=""): return f'<text x="{x}" y="{y}" font-size="{size}" fill="{f}" text-anchor="middle" {FONT} {e}>{s}</text>'
def g(part, body, pivot=None, tr=""):
    a = f' data-pivot="{pivot[0]},{pivot[1]}"' if pivot else ""
    return f'<g id="@{part}"{a}{f" transform={chr(34)}{tr}{chr(34)}" if tr else ""}>{body}</g>'

# ---------------------------------------------------------------- characters (400 x 600)
PEOPLE = {
    "bob":   dict(skin="#F2B48C", shade="#DE9B72", hair="#4A2C1D", shirt=BLUE, shirt2="#3B82F6", pants=NAVY2, shoe="#F4F4F5"),
    "alice": dict(skin="#C98A5E", shade="#B07448", hair="#1F1720", shirt=VIOLET, shirt2="#8B5CF6", pants="#3F3F56", shoe="#F4F4F5"),
    "cheater": dict(skin="#F5C9A6", shade="#E0AE87", hair="#7C2D12", shirt="#3F3F46", shirt2="#27272A", pants="#18181B", shoe=RED),
}
# arm: shoulder, elbow, hand. left = the viewer's left.
POSE = {
    "stand":  dict(L=((142, 292), (112, 350), (118, 408)), R=((258, 292), (288, 350), (282, 408))),
    "wave":   dict(L=((142, 292), (112, 350), (118, 408)), R=((258, 292), (318, 270), (336, 196))),
    "play":   dict(L=((142, 292), (108, 356), (168, 384)), R=((258, 292), (292, 356), (232, 384))),
    "cheer":  dict(L=((142, 292), (82, 246), (74, 168)), R=((258, 292), (318, 246), (326, 168))),
    "think":  dict(L=((142, 292), (116, 362), (196, 372)), R=((258, 292), (290, 352), (240, 264))),
    "shrug":  dict(L=((142, 292), (92, 346), (44, 304)), R=((258, 292), (308, 346), (356, 304))),
    "point":  dict(L=((142, 292), (112, 350), (118, 408)), R=((258, 292), (314, 306), (372, 288))),
}
def arm(side, pts, k):
    (a, b), (x, y), (m, n) = pts
    mid = ((a + x) / 2 + (x - a) * .3, (b + y) / 2 + (y - b) * .3)
    return g("arm-" + side, ln(f"M{x} {y}L{m} {n}", k["skin"], 30) + ln(f"M{a} {b}L{x} {y}", k["shirt2"], 38) + c(m, n, 20, k["skin"]), (a, b))

def face(expr, k):
    eye = lambda x, y=0: c(x, 172 + y, 9, "#1B1B1F")
    brow = lambda x1, y1, x2, y2: ln(f"M{x1} {y1}L{x2} {y2}", k["hair"], 8)
    eyes, brows, mouth = eye(172) + eye(228), brow(158, 146, 184, 144) + brow(216, 144, 242, 146), ln("M182 208Q200 220 218 208", "#1B1B1F", 7)
    if expr == "happy":
        eyes = ln("M161 176Q172 160 183 176", "#1B1B1F", 7) + ln("M217 176Q228 160 239 176", "#1B1B1F", 7)
        mouth = p("M174 200H226Q224 236 200 236Q176 236 174 200Z", "#7F1D1D") + p("M184 226Q200 214 216 226Q210 236 200 236Q190 236 184 226Z", RED)
    if expr == "puzzled":
        brows = brow(158, 150, 184, 152) + brow(216, 134, 242, 128); mouth = ln("M184 214Q194 206 202 213T220 210", "#1B1B1F", 7)
    if expr == "annoyed":
        brows = brow(158, 142, 186, 154) + brow(214, 154, 242, 142); mouth = ln("M182 218Q200 204 218 218", "#1B1B1F", 7)
    if expr == "surprised":
        eyes = "".join(c(x, 172, 15, WHITE) + c(x, 172, 7, "#1B1B1F") for x in (172, 228)); brows = brow(156, 138, 184, 134) + brow(216, 134, 244, 138); mouth = el(200, 214, 11, 14, "#7F1D1D")
    if expr == "smug":
        brows = brow(158, 146, 186, 154) + brow(214, 140, 242, 134); mouth = ln("M182 212Q206 222 222 202", "#1B1B1F", 7)
    return g("eyes", eyes, (200, 172)) + g("brows", brows, (200, 146)) + g("mouth", mouth, (200, 212))

def person(who, pose, expr, prop=""):
    k = PEOPLE[who]; P = POSE[pose]; h = k["hair"]
    back = p("M112 176Q104 74 200 72Q296 74 288 176L294 246Q296 268 270 266H130Q104 268 106 246Z", h) if who == "alice" else ""
    front = {"bob": p("M122 160Q112 78 196 74Q214 60 250 78Q290 92 279 160Q268 128 238 122Q196 132 160 118Q132 128 122 160Z", h),
             "alice": p("M122 172Q112 78 200 76Q288 78 278 172Q270 124 222 112Q176 138 138 134Q126 146 122 172Z", h),
             "cheater": p("M118 142Q120 66 200 66Q280 66 282 142Z", "#27272A") + r(108, 132, 184, 18, "#18181B", 9)}[who]
    mask = p("M126 156H274V186Q236 200 214 182H186Q164 200 126 186Z", "#18181B") if who == "cheater" else ""
    legs = g("leg-left", ln("M174 420L168 540", k["pants"], 44) + p("M138 566Q138 540 168 540H192V566Z", k["shoe"]), (174, 420)) + \
           g("leg-right", ln("M226 420L232 540", k["pants"], 44) + p("M208 566V540H232Q262 540 262 566Z", k["shoe"]), (226, 420))
    torso = g("torso", p("M136 300Q138 258 180 256H220Q262 258 264 300L258 420Q258 438 240 438H160Q142 438 142 420Z", k["shirt"]) +
              p("M176 256Q200 284 224 256Z", k["skin"]) + p("M142 408H258V420Q258 438 240 438H160Q142 438 142 420Z", k["shirt2"]), (200, 430))
    ears = c(122, 180, 16, k["shade"]) + c(278, 180, 16, k["shade"])
    f = face(expr, k)
    if who == "cheater": f = re.sub(r'<g id="@brows".*?</g>', "", f.replace("#1B1B1F", WHITE, 2))
    head = g("head", back + r(184, 226, 32, 40, k["shade"], 10) + ears + r(122, 92, 156, 156, k["skin"], 62) + mask + front + f, (200, 250))
    return el(200, 570, 110, 12, "#000000", 'opacity=".18"') + legs + torso + head + arm("left", P["L"], k) + arm("right", P["R"], k) + prop

PAD = g("gamepad", p("M150 372Q152 354 172 354H228Q248 354 250 372L260 408Q262 426 246 424Q234 422 226 404H174Q166 422 154 424Q138 426 140 408Z", INK) + r(168, 374, 20, 6, STAR, 3) + r(175, 367, 6, 20, STAR, 3) + c(220, 372, 5, RED) + c(232, 382, 5, GREEN), (200, 390))
for who in ("bob", "alice"):
    n = who.title()
    add("characters", who + "-idle", 400, 600, person(who, "stand", "neutral"), f"{n}, neutral base to pose")
    add("characters", who + "-playing", 400, 600, person(who, "play", "happy", PAD), "Game night opening")
    add("characters", who + "-annoyed", 400, 600, person(who, "play", "annoyed", PAD), "Something feels off; the delay")
    add("characters", who + "-puzzled", 400, 600, person(who, "think", "puzzled"), "Same room, so why the lag?")
    add("characters", who + "-shrug", 400, 600, person(who, "shrug", "puzzled"), "Why not host it yourself?")
    add("characters", who + "-surprised", 400, 600, person(who, "stand", "surprised"), "The move appears right away")
    add("characters", who + "-cheering", 400, 600, person(who, "cheer", "happy"), "Alice never feels the delay; ending")
    add("characters", who + "-waving", 400, 600, person(who, "wave", "happy"), "Thanks for watching")
add("characters", "bob-pointing", 400, 600, person("bob", "point", "neutral"), "Pointing at a diagram or the QR code")
add("characters", "cheater", 400, 600, person("cheater", "stand", "smug"), "Not every friend plays fair")
add("characters", "cheater-playing", 400, 600, person("cheater", "play", "smug", PAD), "The host has the power to cheat")

# ---------------------------------------------------------------- server and network (400 x 400)
def rack(x, y, w, n, face_=None):
    b = r(x, y, w, n * 74 + 22, NAVY2, 20)
    for i in range(n):
        yy = y + 16 + i * 74
        b += r(x + 16, yy, w - 32, 60, NAVY, 12) + g(f"led-{i+1}", c(x + 42, yy + 30, 8, GREEN) + c(x + 66, yy + 30, 8, BLUE if i % 2 else AMBER)) + ("" if w < 160 else "".join(r(x + w - 90 + q * 16, yy + 18, 7, 24, NAVY2, 3) for q in range(4)))
    return b
add("network", "server", 400, 400, el(200, 366, 120, 12, "#000", 'opacity=".18"') + rack(100, 40, 200, 4), "The central server")
ref = rack(100, 110, 200, 3) + g("face", c(168, 160, 26, WHITE) + c(232, 160, 26, WHITE) + g("pupils", c(172, 162, 11, "#1B1B1F") + c(236, 162, 11, "#1B1B1F")) + ln("M176 208Q200 226 224 208", WHITE, 8), (200, 170)) + \
      g("cap", p("M108 116Q112 50 200 48Q288 50 292 116Z", "#18181B") + r(96, 104, 208, 20, WHITE, 10) + r(186, 62, 28, 22, AMBER, 6), (200, 112)) + \
      g("arm-left", ln("M100 230L56 262L64 306", NAVY2, 22) + c(64, 308, 16, WHITE), (100, 230)) + g("arm-right", ln("M300 230L346 206L340 150", NAVY2, 22) + c(340, 146, 16, WHITE) + g("whistle", c(340, 116, 16, AMBER) + r(340, 101, 34, 13, AMBER, 4) + c(340, 116, 6, NAVY)), (300, 230))
add("network", "server-referee", 400, 400, el(200, 366, 120, 12, "#000", 'opacity=".18"') + ref, "The server is the referee, and has the final say")
CLOUD = "M96 286Q40 286 40 234Q40 188 88 182Q92 112 166 108Q210 72 262 106Q312 110 320 168Q364 176 362 230Q360 286 306 286Z"
add("network", "cloud", 400, 400, p(CLOUD, INK) + p("M96 286Q40 286 40 234Q60 262 110 258H362Q350 286 306 286Z", "#D4D4D8"), "The internet between player and server")
add("network", "cloud-server", 400, 400, p(CLOUD, INK) + g("server", rack(144, 176, 112, 2), (200, 250)), "Hosted server: online from anywhere")
def packet(col, icon, extra=""): return extra + r(90, 130, 220, 140, col, 26) + icon
MOVE = p("M176 164L240 200L176 236Z", WHITE)
add("network", "packet-move", 400, 400, g("trail", "".join(r(20 + i * 6, 156 + i * 34, 52 - i * 8, 12, BLUE, 6, f'opacity="{.7-.18*i:.2f}"') for i in range(3))) + packet(BLUE, MOVE), "A move on its way to the server")
add("network", "packet-preview", 400, 400, r(96, 136, 208, 128, GREEN, 24, f'fill-opacity=".22" stroke="{GREEN}" stroke-width="12" stroke-dasharray="26 18"') + p("M176 164L240 200L176 236Z", GREEN), "The preview sent straight to the friend")
add("network", "packet-answer", 400, 400, packet(AMBER, ln("M160 202L190 230L244 172", WHITE, 20)), "The server's real answer")
add("network", "packet-corrected", 400, 400, packet(RED, ln("M168 168L232 232M232 168L168 232", WHITE, 20)), "A wrong preview, corrected")
def arrow(col, d, head, dash=""): return ln(d, col, 18, f'stroke-dasharray="{dash}"' if dash else "") + p(head, col)
add("network", "route-long", 800, 400, g("up", arrow(BLUE, "M70 340Q120 90 350 70", "M396 66L340 38L346 102Z")) + g("down", arrow(AMBER, "M450 70Q680 90 726 310", "M734 356L694 306L758 296Z")), "The round trip: up to the server and back")
add("network", "route-direct", 800, 200, arrow(GREEN, "M60 100H690", "M750 100L682 62V138Z", "2 34"), "The short path between two players")
add("network", "router", 400, 400, g("waves", ln("M150 132Q200 88 250 132", GREEN, 14) + ln("M118 100Q200 28 282 100", GREEN, 14, 'opacity=".6"'), (200, 150)) + ln("M120 250V150M280 250V150", FAINT, 16) + r(70, 244, 260, 80, INK, 24) + "".join(c(116 + 34 * i, 284, 9, [GREEN, GREEN, BLUE][i]) for i in range(3)) + r(238, 278, 60, 12, "#D4D4D8", 6), "Both players on the same network")
add("network", "layers", 400, 400, "".join(g(n, r(60, y, 280, 76, col, 18) + t(200, y + 49, lab, 30, tc)) for n, y, col, lab, tc in (("app", 66, SURF2, "Game", INK), ("lmp", 162, GREEN, "LMP", BG), ("network", 258, NAVY2, "Network", INK))), "LMP sits underneath the application layer")

# ---------------------------------------------------------------- props (400 x 400)
def screen(x, y, w, h, inner=""): return r(x, y, w, h, NAVY2, 18) + r(x + 12, y + 12, w - 24, h - 24, SURF, 8) + inner
GAME = lambda x, y, s=1: g("game", r(x, y + 70 * s, 196 * s, 26 * s, GREEN) + r(x + 40 * s, y + 38 * s, 32 * s, 32 * s, BLUE, 5) + r(x + 124 * s, y + 38 * s, 32 * s, 32 * s, VIOLET, 5))
add("props", "laptop", 400, 400, screen(82, 90, 236, 160, GAME(102, 126)) + p("M50 262H350L372 298Q374 310 360 310H40Q26 310 28 298Z", "#D4D4D8") + r(160, 266, 80, 12, MUTED, 6), "Hosting on your own laptop")
add("props", "desktop-pc", 400, 400, screen(40, 80, 230, 170, GAME(57, 122)) + r(140, 250, 30, 40, FAINT) + r(100, 286, 110, 16, FAINT, 8) + r(290, 96, 80, 206, NAVY2, 14) + g("power", c(330, 130, 12, GREEN)) + r(306, 160, 48, 8, NAVY, 4) + r(306, 178, 48, 8, NAVY, 4), "Away from your PC, nobody can join")
add("props", "tv", 400, 400, screen(30, 80, 340, 210, r(60, 220, 280, 40, GREEN) + r(110, 176, 44, 44, BLUE, 6) + r(240, 176, 44, 44, VIOLET, 6)) + r(120, 298, 160, 16, FAINT, 8), "Shared game screen")
add("props", "gamepad", 400, 400, g("gamepad", f'<g transform="translate(-300,-770) scale(2.5)">{PAD.replace("@gamepad", "@pad")}</g>', (200, 200)), "Button press")
add("props", "couch", 800, 400, r(90, 80, 620, 190, "#BE5A5A", 44) + r(120, 180, 276, 110, RED, 26) + r(404, 180, 276, 110, RED, 26) + r(50, 150, 100, 170, "#D66A6A", 40) + r(650, 150, 100, 170, "#D66A6A", 40) + r(110, 280, 580, 46, "#BE5A5A", 14) + r(120, 320, 26, 40, "#7C4A2D", 8) + r(654, 320, 26, 40, "#7C4A2D", 8), "Same room, side by side")
add("props", "house", 400, 400, r(90, 180, 220, 160, "#FDE68A", 8) + p("M60 196L200 70L340 196Z", RED, f'stroke="{RED}" stroke-width="16" stroke-linejoin="round"') + r(176, 248, 54, 92, "#7C4A2D", 8) + g("windows", r(112, 216, 48, 48, BLUE, 6) + r(246, 216, 48, 48, BLUE, 6)), "Join from your home or a friend's place")
add("props", "globe", 400, 400, c(200, 200, 140, BLUE) + g("land", p("M96 140Q130 90 184 96Q196 130 160 150Q170 190 130 196Q88 190 96 140Z", GREEN) + p("M214 190Q262 160 306 196Q310 250 262 288Q226 276 232 240Q206 224 214 190Z", GREEN) + p("M232 84Q276 92 298 128Q262 138 240 118Z", GREEN)), "Anyone can join from anywhere")
add("props", "map-pin", 400, 400, p("M200 350Q96 224 96 158A104 104 0 0 1 304 158Q304 224 200 350Z", RED) + c(200, 158, 42, WHITE), "Where a player or server is")
add("props", "stopwatch", 400, 400, r(180, 40, 40, 44, FAINT, 8) + r(160, 32, 80, 20, FAINT, 10) + c(200, 214, 138, INK) + c(200, 214, 112, SURF2) + g("sweep", p("M200 214V112A102 102 0 0 1 302 214Z", AMBER), (200, 214)) + g("hand", ln("M200 214V126", WHITE, 12), (200, 214)) + c(200, 214, 14, WHITE), "Counting the delay")
add("props", "one-second", 400, 400, c(200, 200, 150, AMBER) + c(200, 200, 122, SURF) + t(200, 232, "1 s", 96, WHITE), "The server delayed by an entire second")
add("props", "hourglass", 400, 400, r(100, 50, 200, 28, "#B45309", 12) + r(100, 322, 200, 28, "#B45309", 12) + p("M126 78H274Q274 150 214 200Q274 250 274 322H126Q126 250 186 200Q126 150 126 78Z", "#E0F2FE") + g("sand-top", p("M146 122H254Q240 160 200 190Q160 160 146 122Z", AMBER), (200, 190)) + g("sand-bottom", p("M140 322Q150 270 200 262Q250 270 260 322Z", AMBER), (200, 322)), "Waiting for the round trip")
add("props", "scales", 400, 400, r(190, 80, 20, 240, AMBER, 8) + r(130, 312, 140, 24, AMBER, 12) + g("beam", r(70, 96, 260, 16, AMBER, 8) + ln("M86 110L56 206M86 110L116 206M314 110L284 206M314 110L344 206", MUTED, 6) + p("M44 206H128Q122 246 86 246Q50 246 44 206Z", INK) + p("M272 206H356Q350 246 314 246Q278 246 272 206Z", INK), (200, 104)) + c(200, 84, 18, AMBER), "Everyone is held to the same rules")
add("props", "pizza", 400, 400, p("M200 340L74 116Q200 50 326 116Z", AMBER) + p("M60 122Q200 34 340 122L322 146Q200 74 78 146Z", "#D97706") + c(166, 170, 22, RED) + c(238, 166, 22, RED) + c(202, 240, 22, RED), "Game night")

# ---------------------------------------------------------------- signs (400 x 400)
add("signs", "check", 400, 400, c(200, 200, 140, GREEN) + ln("M136 206L182 250L268 156", WHITE, 32), "The preview was right")
add("signs", "cross", 400, 400, c(200, 200, 140, RED) + ln("M150 150L250 250M250 150L150 250", WHITE, 32), "Wrong, or can't reach the host")
add("signs", "question", 400, 400, t(200, 300, "?", 300, AMBER), "What if you could skip that wait?")
add("signs", "exclamation", 400, 400, t(200, 300, "!", 300, RED), "Something feels off")
add("signs", "speech-bubble", 400, 400, p("M60 70H340Q366 70 366 96V240Q366 266 340 266H190L120 336V266H60Q34 266 34 240V96Q34 70 60 70Z", WHITE), "Dialogue; put text on top")
add("signs", "thought-bubble", 400, 400, p("M100 238Q44 232 48 178Q54 134 104 134Q118 72 188 80Q246 48 288 98Q352 102 350 168Q350 236 284 236Q236 270 190 240Q144 262 100 238Z", WHITE) + c(116, 292, 20, WHITE) + c(82, 334, 12, WHITE), "A player wondering")
add("signs", "lag-spinner", 400, 400, g("spinner", "".join(c(round(200 + 110 * math.cos(math.radians(a)), 1), round(200 + 110 * math.sin(math.radians(a)), 1), 22, WHITE, f'opacity="{.15 + .85 * i / 7:.2f}"') for i, a in enumerate(range(0, 360, 45))), (200, 200)), "The game is waiting")
add("signs", "final-say-stamp", 400, 400, g("stamp", r(40, 130, 320, 140, "none", 20, f'stroke="{AMBER}" stroke-width="14"') + t(200, 192, "SERVER", 48, AMBER) + t(200, 244, "HAS FINAL SAY", 32, AMBER), (200, 200), "rotate(-8 200 200)"), "The server always has the final say")
MASK = p("M40 150Q120 118 200 150Q280 118 360 150Q364 262 282 274Q232 276 200 232Q168 276 118 274Q36 262 40 150Z", GREEN) + p("M86 190Q124 168 164 198Q126 226 86 190Z", BG) + p("M314 190Q276 168 236 198Q274 226 314 190Z", BG)
add("signs", "lmp-mask", 400, 400, g("mask", MASK, (200, 200)), "It masks the delay")
add("signs", "lmp-title", 800, 400, f'<g transform="translate(290,-20) scale(.55)">{MASK}</g>' + t(400, 270, "LMP", 130, WHITE) + t(400, 330, "Latency Masking Protocol", 44, GREEN), "The name reveal")

# ---------------------------------------------------------------- blocky demo (400 x 600)
def blocky(shirt, hair, skin):
    return g("leg-left", r(146, 390, 52, 160, NAVY2) + r(146, 526, 52, 24, "#18181B"), (172, 390)) + g("leg-right", r(202, 390, 52, 160, "#2B3A50") + r(202, 526, 52, 24, "#18181B"), (228, 390)) + \
        r(146, 232, 108, 158, shirt) + g("arm-left", r(92, 232, 52, 60, shirt) + r(92, 292, 52, 98, skin), (118, 240)) + g("arm-right", r(256, 232, 52, 60, shirt) + r(256, 292, 52, 98, skin), (282, 240)) + \
        g("head", r(142, 112, 116, 116, skin) + r(142, 112, 116, 34, hair) + r(142, 146, 16, 24, hair) + r(242, 146, 16, 24, hair) + r(164, 172, 14, 14, "#1B1B1F") + r(222, 172, 14, 14, "#1B1B1F") + r(180, 202, 40, 10, "#7C4A2D"), (200, 228))
add("demo", "block-bob", 400, 600, blocky(BLUE, "#4A2C1D", "#F2B48C"), "Bob in the block-world demo")
add("demo", "block-alice", 400, 600, blocky(VIOLET, "#1F1720", "#C98A5E"), "Alice in the block-world demo")
add("demo", "server-position-box", 400, 600, r(84, 100, 232, 456, CYAN, 0, f'fill-opacity=".12" stroke="{CYAN}" stroke-width="10"'), "Cyan box: Bob's last known server position")
def cube(top, l, q): return p("M200 70L330 140L200 210L70 140Z", top) + p("M70 140L200 210V350L70 280Z", l) + p("M330 140L200 210V350L330 280Z", q)
add("demo", "block-grass", 400, 400, cube("#4ADE80", "#92602F", "#7A4E24") + p("M70 140L200 210V240L70 170Z", "#22C55E") + p("M330 140L200 210V240L330 170Z", "#16A34A"), "Block-world ground or placed block")

# ---------------------------------------------------------------- backgrounds (1920 x 1080)
W, H = 1920, 1080
QR = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "repo_qr.json")))     # the repo's link as a QR code
full = lambda f: r(0, 0, W, H, f)
add("backgrounds", "bg-living-room", W, H, full("#312E5C") + r(0, 800, W, 280, "#4B3B63") + r(0, 790, W, 16, "#5E4B7A") + g("window", r(180, 150, 380, 330, "#1E1B3A", 20) + r(200, 170, 165, 290, "#0F172A") + r(375, 170, 165, 290, "#0F172A") + c(470, 250, 40, "#FDE68A") + "".join(c(x, y, 4, WHITE) for x, y in ((240, 220), (310, 300), (270, 400), (410, 390), (500, 420)))) + r(1300, 190, 180, 230, "#4C4785", 12) + r(1520, 250, 140, 170, "#4C4785", 12) + g("lamp", r(1712, 520, 16, 300, FAINT, 8) + p("M1650 520L1680 400H1760L1790 520Z", AMBER)) + el(960, 940, 620, 80, "#5B4A78"), "Two friends, one room")
add("backgrounds", "bg-sky", W, H, full("#1D4ED8") + r(0, 540, W, 540, "#2563EB") + g("clouds", "".join(f'<g transform="translate({x},{y}) scale({s})" opacity=".25">{p(CLOUD, WHITE)}</g>' for x, y, s in ((80, 60, 1), (1350, 160, 1.3), (760, -40, .8), (420, 480, .9)))) + el(500, 1120, 900, 200, "#16A34A") + el(1500, 1130, 900, 220, "#22C55E"), "Moves travelling up to the cloud")
add("backgrounds", "bg-diagram", W, H, full(BG) + "".join(c(x, y, 3, STAR) for x in range(60, W, 60) for y in range(60, H, 60)), "Network diagrams; the idea explained")
add("backgrounds", "bg-burst", W, H, full("#5B21B6") + g("rays", "".join(p("M960 540L%d %dL%d %dZ" % (960 + 1500 * math.cos(a), 540 + 1500 * math.sin(a), 960 + 1500 * math.cos(a + .13), 540 + 1500 * math.sin(a + .13)), "#6D28D9") for a in (i * math.pi / 12 for i in range(24))), (960, 540)), "Questions, reveals and the title")
add("backgrounds", "bg-split-screen", W, H, full(BG) + r(40, 120, 900, 840, "#7DD3FC", 24) + r(980, 120, 900, 840, "#7DD3FC", 24) + p("M40 760H940V936Q940 960 916 960H64Q40 960 40 936Z", "#4ADE80") + p("M980 760H1880V936Q1880 960 1856 960H1004Q980 960 980 936Z", "#4ADE80") + t(490, 84, "Bob&#8217;s screen", 48, BLUE) + t(1430, 84, "Alice&#8217;s screen", 48, VIOLET), "The demo: Bob left, Alice right")
add("backgrounds", "bg-end-card", W, H, full(BG) + t(600, 440, "Thanks for watching", 84, WHITE) + t(600, 540, "Latency Masking Protocol", 48, GREEN) + g("qr", r(1220, 300, 480, 480, WHITE, 28) + f'<g transform="translate(1260,340) scale({400 / QR["size"]:.4f})">{p(QR["path"], BG)}</g>'), "Ending, with the QR code to the repo")

# ---------------------------------------------------------------- write
def main():
    here = os.path.dirname(os.path.abspath(__file__)); out = os.path.join(here, "assets"); shutil.rmtree(out, ignore_errors=True)
    named = lambda body, n: body.replace('id="@', f'id="{n}-')
    for grp, n, w, h, body, use in ASSETS:
        os.makedirs(os.path.join(out, grp), exist_ok=True)
        with open(os.path.join(out, grp, n + ".svg"), "w") as f:
            f.write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}"><title>{use.replace("&", "&amp;")}</title>{named(body, n)}</svg>\n')
    cols, cw, y, b = 7, 270, 150, ""
    for grp in dict.fromkeys(a[0] for a in ASSETS):
        items = [a for a in ASSETS if a[0] == grp]; wide = grp == "backgrounds"; k = 3 if wide else cols; ww = cols * cw / k
        ih = 330 if wide else 300 if grp in ("characters", "demo") else 210
        b += f'<text x="40" y="{y+30}" font-size="34" fill="{WHITE}" {FONT}>{grp.title()}</text>'; y += 56
        for i, (_, n, w, h, body, use) in enumerate(items):
            tw = min(ww - 36, (ih - 14) * w / h)
            x, yy = 40 + (i % k) * ww, y + (i // k) * (ih + 76)
            b += r(x, yy, ww - 16, ih + 60, "#2A2D3A", 16) + f'<svg x="{x+10+(ww-36-tw)/2:.1f}" y="{yy+10}" width="{tw:.1f}" height="{ih-14}" viewBox="0 0 {w} {h}">{named(body, n)}</svg>' + t(x + (ww - 16) / 2, yy + ih + 28, n, 19, WHITE)
        y += -(-len(items) // k) * (ih + 76) + 26
    w = cols * cw + 64
    with open(os.path.join(here, "catalog.svg"), "w") as f:
        f.write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {y}" width="{w}" height="{y}">{r(0, 0, w, y, SURF)}<text x="40" y="92" font-size="56" fill="{WHITE}" {FONT}>LMP video: asset catalog</text>{b}</svg>\n')
    with open(os.path.join(here, "README.md"), "w") as f:
        f.write("# LMP video assets\n\n![All assets](catalog.svg)\n\nFlat SVGs for the LMP explainer video, written by `build_assets.py`. Change a colour or a shape there and run it again; do not edit the files in `assets/`.\n\nMoving parts are groups with an id such as `bob-waving-arm-right`. Rotate or scale a part around its `data-pivot`.\n")
        for grp in dict.fromkeys(a[0] for a in ASSETS):
            f.write(f"\n## {grp.title()}\n\n| File | Size | Where it fits |\n| --- | --- | --- |\n" + "".join(f"| [{n}](assets/{gg}/{n}.svg) | {w}x{h} | {use} |\n" for gg, n, w, h, _, use in ASSETS if gg == grp))
    print(len(ASSETS), "assets, sheet", w, "x", y)
if __name__ == "__main__": main()
