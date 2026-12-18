// Brings sessions saved by older versions up to date (runs once per session, then it is saved).
import { byId } from './exercises.js';

/**
 * Older sessions have one pitch line for the whole session but none per exercise. The microphone only
 * ran during the exercises that use it (not during timer exercises), so the session line is those
 * exercises one after another: cut it into pieces by each exercise's length. Returns true if changed.
 */
export function upgradeSession(s) {
  const ex = s.exercises || [];
  if (!ex.length || !s.trace?.length || ex.every(r => r.trace)) return false;
  const mic = ex.filter(r => byId(r.id)?.kind !== 'TIMER' && r.seconds > 0);
  const total = s.trace.length * s.traceSec, sum = mic.reduce((a, r) => a + r.seconds, 0);
  if (!mic.length || sum <= 0) return false;
  const k = total / sum;            // small timing differences are spread evenly
  let t = 0;
  for (const r of ex) {
    if (r.trace) continue;
    if (!mic.includes(r)) { r.trace = []; r.traceSec = s.traceSec; continue; }
    const i0 = Math.round(t / s.traceSec); t += r.seconds * k;
    const i1 = Math.min(s.trace.length, Math.round(t / s.traceSec));
    r.trace = s.trace.slice(i0, i1); r.traceSec = s.traceSec; r.rebuilt = true;
  }
  return true;
}
