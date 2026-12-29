package app.qalam.art

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Log
import app.qalam.ink.Art
import app.qalam.ink.Photo
import app.qalam.ink.toBitmap
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.concurrent.Executors

/** One artwork in the gallery. */
data class Piece(val id: String, val name: String, val modified: Long)

/**
 * Artworks on disk, one folder each. Files are replaced in one step, so a crash or a flat battery
 * leaves the previous version rather than half a file. Loading and listing block; call them off the main thread.
 */
class ArtStore(context: Context) {
    private val root = File(context.filesDir, "art").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("gallery", Context.MODE_PRIVATE)

    /** One writer, in order. Not tied to any screen, so a save started on leaving still finishes. */
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "save").apply { priority = Thread.MIN_PRIORITY + 1 } }

    var openId: String?
        get() = prefs.getString("open", null)
        set(v) = prefs.edit().putString("open", v).apply()

    private fun art(id: String) = AtomicFile(File(root, "$id/art.qalam"))
    private fun photo(id: String, name: String) = AtomicFile(File(root, "$id/$name.photo"))
    private fun info(id: String) = AtomicFile(File(root, "$id/info.json"))
    private fun thumb(id: String) = AtomicFile(File(root, "$id/thumb.webp"))

    fun list(): List<Piece> = root.listFiles().orEmpty().filter { art(it.name).baseFile.exists() }.map { dir ->
        val o = runCatching { JSONObject(info(dir.name).readFully().decodeToString()) }.getOrNull()
        Piece(dir.name, o?.optString("name")?.ifBlank { null } ?: "Untitled", o?.optLong("modified") ?: art(dir.name).baseFile.lastModified())
    }.sortedByDescending { it.modified }

    fun picture(p: Piece): Bitmap? = runCatching { thumb(p.id).readFully().let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()

    /** True when the app was closed before it could redraw the gallery picture. */
    fun isPictureOld(p: Piece) = thumb(p.id).baseFile.lastModified() < art(p.id).baseFile.lastModified()

    fun load(id: String): Result<Art> = runCatching {
        art(id).openRead().use { file ->
            ArtCodec.read(file) { name -> runCatching { Photo.of(name, photo(id, name).readFully()) }.onFailure { Log.w("Qalam", "Photo lost", it) }.getOrNull() }
        }
    }
        .onFailure { Log.w("Qalam", "Could not open $id", it) }

    fun save(piece: Piece, a: Art, picture: Boolean, done: (Boolean) -> Unit = {}) = writer.execute {
        val ok = runCatching {
            File(root, piece.id).mkdirs()
            // The photo goes first, so the artwork never names one that is not there yet.
            a.photo?.photo?.let { p -> photo(piece.id, p.id).let { f -> if (!f.baseFile.exists()) f.replace { it.write(p.bytes) } } }
            art(piece.id).replace { ArtCodec.write(a, it) }
            File(root, piece.id).listFiles { f -> f.name.endsWith(".photo") && f.name != "${a.photo?.photo?.id}.photo" }?.forEach { it.delete() }
            writeInfo(piece)
        }.onFailure { Log.w("Qalam", "Could not save ${piece.id}", it) }.isSuccess
        done(ok)
        if (!picture) return@execute
        // The picture is only for the gallery; the artwork is already safe if this fails.
        runCatching {
            val b = a.toBitmap(640)
            thumb(piece.id).replace { b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, it) }
        }
    }

    fun rename(p: Piece, name: String, done: () -> Unit) = after(done) { writeInfo(p.copy(name = name)) }

    fun duplicate(p: Piece, done: () -> Unit) = after(done) {
        val to = newId()
        File(root, p.id).copyRecursively(File(root, to))
        writeInfo(Piece(to, "${p.name} copy".take(40), System.currentTimeMillis()))
    }

    fun delete(p: Piece, done: () -> Unit) = after(done) { File(root, p.id).deleteRecursively() }

    /** Everything in the gallery, and the pens and settings in [desk], as one zip file. Gives the number of artworks, or null if it failed. */
    fun backUp(to: OutputStream, desk: String?, done: (Int?) -> Unit) = writer.execute {
        done(runCatching {
            val all = list()
            ZipOutputStream(to.buffered()).use { zip ->
                // Artwork files are packed already.
                zip.setLevel(1)
                desk?.let { zip.putNextEntry(ZipEntry(DESK)); zip.write(it.encodeToByteArray()); zip.closeEntry() }
                for (p in all) for (f in File(root, p.id).listFiles().orEmpty().sorted()) {
                    val name = "${p.id}/${f.name}"
                    if (!OURS.matches(name)) continue
                    zip.putNextEntry(ZipEntry(name))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            all.size
        }.onFailure { Log.w("Qalam", "Could not back up", it) }.getOrNull())
    }

    /**
     * Brings back what [backUp] wrote, beside what is here now. Nothing is replaced: an artwork that
     * has changed since comes back as another one. Gives how many came and the settings, or null if it failed.
     */
    fun restore(from: InputStream, done: (Pair<Int, String?>?) -> Unit) = writer.execute {
        val desk = File(root.parentFile, "restoring")
        done(runCatching {
            desk.deleteRecursively()
            var settings: String? = null
            ZipInputStream(from.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    // Only names this app makes, so no file can land anywhere else.
                    if (e.name == DESK) settings = zip.readBytes().decodeToString()
                    else if (OURS.matches(e.name)) File(desk, e.name).apply { parentFile!!.mkdirs() }.outputStream().use { zip.copyTo(it) }
                }
            }
            var came = 0
            for (dir in desk.listFiles().orEmpty()) {
                val art = File(dir, "art.qalam")
                // A damaged one is left out rather than put in the gallery.
                if (!art.exists() || runCatching { art.inputStream().use { ArtCodec.read(it) } }.isFailure) continue
                val here = File(root, dir.name)
                if (here.exists() && File(here, "art.qalam").let { it.exists() && it.readBytes().contentEquals(art.readBytes()) }) continue
                if (!dir.renameTo(if (here.exists()) File(root, newId()) else here)) throw IOException("Could not move ${dir.name}")
                came++
            }
            if (came == 0 && settings == null && desk.listFiles().isNullOrEmpty()) throw IOException("Not a Midad backup")
            came to settings
        }.onFailure { Log.w("Qalam", "Could not restore", it) }.getOrNull())
        desk.deleteRecursively()
    }

    /** Runs [done] on the writer thread once everything queued so far is on disk. */
    fun afterSaves(done: () -> Unit) = writer.execute(done)

    private fun after(done: () -> Unit, work: () -> Unit) = writer.execute {
        runCatching(work).onFailure { Log.w("Qalam", "Gallery change failed", it) }
        done()
    }

    private fun writeInfo(p: Piece) = info(p.id).replace {
        it.write(JSONObject().put("name", p.name).put("modified", p.modified).toString().encodeToByteArray())
    }

    private fun AtomicFile.replace(write: (OutputStream) -> Unit) {
        val out = startWrite()
        try {
            write(out)
            finishWrite(out)
        } catch (e: Throwable) {
            failWrite(out)
            throw e
        }
    }

    companion object {
        private const val DESK = "settings.json"
        private val OURS = Regex("""[0-9A-Za-z-]{1,64}/(art\.qalam|info\.json|thumb\.webp|[0-9A-Za-z-]{1,64}\.photo)""")

        fun newId() = java.util.UUID.randomUUID().toString()
    }
}
