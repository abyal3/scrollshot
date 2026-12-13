package com.abyal3.scrollshot

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * Stitches consecutive screen frames into one tall image.
 *
 * Each pixel row is reduced to a short "signature": the average brightness of
 * [BLOCKS] horizontal blocks. Rows are compared with a tolerance, so text that
 * renders a little differently after a fractional-pixel scroll still matches.
 * We find the fixed header/footer, then the vertical offset that lines the new
 * frame up with the previous one, and keep only the new rows (written to a raw
 * cache file so memory stays low until the end).
 */
class Stitcher(
    private val width: Int,
    private val height: Int,
    cacheDir: File,
    private val maxPixels: Long = 60_000_000L,
) {
    enum class Result { ADDED, END, FAILED, FULL }

    companion object {
        private const val BLOCKS = 48
        private const val ROW_TOL = 5.0      // mean block difference (0–255) that still counts as "same row"
        private const val INFO_MIN = 8       // min brightness spread for a row to be informative
        private const val ROW_CAP = 30.0     // one very different row can't dominate the average
        private const val MAX_COST = 25.0
    }

    private val rawFile = File(cacheDir, "strips.raw").apply { delete() }
    private val out = FileOutputStream(rawFile).buffered(1 shl 20)
    private val rowBytes = ByteBuffer.allocate(width * 4).order(ByteOrder.nativeOrder())

    private class Frame(val px: IntArray, val sig: IntArray, val info: BooleanArray)

    private var prev: Frame? = null
    /** First row of [prev] that hasn't been written out yet. */
    private var prevTop = 0

    var totalHeight = 0
        private set
    var frames = 0
        private set
    var lastScore = 0.0
        private set

    private val maxHeight: Int get() = (maxPixels / width).toInt()

    fun addFirst(bmp: Bitmap) {
        prev = analyse(bmp)
        prevTop = 0
        frames = 1
    }

    /** [expected] is roughly how far (px) we tried to scroll. */
    fun add(bmp: Bitmap, expected: Int): Result {
        val cur = analyse(bmp)
        val p = prev!!

        // Nothing moved → end of the page.
        var moved = 0
        for (y in 0 until height) if (rowDiff(p.sig, y, cur.sig, y) > ROW_TOL) moved++
        if (moved < height / 100 + 3) return Result.END

        val top = fixedRun(p, cur, fromTop = true)
        var bottomFixed = fixedRun(p, cur, fromTop = false)
        if (top + bottomFixed > height * 0.6) bottomFixed = 0
        val d = findOffset(p, cur, top, height - bottomFixed, expected)
        if (d <= 0) return Result.FAILED

        // Where the scrolling content ends in the previous frame. Anything below it
        // (Reply/Forward bars, bottom navigation, floating buttons) is left out here
        // and only added once, from the very last frame.
        val pb = contentBottom(p, cur, d, top)
        if (totalHeight + (pb - prevTop) + (height - pb) > maxHeight) return Result.FULL

        writeRows(p.px, prevTop, pb)
        prevTop = max(pb - d, top)
        prev = cur
        frames++
        return Result.ADDED
    }

    /** Lowest row of [p] that shows up again in [c], [d] rows higher. */
    private fun contentBottom(p: Frame, c: Frame, d: Int, top: Int): Int {
        var run = 0
        var a = height - 1
        while (a > top + d) {
            if (rowDiff(p.sig, a, c.sig, a - d) <= ROW_TOL) {
                run++
                if (run >= 8) return minOf(height, a + 8)
            } else run = 0
            a--
        }
        return height
    }

    /** Rows at the top (or bottom) that stay the same between frames: toolbars, nav bars. */
    private fun fixedRun(p: Frame, c: Frame, fromTop: Boolean): Int {
        var run = 0
        var badStreak = 0
        var lastGood = 0
        val limit = (height * 0.35).toInt()
        while (run < limit) {
            val y = if (fromTop) run else height - 1 - run
            if (rowDiff(p.sig, y, c.sig, y) <= ROW_TOL / 2) {
                badStreak = 0; lastGood = run + 1
            } else {
                badStreak++
                // A few odd rows (e.g. the clock ticking) don't end the bar.
                if (badStreak > 6) break
            }
            run++
        }
        return lastGood
    }

    private fun findOffset(p: Frame, c: Frame, top: Int, bottom: Int, expected: Int): Int {
        val content = bottom - top
        val minOverlap = max(60, content / 8)
        // The page can't move further than the finger did (we hold before lifting, so no fling).
        val maxD = minOf(content - minOverlap, (expected * 1.3).toInt())
        if (maxD < 1) return -1
        // Blocks that look the same at the same spot in both frames didn't scroll:
        // background, overlays (the system screenshot thumbnail), a side pane on the
        // unfolded screen. Leave them out of the comparison.
        val still = BooleanArray(height * BLOCKS)
        for (i in still.indices) still[i] = abs(p.sig[i] - c.sig[i]) <= 1

        val cost = DoubleArray(maxD + 1) { Double.NaN }
        val rowCosts = DoubleArray(content)
        for (d in 1..maxD) {
            var n = 0
            var y = top
            val end = bottom - d
            while (y < end) {
                val a = y + d
                var oc = y * BLOCKS; var op = a * BLOCKS
                var cnt = 0; var rs = 0
                for (k in 0 until BLOCKS) {
                    if (!still[oc] && !still[op]) {
                        rs += abs(p.sig[op] - c.sig[oc]); cnt++
                    }
                    oc++; op++
                }
                if (cnt >= 4) {
                    val diff = rs.toDouble() / cnt
                    rowCosts[n++] = if (diff > ROW_CAP) ROW_CAP else diff
                }
                y++
            }
            if (n >= 12) {
                // Score on the best-matching 65% of rows: overlays that scrolled in or out
                // (a bottom bar hiding, a floating button) can't sink the right offset.
                java.util.Arrays.sort(rowCosts, 0, n)
                val keep = max(12, (n * 0.65).toInt())
                var sum = 0.0
                for (i in 0 until keep) sum += rowCosts[i]
                cost[d] = sum / keep
            }
        }
        val valid = cost.filter { !it.isNaN() }
        if (valid.isEmpty()) { lastScore = 0.0; return -1 }
        val best = valid.min()
        val median = valid.sorted()[valid.size / 2]
        lastScore = if (median > 0) 1.0 - best / median else 0.0
        // The right offset must stand out clearly from all the wrong ones.
        if (best > 0.5 * median || best > MAX_COST) return -1
        // Repeating content (lists) can give several near-equal minima: take the one closest to the swipe.
        var bestD = -1
        for (d in 1..maxD) {
            val v = cost[d]
            if (v.isNaN() || v > best * 1.03 + 0.15) continue
            if (bestD < 0 || abs(d - expected) < abs(bestD - expected)) bestD = d
        }
        return bestD
    }

    fun previousFrame(): Bitmap? = prev?.let { Bitmap.createBitmap(it.px, width, height, Bitmap.Config.ARGB_8888) }

    /** True when two frames are (almost) the same – used to wait for the screen to settle. */
    fun similar(a: Bitmap, b: Bitmap): Boolean {
        val sa = Bitmap.createScaledBitmap(a, 64, 128, true)
        val sb = Bitmap.createScaledBitmap(b, 64, 128, true)
        val pa = IntArray(64 * 128); val pb = IntArray(64 * 128)
        sa.getPixels(pa, 0, 64, 0, 0, 64, 128); sb.getPixels(pb, 0, 64, 0, 0, 64, 128)
        sa.recycle(); sb.recycle()
        var diff = 0L
        for (i in pa.indices) {
            val x = pa[i]; val y = pb[i]
            diff += abs((x shr 16 and 0xFF) - (y shr 16 and 0xFF)) +
                abs((x shr 8 and 0xFF) - (y shr 8 and 0xFF)) + abs((x and 0xFF) - (y and 0xFF))
        }
        return diff.toDouble() / (pa.size * 3) < 1.5
    }

    private fun rowDiff(s1: IntArray, y1: Int, s2: IntArray, y2: Int): Double {
        var o1 = y1 * BLOCKS; var o2 = y2 * BLOCKS
        var sum = 0
        repeat(BLOCKS) { sum += abs(s1[o1++] - s2[o2++]) }
        return sum.toDouble() / BLOCKS
    }

    private fun analyse(bmp: Bitmap): Frame {
        val px = IntArray(width * height)
        bmp.getPixels(px, 0, width, 0, 0, width, height)
        bmp.recycle()
        val sig = IntArray(height * BLOCKS)
        val info = BooleanArray(height)
        // Skip the right edge, where scrollbars fade in and out.
        val usable = (width * 0.95).toInt()
        val bw = max(1, usable / BLOCKS)
        for (y in 0 until height) {
            val base = y * width
            var mn = 255; var mx = 0
            for (k in 0 until BLOCKS) {
                var s = 0; var cnt = 0
                var x = k * bw
                val xe = minOf(usable, x + bw)
                while (x < xe) {
                    val v = px[base + x]
                    s += ((v shr 16 and 0xFF) * 3 + (v shr 8 and 0xFF) * 6 + (v and 0xFF)) / 10
                    cnt++; x += 2
                }
                val avg = if (cnt > 0) s / cnt else 0
                sig[y * BLOCKS + k] = avg
                if (avg < mn) mn = avg
                if (avg > mx) mx = avg
            }
            info[y] = mx - mn >= INFO_MIN
        }
        return Frame(px, sig, info)
    }

    private fun writeRows(px: IntArray, from: Int, to: Int) {
        if (to <= from) return
        val ib = rowBytes.asIntBuffer()
        for (y in from until to) {
            rowBytes.clear(); ib.clear()
            ib.put(px, y * width, width)
            out.write(rowBytes.array(), 0, width * 4)
        }
        totalHeight += to - from
    }

    /** Builds the final image. Call once, at the end. */
    fun finish(): Bitmap {
        writeRows(prev!!.px, prevTop, height)
        out.flush(); out.close()
        prev = null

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
