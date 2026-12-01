package com.davidleeds.spectrumvideo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * An analog VU meter. The face is drawn flat (fw x fh) once, then mapped onto a free four-corner window
 * with a perspective matrix. The needle is redrawn every frame through the same matrix.
 */
class VuMeter(q: Array<PointF>) {
    private fun d(a: PointF, b: PointF): Float = hypot(a.x - b.x, a.y - b.y)

    val fw: Float = (max(d(q[0], q[1]), d(q[3], q[2])) * 1.3f).coerceIn(160f, 900f)
    val fh: Float = (max(d(q[0], q[3]), d(q[1], q[2])) * 1.3f).coerceIn(90f, 600f)
    val matrix = Matrix()
    private val rr = 0.94f * fh
    private val px = fw / 2f
    private val py = fh * 1.12f
    private val am: Float = min(Math.toRadians(55.0), asin(min(1.0, (fw * 0.44f / rr).toDouble()))).toFloat()
    private val ticks = listOf(-20 to 0f, -10 to 0.22f, -7 to 0.36f, -5 to 0.47f, -3 to 0.6f, 0 to 0.8f, 2 to 0.92f, 3 to 1f)
    private val needleP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val facePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val face: Bitmap

    init {
        matrix.setPolyToPoly(
            floatArrayOf(0f, 0f, fw, 0f, fw, fh, 0f, fh), 0,
            floatArrayOf(q[0].x, q[0].y, q[1].x, q[1].y, q[2].x, q[2].y, q[3].x, q[3].y), 0, 4
        )
        needleP.color = Color.rgb(248, 233, 189)
        needleP.style = Paint.Style.STROKE
        needleP.strokeCap = Paint.Cap.ROUND
        shadowP.color = Color.argb(128, 0, 0, 0)
        shadowP.style = Paint.Style.STROKE
        shadowP.strokeCap = Paint.Cap.ROUND
        face = renderFace()
    }

    private fun ang(v: Float): Float = -am + 2f * am * v

    private fun renderFace(): Bitmap {
        val bmp = Bitmap.createBitmap(fw.toInt(), fh.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val box = RectF(0f, 0f, fw, fh)
        val rad = fh * 0.06f
        val clip = Path()
        clip.addRoundRect(box, rad, rad, Path.Direction.CW)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.save()
        c.clipPath(clip)
        p.shader = LinearGradient(0f, 0f, 0f, fh, Color.rgb(28, 20, 6), Color.rgb(10, 7, 3), Shader.TileMode.CLAMP)
        c.drawRect(box, p)
        p.shader = RadialGradient(
            fw / 2f, fh * 0.75f, fw * 0.6f,
            Color.argb(77, 255, 190, 70), Color.argb(0, 255, 190, 70), Shader.TileMode.CLAMP
        )
        c.drawRect(box, p)
        p.shader = null

        fun arc(r: Float, v0: Float, v1: Float, width: Float, color: Int) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = width
            p.color = color
            val a0 = Math.toDegrees(-Math.PI / 2 + ang(v0)).toFloat()
            val sw = Math.toDegrees((ang(v1) - ang(v0)).toDouble()).toFloat()
            c.drawArc(RectF(px - r, py - r, px + r, py + r), a0, sw, false, p)
        }
        arc(rr * 0.985f, 0.8f, 1f, fh * 0.035f, Color.rgb(224, 67, 43))
        arc(rr * 0.985f, 0f, 0.8f, fh * 0.012f, Color.rgb(232, 179, 74))

        p.style = Paint.Style.STROKE
        p.strokeWidth = max(1f, fh * 0.008f)
        p.color = Color.rgb(180, 135, 58)
        var v = 0f
        while (v <= 1.0001f) {
            val a = ang(v)
            c.drawLine(
                px + sin(a) * rr * 0.94f, py - cos(a) * rr * 0.94f,
                px + sin(a) * rr * 0.985f, py - cos(a) * rr * 0.985f, p
            )
            v += 0.04f
        }

        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        tp.typeface = Cfg.typeface(3)
        tp.textAlign = Paint.Align.CENTER
        tp.textSize = max(8f, fh * 0.085f)
        for ((db, vv) in ticks) {
            val a = ang(vv)
            val col = if (db >= 0) Color.rgb(255, 90, 60) else Color.rgb(241, 195, 106)
            p.color = col
            p.strokeWidth = max(1f, fh * 0.014f)
            c.drawLine(
                px + sin(a) * rr * 0.88f, py - cos(a) * rr * 0.88f,
                px + sin(a) * rr * 0.985f, py - cos(a) * rr * 0.985f, p
            )
            tp.color = col
            val s = if (db > 0) "+$db" else "$db"
            val fm = tp.fontMetrics
            c.drawText(s, px + sin(a) * rr * 0.78f, py - cos(a) * rr * 0.78f - (fm.ascent + fm.descent) / 2f, tp)
        }
        tp.textSize = max(8f, fh * 0.2f)
        tp.color = Color.rgb(241, 195, 106)
        val fm2 = tp.fontMetrics
        c.drawText("VU", fw / 2f, fh * 0.66f - (fm2.ascent + fm2.descent) / 2f, tp)
        c.restore()

        p.style = Paint.Style.STROKE
        p.strokeWidth = fh * 0.05f
        p.color = Color.rgb(12, 8, 3)
        c.drawRoundRect(box, rad, rad, p)
        return bmp
    }

