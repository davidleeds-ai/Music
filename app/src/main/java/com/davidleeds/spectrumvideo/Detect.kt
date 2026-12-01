package com.davidleeds.spectrumvideo

import android.graphics.Bitmap
import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Finds the spectrum display, the VU windows and the speaker drivers on a photo. All results are in photo pixels. */
object RackDetect {

    class Result(
        val bars: Array<PointF>?,
        val vus: List<Array<PointF>>,
        val spks: List<FloatArray>   // centre x, centre y, radius
    )

    private class Comp(val own: IntArray, val all: IntArray)

    private const val TT = 48
    private val CS_X = FloatArray(TT) { cos(it * 2 * PI / TT).toFloat() }
    private val CS_Y = FloatArray(TT) { sin(it * 2 * PI / TT).toFloat() }

    fun detect(src: Bitmap): Result {
        val iw = src.width
        val ih = src.height
        val ds = min(1f, 640f / max(iw, ih))
        val w = max(8, (iw * ds).roundToInt())
        val h = max(8, (ih * ds).roundToInt())
        val bmp = if (w == iw && h == ih) src else Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        if (bmp !== src) bmp.recycle()
        val n = w * h
        val hue = FloatArray(n)
        val sat = FloatArray(n)
        val vv = FloatArray(n)
        val yy = FloatArray(n)
        for (i in 0 until n) {
            val c = px[i]
            val r = ((c shr 16) and 255) / 255f
            val g = ((c shr 8) and 255) / 255f
            val b = (c and 255) / 255f
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val d = mx - mn
            var hh = 0f
            if (d > 0f) {
                hh = when {
                    mx == r -> (((g - b) / d) % 6f + 6f) % 6f
                    mx == g -> (b - r) / d + 2f
                    else -> (r - g) / d + 4f
                }
                hh *= 60f
            }
            hue[i] = hh
            sat[i] = if (mx > 0f) d / mx else 0f
            vv[i] = mx
            yy[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        val inv = 1f / ds

        fun comps(mask: BooleanArray, grow: Int): List<Comp> {
            val m = BooleanArray(n)
            for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) {
                for (dy in -grow..grow) {
                    val y2 = y + dy
                    if (y2 < 0 || y2 >= h) continue
                    for (dx in -grow..grow) {
                        val x2 = x + dx
                        if (x2 < 0 || x2 >= w) continue
                        m[y2 * w + x2] = true
                    }
                }
            }
            val lab = BooleanArray(n)
            val out = ArrayList<Comp>()
            val stack = IntArray(n)
            for (i in 0 until n) {
                if (!m[i] || lab[i]) continue
                var sp = 0
                stack[sp++] = i
                lab[i] = true
                val idx = ArrayList<Int>()
                while (sp > 0) {
                    val p = stack[--sp]
                    idx.add(p)
                    val x = p % w
                    val y = p / w
                    if (x > 0 && m[p - 1] && !lab[p - 1]) { lab[p - 1] = true; stack[sp++] = p - 1 }
                    if (x < w - 1 && m[p + 1] && !lab[p + 1]) { lab[p + 1] = true; stack[sp++] = p + 1 }
                    if (y > 0 && m[p - w] && !lab[p - w]) { lab[p - w] = true; stack[sp++] = p - w }
                    if (y < h - 1 && m[p + w] && !lab[p + w]) { lab[p + w] = true; stack[sp++] = p + w }
                }
                out.add(Comp(idx.filter { mask[it] }.toIntArray(), idx.toIntArray()))
            }
            return out
        }

        fun bbox(idx: IntArray): IntArray {
            var x0 = w
            var y0 = h
            var x1 = 0
            var y1 = 0
            for (p in idx) {
                val x = p % w
                val y = p / w
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
            }
            return intArrayOf(x0, y0, x1, y1)
        }

        // ---- spectrum display: a block holding green + yellow + red LEDs together
        var barsBox: IntArray? = null
        var barsQuad: Array<PointF>? = null
        val led = BooleanArray(n) { sat[it] > 0.6f && vv[it] > 0.5f && hue[it] < 150f }
        var bestN = 0
        var bestBox: IntArray? = null
        for (c in comps(led, 2)) {
            if (c.own.size < 60) continue
            var gr = 0
            var ye = 0
            var re = 0
            for (p in c.own) {
                val hh = hue[p]
                if (hh >= 75f) gr++ else if (hh >= 42f) ye++ else if (hh < 28f) re++
            }
            val cnt = c.own.size
            if (gr.toFloat() / cnt < 0.06f || ye.toFloat() / cnt < 0.04f || re.toFloat() / cnt < 0.02f) continue
            val bb = bbox(c.own)
            if (bb[2] - bb[0] < w * 0.12f) continue
            if (cnt > bestN) { bestN = cnt; bestBox = bb }
        }
        if (bestBox == null) {
            // fallback: a saturated bright blob spanning several LED hue families (glow-merged columns)
            val anyLed = BooleanArray(n) { sat[it] > 0.55f && vv[it] > 0.45f }
            for (c in comps(anyLed, 2)) {
                val cnt = c.own.size
                if (cnt < 400) continue
                val fam = IntArray(5)
                for (p in c.own) {
                    val hh = hue[p]
                    if (hh < 75f) fam[0]++ else if (hh < 150f) fam[1]++ else if (hh < 205f) fam[2]++ else if (hh < 275f) fam[3]++ else fam[4]++
                }
                if (fam.count { it >= cnt * 0.12f } < 2) continue
                val bb = bbox(c.own)
                val bw = bb[2] - bb[0]
                val bh = bb[3] - bb[1]
                if (bw < w * 0.2f || bw.toFloat() / max(1, bh) < 0.8f) continue
                if (cnt > bestN) { bestN = cnt; bestBox = bb }
            }
        }
        bestBox?.let { bb ->
            val x0 = bb[0]
            var y0 = bb[1]
            val x1 = bb[2]
            var y1 = bb[3]
            barsBox = bb
            for (k in 0 until ((y1 - y0) * 0.5f).roundToInt()) {
                val y = y1 + 1
                if (y >= h) break
                var cy = 0
                for (x in x0..x1) {
                    val i = y * w + x
                    if (sat[i] > 0.55f && vv[i] > 0.45f && hue[i] >= 150f && hue[i] < 205f) cy++
                }
                if (cy < 3) break
                y1 = y
            }
            for (k in 0 until ((y1 - y0) * 0.4f).roundToInt()) {
                val y = y0 - 1
                if (y < 0) break
                var dk = 0
                for (x in x0..x1) if (vv[y * w + x] < 0.2f) dk++
                if (dk < (x1 - x0) * 0.7f) break
                y0 = y
            }
            val m = 1.5f
            barsQuad = arrayOf(
                PointF((x0 - m) * inv, (y0 - m) * inv), PointF((x1 + m) * inv, (y0 - m) * inv),
                PointF((x1 + m) * inv, (y1 + m) * inv), PointF((x0 - m) * inv, (y1 + m) * inv)
            )
        }

        // ---- VU windows: solid, bright amber rectangles
        class VuCand(val n: Int, val all: IntArray, val bb: IntArray)
        val amb = BooleanArray(n) {
            val hh = hue[it]
            ((hh in 18f..50f) || hh < 18f || hh > 340f) && sat[it] > 0.55f && vv[it] > 0.28f
        }
        val cand = ArrayList<VuCand>()
        for (c in comps(amb, 3)) {
            val bb = bbox(c.all)
            val bw = bb[2] - bb[0]
            val bh = bb[3] - bb[1]
            if (bw < w * 0.1f || bh < h * 0.015f || bw.toFloat() / max(1, bh) < 1f || bw.toFloat() / max(1, bh) > 4f) continue
            val b = barsBox
            if (b != null && bb[0] <= b[2] && bb[2] >= b[0] && bb[1] <= b[3] && bb[3] >= b[1]) continue
            val ob = bbox(c.own)
            val fill = c.own.size.toFloat() / ((ob[2] - ob[0] + 1) * (ob[3] - ob[1] + 1))
            var mv = 0f
            for (p in c.own) mv += vv[p]
            mv /= max(1, c.own.size)
            if (fill < 0.35f || mv < 0.4f) continue
            cand.add(VuCand(c.own.size, c.all, bb))
        }
        cand.sortByDescending { it.n }
        fun sim(a: VuCand, b: VuCand): Boolean {
            val wa = (a.bb[2] - a.bb[0]).toFloat(); val ha = (a.bb[3] - a.bb[1]).toFloat()
            val wb = max(1f, (b.bb[2] - b.bb[0]).toFloat()); val hb = max(1f, (b.bb[3] - b.bb[1]).toFloat())
            return wa / wb > 0.7f && wa / wb < 1.43f && ha / hb > 0.7f && ha / hb < 1.43f
        }
        val paired = cand.filter { c -> cand.any { it !== c && sim(c, it) } }
        cand.clear(); cand.addAll(paired)
        val vus = ArrayList<Array<PointF>>()
        if (cand.size >= 2) {
            val keep = cand.filter { it.n >= cand[0].n * 0.3f }.take(6).sortedBy { it.bb[0] }
            for (c in keep) {
                var tl = 0; var tr = 0; var br = 0; var bl = 0
                var a = Int.MAX_VALUE; var b2 = Int.MIN_VALUE; var cc = Int.MIN_VALUE; var d = Int.MAX_VALUE
                for (j in c.all.indices) {
                    val p = c.all[j]
                    val x = p % w
                    val y = p / w
                    if (x + y < a) { a = x + y; tl = p }
                    if (x - y > b2) { b2 = x - y; tr = p }
                    if (x + y > cc) { cc = x + y; br = p }
                    if (x - y < d) { d = x - y; bl = p }
                }
                val q = listOf(tl, tr, br, bl).map { PointF((it % w).toFloat(), (it / w).toFloat()) }
                val mx = q.sumOf { it.x.toDouble() }.toFloat() / 4f
                val my = q.sumOf { it.y.toDouble() }.toFloat() / 4f
                vus.add(Array(4) { PointF((mx + (q[it].x - mx) * 1.06f) * inv, (my + (q[it].y - my) * 1.06f) * inv) })
            }
        }

        // ---- speaker drivers: gradient Hough circles
        val spks = detectSpeakers(yy, w, h, inv, barsBox, cand.take(2).map { it.bb }).filter {
            val x = it[0]; val y = it[1]; val r = it[2]
            r >= iw * 0.045f && r <= iw * 0.25f && x - r >= 0f && x + r <= iw && y - r >= 0f && y + r <= ih
        }.take(3)
        return Result(barsQuad, vus, spks)
    }

    private fun bil(y: FloatArray, w: Int, h: Int, xin: Float, yin: Float): Float {
        val x = min(w - 1.001f, max(0f, xin))
        val yv = min(h - 1.001f, max(0f, yin))
        val x0 = x.toInt()
        val y0 = yv.toInt()
        val fx = x - x0
        val fy = yv - y0
        val i = y0 * w + x0
        return y[i] * (1 - fx) * (1 - fy) + y[i + 1] * fx * (1 - fy) + y[i + w] * (1 - fx) * fy + y[i + w + 1] * fx * fy
    }

    /** returns (mean edge strength, fraction of the ring that has an edge) */
    private fun ringStat(y: FloatArray, w: Int, h: Int, x: Float, yc: Float, r: Float): FloatArray {
        var s = 0f
        var cnt = 0
        var hit = 0
        for (k in 0 until TT) {
            val cx = CS_X[k]
            val cy = CS_Y[k]
            val px = x + cx * r
            val py = yc + cy * r
            if (px < 2 || px > w - 3 || py < 2 || py > h - 3) continue
            var m = 0f
            for (d in -2..2) {
                val v = abs(bil(y, w, h, x + cx * (r + d + 2), yc + cy * (r + d + 2)) - bil(y, w, h, x + cx * (r + d - 2), yc + cy * (r + d - 2)))
                if (v > m) m = v
            }
            s += m
            cnt++
            if (m > 0.05f) hit++
        }
        return if (cnt < TT * 0.4f) floatArrayOf(0f, 0f) else floatArrayOf(s / cnt, hit.toFloat() / cnt)
    }

    /** Slide the circle so its rim sits on the strongest radial edge. */
    private fun refine(y: FloatArray, w: Int, h: Int, c0: FloatArray): FloatArray {
        val x0 = c0[0]
        val y0 = c0[1]
        val r0 = c0[2]
        var best = -1f
        var bv = c0.copyOf()
        var dy = -0.3f
        while (dy <= 0.3001f) {
            var dx = -0.3f
            while (dx <= 0.3001f) {
                var dr = -0.3f
                while (dr <= 0.3001f) {
                    val x = x0 + dx * r0
                    val yc = y0 + dy * r0
                    val r = r0 * (1 + dr)
                    var s = 0f
                    var cnt = 0
                    for (k in 0 until TT) {
                        val cx = CS_X[k]
                        val cy = CS_Y[k]
                        val px = x + cx * r
                        val py = yc + cy * r
                        if (px < 2 || px > w - 3 || py < 2 || py > h - 3) continue
                        s += abs(bil(y, w, h, x + cx * (r + 2), yc + cy * (r + 2)) - bil(y, w, h, x + cx * (r - 2), yc + cy * (r - 2)))
                        cnt++
                    }
                    val v = if (cnt < TT * 0.4f) 0f else s / cnt * sqrt(cnt / TT.toFloat())
                    if (v > best) { best = v; bv = floatArrayOf(x, yc, r) }
                    dr += 0.04f
                }
                dx += 0.04f
            }
            dy += 0.04f
        }
        return bv
    }

    private fun detectSpeakers(Y: FloatArray, w: Int, h: Int, inv: Float, barsBox: IntArray?, vuBoxes: List<IntArray>): List<FloatArray> {
        val sm = 2
        val gw = w / sm
        val gh = h / sm
        val gn = gw * gh
        val gy = FloatArray(gn)
        for (y in 0 until gh) for (x in 0 until gw) {
            var s = 0f
            for (dy in 0 until sm) for (dx in 0 until sm) s += Y[(y * sm + dy) * w + x * sm + dx]
            gy[y * gw + x] = s / (sm * sm)
        }
        val ex = ArrayList<Int>()
        val ey = ArrayList<Int>()
        val edx = ArrayList<Float>()
        val edy = ArrayList<Float>()
        val mags = ArrayList<Float>()
        for (y in 1 until gh - 1) for (x in 1 until gw - 1) {
            val i = y * gw + x
            val gxv = (gy[i + 1 - gw] + 2 * gy[i + 1] + gy[i + 1 + gw]) - (gy[i - 1 - gw] + 2 * gy[i - 1] + gy[i - 1 + gw])
            val gyv = (gy[i + gw - 1] + 2 * gy[i + gw] + gy[i + gw + 1]) - (gy[i - gw - 1] + 2 * gy[i - gw] + gy[i - gw + 1])
            val m = hypot(gxv, gyv)
            if (m > 0f) { ex.add(x); ey.add(y); edx.add(gxv / m); edy.add(gyv / m); mags.add(m) }
        }
        if (mags.size < 50) return emptyList()
        val sorted = mags.toFloatArray().also { it.sort() }
        val thr = sorted[floor(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)]
        val sel = (0 until mags.size).filter { mags[it] >= thr }
        val rmin = (w * 0.03f / sm).roundToInt()
        val rmax = (w * 0.2f / sm).roundToInt()
        var bs = 0f
        val cands = ArrayList<FloatArray>()
        val acc = FloatArray(gn)
        for (r in rmin..rmax) {
            java.util.Arrays.fill(acc, 0f)
            for (k in sel) {
                for (sg in intArrayOf(1, -1)) {
                    val cx = (ex[k] + sg * r * edx[k]).roundToInt()
                    val cy = (ey[k] + sg * r * edy[k]).roundToInt()
                    if (cx >= 0 && cx < gw && cy >= 0 && cy < gh) acc[cy * gw + cx] += 1f
                }
            }
            for (y in 1 until gh - 1) for (x in 1 until gw - 1) {
                val i = y * gw + x
                val v = (acc[i] * 2 + acc[i - 1] + acc[i + 1] + acc[i - gw] + acc[i + gw]) / (2f * PI.toFloat() * r * 2f)
                val score = v * Math.pow(r.toDouble(), 0.9).toFloat()
                if (score > bs) bs = score
                if (score > 1.2f) cands.add(floatArrayOf(score, (x * sm).toFloat(), (y * sm).toFloat(), (r * sm).toFloat()))
            }
        }
        if (cands.isEmpty() || bs <= 0.02f) return emptyList()
        val ok = cands.filter { it[0] >= 0.3f * bs }.sortedByDescending { it[0] }
        val kept = ArrayList<FloatArray>()
        for (c in ok) {
            if (kept.size >= 50) break
            if (kept.any { k -> hypot(k[1] - c[1], k[2] - c[2]) < min(k[3], c[3]) * 0.5f && abs(k[3] - c[3]) < max(k[3], c[3]) * 0.25f }) continue
            kept.add(c)
        }
        val avoid = ArrayList<IntArray>()
        if (barsBox != null) avoid.add(barsBox)
        avoid.addAll(vuBoxes)
        class Sc(val c: FloatArray, val f: Float, val cov: Float, val inner: Float)
        val scored = kept.map { c ->
            val sc = c[0]; val x = c[1]; val y = c[2]; val r = c[3]
            val rim = ringStat(Y, w, h, x, y, r)
            var inner = 0f
            for (f in floatArrayOf(0.26f, 0.34f, 0.42f, 0.5f, 0.58f)) {
                val q = ringStat(Y, w, h, x, y, r * f)
                if (q[1] > 0.5f && q[0] > inner) inner = q[0]
            }
            var fs = sc * (0.25f + rim[1]) * (1f + min(2f, inner / (rim[0] + 0.004f)))
            if (rim[1] < 0.55f) fs *= 0.3f
            if (avoid.any { b -> x >= b[0] - 4 && x <= b[2] + 4 && y >= b[1] - 4 && y <= b[3] + 4 }) fs *= 0.15f
            if (avoid.any { b -> hypot((b[0] + b[2]) / 2f - x, (b[1] + b[3]) / 2f - y) < r * 0.95f }) fs *= 0.15f
            if (inner <= 0f) fs *= 0.5f
            Sc(c, fs, rim[1], inner)
        }.sortedByDescending { it.f }
        if (scored.isEmpty()) return emptyList()
        val top = scored[0]
        var pick = top
        for (o in scored) {
            if (o.f >= 0.45f * top.f && o.c[3] > pick.c[3] * 1.04f &&
                hypot(o.c[1] - top.c[1], o.c[2] - top.c[2]) < top.c[3] * 0.35f
            ) pick = o
        }
        val more = ArrayList<FloatArray>()
        more.add(floatArrayOf(pick.c[1], pick.c[2], pick.c[3]))
        for (o in scored) {
            if (more.size >= 6) break
            val x = o.c[1]; val y = o.c[2]; val r = o.c[3]
            if (o.f < 0.3f * top.f || o.cov < 0.8f || o.inner <= 0f) continue
            if (r < pick.c[3] * 0.7f || r > pick.c[3] * 1.35f) continue
            if (more.any { m -> hypot(m[0] - x, m[1] - y) < max(m[2], r) * 1.5f }) continue
            if (avoid.any { b -> x >= b[0] - 4 && x <= b[2] + 4 && y >= b[1] - 4 && y <= b[3] + 4 }) continue
            more.add(floatArrayOf(x, y, r))
        }
        return more.map { m -> refine(Y, w, h, m) }.map { floatArrayOf(it[0] * inv, it[1] * inv, it[2] * inv) }
    }
}
