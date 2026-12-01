package com.davidleeds.spectrumvideo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Shows how the finished video will look and lets the user drag the 4 corners of the bar area. */
class PreviewView(context: Context, private val o: Options) : View(context) {

    var onQuadChanged: (() -> Unit)? = null

    private var raw: Bitmap? = null
    private var scene: Scene? = null
    private var frame: Bitmap? = null
    private var sceneKey = ""
    private var title = "SONG TITLE"

    private val dest = RectF()
    private val bg = Paint().apply { color = Color.rgb(24, 24, 26) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 214, 10); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 214, 10) }
    private val lineVu = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(33, 222, 255); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val lineSpk = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 150, 40); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val dotP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(170, 170, 170); textSize = 36f; textAlign = Paint.Align.CENTER
    }
    private val frameP = Paint(Paint.FILTER_BITMAP_FLAG)

    private var plain: Bitmap? = null
    private var guide = false
    private var offX = 0f
    private var offY = 0f
    private val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 0, 255, 255); style = Paint.Style.STROKE; strokeWidth = 2f
    }
    private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5f
    }
    private val crossP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 40, 40); style = Paint.Style.STROKE; strokeWidth = 2f
    }

    private var playBmp: Bitmap? = null
    fun rawImage(): Bitmap? = raw
    /** While a bitmap is given, the preview shows it (live playback); null returns to the editor picture. */
    fun showFrame(b: Bitmap?) {
        playBmp = b
        invalidate()
    }

    fun setGuide(b: Boolean) {
        guide = b
        invalidate()
    }

    // object ids: 0 = bars quad, 100 + j = VU window j (0 = left, 1 = right, more after), 200 + i = speaker i
    private fun objs(): List<Int> {
        val r = ArrayList<Int>()
        if (o.showBars) r.add(0)
        if (o.vu) for (j in 0 until o.vuQ.size) r.add(100 + j)
        if (o.spk) for (i in 0..o.spkMore.size) r.add(200 + i)
        return r
    }

    private fun currentVu(j: Int): Array<PointF> {
        val q = o.vuQ[j]
        if (q != null) return q
        val d = Cfg.defaultFx(o.sizeKey).first[j]
        o.vuQ[j] = d
        return d
    }

    private fun currentSpk(): FloatArray {
        val g = o.spkGeo
        if (g != null) return g
        val d = Cfg.defaultFx(o.sizeKey).second
        o.spkGeo = d
        return d
    }

    private fun spkAt(i: Int): FloatArray = if (i <= 0) currentSpk() else o.spkMore[i - 1]

    /** Handle points of an object (materialises the default so edits stick). Speaker: centre, then edge point. */
    private fun ptsOf(id: Int): Array<PointF> = when {
        id == 0 -> currentQuad()
        id < 200 -> currentVu(id - 100)
        else -> {
            val g = spkAt(id - 200)
            arrayOf(PointF(g[0], g[1]), PointF(g[0] + g[2], g[1]))
        }
    }

    private fun colorOf(id: Int): Paint = when {
        id == 0 -> line
        id >= 200 -> lineSpk
        else -> lineVu
    }

    private fun clampX(v: Float): Float = v.coerceIn(0f, logicalSize().first.toFloat())
    private fun clampY(v: Float): Float = v.coerceIn(0f, logicalSize().second.toFloat())

    /** nudge target 0..3 = bar corner, 4 = whole bars, 5 = left VU, 6 = right VU, 7 = speaker. */
    fun nudge(target: Int, dx: Float, dy: Float) {
        if (target == 7) {
            if (!o.spk) return
            val g = currentSpk()
            g[0] = clampX(g[0] + dx)
            g[1] = clampY(g[1] + dy)
        } else {
            val id = if (target <= 4) 0 else 99 + (target - 4)
            if (id !in objs()) return
            val q = ptsOf(id)
            val idx = if (target in 0..3) listOf(target) else listOf(0, 1, 2, 3)
            for (i in idx) q[i].set(clampX(q[i].x + dx), clampY(q[i].y + dy))
        }
        refresh()
        onQuadChanged?.invoke()
    }

    fun scaleTarget(target: Int, f: Float) {
        if (target == 7) {
            if (!o.spk) return
            val g = currentSpk()
            g[2] = (g[2] * f).coerceAtLeast(12f)
        } else {
            val id = if (target <= 4) 0 else 99 + (target - 4)
            if (id !in objs()) return
            val q = ptsOf(id)
            val cx = q.sumOf { it.x.toDouble() }.toFloat() / 4f
            val cy = q.sumOf { it.y.toDouble() }.toFloat() / 4f
            for (p in q) p.set(clampX(cx + (p.x - cx) * f), clampY(cy + (p.y - cy) * f))
        }
        refresh()
        onQuadChanged?.invoke()
    }

    var onMessage: ((String?) -> Unit)? = null

    private var det: RackDetect.Result? = null

    /** Detect on the photo and place only the parts in [mask] (1 = bars, 2 = VU, 4 = speaker). */
    fun autoFind(mask: Int = 7) {
        val src = raw
        if (src == null) {
            onMessage?.invoke(T("먼저 배경 이미지를 선택하세요.", "Choose a background image first."))
            return
        }
        val cached = det
        if (cached != null) {
            applyFound(src, cached, mask)
            return
        }
        onMessage?.invoke(T("사진을 분석하는 중…", "Analyzing the photo…"))
        Thread {
            val r = try {
                RackDetect.detect(src)
            } catch (e: Throwable) {
                null
            }
            post {
                if (raw === src) det = r
                applyFound(src, r, mask)
            }
        }.start()
    }

    /** Put back the automatic positions of everything that is currently switched on. */
    fun resetToAuto() {
        val m = (if (o.showBars) 1 else 0) or (if (o.vu) 2 else 0) or (if (o.spk) 4 else 0)
        if (m == 0) {
            onMessage?.invoke(T("표시된 것이 없습니다.", "Nothing is shown."))
            return
        }
        autoFind(m)
    }

    /** Remove every mark (bars, VU, speaker) from the picture. */
    fun clearAll() {
        o.resetFx()
        o.showBars = false
        o.vu = false
        o.spk = false
        refresh()
        onMessage?.invoke(T("모두 지웠습니다.", "Everything cleared."))
    }

    private fun applyFound(src: Bitmap, r: RackDetect.Result?, mask: Int) {
        val ls = logicalSize()
        if (r == null) {
            onMessage?.invoke(T("찾지 못했습니다. 미리보기의 점을 끌어 직접 맞추세요.", "Nothing found. Drag the dots in the preview to place them by hand."))
            return
        }
        val sc = max(ls.first / src.width.toFloat(), ls.second / src.height.toFloat())
        val off = o.offset.coerceIn(0f, 1f)
        val ox = (src.width * sc - ls.first) * off
        val oy = (src.height * sc - ls.second) * off
        fun mp(x: Float, y: Float) = PointF((x * sc - ox).coerceIn(0f, ls.first.toFloat()), (y * sc - oy).coerceIn(0f, ls.second.toFloat()))
        val found = ArrayList<String>()
        val missing = ArrayList<String>()
        var small = false
        if (mask and 1 != 0) {
            val bq = r.bars
            if (bq != null) {
                o.quad = Array(4) { mp(bq[it].x, bq[it].y) }
                found.add(T("막대", "bars"))
            } else {
                val bw = ls.first * 0.30f
                val bh = ls.second * 0.09f
                val cx = ls.first / 2f
                val cy = ls.second * 0.5f
                o.quad = arrayOf(PointF(cx - bw / 2, cy - bh / 2), PointF(cx + bw / 2, cy - bh / 2), PointF(cx + bw / 2, cy + bh / 2), PointF(cx - bw / 2, cy + bh / 2))
                small = true
            }
            o.showBars = true
        }
        if (mask and 2 != 0) {
            if (r.vus.size >= 2) {
                o.vuQ.clear()
                for (v in r.vus) o.vuQ.add(Array(4) { mp(v[it].x, v[it].y) })
                o.vu = true
                found.add("VU x" + r.vus.size)
            } else {
                missing.add("VU")
                o.vu = false
            }
        }
        if (mask and 4 != 0) {
            if (r.spks.isNotEmpty()) {
                val gs = r.spks.map { val c = mp(it[0], it[1]); floatArrayOf(c.x, c.y, max(12f, it[2] * sc)) }
                o.spkGeo = gs[0]
                o.spkMore.clear()
                o.spkMore.addAll(gs.drop(1))
                o.spk = true
                found.add(T("스피커", "speaker") + (if (gs.size > 1) " x" + gs.size else ""))
            } else {
                missing.add(T("스피커", "speaker"))
                o.spk = false
            }
        }
        refresh()
        var msg = ""
        if (found.isNotEmpty()) msg += T("찾은 것: ", "Found: ") + found.joinToString(", ") + T(". 어긋나면 점을 끌어 고치세요.", ". If off, drag the dots to fix it.")
        if (missing.isNotEmpty()) msg += (if (msg.isEmpty()) "" else " ") + missing.joinToString(", ") + T("은(는) 사진에서 찾지 못했습니다.", " not found in the photo.")
        if (small) msg += T(" 막대 위치는 못 찾아 작은 사각형을 놓았습니다. 점을 끌어 스펙트럼 창에 맞추세요.", " Bars not found - a small rectangle was placed. Drag its dots onto the spectrum window.")
        onMessage?.invoke(msg)
    }

    fun addSpeaker() {
        val ls = logicalSize()
        val b = if (o.spkMore.isEmpty()) currentSpk() else o.spkMore.last()
        val r = b[2]
        val below = b[1] + r * 2.1f <= ls.second - r * 0.5f
        o.spkMore.add(
            floatArrayOf(
                if (below) b[0] else min(ls.first.toFloat(), b[0] + r * 2.1f),
                if (below) b[1] + r * 2.1f else b[1],
                r
            )
        )
        o.spk = true
        refresh()
        onMessage?.invoke(null)
    }

    fun removeSpeaker() {
        if (o.spkMore.isNotEmpty()) {
            o.spkMore.removeAt(o.spkMore.size - 1)
            refresh()
            onMessage?.invoke(null)
        }
    }

    fun addVu() {
        val ls = logicalSize()
        val q = currentVu(o.vuQ.size - 1)
        val minY = q.minOf { it.y }
        val maxY = q.maxOf { it.y }
        val hg = maxY - minY
        val dy = if (maxY + hg * 1.15f <= ls.second) hg * 1.15f else -hg * 1.15f
        o.vuQ.add(Array(4) { PointF(q[it].x, (q[it].y + dy).coerceIn(0f, ls.second.toFloat())) })
        o.vu = true
        refresh()
        onMessage?.invoke(null)
    }

    fun removeVu() {
        if (o.vuQ.size > 2) {
            o.vuQ.removeAt(o.vuQ.size - 1)
            refresh()
            onMessage?.invoke(null)
        }
    }

    private var dKind = 0         // 0 = none, 1 = one handle, 2 = move whole object, 3 = new bar rectangle
    private var dObj = 0
    private var dIdx = 0
    private var lastX = 0f
    private var lastY = 0f
    private var startX = 0f
    private var startY = 0f
    private var hx0 = 0f
    private var hy0 = 0f

    fun setImage(bmp: Bitmap?, songTitle: String) {
        raw = bmp
        det = null
        if (songTitle.isNotEmpty()) title = songTitle
        refresh()
    }

    /** Rebuild the preview picture after any option changed. */
    fun refresh() {
        val src = raw
        if (src == null) {
            scene = null
            invalidate()
            return
        }
        val sz = Cfg.sizes[o.sizeKey]!!
        val k = 0.4f
        val pw = (sz.first * k).toInt() / 2 * 2
        val ph = (sz.second * k).toInt() / 2 * 2
        try {
            val photo = ImageTools.cover(src, pw, ph, o.offset)
            val sc = Scene(o, pw, ph, photo, emptyList(), emptyList(), title, 180.0)
            plain?.recycle()
            plain = photo
            var fb = frame
            if (fb == null || fb.width != pw || fb.height != ph) {
                fb?.recycle()
                fb = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                frame = fb
            }
            fb.eraseColor(Color.BLACK)
            sc.drawPreview(Canvas(fb))
            scene = sc
        } catch (e: Exception) {
            scene = null
        }
        invalidate()
    }

    private fun logicalSize(): Pair<Int, Int> = Cfg.sizes[o.sizeKey]!!

    private fun computeDest() {
        val ls = logicalSize()
        val s = min(width / ls.first.toFloat(), height / ls.second.toFloat())
        val w = ls.first * s
        val h = ls.second * s
        dest.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
    }

    private fun scale(): Float = dest.width() / logicalSize().first

    private fun toView(p: PointF): PointF = PointF(dest.left + p.x * scale(), dest.top + p.y * scale())

    private fun currentQuad(): Array<PointF> {
        val q = o.quad
        if (q != null) return q
        val d = Cfg.defaultQuad(o.sizeKey)
        o.quad = d
        return d
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        computeDest()
        val fb = frame
        if (fb == null || scene == null) {
            canvas.drawText(T("이미지를 선택하세요", "Choose an image"), width / 2f, height / 2f, hint)
            return
        }
        val pb = playBmp
        if (pb != null) {
            canvas.drawBitmap(pb, null, dest, frameP)
            return
        }
        val pl = plain
        val showPlain = (guide || dKind != 0) && pl != null
        canvas.drawBitmap(if (showPlain && pl != null) pl else fb, null, dest, frameP)
        if (showPlain && o.showBars) drawGrid(canvas, currentQuad())
        for (id in objs()) {
            val pts = ptsOf(id)
            val lp = colorOf(id)
            dotP.color = lp.color
            if (id >= 200) {
                val c0 = toView(pts[0])
                val c1 = toView(pts[1])
                canvas.drawCircle(c0.x, c0.y, hypot(c1.x - c0.x, c1.y - c0.y), lp)
            } else {
                val path = Path()
                for (i in 0 until 4) {
                    val v = toView(pts[i])
                    if (i == 0) path.moveTo(v.x, v.y) else path.lineTo(v.x, v.y)
                }
                path.close()
                canvas.drawPath(path, lp)
            }
            for (p in pts) {
                val v = toView(p)
                canvas.drawCircle(v.x, v.y, 16f, dotP)
            }
        }
        if (dKind == 1 && pl != null) drawLoupe(canvas, pl, ptsOf(dObj)[dIdx])
    }

    private fun drawGrid(c: Canvas, q: Array<PointF>) {
        val vq = FloatArray(8)
        for (i in 0 until 4) {
            val v = toView(q[i])
            vq[i * 2] = v.x
            vq[i * 2 + 1] = v.y
        }
        val m = Matrix()
        m.setPolyToPoly(floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), 0, vq, 0, 4)
        val n = o.bars
        for (i in 0..n) {
            val u = i / n.toFloat()
            val a = floatArrayOf(u, 0f, u, 1f)
            m.mapPoints(a)
            c.drawLine(a[0], a[1], a[2], a[3], gridP)
        }
        for (k in 0..6) {
            val v = k / 6f
            val a = floatArrayOf(0f, v, 1f, v)
            m.mapPoints(a)
            c.drawLine(a[0], a[1], a[2], a[3], gridP)
        }
    }

    private fun drawLoupe(c: Canvas, bmp: Bitmap, corner: PointF) {
        val r = 120f
        val z = 4f
        val cv = toView(corner)
        val cx = if (cv.x < width / 2f) width - r - 12f else r + 12f
        val cy = r + 12f
        val k = bmp.width / dest.width()
        val s = z / k
        val bx = corner.x * bmp.width / logicalSize().first.toFloat()
        val by = corner.y * bmp.height / logicalSize().second.toFloat()
        c.save()
        val clip = Path()
        clip.addCircle(cx, cy, r, Path.Direction.CW)
        c.clipPath(clip)
        c.drawRect(cx - r, cy - r, cx + r, cy + r, bg)
        c.translate(cx - bx * s, cy - by * s)
        c.scale(s, s)
        c.drawBitmap(bmp, 0f, 0f, frameP)
        c.restore()
        c.drawCircle(cx, cy, r, ringP)
        c.drawLine(cx - 22f, cy, cx + 22f, cy, crossP)
        c.drawLine(cx, cy - 22f, cx, cy + 22f, crossP)
    }

    /** logical delta -> damped logical delta: 0.3x for the first 120 screen px, then 1x. */
    private fun fine(d: Float, sc: Float): Float {
        val v = d * sc
        val a = abs(v)
        val lim = 120f
        val e = if (a <= lim) a * 0.3f else lim * 0.3f + (a - lim)
        return (if (v < 0) -e else e) / sc
    }

    private fun inside(q: Array<PointF>, x: Float, y: Float): Boolean {
        var c = false
        var j = 3
        for (i in 0 until 4) {
            if ((q[i].y > y) != (q[j].y > y) &&
                x < (q[j].x - q[i].x) * (y - q[i].y) / (q[j].y - q[i].y) + q[i].x
            ) c = !c
            j = i
        }
        return c
    }

    private fun insideObj(id: Int, x: Float, y: Float): Boolean {
        val p = ptsOf(id)
        return if (id >= 200) hypot(x - p[0].x, y - p[0].y) <= hypot(p[1].x - p[0].x, p[1].y - p[0].y) else inside(p, x, y)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (scene == null || !isEnabled || playBmp != null) return false
        computeDest()
        val ls = logicalSize()
        val sc = scale()
        val lx = ((e.x - dest.left) / sc).coerceIn(0f, ls.first.toFloat())
        val ly = ((e.y - dest.top) / sc).coerceIn(0f, ls.second.toFloat())
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dKind = 0
                var best = 70f / sc
                for (id in objs().reversed()) {
                    val pts = ptsOf(id)
                    for (i in pts.indices) {
                        val d = hypot(pts[i].x - lx, pts[i].y - ly)
                        if (d < best) {
                            best = d
                            dKind = 1
                            dObj = id
                            dIdx = i
                        }
                    }
                }
                if (dKind == 0) {
                    for (id in objs().reversed()) {
                        if (insideObj(id, lx, ly)) {
                            dKind = 2
                            dObj = id
                            break
                        }
                    }
                }
                if (dKind == 0) return false   // empty spot: let the page scroll
                parent?.requestDisallowInterceptTouchEvent(true)
                if (dKind == 1) {
                    val p = ptsOf(dObj)[dIdx]
                    hx0 = p.x
                    hy0 = p.y
                }
                invalidate()
                lastX = lx
                lastY = ly
                startX = lx
                startY = ly
            }
            MotionEvent.ACTION_MOVE -> {
                when (dKind) {
                    1 -> {
                        // fine control: slow near the touch start, normal speed for long drags
                        val nx = clampX(hx0 + fine(lx - startX, sc))
                        val ny = clampY(hy0 + fine(ly - startY, sc))
                        if (dObj >= 200) {
                            val g = spkAt(dObj - 200)
                            if (dIdx == 0) {
                                g[0] = nx
                                g[1] = ny
                            } else {
                                g[2] = max(12f, hypot(nx - g[0], ny - g[1]))
                            }
                        } else {
                            ptsOf(dObj)[dIdx].set(nx, ny)
                        }
                    }
                    2 -> {
                        var dx = (lx - lastX) * 0.5f
                        var dy = (ly - lastY) * 0.5f
                        if (dObj >= 200) {
                            val g = spkAt(dObj - 200)
                            g[0] = clampX(g[0] + dx)
                            g[1] = clampY(g[1] + dy)
                        } else {
                            val q = ptsOf(dObj)
                            for (p in q) {
                                if (p.x + dx < 0f || p.x + dx > ls.first) dx = 0f
                                if (p.y + dy < 0f || p.y + dy > ls.second) dy = 0f
                            }
                            for (p in q) p.offset(dx, dy)
                        }
                    }
                    3 -> {
                        if (abs(lx - startX) > 20f && abs(ly - startY) > 20f) {
                            val q = currentQuad()
                            val l = min(startX, lx)
                            val r = max(startX, lx)
                            val t = min(startY, ly)
                            val b = max(startY, ly)
                            q[0].set(l, t)
                            q[1].set(r, t)
                            q[2].set(r, b)
                            q[3].set(l, b)
                        }
                    }
                }
                lastX = lx
                lastY = ly
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dKind != 0) {
                    dKind = 0
                    refresh()
                    onQuadChanged?.invoke()
                }
            }
        }
        return true
    }
}
