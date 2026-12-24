// LMP deck, in the netplay example's colours (examples/netplay/src/server/window.c3, netview.c3).
const pptxgen = require("pptxgenjs");
const fs = require("fs");
const React = require("react");
const ReactDOMServer = require("react-dom/server");
const sharp = require("sharp");
const fa = require("react-icons/fa");
const QRCode = require("qrcode");
const { applyTheme } = require(process.env.SKILL + "/scripts/apply_theme.js");

const HEX = {
  bg: "0B0B0D", surface: "18181B", surface2: "232328", ink: "F4F4F5", muted: "A1A1AA", faint: "71717A",
  blue: "60A5FA", green: "34D399", amber: "FBBF24", violet: "A78BFA", red: "F87171", star: "3F3F46",
};
const REPO = "https://github.com/mmujtabamain/latency-masking-protocol";
const THEME = {
  name: "LMP Netplay",
  headFontFace: "Arial",
  bodyFontFace: "Arial",
  colors: {
    dk1: HEX.bg, lt1: "FFFFFF", dk2: HEX.surface, lt2: HEX.ink,
    accent1: HEX.blue, accent2: HEX.green, accent3: HEX.amber, accent4: HEX.muted, accent5: HEX.violet, accent6: HEX.red,
    hlink: HEX.blue, folHlink: HEX.violet,
  },
};
const SHOTS = process.env.SHOTS || __dirname; // connections.png, world.png: server window screenshots

async function icon(Comp, color, size = 256) {
  const svg = ReactDOMServer.renderToStaticMarkup(React.createElement(Comp, { color: "#" + color, size }));
  const png = await sharp(Buffer.from(svg)).png().toBuffer();
  return "image/png;base64," + png.toString("base64");
}

