package app.mp3splitter.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.Executors

/**
 * Keeps a copy of every saved session (report data .json + recording .mp3) and the imported plan in a
 * folder the user chooses once (e.g. Documents/Recorder). Files there survive uninstalling the app;
 * after a reinstall, choosing the same folder brings everything back.
 *
 * Android only lets a reinstalled app read such files when the user picks the folder, which is why
 * the folder is chosen with the system picker rather than fixed.
 */
object SessionFolder {
    private const val KEY = "sessionFolder"
    private val io = Executors.newSingleThreadExecutor()   // one sync at a time, in order

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private fun local(ctx: Context) = File(ctx.filesDir, "voice").apply { mkdirs() }

    /** The chosen folder, if we still have permission for it. */
    fun folder(ctx: Context): DocumentFile? {
        val s = prefs(ctx).getString(KEY, null) ?: return null
        val uri = Uri.parse(s)
        val ok = ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return if (ok) DocumentFile.fromTreeUri(ctx, uri)?.takeIf { it.canWrite() } else null
    }

    /** Readable name, e.g. "Documents/Recorder". */
    fun label(ctx: Context): String? {
        val uri = prefs(ctx).getString(KEY, null)?.let { Uri.parse(it) } ?: return null
        if (folder(ctx) == null) return null
        val id = Uri.decode(uri.lastPathSegment ?: return null)          // "primary:Documents/Recorder"
        return id.substringAfter(':').ifEmpty { "phone storage" }
    }

    /** Called with the folder the user picked: remember it, bring back sessions found there, copy ours there. */
    fun choose(ctx: Context, uri: Uri, done: (restored: Int) -> Unit) {
        val app = ctx.applicationContext
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs(app).edit().putString(KEY, uri.toString()).apply()
        io.execute {
            val n = try { syncIn(app) } catch (e: Exception) { 0 }
            try { syncOut(app) } catch (_: Exception) {}
            android.os.Handler(app.mainLooper).post { done(n) }
        }
    }

    /** Copy anything new or changed to the folder (in the background). */
    fun backup(ctx: Context) {
        val app = ctx.applicationContext
        if (prefs(app).getString(KEY, null) == null) return
        io.execute { try { syncOut(app) } catch (_: Exception) {} }
    }

    /** Bring back sessions that are in the folder but not in the app (in the background). */
    fun restore(ctx: Context, done: (Int) -> Unit = {}) {
        val app = ctx.applicationContext
        if (prefs(app).getString(KEY, null) == null) return
        io.execute {
            val n = try { syncIn(app) } catch (e: Exception) { 0 }
            if (n > 0) android.os.Handler(app.mainLooper).post { done(n) }
        }
    }

    /** Remove a deleted session from the folder too. */
    fun delete(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        io.execute {
            try { folder(app)?.listFiles()?.filter { it.name == "$id.json" || it.name == "$id.mp3" }?.forEach { it.delete() } } catch (_: Exception) {}
        }
    }

    /** Remove the plan file from the folder (plan removed in the app). */
    fun deletePlan(ctx: Context) {
        val app = ctx.applicationContext
        io.execute { try { folder(app)?.findFile("plan.json")?.delete() } catch (_: Exception) {} }
    }

    private fun wanted(name: String) = name == "plan.json" || Regex("^\\d+\\.(json|mp3)$").matches(name)

    private fun syncOut(ctx: Context) {
        val dir = folder(ctx) ?: return
        val there = dir.listFiles().associateBy { it.name ?: "" }
        for (f in local(ctx).listFiles() ?: return) {
            if (!wanted(f.name) || f.length() == 0L) continue
            val d = there[f.name]
            if (d != null && d.length() == f.length() && d.lastModified() >= f.lastModified()) continue
            val target = d ?: dir.createFile(if (f.name.endsWith(".mp3")) "audio/mpeg" else "application/json", f.name) ?: continue
            ctx.contentResolver.openOutputStream(target.uri, "wt")?.use { out -> f.inputStream().use { it.copyTo(out) } }
        }
    }

    /** Returns how many sessions were brought back. */
    private fun syncIn(ctx: Context): Int {
        val dir = folder(ctx) ?: return 0
        val here = local(ctx)
        var sessions = 0
        for (d in dir.listFiles()) {
            val name = d.name ?: continue
            if (!wanted(name)) continue
            val f = File(here, name)
            if (f.exists() && f.length() > 0) continue
            val tmp = File(here, "$name.restoring")
            ctx.contentResolver.openInputStream(d.uri)?.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (tmp.length() > 0 && tmp.renameTo(f)) { if (name.endsWith(".json") && name != "plan.json") sessions++ } else tmp.delete()
        }
        if (sessions > 0 || File(here, "plan.json").exists()) { VoiceStore.invalidate(); PlanStore.reload(ctx) }
        return sessions
    }
}
