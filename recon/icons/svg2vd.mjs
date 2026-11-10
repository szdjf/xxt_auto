// 把 Kimi 给的那种"简单 SVG"转成 Android VectorDrawable XML。
// 支持：svg / rect(含 rx) / circle / ellipse / path(含 stroke) / polygon
// 用法： node svg2vd.mjs <in.svg> <out.xml> [viewport]
import { readFileSync, writeFileSync } from "node:fs";

const [inPath, outPath, vpArg] = process.argv.slice(2);
if (!inPath || !outPath) {
  console.error("usage: node svg2vd.mjs <in.svg> <out.xml> [viewport]");
  process.exit(1);
}

const svg = readFileSync(inPath, "utf8");
const vb = /viewBox="([^"]+)"/.exec(svg);
const vp = vpArg ? Number(vpArg) : vb ? Number(vb[1].trim().split(/\s+/)[2]) : 108;

// #RRGGBB -> #FFRRGGBB
function color(c) {
  if (!c || c === "none" || c === "transparent") return null;
  const s = String(c).trim();
  if (/^#[0-9a-fA-F]{6}$/.test(s)) return "#FF" + s.slice(1).toUpperCase();
  if (/^#[0-9a-fA-F]{8}$/.test(s)) return "#" + s.slice(1).toUpperCase();
  return s;
}

const attrs = (tag, name) => {
  const m = new RegExp(name + '="([^"]*)"').exec(tag);
  return m ? m[1].trim() : null;
};
const num = (tag, name, dflt) => {
  const v = attrs(tag, name);
  return v === null ? dflt : Number(v);
};

function pathFromRect(x, y, w, h, rx) {
  if (!rx || rx <= 0) return `M${x},${y} L${x + w},${y} L${x + w},${y + h} L${x},${y + h} Z`;
  const r = Math.min(rx, w / 2, h / 2);
  return (
    `M${x + r},${y} L${x + w - r},${y} A${r},${r} 0 0 1 ${x + w},${y + r} ` +
    `L${x + w},${y + h - r} A${r},${r} 0 0 1 ${x + w - r},${y + h} ` +
    `L${x + r},${y + h} A${r},${r} 0 0 1 ${x},${y + h - r} ` +
    `L${x},${y + r} A${r},${r} 0 0 1 ${x + r},${y} Z`
  );
}
function pathFromCircle(cx, cy, r) {
  return `M${cx - r},${cy} a${r},${r} 0 1,0 ${2 * r},0 a${r},${r} 0 1,0 ${-2 * r},0 Z`;
}
function pathFromEllipse(cx, cy, rx, ry) {
  return `M${cx - rx},${cy} a${rx},${ry} 0 1,0 ${2 * rx},0 a${rx},${ry} 0 1,0 ${-2 * rx},0 Z`;
}
function pathFromPolygon(points) {
  const pts = points.trim().split(/\s+/).map((p) => p.split(","));
  return "M" + pts.map(([x, y]) => `${x},${y}`).join(" L") + " Z";
}

const body = svg.replace(/<\?xml[\s\S]*?\?>/, "");
const lines = [];

/** 统一的属性拼装：fill + stroke 都要处理（否则 fill="none" stroke=... 的元素会丢描边）。 */
function emit(pd, tag) {
  const f = color(attrs(tag, "fill"));
  const s = color(attrs(tag, "stroke"));
  const sw = attrs(tag, "stroke-width");
  const cap = attrs(tag, "stroke-linecap") || "";
  const join = attrs(tag, "stroke-linejoin") || "";
  let out = `  <path\n      android:pathData="${pd}"\n      android:fillColor="${f || "#00000000"}"`;
  if (s) {
    out += `\n      android:strokeColor="${s}"\n      android:strokeWidth="${sw || 1}"`;
    if (cap) out += `\n      android:strokeLineCap="${cap}"`;
    out += `\n      android:strokeLineJoin="${join || "round"}"`;
  }
  out += `\n      android:fillType="evenOdd"/>`;
  return out;
}

// rect / circle / ellipse / polygon
for (const m of body.matchAll(/<rect\b[^>]*\/?>/g)) {
  const t = m[0];
  lines.push(
    emit(
      pathFromRect(num(t, "x", 0), num(t, "y", 0), num(t, "width", 0), num(t, "height", 0), num(t, "rx", num(t, "ry", 0))),
      t,
    ),
  );
}
for (const m of body.matchAll(/<circle\b[^>]*\/?>/g)) {
  const t = m[0];
  lines.push(emit(pathFromCircle(num(t, "cx", 0), num(t, "cy", 0), num(t, "r", 0)), t));
}
for (const m of body.matchAll(/<ellipse\b[^>]*\/?>/g)) {
  const t = m[0];
  lines.push(emit(pathFromEllipse(num(t, "cx", 0), num(t, "cy", 0), num(t, "rx", 0), num(t, "ry", 0)), t));
}
for (const m of body.matchAll(/<polygon\b[^>]*\/?>/g)) {
  const t = m[0];
  lines.push(emit(pathFromPolygon(attrs(t, "points") || ""), t));
}
// path
for (const m of body.matchAll(/<path\b[^>]*\/?>/g)) {
  const t = m[0];
  const d = attrs(t, "d");
  if (!d) continue;
  lines.push(emit(d, t));
}

const xml =
  `<?xml version="1.0" encoding="utf-8"?>\n` +
  `<vector xmlns:android="http://schemas.android.com/apk/res/android"\n` +
  `    android:width="${vp}dp"\n    android:height="${vp}dp"\n` +
  `    android:viewportWidth="${vp}"\n    android:viewportHeight="${vp}">\n` +
  lines.join("\n") +
  `\n</vector>\n`;

writeFileSync(outPath, xml, "utf8");
console.log(`converted ${inPath} -> ${outPath} (${lines.length} paths, viewport ${vp})`);