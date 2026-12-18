package app.mp3splitter.voice

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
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
        // 2. analyse frame by frame, exactly like live (2048-sample window every 1024 samples)
        val builder = SessionBuilder(settings.target, settings.tolerance, copy, settings.goal, start = recordedAt)
        val analyzer = VoiceAnalyzer(LiveAnalyzer.RATE)
        val win = FloatArray(frame); val bytes = ByteArray(hop * 2)
        var filled = 0; var done = 0L
        BufferedInputStream(FileInputStream(copy), 1 shl 16).use { inp ->
            while (true) {
                if (isCancelled()) { copy.delete(); return null }
                var got = 0
                while (got < bytes.size) { val r = inp.read(bytes, got, bytes.size - got); if (r <= 0) break; got += r }
                if (got < bytes.size) break
                System.arraycopy(win, hop, win, 0, frame - hop)
                for (i in 0 until hop) win[frame - hop + i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() / 32768f
                filled += hop; done += hop
                if (filled >= frame) builder.add(analyzer.analyze(win, 0))
                if (done % (hop * 200L) == 0L) onProgress(done.toFloat() / n)
            }
        }
        val s = builder.build()
        return if (s.stats == null) { copy.delete(); null } else s.also { it.recording = true }
    }
}
