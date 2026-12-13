package com.abyal3.scrollshot

import android.graphics.Bitmap
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * Stitches consecutive screen frames into one tall image.
 *
 * Every frame is reduced to one hash per pixel row. Between two frames we find
 * the fixed header/footer (rows that never change), then the vertical offset at
 * which the scrolling part of the new frame lines up with the previous one.
 * Only the new rows are kept, written to a raw cache file, so memory stays low
 * until the final image is put together.
 */
class Stitcher(
    private val width: Int,
    private val height: Int,
    cacheDir: File,
    private val maxPixels: Long = 60_000_000L,
) {
    enum class Result { ADDED, END, FAILED, FULL }

    private val rawFile = File(cacheDir, "strips.raw").apply { delete() }
    private val out = FileOutputStream(rawFile).buffered(1 shl 20)
    private val stripHeights = ArrayList<Int>()
    private val rowBytes = ByteBuffer.allocate(width * 4).order(ByteOrder.nativeOrder())

    private var prevPx: IntArray? = null
    private var prevHash: LongArray? = null
    private var prevUni: BooleanArray? = null

    private var header = 0
    private var footer = 0
    private var fixedKnown = false
    var totalHeight = 0
        private set
    var frames = 0
        private set

    private val maxHeight: Int get() = (maxPixels / width).toInt()

    fun addFirst(bmp: Bitmap) {
        val px = pixelsOf(bmp)
        prevPx = px
        val (h, u) = hashes(px)
        prevHash = h; prevUni = u
        frames = 1
    }

    /** [expected] is how far (px) we tried to scroll. */
    fun add(bmp: Bitmap, expected: Int): Result {
        val px = pixelsOf(bmp)
        val (ch, cu) = hashes(px)
        val ph = prevHash!!; val pu = prevUni!!

        if (ch.contentEquals(ph)) return Result.END

        if (!fixedKnown) {
            var top = 0
            while (top < height && ph[top] == ch[top]) top++
            var bottom = 0
            while (bottom < height - top && ph[height - 1 - bottom] == ch[height - 1 - bottom]) bottom++
            if (top + bottom > height * 0.7) { top = 0; bottom = 0 }
            header = top; footer = bottom
            fixedKnown = true
            // First frame: everything above the footer.
            writeRows(prevPx!!, 0, height - footer)
        }

        val b = height - footer
        val c = b - header
        val d = findOffset(ph, pu, ch, cu, header, c, expected)
        if (d <= 0) return Result.FAILED

        if (totalHeight + d + footer > maxHeight) return Result.FULL

        writeRows(px, b - d, b)
        prevPx = px; prevHash = ch; prevUni = cu
        frames++
        return Result.ADDED
    }

    private fun findOffset(
        ph: LongArray, pu: BooleanArray, ch: LongArray, cu: BooleanArray,
        top: Int, c: Int, expected: Int,
    ): Int {
        val minOverlap = max(40, c / 10)
        var bestD = -1
        var bestScore = 0.0
        for (d in 1..(c - minOverlap)) {
            val overlap = c - d
            val allowed = overlap / 25 + 1
            var match = 0; var considered = 0; var miss = 0
            var i = 0
            while (i < overlap) {
                val a = top + d + i
                val bRow = top + i
                if (ph[a] != ch[bRow]) {
                    miss++; considered++
                    if (miss > allowed) break
                } else if (!pu[a]) {
                    match++; considered++
                }
                i++
            }
            if (miss > allowed || considered < 8) continue
            val score = match.toDouble() / considered
            val better = when {
                score > bestScore + 0.002 -> true
                abs(score - bestScore) <= 0.002 && abs(d - expected) < abs(bestD - expected) -> true
                else -> false
            }
            if (better) { bestScore = score; bestD = d }
        }
        return if (bestScore >= 0.95) bestD else -1
    }

    private fun hashes(px: IntArray): Pair<LongArray, BooleanArray> {
        val h = LongArray(height)
        val u = BooleanArray(height)
        // Skip the right edge, where scrollbars fade in and out.
        val xEnd = (width * 0.95).toInt()
        for (y in 0 until height) {
            val base = y * width
            val first = px[base] and 0xF8F8F8
            var hash = -3750763034362895579L
            var uni = true
            var x = 0
            while (x < xEnd) {
                val p = px[base + x] and 0xF8F8F8
                if (p != first) uni = false
                hash = (hash xor p.toLong()) * 1099511628211L
                x += 2
            }
            h[y] = hash; u[y] = uni
        }
        return h to u
    }

    private fun pixelsOf(bmp: Bitmap): IntArray {
        val px = IntArray(width * height)
        bmp.getPixels(px, 0, width, 0, 0, width, height)
        bmp.recycle()
        return px
    }

    private fun writeRows(px: IntArray, from: Int, to: Int) {
        if (to <= from) return
        val ib = rowBytes.asIntBuffer()
        for (y in from until to) {
            rowBytes.clear(); ib.clear()
            ib.put(px, y * width, width)
            out.write(rowBytes.array(), 0, width * 4)
        }
        stripHeights.add(to - from)
        totalHeight += to - from
    }

    /** Builds the final image. Call once, at the end. */
    fun finish(): Bitmap {
        val last = prevPx!!
        if (!fixedKnown) {
            writeRows(last, 0, height)
        } else {
            writeRows(last, height - footer, height)
        }
        out.flush(); out.close()
        prevPx = null

        val result = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        val bytes = ByteArray(width * 4)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asIntBuffer()
        DataInputStream(BufferedInputStream(FileInputStream(rawFile), 1 shl 20)).use { inp ->
            for (y in 0 until totalHeight) {
                inp.readFully(bytes)
                bb.clear(); bb.get(row)
                result.setPixels(row, 0, width, 0, y, width, 1)
            }
        }
        rawFile.delete()
        return result
    }

    fun abort() {
        runCatching { out.close() }
        rawFile.delete()
    }
}
