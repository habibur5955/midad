package app.qalam.art

import app.qalam.ink.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.IdentityHashMap
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The file format of an artwork: strokes, not pixels, so it stays sharp at any size. Holds both the
 * pen data and the settled path; the ink is rebuilt from the path when opened. A photo is only named
 * here and kept in a file of its own, so saving a new stroke does not mean writing the photo again.
 */
object ArtCodec {
    private const val MAGIC = 0x51414C4D // QALM
    private const val VERSION = 4

    fun write(art: Art, to: OutputStream) {
        val zip = object : GZIPOutputStream(to, 1 shl 16) { init { def.setLevel(Deflater.BEST_SPEED) } }
        val o = DataOutputStream(zip.buffered(1 shl 16))
        o.writeInt(MAGIC); o.writeInt(VERSION)
        o.writeInt(art.width); o.writeInt(art.height); o.writeInt(art.activeId)
        o.ground(art)
        o.writeInt(art.layers.size)
        for (l in art.layers) {
            o.writeInt(l.id); o.writeUTF(l.name); o.writeBoolean(l.visible); o.writeBoolean(l.locked); o.writeFloat(l.opacity)
            // One pass of the eraser often cuts many strokes, so each is written once and then pointed to.
            val cuts = IdentityHashMap<Cut, Int>()
            for (s in l.strokes) for (c in s.cuts) cuts.getOrPut(c) { cuts.size }
            o.writeInt(cuts.size)
            for ((c, _) in cuts.entries.sortedBy { it.value }) { o.nib(c.nib); o.nodes(c.nodes) }
            o.writeInt(l.strokes.size)
            for (s in l.strokes) {
                o.stroke(s)
                s.box.let { o.writeFloat(it.l); o.writeFloat(it.t); o.writeFloat(it.r); o.writeFloat(it.b) }
                o.writeInt(s.cuts.size)
                s.cuts.forEach { o.writeInt(cuts.getValue(it)) }
            }
        }
        o.flush()
        zip.finish()
    }

    /** [photo] finds the picture with a given name, or null if it is lost; the rest still opens. */
    fun read(from: InputStream, photo: (String) -> Photo? = { null }): Art {
        val i = DataInputStream(GZIPInputStream(from, 1 shl 16).buffered(1 shl 16))
        if (i.readInt() != MAGIC) throw IOException("Not a Midad artwork")
        val version = i.readInt()
        if (version !in 1..VERSION) throw IOException("Made by a newer Midad (format $version)")
        val page = Art(i.readInt(), i.readInt(), activeId = i.readInt()).let { if (version >= 2) i.ground(it, photo, version) else it }
        val layers = List(i.readInt()) {
            val id = i.readInt(); val name = i.readUTF(); val visible = i.readBoolean(); val locked = i.readBoolean(); val opacity = i.readFloat()
            Layer(id, name, visible, locked, opacity, if (version >= 2) i.strokes(version) else i.oldStrokes())
        }
        if (layers.isEmpty()) throw IOException("No layers")
        return page.copy(layers = layers)
    }

    private fun DataInputStream.strokes(version: Int): List<Stroke> {
        val cuts = List(readInt()) { Cut(nib(), nodes()) }
        // Reading has to go in order, but the slow part, inking each stroke, does not.
        val made = List(readInt()) {
            val nib = nib(); val color = readInt(); val raw = samples(); val nodes = nodes()
            // Since format 3 the bounds are kept too, which saves inking everything just to open it.
            val box = if (version >= 3) Box(readFloat(), readFloat(), readFloat(), readFloat()) else null
            val mine = List(readInt()) { cuts[readInt()] }
            val make = { if (box != null) Stroke.known(nib, color, raw, nodes, mine, box) else Stroke(nib, color, raw, nodes, mine) }
            make
        }
        return made.parallelStream().map { it() }.gathered()
    }

    /** Format 1 kept the eraser's passes among the strokes; each one cuts whatever came before it. */
    private fun DataInputStream.oldStrokes(): List<Stroke> {
        var all = ArrayList<Stroke>()
        repeat(readInt()) {
            val nib = nib()
            val color = readInt()
            val erases = readBoolean()
            val raw = samples()
            val nodes = nodes()
            if (!erases) all.add(Stroke(nib, color, raw, nodes)) else Cut(nib, nodes).let { c -> all = all.mapNotNullTo(ArrayList()) { it.cutBy(c) } }
        }
        return all
    }

