package app.mp3splitter.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.mp3splitter.AudioImporter
import app.mp3splitter.Saver
import app.mp3splitter.core.IN_RATE
import app.mp3splitter.core.Part
import app.mp3splitter.core.PartEncoder
import app.mp3splitter.core.Quality
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Share for email": an MP3 of the session with the silence cut out (saved in Music/Recorder),
 * shared together with the PDF report.
 */
object EmailExport {

    /** What the PDF says about the attached recording. */
    class Recording(val name: String, val seconds: Float, val bytes: Long)

    /**
     * Builds the voice-only MP3 for [s]. [raw] is the session's raw recording (44.1 kHz mono 16-bit) or null to
     * decode the saved MP3. Returns the saved file's Uri and its details, or null when there is no audio.
     */
    fun buildMp3(ctx: Context, s: Session, raw: File?, onProgress: (Float) -> Unit = {}): Pair<Uri, Recording>? {
        val work = File(ctx.cacheDir, "email").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        // 1. the whole recording as raw PCM at IN_RATE
        val pcm: File = when {
            raw != null && raw.exists() && raw.length() > 0 -> raw
            else -> {
                val mp3 = VoiceStore.audioFile(ctx, s.id)
                if (!mp3.exists() || mp3.length() == 0L) return null
                val out = File(work, "full.pcm")
                AudioImporter.import(ctx, Uri.fromFile(mp3), out, { onProgress(it * 0.4f) }, { false })
                out
            }
        }
        // 2. keep the voiced stretches, with 15 ms fades so the cuts don't click
        val segs = Highlights.voicedSegments(s.trace, s.traceSec)
        if (segs.isEmpty()) return null
        val cut = File(work, "voice.pcm")
        val fade = (IN_RATE * 0.015f).toInt()
        val total = pcm.length() / 2
        RandomAccessFile(pcm, "r").use { inp ->
            BufferedOutputStream(FileOutputStream(cut), 1 shl 16).use { os ->
                for ((a, b) in segs) {
                    val i0 = (a * IN_RATE).toLong().coerceIn(0, total); val i1 = (b * IN_RATE).toLong().coerceIn(0, total)
                    val n = (i1 - i0).toInt(); if (n < IN_RATE / 10) continue
                    val bytes = ByteArray(n * 2)
                    inp.seek(i0 * 2); inp.readFully(bytes)
                    for (k in 0 until minOf(fade, n / 2)) {
                        val g = k.toFloat() / fade
                        for (idx in intArrayOf(k, n - 1 - k)) {
                            val v = ((bytes[idx * 2].toInt() and 0xFF) or (bytes[idx * 2 + 1].toInt() shl 8)).toShort()
                            val w = (v * g).toInt()
                            bytes[idx * 2] = (w and 0xFF).toByte(); bytes[idx * 2 + 1] = ((w shr 8) and 0xFF).toByte()
                        }
                    }
                    os.write(bytes)
                }
            }
        }
        val samples = cut.length() / 2
        if (samples < IN_RATE / 2) return null
        // 3. encode (voice quality: 64 kbps, 22 kHz — about 0.5 MB a minute) and save to Music/Recorder
        val name = "voice_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(s.id)) + "_voice.mp3"
        val mp3 = File(work, name)
        var done = 0L
        PartEncoder(cut).encode(Part(0, 0, samples), Quality.VOICE, false, mp3, { n -> done += n; onProgress(0.4f + 0.6f * done / samples) })
        val uri = Saver.saveToMusic(ctx, mp3)
        val rec = Recording(name, samples.toFloat() / IN_RATE, mp3.length())
        work.listFiles()?.forEach { it.delete() }
        return uri to rec
    }

    /** Opens the share sheet with the PDF and (if any) the MP3, ready for Gmail/Outlook. */
    fun share(ctx: Context, pdf: Uri, mp3: Uri?) {
        val uris = arrayListOf(pdf).apply { mp3?.let { add(it) } }
        val i = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
            type = if (uris.size > 1) "*/*" else "application/pdf"
            if (uris.size > 1) putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris) else putExtra(Intent.EXTRA_STREAM, pdf)
            putExtra(Intent.EXTRA_SUBJECT, "Voice training report")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(i, "Send report (also saved in Download/Recorder and Music/Recorder)"))
    }
}