(async () => {
  const pres = new pptxgen();
  pres.layout = "LAYOUT_WIDE"; // 13.33 x 7.5
  pres.theme = { headFontFace: THEME.headFontFace, bodyFontFace: THEME.bodyFontFace };
  pres.title = "LMP: Latency Masking Protocol";
  pres.author = "LMP";
  const C = pres.SchemeColor;

  // Layouts: everything sits on the netplay dark surface.
  pres.defineSlideMaster({
    title: "LMP_TITLE",
    background: { color: C.text1 },
    objects: [
      { placeholder: { options: { name: "title", type: "title", x: 0.8, y: 2.3, w: 11.7, h: 1.4, fontSize: 54, bold: true, align: "left", color: C.background1, valign: "bottom", margin: 0 }, text: "" } },
      { placeholder: { options: { name: "body", type: "body", x: 0.8, y: 3.85, w: 11.7, h: 1.0, fontSize: 22, color: C.accent4, valign: "top", margin: 0 }, text: "" } },
    ],
  });
  pres.defineSlideMaster({
    title: "LMP_CONTENT",
    background: { color: C.text1 },
    objects: [
      { placeholder: { options: { name: "title", type: "title", x: 0.6, y: 0.45, w: 12.1, h: 0.9, fontSize: 36, bold: true, align: "left", color: C.background1, valign: "middle", margin: 0 }, text: "" } },
    ],
    slideNumber: { x: 12.3, y: 6.95, w: 0.6, h: 0.3, fontSize: 10, color: C.accent4, align: "right" },
  });
  pres.defineSlideMaster({
    title: "LMP_SECTION",
    background: { color: C.text2 },
    objects: [
      { placeholder: { options: { name: "title", type: "title", x: 0.8, y: 2.8, w: 11.7, h: 1.2, fontSize: 44, bold: true, align: "left", color: C.background1, valign: "middle", margin: 0 }, text: "" } },
      { placeholder: { options: { name: "body", type: "body", x: 0.8, y: 4.0, w: 11.7, h: 0.8, fontSize: 20, color: C.accent4, margin: 0 }, text: "" } },
    ],
  });

  const content = (section, title) => {
    const s = pres.addSlide({ masterName: "LMP_CONTENT", sectionTitle: section });
    s.addText(title, { placeholder: "title" });
    return s;
  };
  const card = (s, name, x, y, w, h, fill = C.text2) =>
    s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w, h, rectRadius: 0.12, fill: { color: fill }, line: { color: fill }, objectName: name });
  const text = (s, t, o) => s.addText(t, Object.assign({ isTextBox: true, margin: 0, fontSize: 16, color: C.background2, valign: "top" }, o));
  const disc = (s, name, x, y, d, color, label, labelColor = C.text1) => {
    s.addShape(pres.shapes.OVAL, { x, y, w: d, h: d, fill: { color }, line: { color }, objectName: name });
    if (label) text(s, label, { x, y, w: d, h: d, align: "center", valign: "middle", fontSize: 16, bold: true, color: labelColor, objectName: name + " label" });
  };
  const arrow = (s, name, x, y, w, h, color, dash, opts = {}) =>
    s.addShape(pres.shapes.LINE, Object.assign({ x, y, w, h, line: { color, width: 3, dashType: dash || "solid", endArrowType: "triangle" }, objectName: name }, opts));

  // 1. Title ---------------------------------------------------------------------------------
  pres.addSection({ title: "Introduction" });
  let s = pres.addSlide({ masterName: "LMP_TITLE", sectionTitle: "Introduction" });
  s.addText("Latency Masking Protocol", { placeholder: "title" });
  s.addText("See other players move now. The server still decides.", { placeholder: "body" });
  disc(s, "Player A", 9.6, 0.9, 0.7, C.accent2, "1");
  disc(s, "Player B", 11.6, 0.9, 0.7, C.accent3, "2");
  arrow(s, "Direct preview", 10.35, 1.25, 1.2, 0, C.accent2);
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: 10.35, y: 1.85, w: 1.2, h: 0.45, rectRadius: 0.08, fill: { color: C.text2 }, line: { color: HEX.star }, objectName: "Server" });
  text(s, "server", { x: 10.35, y: 1.85, w: 1.2, h: 0.45, align: "center", valign: "middle", fontSize: 12, color: C.accent4 });
  s.addShape(pres.shapes.LINE, { x: 9.95, y: 1.6, w: 0.4, h: 0.45, line: { color: HEX.star, width: 1.5 }, objectName: "Star A" });
  s.addShape(pres.shapes.LINE, { x: 11.55, y: 1.6, w: 0.4, h: 0.45, flipH: true, line: { color: HEX.star, width: 1.5 }, objectName: "Star B" });

  // 2. The problem ---------------------------------------------------------------------------
  pres.addSection({ title: "Problem" });
  s = content("Problem", "Every move takes the long way round");
  const legs = [
    ["Player 1", C.accent2, "1"], ["Server", C.text2, ""], ["Player 2", C.accent3, "2"],
  ];
  disc(s, "Sender", 0.9, 2.6, 1.1, C.accent2, "1");
  card(s, "Server box", 5.4, 2.55, 2.5, 1.2);
  text(s, "server", { x: 5.4, y: 2.55, w: 2.5, h: 1.2, align: "center", valign: "middle", fontSize: 20, color: C.background2 });
  disc(s, "Receiver", 11.3, 2.6, 1.1, C.accent3, "2");
  arrow(s, "Upstream", 2.1, 3.15, 3.2, 0, HEX.faint);
  arrow(s, "Downstream", 8.0, 3.15, 3.2, 0, HEX.faint);
  const waits = [["upstream", 2.1], ["tick + snapshot", 5.4], ["interpolation", 8.0]];
  text(s, "network", { x: 2.1, y: 3.35, w: 3.2, h: 0.4, align: "center", fontSize: 14, color: C.accent4 });
  text(s, "tick · snapshot", { x: 5.4, y: 3.85, w: 2.5, h: 0.4, align: "center", fontSize: 14, color: C.accent4 });
  text(s, "network · interpolation", { x: 8.0, y: 3.35, w: 3.2, h: 0.4, align: "center", fontSize: 14, color: C.accent4 });
  text(s, "221 ms", { x: 0.9, y: 4.8, w: 5, h: 1.2, fontSize: 66, bold: true, color: C.accent4 });
  text(s, "until player 2 sees player 1 move, server only\n(80 ms up, 90 ms down)", { x: 5.6, y: 5.05, w: 6.8, h: 1.0, fontSize: 16, color: C.accent4 });
  s.addNotes("Measured in the netplay evaluation: first visible median, server-only, 80 ms client to server, 90 ms server to client.");

  // 3. The idea ------------------------------------------------------------------------------
  pres.addSection({ title: "Idea" });
  s = content("Idea", "Send it straight across too, as a guess");
  disc(s, "Sender", 1.2, 2.5, 1.1, C.accent2, "1");
  disc(s, "Receiver", 11.0, 2.5, 1.1, C.accent3, "2");
  card(s, "Server box", 5.4, 4.5, 2.5, 1.0);
  text(s, "server", { x: 5.4, y: 4.5, w: 2.5, h: 1.0, align: "center", valign: "middle", fontSize: 20, color: C.background2 });
  arrow(s, "Preview", 2.4, 3.05, 8.5, 0, C.accent2);
  text(s, "preview, shown at once", { x: 2.4, y: 2.45, w: 8.5, h: 0.45, align: "center", fontSize: 18, bold: true, color: C.accent2 });
  arrow(s, "Submit", 2.1, 3.65, 3.3, 1.2, HEX.faint);
  arrow(s, "Confirm", 7.9, 4.85, 3.3, -1.2, C.accent1, null, { flipV: true, y: 3.65, h: 1.2 });
  text(s, "operation", { x: 2.2, y: 4.6, w: 2.6, h: 0.4, fontSize: 14, color: C.accent4 });
  text(s, "confirm · correct · remove", { x: 8.6, y: 4.6, w: 3.6, h: 0.4, fontSize: 14, color: C.accent1 });
  text(s, "The server's answer always wins.", { x: 0.6, y: 6.2, w: 12, h: 0.5, fontSize: 20, color: C.background2 });

  // 4. Rules ---------------------------------------------------------------------------------
  s = content("Idea", "Four rules");
  const rules = [
    [fa.FaGavel, C.accent1, HEX.blue, "Server decides", "Peers can never change what is true"],
    [fa.FaFingerprint, C.accent5, HEX.violet, "Counted once", "Each operation has an ID, however it arrives"],
    [fa.FaUserFriends, C.accent2, HEX.green, "Only who cares", "Previews go to relevant players, a few each"],
    [fa.FaLifeRing, C.accent3, HEX.amber, "Always a fallback", "No peers? It all still works via the server"],
  ];
  for (let i = 0; i < rules.length; i++) {
    const [I, , hex, head, body] = rules[i];
    const x = 0.6 + i * 3.08;
    card(s, "Rule " + (i + 1), x, 1.9, 2.85, 3.9);
    s.addShape(pres.shapes.OVAL, { x: x + 0.35, y: 2.3, w: 0.95, h: 0.95, fill: { color: C.text1 }, line: { color: hex }, objectName: "Rule icon ring " + (i + 1) });
    s.addImage({ data: await icon(I, hex), x: x + 0.58, y: 2.53, w: 0.5, h: 0.5, altText: head });
    text(s, head, { x: x + 0.35, y: 3.6, w: 2.4, h: 0.5, fontSize: 18, bold: true, color: C.background1 });
    text(s, body, { x: x + 0.35, y: 4.2, w: 2.2, h: 1.3, fontSize: 16, color: C.accent4 });
  }

  // 5. How a route forms ---------------------------------------------------------------------
  pres.addSection({ title: "Protocol" });
  s = content("Protocol", "How a direct route forms");
  const steps = [
    ["Interest", "Players become relevant", C.accent4],
    ["Introduce", "Server pairs two players", C.accent3],
    ["Hello", "Link bound to that pair", C.accent5],
    ["Probe", "3 pings measure the path", C.accent1],
    ["Grant", "Route if it saves ≥\u00a010\u00a0ms", C.accent2],
  ];
  for (let i = 0; i < steps.length; i++) {
    const [h, b, col] = steps[i];
    const x = 0.6 + i * 2.5;
    s.addShape(pres.shapes.OVAL, { x: x + 0.65, y: 2.2, w: 0.9, h: 0.9, fill: { color: col }, line: { color: col }, objectName: "Step " + (i + 1) });
    text(s, String(i + 1), { x: x + 0.65, y: 2.2, w: 0.9, h: 0.9, align: "center", valign: "middle", fontSize: 24, bold: true, color: C.text1 });
    if (i < steps.length - 1) s.addShape(pres.shapes.LINE, { x: x + 1.65, y: 2.65, w: 1.5, h: 0, line: { color: HEX.star, width: 2 }, objectName: "Step link " + (i + 1) });
    text(s, h, { x, y: 3.35, w: 2.2, h: 0.5, align: "center", fontSize: 22, bold: true, color: C.background1 });
    text(s, b, { x, y: 3.9, w: 2.2, h: 0.9, align: "center", fontSize: 16, color: C.accent4 });
  }
  card(s, "Lease", 0.6, 5.35, 12.1, 1.05);
  text(s, [
    { text: "Leases ", options: { bold: true, color: C.background1 } },
    { text: "renew every 10 s and lapse after 30 s. At most 4 routes out, 4 in. The server can revoke any.", options: { color: C.accent4 } },
  ], { x: 0.95, y: 5.35, w: 11.5, h: 1.05, valign: "middle", fontSize: 18 });

  // 6. Delivery policies ---------------------------------------------------------------------
  s = content("Protocol", "Each stream picks how it settles");
  const pol = [
    ["COVERED", "Movement", "Settled when a snapshot covers it", C.accent2, HEX.green],
    ["SPECULATIVE", "Shared list", "Settled by the server's decision", C.accent1, HEX.blue],
    ["LATEST STATE", "Replaceable values", "The newest value wins", C.accent5, HEX.violet],
    ["AUTHORITATIVE", "Can't be undone", "Never shown early", C.accent6, HEX.red],
  ];
  for (let i = 0; i < pol.length; i++) {
    const [name, use, how, col] = pol[i];
    const x = 0.6 + (i % 2) * 6.15, y = 1.75 + Math.floor(i / 2) * 2.45;
    card(s, name, x, y, 5.95, 2.2);
    s.addShape(pres.shapes.OVAL, { x: x + 0.4, y: y + 0.45, w: 0.3, h: 0.3, fill: { color: col }, line: { color: col }, objectName: name + " dot" });
    text(s, name, { x: x + 0.9, y: y + 0.35, w: 4.8, h: 0.5, fontSize: 22, bold: true, color: col });
    text(s, use, { x: x + 0.9, y: y + 0.95, w: 4.8, h: 0.45, fontSize: 18, color: C.background1 });
    text(s, how, { x: x + 0.9, y: y + 1.45, w: 4.8, h: 0.45, fontSize: 16, color: C.accent4 });
  }

  // 7. Modes ---------------------------------------------------------------------------------
  s = content("Protocol", "Three ways to receive a move");
  const modes = [
    ["Server", "LMP off", "Snapshots only", HEX.muted, C.accent4],
    ["Relay", "Server forwards", "On arrival, before its tick", HEX.blue, C.accent1],
    ["Adaptive", "LMP", "Direct when measurably faster", HEX.green, C.accent2],
  ];
  for (let i = 0; i < modes.length; i++) {
    const [name, sub, how, hex, col] = modes[i];
    const x = 0.6 + i * 4.1;
    card(s, name, x, 1.8, 3.85, 2.8);
    s.addShape(pres.shapes.OVAL, { x: x + 0.4, y: 2.25, w: 0.5, h: 0.5, fill: { color: col }, line: { color: col }, objectName: name + " path dot" });
    text(s, name, { x: x + 1.1, y: 2.2, w: 2.5, h: 0.6, fontSize: 28, bold: true, color: C.background1, valign: "middle" });
    text(s, sub, { x: x + 0.4, y: 3.15, w: 3.1, h: 0.45, fontSize: 18, color: col });
    text(s, how, { x: x + 0.4, y: 3.7, w: 3.1, h: 1.2, fontSize: 18, color: C.accent4 });
  }
  text(s, "In the netplay client each remote square carries its path dot: grey, blue or green.", { x: 0.6, y: 5.0, w: 12, h: 0.5, fontSize: 16, color: C.accent4 });

  // 8–9. Netplay example ---------------------------------------------------------------------
  pres.addSection({ title: "Netplay" });
  s = pres.addSlide({ masterName: "LMP_SECTION", sectionTitle: "Netplay" });
  s.addText("The netplay example", { placeholder: "title" });
  s.addText("Coloured squares, one server, direct routes between nearby players", { placeholder: "body" });

  s = content("Netplay", "Four players, routes at a glance");
  s.addImage({ path: SHOTS + "/connections.png", x: 0.6, y: 1.55, w: 8.9, h: 5.0, altText: "Netplay client and server window: Network view beside four clients, with the direct routes between players" });
  const legend = [[C.accent2, "Direct route", "››› one way, ||| both ways"], [C.accent3, "Introduced", "measuring, no route yet"], [C.accent4, "To server", "every player, always"]];
  for (let i = 0; i < legend.length; i++) {
    const [col, h, b] = legend[i];
    const y = 1.75 + i * 1.5;
    s.addShape(pres.shapes.OVAL, { x: 9.9, y: y + 0.08, w: 0.3, h: 0.3, fill: { color: col }, line: { color: col }, objectName: h + " legend" });
    text(s, h, { x: 10.4, y, w: 2.4, h: 0.45, fontSize: 20, bold: true, color: C.background1 });
    text(s, b, { x: 10.4, y: y + 0.5, w: 2.4, h: 0.7, fontSize: 14, color: C.accent4 });
  }

  s = content("Netplay", "Interest follows position");
  s.addImage({ path: SHOTS + "/world.png", x: 4.0, y: 1.55, w: 8.9, h: 5.0, altText: "Netplay server World view beside four clients: spatial cells, trails and direct routes between nearby players" });
  text(s, "Spatial cells", { x: 0.6, y: 1.8, w: 3.1, h: 0.5, fontSize: 22, bold: true, color: C.background1 });
  text(s, "Publish in your cell, listen to the 3 × 3 around it.", { x: 0.6, y: 2.4, w: 3.1, h: 1.1, fontSize: 16, color: C.accent4 });
  text(s, "Moving cell", { x: 0.6, y: 3.8, w: 3.1, h: 0.5, fontSize: 22, bold: true, color: C.background1 });
  text(s, "Routes transfer in one message. No new link, no new probe.", { x: 0.6, y: 4.4, w: 3.1, h: 1.1, fontSize: 16, color: C.accent4 });

  // 10. Results ------------------------------------------------------------------------------
  pres.addSection({ title: "Results" });
  s = content("Results", "From 221 ms to 7 ms");
  s.addChart(pres.charts.BAR, [{ name: "First visible, median (ms)", labels: ["Server only", "Server relay", "Adaptive LMP"], values: [220.8, 173.2, 6.6] }], {
    x: 0.6, y: 1.5, w: 7.6, h: 5.0, barDir: "bar", chartColors: [HEX.muted, HEX.blue, HEX.green],
    showValue: true, dataLabelPosition: "outEnd", dataLabelColor: HEX.ink, dataLabelFontSize: 16, dataLabelFontFace: "+mn-lt", dataLabelFormatCode: "0",
    catAxisLabelColor: HEX.ink, catAxisLabelFontSize: 16, catAxisLabelFontFace: "+mn-lt", catAxisOrientation: "maxMin",
    valAxisHidden: true, valGridLine: { style: "none" }, catGridLine: { style: "none" }, showLegend: false,
    showTitle: true, title: "First visible move, median (ms)", titleColor: HEX.muted, titleFontSize: 14, titleFontFace: "+mn-lt",
    catAxisLineShow: false, barGapWidthPct: 60,
  });
  text(s, "−214 ms", { x: 8.7, y: 2.0, w: 4.0, h: 1.2, fontSize: 60, bold: true, color: C.accent2 });
  text(s, "with a fast direct path\n(80 / 90 ms server, 3 ms direct)", { x: 8.7, y: 3.2, w: 4.0, h: 0.9, fontSize: 16, color: C.accent4 });
  text(s, "0", { x: 8.7, y: 4.5, w: 4.0, h: 0.8, fontSize: 44, bold: true, color: C.background1 });
  text(s, "unauthorized previews accepted", { x: 8.7, y: 5.3, w: 4.0, h: 0.5, fontSize: 16, color: C.accent4 });
  s.addNotes("Principal comparison of docs/eval/report.md: 2 paired seeds × 20 s per configuration.");

  // 11. When it pays -------------------------------------------------------------------------
  s = content("Results", "It picks the faster path, every time");
  const cases = [
    ["Fast direct path", "−214 ms", "Direct previews", C.accent2],
    ["No added delay", "−56 ms", "No wait for the server's tick or snapshot", C.accent2],
    ["Slow direct path", "No route", "Stays on the server path", C.accent4],
    ["Direct path dies", "Falls back", "Server path takes over", C.accent3],
  ];
  for (let i = 0; i < cases.length; i++) {
    const [h, big, b, col] = cases[i];
    const x = 0.6 + (i % 2) * 6.15, y = 1.75 + Math.floor(i / 2) * 2.45;
    card(s, h, x, y, 5.95, 2.2);
    text(s, h, { x: x + 0.4, y: y + 0.3, w: 5.2, h: 0.45, fontSize: 18, color: C.accent4 });
    text(s, big, { x: x + 0.4, y: y + 0.8, w: 5.2, h: 0.7, fontSize: 34, bold: true, color: col });
    text(s, b, { x: x + 0.4, y: y + 1.55, w: 5.2, h: 0.45, fontSize: 16, color: C.background2 });
  }

  s.addNotes("Against server-only, medians. With no added delay the saving comes from skipping the server's tick, snapshot and interpolation waits; a server relay saves about the same there. The direct path pulls ahead once the trip to the server is slow: 167 ms faster than relay in the principal comparison.");

  // 13. Close --------------------------------------------------------------------------------
  pres.addSection({ title: "Close" });
  s = pres.addSlide({ masterName: "LMP_TITLE", sectionTitle: "Close" });
  s.addText("Thank you", { placeholder: "title" });
  s.addText("Any questions?", { placeholder: "body" });
  const qr = await QRCode.toDataURL(REPO, { width: 900, margin: 2, errorCorrectionLevel: "M", color: { dark: "#" + HEX.bg, light: "#FFFFFF" } });
  s.addImage({ data: qr.replace(/^data:/, ""), x: 9.1, y: 2.0, w: 3.0, h: 3.0, altText: "QR code: " + REPO, hyperlink: { url: REPO } });
  text(s, REPO.replace("https://", "").replace("/latency", "/\nlatency"), { x: 8.4, y: 5.15, w: 4.4, h: 0.7, align: "center", fontSize: 14, color: C.accent4 });

  const out = process.env.OUT || __dirname + "/LMP.pptx";
  await pres.writeFile({ fileName: out });
  await applyTheme(out, THEME);
  console.log("wrote", out);
})().catch((e) => { console.error(e); process.exit(1); });