    /** The static face, drawn into a canvas that works in picture coordinates. */
    fun bake(c: Canvas) {
        c.save()
        c.concat(matrix)
        c.drawBitmap(face, 0f, 0f, facePaint)
        c.restore()
    }

    /** The swinging needle (v is 0..1.06). */
    fun needle(c: Canvas, v: Float) {
        val a = ang(v.coerceIn(0f, 1.06f))
        val ex = px + sin(a) * rr
        val ey = py - cos(a) * rr
        val th = max(2f, fh * 0.014f)
        val o = max(1f, fh * 0.015f)
        c.save()
        c.concat(matrix)
        c.clipRect(0f, 0f, fw, fh)
        shadowP.strokeWidth = th * 1.7f
        c.drawLine(px + o, py + o, ex + o, ey + o, shadowP)
        needleP.strokeWidth = th
        c.drawLine(px, py, ex, ey, needleP)
        c.restore()
    }
}

/** VU meters + speaker cone push, all optional. Coordinates are picture ("logical") pixels. */
class Fx(private val o: Options, lw: Int, lh: Int, private val sx: Float, private val sy: Float) {

    private class Ring(val cx: Float, val cy: Float, val k: Float, val bounds: RectF, val mask: Paint)

    private val vus = ArrayList<VuMeter>()
    private val rings = ArrayList<Ring>()
    private val whole = RectF(0f, 0f, lw.toFloat(), lh.toFloat())
    private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        val dq = Cfg.defaultFx(o.sizeKey)
        if (o.vu) {
            for (j in 0 until max(2, o.vuQ.size)) {
                val q = o.vuQ.getOrNull(j) ?: (if (j < 2) dq.first[j] else null)
                if (q != null) vus.add(VuMeter(q))
            }
        }
        if (o.spk) {
            val geos = ArrayList<FloatArray>()
            geos.add(o.spkGeo ?: dq.second)
            geos.addAll(o.spkMore)
            for (g in geos) {
                val cx = g[0]
                val cy = g[1]
                val r = max(12f, g[2])
                for (pair in listOf(Pair(r, 0.30f), Pair(r * 0.4f, 0.60f))) {
                    val rad = pair.first
                    val m = Paint()
                    m.shader = RadialGradient(
                        cx * sx, cy * sy, rad * sx,
                        intArrayOf(Color.WHITE, Color.WHITE, Color.TRANSPARENT), floatArrayOf(0f, 0.34f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    m.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                    rings.add(Ring(cx, cy, pair.second, RectF((cx - rad) * sx, (cy - rad) * sy, (cx + rad) * sx, (cy + rad) * sy), m))
                }
            }
        }
    }

    /** Draw the meter faces into the baked picture (canvas already scaled to picture coordinates). */
    fun bake(c: Canvas) {
        for (v in vus) v.bake(c)
    }

    /** Speaker cone: a feathered, zoomed copy of the picture around the speaker. Canvas is in pixels. */
    fun pre(canvas: Canvas, baked: Bitmap, s: Float) {
        if (rings.isEmpty()) return
        for (g in rings) {
            val z = 1f + o.spkAmt * g.k * s
            if (z < 1.002f) continue
            val cnt = canvas.saveLayer(g.bounds, null)
            canvas.save()
            canvas.clipRect(g.bounds)
            canvas.scale(sx, sy)
            canvas.translate(g.cx * (1f - z), g.cy * (1f - z))
            canvas.scale(z, z)
            canvas.drawBitmap(baked, null, whole, bmpP)
            canvas.restore()
            canvas.drawRect(g.bounds, g.mask)
            canvas.restoreToCount(cnt)
        }
    }

    /** Needles. Canvas is in picture coordinates. */
    fun needles(c: Canvas, vl: Float, vr: Float) {
        for ((i, v) in vus.withIndex()) v.needle(c, if (i % 2 == 0) vl else vr)
    }
}
