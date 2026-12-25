# LMP demo film

`film.js` draws the 4-minute explainer: `render(t)` returns the picture for second `t`, timed to the voiceover (`subtitles.srt` has each line's time). Open `film.html` and call `seek(42)` in the console to see one moment; `node shot.mjs stills 42,90 out-` saves stills; `render.sh` makes the whole film.

- People: [Humaaans](https://www.humaaans.com/) by Pablo Stanley, CC0, recoloured, with a small face added (`humaaans.js`).
- Props: this repository's own set in `../assets` (`assets.js`).
- Type: Bricolage Grotesque and Instrument Sans, SIL Open Font License.
- The Minecraft and netplay recordings and the voiceover are not in the repository.
- The "221 ms" bar is the fast-path result in `docs/eval`.