    private fun DataOutputStream.ground(a: Art) {
        val p = a.paper
        writeUTF(p.texture.name); writeInt(p.color); writeInt(p.accent)
        writeFloat(p.strength); writeFloat(p.size); writeFloat(p.edge)
        writeBoolean(a.photo != null)
        a.photo?.let {
            writeUTF(it.photo.id)
            for (f in floatArrayOf(it.x, it.y, it.width, it.turn, it.fade, it.light, it.colour, it.blur)) writeFloat(f)
        }
        val g = a.guides
        writeBoolean(g.on); writeBoolean(g.followsNib); writeBoolean(g.dots); writeBoolean(g.columns)
        writeInt(g.above); writeInt(g.below); writeInt(g.gap)
        for (f in floatArrayOf(g.nibPx, g.angle, g.slope, g.shift, g.strength)) writeFloat(f)
        writeBoolean(g.latin); writeInt(g.waist); writeFloat(g.slant)
    }

    private fun DataInputStream.ground(a: Art, photo: (String) -> Photo?, version: Int): Art {
        val paper = Paper(Texture.valueOf(readUTF()), readInt(), readInt(), readFloat(), readFloat(), readFloat())
        val look = if (!readBoolean()) null else {
            val found = photo(readUTF())
            val f = FloatArray(8) { readFloat() }
            found?.let { PhotoLook(it, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7]) }
        }
        val on = readBoolean(); val follows = readBoolean(); val dots = readBoolean(); val columns = readBoolean()
        val above = readInt(); val below = readInt(); val gap = readInt()
        val f = FloatArray(5) { readFloat() }
        return a.copy(paper = paper, photo = look, guides = Guides(on, follows, above, below, gap, dots, columns, f[0], f[1], f[2], f[3], f[4]).let {
            // Lines for Latin scripts came with format 4.
            if (version >= 4) it.copy(latin = readBoolean(), waist = readInt(), slant = readFloat()) else it
        })
    }

    private fun DataOutputStream.stroke(s: Stroke) {
        nib(s.nib)
        writeInt(s.color)
        val r = s.raw
        writeInt(r.size)
        val b = ByteBuffer.allocate(r.size * 28)
        for (i in 0 until r.size) {
            for (k in 0 until 5) b.putFloat(r.v[5 * i + k])
            b.putLong(r.times[i])
        }
        write(b.array())
        nodes(s.nodes)
    }

    private fun DataInputStream.samples(): Samples {
        val n = readInt()
        val b = bytes(n, 28)
        val v = FloatArray(n * 5)
        val times = LongArray(n)
        for (i in 0 until n) {
            for (k in 0 until 5) v[5 * i + k] = b.getFloat()
            times[i] = b.getLong()
        }
        return Samples(v, times)
    }

    /** Checks the count first, so a damaged file cannot ask for all the memory there is. */
    private fun DataInputStream.bytes(n: Int, each: Int): ByteBuffer {
        if (n !in 0..5_000_000) throw IOException("Damaged artwork")
        return ByteBuffer.wrap(ByteArray(n * each).also { readFully(it) })
    }

    private fun DataOutputStream.nib(n: Nib) {
        writeUTF(n.mode.name); writeUTF(n.angleMode.name); writeUTF(n.shape.name); writeUTF(n.finish.name)
        for (f in floatArrayOf(n.widthPx, n.angleDeg, n.thicknessRatio, n.cornerCut, n.minWidthRatio, n.firmness, n.steadiness, n.follow, n.trimDeg, n.unit)) writeFloat(f)
    }

    private fun DataInputStream.nib(): Nib {
        val mode = NibMode.valueOf(readUTF()); val angleMode = AngleMode.valueOf(readUTF())
        val shape = NibShape.valueOf(readUTF()); val finish = Finish.valueOf(readUTF())
        val f = FloatArray(10) { readFloat() }
        return Nib(mode, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], angleMode, f[8], shape, finish, f[9])
    }

    private fun DataOutputStream.nodes(all: List<Node>) {
        val v = Nodes.of(all).v
        writeInt(v.size / 4)
        write(ByteBuffer.allocate(v.size * 4).also { it.asFloatBuffer().put(v) }.array())
    }

    private fun DataInputStream.nodes() = readInt().let { n -> Nodes(FloatArray(n * 4).also { bytes(n, 16).asFloatBuffer().get(it) }) }
}
