package app.mp3splitter.voice

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Voice report from a plain recording (e.g. 40 minutes during an online appointment): runs the same
 * voice analysis as the Voice tab over [startSample, endSample) of the raw recording (44.1 kHz mono 16-bit)
 * and returns an unsaved session for the report screen. The selected audio is copied so the report can
 * play it, save it and cut the silence out for email.
 */
object RecordingReport {

    fun analyze(ctx: Context, pcm: File, startSample: Long, endSample: Long, recordedAt: Long,
                onProgress: (Float) -> Unit, isCancelled: () -> Boolean): Session? {
        val settings = VoiceSettings(ctx)
        val copy = VoiceStore.pendingPcm(ctx).apply { delete() }
        val frame = VoiceAnalyzer.FRAME; val hop = LiveAnalyzer.HOP
        val n = (endSample - startSample).coerceAtLeast(0)
        if (n < frame) return null
        // 1. copy the selection (for playback / saving / the email MP3)
        RandomAccessFile(pcm, "r").use { inp ->
            FileOutputStream(copy).use { out ->
                inp.seek(startSample * 2)
                val buf = ByteArray(1 shl 16); var left = n * 2
                while (left > 0) { val r = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r <= 0) break; out.write(buf, 0, r); left -= r }
            }
        }
        // 2. analyse frame by frame, exactly like live (2048-sample window every 1024 samples), split over
        //    the phone's cores; each part has its own analyser and reads its own stretch of the copy
        val builder = SessionBuilder(settings.target, settings.tolerance, copy, settings.goal, start = recordedAt)
        val count = ((n - frame) / hop + 1).toInt()
        val frames = arrayOfNulls<VoiceFrame>(count)
        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)
        val chunk = (count + threads - 1) / threads
        val doneFrames = java.util.concurrent.atomic.AtomicInteger(0)
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val workers = (0 until threads).map { t ->
            Thread {
                try {
                    val k0 = t * chunk; val k1 = minOf(count, k0 + chunk)
                    if (k0 >= k1) return@Thread
                    val analyzer = VoiceAnalyzer(LiveAnalyzer.RATE)
                    val win = FloatArray(frame)
                    val step = 256                                  // frames read per block
                    val bytes = ByteArray(((step - 1) * hop + frame) * 2)
                    val x = FloatArray((step - 1) * hop + frame)
                    RandomAccessFile(copy, "r").use { raf ->
                        var k = k0
                        while (k < k1) {
                            if (isCancelled() || failed.get() != null) return@Thread
                            val m = minOf(step, k1 - k)
                            val len = (m - 1) * hop + frame
                            raf.seek(k.toLong() * hop * 2); raf.readFully(bytes, 0, len * 2)
                            for (i in 0 until len) x[i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() / 32768f
                            for (j in 0 until m) {
                                System.arraycopy(x, j * hop, win, 0, frame)
                                frames[k + j] = analyzer.analyze(win, 0)
                            }
                            k += m
                            val d = doneFrames.addAndGet(m)
                            if (t == 0) onProgress(d.toFloat() / count)
                        }
                    }
                } catch (e: Throwable) { failed.compareAndSet(null, e) }
            }.apply { start() }
        }
        workers.forEach { it.join() }
        failed.get()?.let { throw it }
        if (isCancelled()) { copy.delete(); return null }
        for (f in frames) builder.add(f ?: continue)
        val s = builder.build()
        return if (s.stats == null) { copy.delete(); null } else s.also { it.recording = true }
    }
}
