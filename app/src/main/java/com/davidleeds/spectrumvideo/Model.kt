package com.davidleeds.spectrumvideo

import android.graphics.Color
import android.graphics.PointF
import android.graphics.Typeface
import kotlin.math.min

data class Cue(val s: Double, val e: Double, val t: String)

class Options {
    var sizeKey = "portrait"
    var quad: Array<PointF>? = null
    var bars = 8
    var palette = 0
    var lyricStyle = "rack"
    var fontIdx = 0
    var textScale = 1f
    var textColor: Int = Color.rgb(230, 228, 220)
    var highlight = ""
    var lyricPos = 0f
    var shade = 0.5f
    var showTitle = true
    var titleScale = 1f
    var titleColor: Int = Color.rgb(235, 232, 225)
    var titleY = 0          // 0 = automatic, 1..100 = percent of the screen height
    var titleAlign = 0      // 0 left, 1 centre, 2 right
    var showSection = true
    var showProgress = true
    var erase = true
    var flash = false
    var fast = true
    var offset = 0.5f
    var showBars = false
    var vu = false
    var spk = false
    var spkAmt = 0.8f
    val vuQ = ArrayList<Array<PointF>?>(listOf(null, null))
    var spkGeo: FloatArray? = null
    val spkMore = ArrayList<FloatArray>()

    fun resetFx() {
        quad = null
        vuQ.clear()
        vuQ.add(null)
        vuQ.add(null)
        spkGeo = null
        spkMore.clear()
    }
}

object Cfg {
    val sizeKeys = listOf("portrait", "landscape", "square")
    val sizeNames get() = listOf(T("세로 9:16", "Portrait 9:16"), T("가로 16:9", "Landscape 16:9"), T("정사각형 1:1", "Square 1:1"))
    val sizes: Map<String, Pair<Int, Int>> = mapOf(
        "portrait" to Pair(1080, 1920),
        "landscape" to Pair(1920, 1080),
        "square" to Pair(1080, 1080)
    )

    val paletteNames get() = listOf(T("Hi-fi (초록/하늘/파랑)", "Hi-fi (green/cyan/blue)"), T("Fire (노랑/빨강)", "Fire (yellow/red)"), T("Neon (분홍/보라)", "Neon (pink/purple)"), T("Ice (흰색/파랑)", "Ice (white/blue)"), T("McIntosh (하늘/초록/노랑/주황/빨강)", "McIntosh (cyan/green/yellow/orange/red)"))
    val palettes: List<List<IntArray>> = listOf(
        listOf(intArrayOf(82, 255, 46), intArrayOf(82, 255, 46), intArrayOf(46, 232, 255), intArrayOf(47, 123, 255)),
        listOf(intArrayOf(255, 230, 60), intArrayOf(255, 140, 30), intArrayOf(255, 50, 40)),
        listOf(intArrayOf(255, 70, 190), intArrayOf(170, 90, 255), intArrayOf(70, 200, 255)),
        listOf(intArrayOf(240, 250, 255), intArrayOf(120, 200, 255), intArrayOf(60, 120, 255)),
        listOf(intArrayOf(30, 200, 255), intArrayOf(30, 205, 50), intArrayOf(255, 225, 0), intArrayOf(255, 40, 30))
    )

    /** Index of the McIntosh palette: every segment row has its own colour (cyan at the bottom, red on top). */
    const val MC = 4

    private val mcStops = arrayOf(
        floatArrayOf(0f, 30f, 200f, 255f), floatArrayOf(0.14f, 30f, 200f, 255f), floatArrayOf(0.22f, 30f, 205f, 50f),
        floatArrayOf(0.5f, 130f, 225f, 25f), floatArrayOf(0.65f, 255f, 225f, 0f), floatArrayOf(0.8f, 255f, 140f, 10f),
        floatArrayOf(1f, 255f, 40f, 30f)
    )

    fun mcColor(t: Float): Int {
        val x = t.coerceIn(0f, 1f)
        for (i in 0 until mcStops.size - 1) {
            val a = mcStops[i]
            val b = mcStops[i + 1]
            if (x <= b[0]) {
                val f = if (b[0] - a[0] <= 0f) 0f else (x - a[0]) / (b[0] - a[0])
                return Color.rgb(
                    (a[1] + (b[1] - a[1]) * f).toInt(),
                    (a[2] + (b[2] - a[2]) * f).toInt(),
                    (a[3] + (b[3] - a[3]) * f).toInt()
                )
            }
        }
        val l = mcStops[mcStops.size - 1]
        return Color.rgb(l[1].toInt(), l[2].toInt(), l[3].toInt())
    }

