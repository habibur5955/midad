package app.qalam.art

import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Writes a PNG in strips, so a picture can be far larger than memory. Strips are packed on their own
 * by [pack], on any thread, and then handed to [add] in order.
 */
class PngWriter(out: OutputStream, private val width: Int, private val height: Int, private val clear: Boolean) {
    private val out = DataOutputStream(out)
    private var adler = 1L
    private var rows = 0

    /** Packed rows, with what is needed to join them to the rest. */
    class Strip(val rows: Int, val bytes: ByteArray, val length: Long, val adler: Long)

    init {
        this.out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val head = ByteArrayOutputStream().also {
            DataOutputStream(it).apply { writeInt(width); writeInt(height); writeByte(8); writeByte(if (clear) 6 else 2); writeByte(0); writeByte(0); writeByte(0) }
        }
        chunk("IHDR", head.toByteArray())
        chunk("sRGB", byteArrayOf(0))
        chunk("IDAT", byteArrayOf(0x78, 0x9C.toByte()))
    }

    /**
     * Packs [count] rows of colours, not multiplied by their alpha. The first row leans on nothing
     * above it: strips drawn apart can differ by a shade where they meet, and one wrong guess there
     * would spread through the rest of the strip.
     */
    fun pack(px: IntArray, count: Int): Strip {
        val each = if (clear) 4 else 3
        val n = width * each
        var above = ByteArray(n)
        var row = ByteArray(n)
        val tries = Array(4) { ByteArray(n) }
        val sum = Adler32()
        val packed = ByteArrayOutputStream(n * count / 2)
        val deflater = Deflater(5, true)
        val zip = DeflaterOutputStream(packed, deflater, 1 shl 16, true)
        for (y in 0 until count) {
            unpack(px, y * width, row)
            val best = filter(row, above, each, tries, if (y == 0) 2 else 4)
            sum.update(best); sum.update(tries[SLOT[best]!!])
            zip.write(best); zip.write(tries[SLOT[best]!!])
            above = row.also { row = above }
        }
        // Ends on a whole byte without ending the stream, so strips can simply follow each other.
        zip.flush()
        deflater.end()
        return Strip(count, packed.toByteArray(), (n + 1L) * count, sum.value)
    }

    fun add(s: Strip) {
        chunk("IDAT", s.bytes)
        adler = join(adler, s.adler, s.length)
        rows += s.rows
    }

    fun finish() {
        check(rows == height) { "Picture is $rows rows, not $height" }
        // An empty last block, then the checksum of everything.
        chunk("IDAT", byteArrayOf(3, 0, (adler shr 24).toByte(), (adler shr 16).toByte(), (adler shr 8).toByte(), adler.toByte()))
        chunk("IEND", ByteArray(0))
        out.flush()
    }

    private fun unpack(px: IntArray, from: Int, to: ByteArray) {
        var o = 0
        for (i in from until from + width) {
            val c = px[i]
            to[o++] = (c shr 16).toByte(); to[o++] = (c shr 8).toByte(); to[o++] = c.toByte()
            if (clear) to[o++] = (c ushr 24).toByte()
        }
    }

    /** Tries each way of predicting a row from its neighbours and picks the one that leaves least. */
    private fun filter(row: ByteArray, above: ByteArray, each: Int, tries: Array<ByteArray>, allowed: Int): Int {
        val sums = IntArray(4)
        val (none, sub, up, paeth) = tries
        for (i in row.indices) {
            val x = row[i].toInt() and 255
            val a = if (i >= each) row[i - each].toInt() and 255 else 0
            val b = above[i].toInt() and 255
            val c = if (i >= each) above[i - each].toInt() and 255 else 0
            val pa = abs(b - c); val pb = abs(a - c); val pc = abs(a + b - 2 * c)
            val p = if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
            none[i] = x.toByte(); sub[i] = (x - a).toByte(); up[i] = (x - b).toByte(); paeth[i] = (x - p).toByte()
            sums[0] += abs(none[i].toInt()); sums[1] += abs(sub[i].toInt()); sums[2] += abs(up[i].toInt()); sums[3] += abs(paeth[i].toInt())
        }
        return KIND[(0 until allowed).minBy { sums[it] }]
    }

    private fun chunk(type: String, data: ByteArray) {
        val t = type.toByteArray()
        out.writeInt(data.size); out.write(t); out.write(data)
        out.writeInt(CRC32().apply { update(t); update(data) }.value.toInt())
    }

    private companion object {
        val KIND = intArrayOf(0, 1, 2, 4)
        val SLOT = mapOf(0 to 0, 1 to 1, 2 to 2, 4 to 3)
        const val BASE = 65521L

        /** The checksum of two runs of bytes from the checksums of each. */
        fun join(one: Long, two: Long, length: Long): Long {
            val a1 = one and 0xffff; val b1 = one shr 16
            val a2 = two and 0xffff; val b2 = two shr 16
            val a = (a1 + a2 + BASE - 1) % BASE
            val b = (b1 + b2 + (length % BASE) * ((a1 + BASE - 1) % BASE)) % BASE
            return (b shl 16) or a
        }
    }
}
