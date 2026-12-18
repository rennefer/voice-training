package app.mp3splitter.voice

import kotlin.math.abs
import kotlin.math.roundToInt

/** Report helpers: silence removal (graphs and audio) and the automatic "Highlights" summary. Same rules as the web app. */
object Highlights {

    class Line(val text: String, val good: Boolean)
    /** One voiced trace point: original time (s), pitch, and whether silence was cut just before it. */
    class Pt(val t: Float, val f: Float, val gap: Boolean)

    /**
     * Voiced stretches of a pitch trace as start/end seconds, padded a little and with short pauses
     * (under [joinGap] s) kept inside a stretch so speech still sounds natural.
     */
    fun voicedSegments(trace: FloatArray, traceSec: Float, pad: Float = 0.25f, joinGap: Float = 0.6f): List<Pair<Float, Float>> {
        val total = trace.size * traceSec
        val out = ArrayList<Pair<Float, Float>>()
        var start = -1
        for (i in 0..trace.size) {
            val on = i < trace.size && trace[i] > 0f
            if (on && start < 0) start = i
            if (!on && start >= 0) {
                val a = (start * traceSec - pad).coerceAtLeast(0f); val b = (i * traceSec + pad).coerceAtMost(total)
                if (out.isNotEmpty() && a - out.last().second < joinGap) out[out.size - 1] = out.last().first to b else out += a to b
                start = -1
            }
        }
        return out
    }

    /** The trace with silence removed. */
    fun compact(trace: FloatArray, traceSec: Float): List<Pt> {
        val pts = ArrayList<Pt>(); var silent = false
        trace.forEachIndexed { i, f ->
            if (f > 0f) { pts += Pt((i + 0.5f) * traceSec, f, silent && pts.isNotEmpty()); silent = false } else silent = true
        }
        return pts
    }

    /** Longest run (seconds) of trace points inside target ± tolerance; silence does not break a run. */
    fun longestOnTarget(trace: FloatArray, traceSec: Float, target: Float, tol: Float): Float {
        var best = 0; var run = 0
        for (f in trace) {
            if (f > 0f && abs(f - target) <= tol) { run++; if (run > best) best = run }
            else if (f > 0f) run = 0
        }
        return best * traceSec
    }

    private val SCORED = setOf(Kind.GLIDE, Kind.LADDER, Kind.HOLD, Kind.TARGET, Kind.MIMIC, Kind.READ, Kind.RESONANCE, Kind.WEIGHT, Kind.MELODY)

    private fun fmt(sec: Float): String { val s = sec.roundToInt(); return "%d:%02d".format(s / 60, s % 60) }

    /** 3–5 short plain-language highlights for a session. */
    fun of(s: Session, prev: SessionStats?, recent: List<SessionStats>): List<Line> {
        val st = s.stats ?: return emptyList()
        val g = s.goal
        val out = ArrayList<Line>()
        val med = st.medianF0.roundToInt()
        if (prev != null) {
            val d = med - prev.medianF0.roundToInt()
            val closer = abs(st.medianF0 - s.target) < abs(prev.medianF0 - s.target) - 1f
            val cmp = if (d == 0) "same as" else "${abs(d)} Hz ${if (d > 0) "higher" else "lower"} than"
            out += Line("Median pitch $med Hz (${VoiceScores.noteName(st.medianF0)}) — $cmp last time${if (closer) ", closer to your target" else ""}.", closer)
        } else out += Line("Median pitch $med Hz (${VoiceScores.noteName(st.medianF0)}). Your target is ${s.target.roundToInt()} Hz.", false)

        val pct = g.pct(st).roundToInt()
        val avg = if (recent.isEmpty()) null else recent.map { g.pct(it) }.average().toFloat()
        out += Line("$pct % of your voice was in the ${g.goalName} range" + (avg?.let { " (last 7 days: ${it.roundToInt()} %)" } ?: "") + ".",
            avg != null && pct > avg + 2)

        var bestSec = longestOnTarget(s.trace, s.traceSec, s.target, s.tolerance); var where = ""
        for (r in s.exercises) {
            val tr = r.trace ?: continue
            val sec = longestOnTarget(tr, r.traceSec, s.target, s.tolerance)
            if (sec >= bestSec - 0.01f) { bestSec = sec; where = Exercises.byId(r.id)?.name ?: "" }
        }
        if (bestSec >= 1f) {
            val v = if (bestSec < 10f) "%.1f".format(bestSec) else bestSec.roundToInt().toString()
            out += Line("Longest stretch on target: $v s" + (if (where.isNotEmpty()) " (${where.replace(Regex("^\\d+ · "), "")})" else "") + ".", bestSec >= 5f)
        }

        val scored = s.exercises.filter { r -> Exercises.byId(r.id)?.kind in SCORED && !r.id.startsWith("plan_") }
        if (scored.size > 1) {
            val top = scored.maxBy { it.score }
            out += Line("Best exercise: ${Exercises.byId(top.id)?.name} — ${top.detail}.", top.score >= 70)
        }
        out += Line("You spoke for ${fmt(st.voicedSeconds)} of ${fmt(s.seconds)}; the graphs and the email recording leave the silence out.", false)
        return out
    }
}
