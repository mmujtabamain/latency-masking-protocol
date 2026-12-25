// The demo film: every quarter second draws, shots are in order, captions say the script and fit, footage exists.
import { readFileSync } from 'fs';
const dir = new URL('../docs/video/demo/', import.meta.url), read = f => readFileSync(new URL(f, dir), 'utf8');
const { render, SH, DUR, CUES, WORDS } = new Function(['art', 'voice', 'lib', 'sets', 'shots'].map(f => read(f + '.js')).join('\n') + ';return{render,SH,DUR,CUES,WORDS}')();
let checks = 0, bad = 0;
const ok = (c, why) => { checks++; if (!c) { bad++; console.error('FAIL ' + why); } };
const last = { a: 319, b: 278, net: 285, obs: 285, srv: 285 };
for (let t = 0; t < DUR; t += 0.25) {
  let s = ''; try { s = render(t); } catch (e) { ok(false, `${t}s: ${e.message}`); continue; }
  ok(!/NaN|undefined|Infinity/.test(s), `${t}s: ${s.match(/.{0,50}(NaN|undefined|Infinity).{0,20}/)?.[0]}`);
  for (const [, c, f] of s.matchAll(/href="fr\/(\w+)\/(\d+)\.jpg"/g)) ok(+f >= 1 && +f <= last[c], `${t}s: no frame ${f} in ${c}`);
}
SH.forEach((s, i) => i && ok(s.from > SH[i - 1].from, `shot ${i} starts before the one in front of it`));
ok(SH[0].from === 0 && SH.at(-1).from < DUR, 'the shots do not cover the film');
// captions: the whole script, in order, one short line each, never two at once
ok(CUES.map(c => c.s).join(' ') === WORDS.map(w => w[2]).join(' '), 'the captions are not the script');
CUES.forEach((c, i) => { ok(c.s.length <= 44, `too long: ${c.s}`); ok(c.b - c.a >= 0.7, `too short to read: ${c.s}`); if (i) ok(c.a >= CUES[i - 1].b - 1e-9, `overlap at ${c.a}`); });
for (const w of WORDS) ok(CUES.some(c => w[0] >= c.a - 0.05 && w[0] <= c.b), `"${w[2]}" at ${w[0]}s has no caption`);
const srt = read('captions.srt').trim().split(/\n\n+/).map(b => b.split('\n').slice(2).join(' '));
ok(srt.join('|') === CUES.map(c => c.s).join('|'), 'captions.srt is out of date: run node srt.js');
ok(WORDS.at(-1)[1] < DUR, 'the voice runs past the film');
console.log(`${SH.length} shots, ${CUES.length} captions, ${checks} checks, ${bad} failures`);
process.exit(bad ? 1 : 0);
