# LMP demo film

The 4-minute explainer, drawn in code. `render(t)` in `shots.js` returns the picture for second `t`, so any moment can be redrawn on its own.

| File | What it holds |
| --- | --- |
| `voice.js` | when each word of the script is spoken |
| `lib.js` | characters, the referee server, the blocky world, captions |
| `sets.js` | the rooms and places |
| `shots.js` | the edit: 56 shots, each started by the word it shows |
| `art.js` | the bundled art, see `NOTICE.md` |
| `captions.srt` | the on-screen captions as a file |

- **Look at one moment:** `node shot.mjs stills 42,90.5 out-`
- **Render the film:** `./render.sh <recordings folder> <voiceover.wav> [out.mp4]`

Colours mean the same thing throughout: cyan is the server, green is the preview, coral is the delay. A `W` key is a move.

The Minecraft and netplay recordings and the voiceover are not in the repository. The 221 ms and 7 ms on screen are the server-only and adaptive medians of the fast-path test in `docs/eval/report.md`.
