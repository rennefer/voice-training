// Report helpers: silence removal (graphs and audio) and the automatic "Highlights" summary.
import { byId, goalPct, DIRS } from './exercises.js';
import { Scores } from './engine.js';

/**
 * Voiced stretches of a pitch trace as [startSec, endSec] pairs, padded a little and with short
 * pauses (under `joinGap` seconds) kept inside a stretch, so speech still sounds natural.
 */
export function voicedSegments(trace, traceSec, pad = 0.25, joinGap = 0.6) {
  const segs = [];
  let start = -1;
  for (let i = 0; i <= trace.length; i++) {
    const on = i < trace.length && trace[i] > 0;
    if (on && start < 0) start = i;
    if (!on && start >= 0) { segs.push([start * traceSec - pad, i * traceSec + pad]); start = -1; }
  }
  const total = trace.length * traceSec, out = [];
  for (const [a0, b0] of segs) {
    const a = Math.max(0, a0), b = Math.min(total, b0);
    if (out.length && a - out[out.length - 1][1] < joinGap) out[out.length - 1][1] = b;
    else out.push([a, b]);
  }
  return out;
}

/** The trace with silence removed: points {t (original seconds), f} plus a `gap` flag where silence was cut. */
export function compactTrace(trace, traceSec) {
  const pts = []; let wasSilent = false;
  trace.forEach((f, i) => {
    if (f > 0) { pts.push({ t: (i + 0.5) * traceSec, f, gap: wasSilent && pts.length > 0 }); wasSilent = false; }
    else wasSilent = true;
  });
  return pts;
}

/** Longest run (seconds) of consecutive trace points inside target ± tolerance. */
export function longestOnTarget(trace, traceSec, target, tol) {
  let best = 0, run = 0;
  for (const f of trace) {
    if (f > 0 && Math.abs(f - target) <= tol) { run++; best = Math.max(best, run); }
    else if (f > 0) run = 0;            // a silent point does not break a run
  }
  return best * traceSec;
}

const SCORED = new Set(['GLIDE', 'LADDER', 'HOLD', 'TARGET', 'MIMIC', 'READ', 'RESONANCE', 'WEIGHT', 'MELODY']);

/** 3–5 short plain-language highlights for a session. Each: { text, good } (good = an achievement-style line). */
export function highlights(s, prev, recent) {
  const st = s.stats, dir = s.dir || 'mtf', D = DIRS[dir], out = [];
  if (!st) return out;
  const med = Math.round(st.medianF0);
  // 1. median pitch, compared with last time and judged against the target
  if (prev) {
    const d = med - Math.round(prev.medianF0);
    const closer = Math.abs(st.medianF0 - s.target) < Math.abs(prev.medianF0 - s.target) - 1;
    out.push({ text: `Median pitch ${med} Hz (${Scores.noteName(st.medianF0)}) — ${d === 0 ? 'same as' : `${Math.abs(d)} Hz ${d > 0 ? 'higher' : 'lower'} than`} last time${closer ? ', closer to your target' : ''}.`, good: closer });
  } else out.push({ text: `Median pitch ${med} Hz (${Scores.noteName(st.medianF0)}). Your target is ${Math.round(s.target)} Hz.`, good: false });
  // 2. share of voice in the goal range, compared with the last week
  const pct = Math.round(goalPct(st, dir));
  const avg = recent.length ? recent.reduce((a, x) => a + goalPct(x, dir), 0) / recent.length : null;
  out.push({ text: `${pct} % of your voice was in the ${D.goalName} range` + (avg != null ? ` (last 7 days: ${Math.round(avg)} %)` : '') + '.', good: avg != null && pct > avg + 2 });
  // 3. longest stretch on target, and where it happened
  let best = { sec: longestOnTarget(s.trace, s.traceSec, s.target, s.tolerance), where: '' };
  for (const r of s.exercises || []) {
    if (!r.trace) continue;
    const sec = longestOnTarget(r.trace, r.traceSec, s.target, s.tolerance);
    if (sec >= best.sec - 0.01) best = { sec, where: byId(r.id)?.name || '' };
  }
  if (best.sec >= 1) out.push({ text: `Longest stretch on target: ${best.sec < 10 ? best.sec.toFixed(1) : Math.round(best.sec)} s${best.where ? ` (${best.where.replace(/^\d+ · /, '')})` : ''}.`, good: best.sec >= 5 });
  // 4. best scored exercise
  const scored = (s.exercises || []).filter(r => SCORED.has(byId(r.id)?.kind) && !r.id.startsWith('plan_'));
  if (scored.length > 1) {
    const top = scored.reduce((a, b) => b.score > a.score ? b : a);
    out.push({ text: `Best exercise: ${byId(top.id)?.name} — ${top.detail}.`, good: top.score >= 70 });
  }
  // 5. how much was voice, now that silence is cut from graphs and audio
  out.push({ text: `You spoke for ${fmt(st.voicedSeconds)} of ${fmt(s.seconds)}; the graphs and the email recording leave the silence out.`, good: false });
  return out;
}

function fmt(sec) { sec = Math.round(sec); return `${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, '0')}`; }
