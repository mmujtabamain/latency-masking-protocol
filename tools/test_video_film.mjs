// The demo film draws every half second without errors, bad numbers, unknown art or missing footage.
import { readFileSync } from 'fs';
const dir = new URL('../docs/video/demo/', import.meta.url);
const src = ['humaaans.js', 'assets.js', 'film.js'].map(f => readFileSync(new URL(f, dir), 'utf8')).join('\n');
const { render, DUR, SC } = new Function(src + '\nreturn { render, DUR, SC };')();
const last = { alice: 319, bob: 278, net: 285, obs: 285, srv: 285 };
let n = 0, bad = 0;
const fail = (t, why) => { bad++; console.error(`FAIL at ${t}s: ${why}`); };
for (let t = 0; t < DUR; t += 0.5, n++) {
  let s; try { s = render(t); } catch (e) { fail(t, e.message); continue; }
  const m = s.match(/.{0,60}(NaN|undefined|Infinity).{0,30}/); if (m) fail(t, m[0]);
  for (const [, c, f] of s.matchAll(/href="fr\/(\w+)\/(\d+)\.jpg"/g)) if (+f < 1 || +f > last[c]) fail(t, `no frame ${f} in ${c}`);
}
if (SC.some(([a], i) => i && a <= SC[i - 1][0])) fail(0, 'scenes out of order');
const cues = [...readFileSync(new URL('subtitles.srt', dir), 'utf8').matchAll(/--> (\d+):(\d+):(\d+)/g)];
const end = Math.max(...cues.map(([, h, m, s]) => +h * 3600 + +m * 60 + +s)); if (end >= DUR) fail(end, 'the voice runs past the film');
console.log(`${n} moments, ${SC.length} scenes, ${cues.length} lines of voice, ${bad} failures`);
process.exit(bad ? 1 : 0);
