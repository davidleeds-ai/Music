package com.davidleeds.spectrumvideo

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Everything that is drawn for one video frame.
 * Coordinates are "logical" (1080 x 1920 for portrait). The canvas is scaled to the real pixel size.
 */
class Scene(
    private val o: Options,
    private val pw: Int,
    private val ph: Int,
    photo: Bitmap,
    private val lines: List<Cue>,
    private val marks: List<Pair<Double, String>>,
    private val title: String,
    private val dur: Double
) {
    companion object {
        const val FW = 1000f
        const val FH = 600f
        const val SEGS = 18
    }

    private val lw: Int = Cfg.sizes[o.sizeKey]!!.first
    private val lh: Int = Cfg.sizes[o.sizeKey]!!.second
    private val sx = pw / lw.toFloat()
    private val sy = ph / lh.toFloat()
    private val quad: Array<PointF> = o.quad ?: Cfg.defaultQuad(o.sizeKey)
    private val matrix = Matrix()
    private val colors = Cfg.paletteColors(o.palette, o.bars)
    private val mc = o.palette == Cfg.MC
    private val segCol = IntArray(SEGS) { Cfg.mcColor(it / (SEGS - 1f)) }
    private val fx = Fx(o, lw, lh, sx, sy)
    private val typeface = Cfg.typeface(o.fontIdx)
    private val hotWords = o.highlight.split(",", ";").map { it.trim().uppercase() }.filter { it.isNotEmpty() }

    private val style = o.lyricStyle
    private val zh: Int = when (style) {
        "rack" -> if (lw < lh) 720 else 560
        "karaoke" -> 360
        "subtitle" -> 240
        "word", "label", "type", "pop" -> 360
        else -> 560
    }
    private val zy0: Int = (o.lyricPos.coerceIn(0f, 1f) * (lh - zh)).roundToInt()
    private val zy1: Int = zy0 + zh
    private val maxW: Int = (lw * (if (lw > lh && (style == "rack" || style == "neon")) 0.62f else 0.88f)).toInt()

    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hiP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(165, 0, 0, 0) }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val layoutCache = HashMap<String, StaticLayout>()

    private val baked: Bitmap = photo.copy(Bitmap.Config.ARGB_8888, true)

    init {
        val q = floatArrayOf(
            quad[0].x, quad[0].y, quad[1].x, quad[1].y,
            quad[2].x, quad[2].y, quad[3].x, quad[3].y
        )
        matrix.setPolyToPoly(floatArrayOf(0f, 0f, FW, 0f, FW, FH, 0f, FH), 0, q, 0, 4)
        bake()
    }

    private fun alphaOf(c: Int, a: Int): Int = (a shl 24) or (c and 0xFFFFFF)

    /** Draw the parts that never move: dark glass over the old bars, faint empty segments, lyric shade. */
    private fun bake() {
        val c = Canvas(baked)
        c.save()
        c.scale(sx, sy)

        if (o.showBars) {
            val path = Path()
            path.moveTo(quad[0].x, quad[0].y)
            path.lineTo(quad[1].x, quad[1].y)
            path.lineTo(quad[2].x, quad[2].y)
            path.lineTo(quad[3].x, quad[3].y)
            path.close()
            val panel = Paint(Paint.ANTI_ALIAS_FLAG)
            panel.color = if (mc) Color.argb(if (o.erase) 242 else 150, 5, 12, 44) else Color.argb(if (o.erase) 238 else 140, 20, 18, 16)
            panel.maskFilter = BlurMaskFilter(10f, BlurMaskFilter.Blur.NORMAL)
            c.drawPath(path, panel)

            c.save()
            c.concat(matrix)
            val ghost = Paint(Paint.ANTI_ALIAS_FLAG)
            ghost.color = if (mc) Color.argb(41, 90, 120, 210) else Color.argb(46, 150, 132, 112)
            val n = o.bars
            val pitch = FW / n
            val bw = pitch * 0.84f
            val sp = FH / SEGS
            for (i in 0 until n) {
                val x = i * pitch + (pitch - bw) / 2
                for (s in 0 until SEGS) {
                    val top = FH - (s + 1) * sp + sp * 0.14f
                    c.drawRect(x, top, x + bw, top + sp * 0.72f, ghost)
                }
            }
            c.restore()

        }
        fx.bake(c)

        var amax = when (style) {
            "rack" -> 0.82f
            "neon" -> 0.55f
            "karaoke" -> 0.38f
            "word", "type", "pop" -> 0.3f
            "label" -> 0.2f
            else -> 0f
        }
        amax *= o.shade.coerceIn(0f, 1f)
        if (amax > 0f) {
            val a0 = if (zy0 > 0) 0f else amax
            val a1 = if (zy1 < lh) 0f else amax
            val cols = intArrayOf(
                Color.argb((a0 * 255).toInt(), 0, 0, 0),
                Color.argb((amax * 255).toInt(), 0, 0, 0),
                Color.argb((amax * 255).toInt(), 0, 0, 0),
                Color.argb((a1 * 255).toInt(), 0, 0, 0)
            )
            val pos = floatArrayOf(0f, 0.33f, 0.67f, 1f)
            val p = Paint()
            p.shader = LinearGradient(0f, zy0.toFloat(), 0f, zy1.toFloat(), cols, pos, Shader.TileMode.CLAMP)
            c.drawRect(0f, zy0.toFloat(), lw.toFloat(), zy1.toFloat(), p)
        }
        c.restore()
    }

    // ------------------------------------------------------------------ per frame

    fun drawFrame(
        canvas: Canvas, t: Double, lvl: FloatArray, peak: FloatArray, kick: Float,
        vl: Float = 0f, vr: Float = 0f, sp: Float = 0f
    ) {
        canvas.drawBitmap(baked, 0f, 0f, null)
        fx.pre(canvas, baked, sp)
        canvas.save()
        canvas.scale(sx, sy)
        drawBars(canvas, lvl, peak)
        fx.needles(canvas, vl, vr)
        drawLyrics(canvas, t)
        if (o.showProgress) drawProgress(canvas, t)
        canvas.restore()
        if (o.flash && kick > 0.03f) {
            canvas.drawColor(Color.argb((kick * 12f).toInt().coerceIn(0, 22), 255, 255, 255))
        }
    }

    /** A still with sample lyrics and idle bars, used by the editor preview. */
    fun drawPreview(canvas: Canvas) {
        val idle = floatArrayOf(.78f, .78f, .9f, .72f, .66f, .7f, .5f, .4f)
        val n = o.bars
        val lv = FloatArray(n) { i -> idle[(i * idle.size / n).coerceIn(0, idle.size - 1)] }
        val pk = FloatArray(n) { i -> (lv[i] + 0.07f).coerceAtMost(1f) }
        canvas.drawBitmap(baked, 0f, 0f, null)
        fx.pre(canvas, baked, 0.6f)
        canvas.save()
        canvas.scale(sx, sy)
        drawBars(canvas, lv, pk)
        fx.needles(canvas, 0.55f, 0.64f)
        drawLyricBlock(canvas, "Previous line of the song", "The line being sung now", "Next line comes here", "Chorus", true)
        if (o.showProgress) drawProgress(canvas, 62.0)
        canvas.restore()
    }

    private fun drawBars(c: Canvas, lvl: FloatArray, peak: FloatArray) {
        if (!o.showBars) return
        val n = o.bars
        val pitch = FW / n
        val bw = pitch * 0.84f
        val sp = FH / SEGS
        c.save()
        c.concat(matrix)
        for (i in 0 until n) {
            val on = (lvl[i] * SEGS).roundToInt().coerceIn(0, SEGS)
            val pk = (peak[i] * SEGS).roundToInt().coerceIn(0, SEGS - 1)
            val x = i * pitch + (pitch - bw) / 2
            for (s in 0 until on) {
                val col = if (mc) segCol[s] else colors[i]
                val top = FH - (s + 1) * sp + sp * 0.14f
                val bot = top + sp * 0.72f
                glowP.color = alphaOf(col, if (mc) 64 else 64)
                c.drawRect(x - sp * 0.22f, top - sp * 0.16f, x + bw + sp * 0.22f, bot + sp * 0.16f, glowP)
                fillP.color = col
                c.drawRect(x, top, x + bw, bot, fillP)
                hiP.color = Color.rgb(
                    minOf(255, Color.red(col) + 55), minOf(255, Color.green(col) + 55), minOf(255, Color.blue(col) + 55)
                )
                c.drawRect(x, top, x + bw, top + (bot - top) / 4f, hiP)
            }
            if (pk > on) {
                val top = FH - (pk + 1) * sp + sp * 0.14f
                fillP.color = if (mc) segCol[pk] else Color.rgb(255, 240, 74)
                c.drawRect(x, top, x + bw, top + sp * 0.72f, fillP)
            }
        }
        c.restore()
    }

    // ------------------------------------------------------------------ lyrics

    private fun stateAt(t: Double): Triple<Int, Boolean, String> {
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].s <= t) idx = i else break
        }
        val inl = idx >= 0 && t < lines[idx].e
        var sec = ""
        for (m in marks) {
            if (m.first <= t) sec = m.second
        }
        return Triple(idx, inl, sec)
    }

    private fun drawLyrics(c: Canvas, t: Double) {
        if (lines.isEmpty()) {
            drawLyricBlock(c, "", null, "", "", false)
            return
        }
        val st = stateAt(t)
        val idx = st.first
        val prev: String
        val cur: String?
        if (st.second) {
            prev = if (idx > 0) lines[idx - 1].t else ""
            cur = lines[idx].t
        } else {
            prev = if (idx >= 0) lines[idx].t else ""
            cur = null
        }
        val nxt = if (idx + 1 < lines.size) lines[idx + 1].t else ""
        if (cur != null) {
            val ln = lines[idx]
            curU = ((t - ln.s) / max(0.05, ln.e - ln.s)).toFloat().coerceIn(0f, 1f)
            curAge = (t - ln.s).toFloat().coerceAtLeast(0f)
        }
        drawLyricBlock(c, prev, cur, nxt, st.third, true)
    }

    private var curU = 0.85f
    private var curAge = 1f
    private val fancyP = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private fun accentFor(base: Int): Int =
        if (base == Color.rgb(255, 224, 70)) Color.rgb(33, 222, 255) else Color.rgb(255, 224, 70)

    private fun tokensOf(text: String): List<String> {
        val parts = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size == 1 && Cfg.hasCjk(parts[0]) && parts[0].length > 3) {
            return parts[0].chunked(2)
        }
        return parts
    }

    private fun fancyText(c: Canvas, s: String, x: Float, base: Float, size: Float, color: Int, stroke: Boolean) {
        if (s.isEmpty()) return
        if (stroke) {
            fancyP.style = Paint.Style.STROKE
            fancyP.strokeWidth = size * 0.1f
            fancyP.strokeJoin = Paint.Join.ROUND
            fancyP.color = Color.BLACK
            c.drawText(s, x, base, fancyP)
        }
        fancyP.style = Paint.Style.FILL
        fancyP.color = color
        c.drawText(s, x, base, fancyP)
    }

    /** TikTok-style caption: mode = word | label | type | pop. */
    private fun drawFancy(c: Canvas, text: String, mode: String, size: Float, cy: Float, col: Int, u: Float, age: Float) {
        val toks = tokensOf(text)
        if (toks.isEmpty()) return
        val wmax = (lw * (if (lw > lh) 0.7f else 0.88f))
        fancyP.typeface = typeface
        var fs = size
        var rows: List<List<Int>> = emptyList()
        var widths = FloatArray(toks.size)
        var gap = 0f
        while (true) {
            fancyP.textSize = fs
            widths = FloatArray(toks.size) { fancyP.measureText(toks[it]) }
            gap = fancyP.measureText(" ") + fs * 0.14f
            val rr = ArrayList<MutableList<Int>>()
            var cur = ArrayList<Int>()
            var cw = 0f
            for (i in toks.indices) {
                val add = if (cur.isEmpty()) widths[i] else gap + widths[i]
                if (cur.isNotEmpty() && cw + add > wmax) {
                    rr.add(cur); cur = ArrayList(); cw = 0f
                    cur.add(i); cw = widths[i]
                } else {
                    cur.add(i); cw += add
                }
            }
            if (cur.isNotEmpty()) rr.add(cur)
            rows = rr
            if (rows.size <= 2 || fs < 34f) break
            fs -= 4f
        }
        fancyP.textSize = fs
        val fm = fancyP.fontMetrics
        val lineH = fs * 1.25f
        val top = cy - rows.size * lineH / 2f
        val rowW = rows.map { r -> r.sumOf { widths[it].toDouble() }.toFloat() + gap * (r.size - 1) }
        val widest = rowW.maxOrNull() ?: 0f
        val total = toks.sumOf { it.length + 1 }.toFloat()
        var act = 0
        run {
            val pos = u * total
            var acc = 0f
            for (i in toks.indices) {
                acc += toks[i].length + 1
                if (pos < acc) { act = i; break }
                act = i
            }
        }
        val accent = accentFor(col)

        c.save()
        if (mode == "pop") {
            val x = (age / 0.3f).coerceIn(0f, 1f) - 1f
            val k1 = 1.70158f
            val eb = 1f + (k1 + 1f) * x * x * x + k1 * x * x
            val sc = 0.55f + 0.45f * eb
            c.scale(sc, sc, lw / 2f, cy)
            val al = (age / 0.1f).coerceIn(0f, 1f)
            c.saveLayerAlpha(0f, 0f, lw.toFloat(), lh.toFloat(), (al * 255).toInt())
        }
        var shown = if (mode == "type") (floor((u / 0.85f).coerceIn(0f, 1f) * total.toDouble()).toInt()) else Int.MAX_VALUE
        for (r in rows.indices) {
            val cyr = top + (r + 0.5f) * lineH
            val base = cyr - (fm.ascent + fm.descent) / 2f
            var x = if (mode == "type") (lw - widest) / 2f else (lw - rowW[r]) / 2f
            if (mode == "label") {
                boxP2.color = Color.argb(153, 0, 0, 0)
                c.drawRoundRect(RectF(x - 26f, cyr - lineH / 2f, x + rowW[r] + 26f, cyr + lineH / 2f), fs * 0.3f, fs * 0.3f, boxP2)
            }
            for (i in rows[r]) {
                val tk = toks[i]
                when (mode) {
                    "word" -> {
                        if (i == act) {
                            c.save()
                            c.scale(1.16f, 1.16f, x + widths[i] / 2f, cyr)
                            fancyText(c, tk, x, base, fs, accent, true)
                            c.restore()
                        } else fancyText(c, tk, x, base, fs, col, true)
                    }
                    "label" -> {
                        if (i == act) {
                            boxP2.color = accent
                            c.drawRoundRect(RectF(x - 14f, cyr - lineH * 0.42f, x + widths[i] + 14f, cyr + lineH * 0.42f), fs * 0.25f, fs * 0.25f, boxP2)
                            fancyText(c, tk, x, base, fs, Color.rgb(17, 17, 17), false)
                        } else fancyText(c, tk, x, base, fs, col, false)
                    }
                    "type" -> {
                        if (shown > 0) {
                            val n = min(tk.length, shown)
                            val part = tk.substring(0, n)
                            fancyText(c, part, x, base, fs, col, true)
                            if (n < tk.length || shown - tk.length - 1 < 0) {
                                if (floor(age * 3f).toInt() % 2 == 0) {
                                    boxP2.color = accent
                                    val cx = x + fancyP.measureText(part) + fs * 0.06f
                                    c.drawRect(cx, cyr - fs * 0.45f, cx + fs * 0.07f, cyr + fs * 0.45f, boxP2)
                                }
                            }
                            shown -= tk.length + 1
                        }
                    }
                    else -> fancyText(c, tk, x, base, fs, col, true)
                }
                x += widths[i] + gap
            }
        }
        if (mode == "pop") c.restore()
        c.restore()
    }

    private val boxP2 = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun build(text: String, size: Float, wmax: Int): StaticLayout {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = typeface
        p.textSize = size
        p.color = Color.WHITE
        return StaticLayout.Builder.obtain(text, 0, text.length, p, wmax)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
    }

    private fun layoutFor(text: String, size: Float, wmax: Int): StaticLayout {
        val key = "$size|$wmax|$text"
        val hit = layoutCache[key]
        if (hit != null) return hit
        var s = size
        var l = build(text, s, wmax)
        while (l.lineCount > 2 && s >= 34f) {
            s -= 4f
            l = build(text, s, wmax)
        }
        layoutCache[key] = l
        return l
    }

    private fun drawCentered(
        c: Canvas, text: String, size: Float, color: Int, cy: Float,
        stroke: Boolean = false, glow: Boolean = false, box: Boolean = false,
        upper: Boolean = true, wmax: Int = maxW
    ) {
        val txt = if (upper && !Cfg.hasCjk(text)) text.uppercase() else text
        val l = layoutFor(txt, size, wmax)
        val left = (lw - wmax) / 2f
        val top = cy - l.height / 2f
        c.save()
        c.translate(left, top)
        if (box) {
            var mw = 0f
            for (i in 0 until l.lineCount) mw = max(mw, l.getLineWidth(i))
            val rr = RectF(wmax / 2f - mw / 2f - 28f, -12f, wmax / 2f + mw / 2f + 28f, l.height + 8f)
            c.drawRoundRect(rr, 18f, 18f, boxP)
        }
        val p = l.paint
        if (glow) {
            p.style = Paint.Style.FILL
            p.color = color
            p.setShadowLayer(size * 0.35f, 0f, 0f, color)
            l.draw(c)
            p.clearShadowLayer()
        }
        if (stroke) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = size * 0.09f
            p.strokeJoin = Paint.Join.ROUND
            p.color = Color.BLACK
            l.draw(c)
        }
        p.style = Paint.Style.FILL
        p.color = color
        l.draw(c)
        c.restore()
    }

    private fun drawTextAt(
        c: Canvas, text: String, size: Float, color: Int, x: Float, cy: Float,
        mono: Boolean = false, align: Paint.Align = Paint.Align.LEFT, stroke: Boolean = false
    ) {
        textP.typeface = if (mono) Cfg.typeface(3) else typeface
        textP.textSize = size
        textP.textAlign = align
        val fm = textP.fontMetrics
        val base = cy - (fm.ascent + fm.descent) / 2f
        if (stroke) {
            textP.style = Paint.Style.STROKE
            textP.strokeWidth = size * 0.09f
            textP.strokeJoin = Paint.Join.ROUND
            textP.color = Color.BLACK
            c.drawText(text, x, base, textP)
        }
        textP.style = Paint.Style.FILL
        textP.color = color
        c.drawText(text, x, base, textP)
    }

    private fun drawDots(c: Canvas, cy: Float, color: Int) {
        glowP.color = alphaOf(color, 90)
        fillP.color = color
        for (k in -1..1) {
            val cx = lw / 2f + k * 70f
            c.drawCircle(cx, cy, 24f, glowP)
            c.drawCircle(cx, cy, 14f, fillP)
        }
    }

    /** Song title with the user's size / colour / position / alignment. autoY = the style's default centre line. */
    private fun drawTitle(c: Canvas, baseSize: Float, autoY: Float, stroke: Boolean) {
        var size = baseSize * o.titleScale
        val text = titleText()
        textP.typeface = typeface
        textP.textSize = size
        val maxW = lw - 120f
        val wdt = textP.measureText(text)
        if (wdt > maxW) size *= maxW / wdt
        val y = if (o.titleY <= 0) autoY else lh * o.titleY / 100f
        val (x, al) = when (o.titleAlign) {
            1 -> Pair(lw / 2f, Paint.Align.CENTER)
            2 -> Pair(lw - 60f, Paint.Align.RIGHT)
            else -> Pair(60f, Paint.Align.LEFT)
        }
        drawTextAt(c, text, size, o.titleColor, x, y, align = al, stroke = stroke)
    }

    private fun titleText(): String = if (Cfg.hasCjk(title)) title else title.uppercase()

    private fun drawLyricBlock(c: Canvas, prev: String, cur: String?, nxt: String, sec: String, hasLines: Boolean) {
        val ts = o.textScale
        val ks = zh / 720f
        val dim = Color.rgb(150, 154, 158)
        val green = Color.rgb(70, 255, 62)
        val hot = cur != null && hotWords.any { cur.uppercase().contains(it) }
        val col = if (hot) green else o.textColor
        val zy = zy0.toFloat()
        val zhf = zh.toFloat()

        if (o.showTitle && style != "rack") {
            drawTitle(c, 46f, 75f, true)
        }
        when (style) {
            "rack" -> {
                val small = max(ks, 0.8f)
                if (o.showTitle) drawTitle(c, 46f * small, zy + zhf * 0.12f, false)
                if (o.showSection && sec.isNotEmpty()) {
                    drawTextAt(c, sec.uppercase(), 30f * small, Color.rgb(33, 222, 255), 60f, zy + zhf * 0.25f, mono = true)
                }
                if (prev.isNotEmpty()) drawCentered(c, prev, 40f * ks * ts, dim, zy + zhf * 0.36f)
                if (nxt.isNotEmpty()) drawCentered(c, nxt, 40f * ks * ts, dim, zy + zhf * 0.82f)
                if (cur != null) {
                    drawCentered(c, cur, 104f * ks * ts, col, zy + zhf * 0.59f, glow = hot)
                } else if (hasLines) {
                    drawDots(c, zy + zhf * 0.59f, Color.rgb(47, 123, 255))
                }
            }
            "karaoke" -> {
                if (cur != null) drawCentered(c, cur, 120f * ts, col, zy + zhf * 0.5f, stroke = true, glow = hot)
            }
            "subtitle" -> {
                if (cur != null) {
                    drawCentered(c, cur, 54f * ts, col, zy + zhf * 0.5f, box = true, upper = false, wmax = (lw * 0.82f).toInt())
                }
            }
            "word", "label", "type", "pop" -> {
                if (cur != null) {
                    val sz = (if (style == "pop") 116f else if (style == "type") 92f else 100f) * ts
                    drawFancy(c, cur, style, sz, zy + zhf * 0.5f, col, curU, curAge)
                }
            }
            else -> {
                if (prev.isNotEmpty()) drawCentered(c, prev, 38f * ts, dim, zy + zhf * 0.17f)
                if (nxt.isNotEmpty()) drawCentered(c, nxt, 38f * ts, dim, zy + zhf * 0.84f)
                if (cur != null) {
                    drawCentered(c, cur, 100f * ts, col, zy + zhf * 0.5f, glow = true)
                } else if (hasLines) {
                    drawDots(c, zy + zhf * 0.5f, o.textColor)
                }
            }
        }
    }

    private fun drawProgress(c: Canvas, t: Double) {
        val py = if (style == "rack") (zy1 - 95f) else (lh - 100f)
        fillP.color = Color.rgb(10, 12, 13)
        c.drawRect(60f, py + 30f, lw - 60f, py + 38f, fillP)
        val frac = (t / max(dur, 0.001)).toFloat().coerceIn(0f, 1f)
        fillP.color = Color.rgb(70, 255, 62)
        c.drawRect(60f, py + 30f, 60f + (lw - 120f) * frac, py + 38f, fillP)
        drawTextAt(c, mmss(t), 26f, Color.rgb(70, 255, 62), 60f, py + 70f, mono = true)
        drawTextAt(c, mmss(dur), 26f, Color.rgb(139, 143, 147), lw - 60f, py + 70f, mono = true, align = Paint.Align.RIGHT)
    }

    private fun mmss(t: Double): String {
        val s = t.toInt().coerceAtLeast(0)
        return String.format("%02d:%02d", s / 60, s % 60)
    }
}