    /** Default left/right VU windows (four corners each) and speaker (centre x, centre y, radius). */
    fun defaultFx(key: String): Pair<Array<Array<PointF>>, FloatArray> {
        val sz = sizes[key] ?: Pair(1080, 1920)
        val w = sz.first.toFloat()
        val h = sz.second.toFloat()
        fun q(vararg p: Float): Array<PointF> = Array(4) { PointF(p[it * 2] * w, p[it * 2 + 1] * h) }
        return if (key == "portrait") {
            Pair(
                arrayOf(
                    q(.02f, .20f, .365f, .165f, .365f, .285f, .015f, .355f),
                    q(.585f, .12f, 1f, .062f, 1f, .17f, .585f, .225f)
                ),
                floatArrayOf(.51f * w, .85f * h, .42f * w)
            )
        } else {
            Pair(
                arrayOf(
                    q(.05f, .06f, .35f, .06f, .35f, .28f, .05f, .28f),
                    q(.65f, .06f, .95f, .06f, .95f, .28f, .65f, .28f)
                ),
                floatArrayOf(.5f * w, .68f * h, .28f * min(w, h))
            )
        }
    }

    val styleKeys = listOf("rack", "karaoke", "subtitle", "neon", "word", "label", "type", "pop")
    val styleNames get() = listOf(T("랙 패널 (제목 + 앞뒤 가사)", "Rack panel (title + previous/next lines)"), T("큰 가사 한 줄 (윤곽선)", "Big single line (outlined)"), T("영화 자막", "Movie subtitle"), T("네온 (빛나는 글씨)", "Neon (glowing text)"),
        T("단어 하이라이트 (틱톡·쇼츠)", "Word highlight (TikTok/Shorts)"), T("라벨 박스 (둥근 박스)", "Label box (rounded)"), T("타자기 (한 글자씩)", "Typewriter (letter by letter)"), T("팝업 (통통 튀며 등장)", "Pop-in (bouncy)"))

    val fontNames get() = listOf(T("고딕 굵게", "Sans bold"), T("좁은 고딕 굵게", "Condensed sans bold"), T("명조 굵게", "Serif bold"), T("고정폭 굵게", "Monospace bold"))
    fun typeface(i: Int): Typeface = when (i) {
        0 -> Typeface.create("sans-serif", Typeface.BOLD)
        1 -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
        2 -> Typeface.create("serif", Typeface.BOLD)
        else -> Typeface.create("monospace", Typeface.BOLD)
    }

    val colorNames get() = listOf(T("흰색", "White"), T("노랑", "Yellow"), T("하늘", "Cyan"), T("초록", "Green"), T("분홍", "Pink"), T("주황", "Orange"))
    val colorValues = listOf(
        Color.rgb(230, 228, 220), Color.rgb(255, 224, 70), Color.rgb(33, 222, 255),
        Color.rgb(70, 255, 62), Color.rgb(255, 120, 200), Color.rgb(255, 150, 40)
    )

    fun defaultQuad(key: String): Array<PointF> {
        val sz = sizes[key] ?: Pair(1080, 1920)
        val w = sz.first.toFloat()
        val h = sz.second.toFloat()
        val l: Float
        val t: Float
        val r: Float
        val b: Float
        when (key) {
            "portrait" -> { l = .12f * w; t = .50f * h; r = .88f * w; b = .82f * h }
            "square" -> { l = .10f * w; t = .55f * h; r = .90f * w; b = .90f * h }
            else -> { l = .20f * w; t = .10f * h; r = .80f * w; b = .45f * h }
        }
        return arrayOf(PointF(l, t), PointF(r, t), PointF(r, b), PointF(l, b))
    }

    fun defaultLyricPos(style: String, key: String): Float = when (style) {
        "rack" -> if (key == "landscape") 1f else 0f
        "karaoke" -> 0.80f
        "subtitle" -> 0.93f
        "word", "label", "type", "pop" -> 0.80f
        else -> 0.06f
    }

    fun paletteColors(idx: Int, n: Int): IntArray {
        val stops = palettes[idx.coerceIn(0, palettes.size - 1)]
        return IntArray(n) { i ->
            val t = if (n <= 1) 0f else i / (n - 1f)
            val pos = t * (stops.size - 1)
            val a = pos.toInt().coerceAtMost(stops.size - 2)
            val f = pos - a
            val c0 = stops[a]
            val c1 = stops[a + 1]
            Color.rgb(
                (c0[0] + (c1[0] - c0[0]) * f).toInt(),
                (c0[1] + (c1[1] - c0[1]) * f).toInt(),
                (c0[2] + (c1[2] - c0[2]) * f).toInt()
            )
        }
    }

    fun hasCjk(s: String): Boolean = s.any { it.code > 0x2FF }
}
