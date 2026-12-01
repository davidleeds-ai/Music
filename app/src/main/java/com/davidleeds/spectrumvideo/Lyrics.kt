package com.davidleeds.spectrumvideo

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.charset.Charset
import kotlin.math.max

class Loaded(val cues: List<Cue>, val info: String)

object Lyrics {
    private val srtTime = Regex("""(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*(\d+):(\d+):(\d+)[,.](\d+)""")
    private val lrcLine = Regex("""^\[(\d+):(\d+(?:\.\d+)?)\](.*)$""")

    private fun tsec(h: String, m: String, s: String, ms: String): Double =
        h.toInt() * 3600 + m.toInt() * 60 + s.toInt() + ms.padEnd(3, '0').take(3).toInt() / 1000.0

    fun parseSrt(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        for (block in text.replace("\r", "").trim().split(Regex("\n\\s*\n"))) {
            val rows = block.split("\n")
            for (i in rows.indices) {
                val m = srtTime.find(rows[i].trim()) ?: continue
                val g = m.groupValues
                val body = rows.drop(i + 1).joinToString(" ") { it.trim() }.trim()
                out.add(Cue(tsec(g[1], g[2], g[3], g[4]), tsec(g[5], g[6], g[7], g[8]), body))
                break
            }
        }
        return out
    }

    fun parseLrc(text: String): List<Cue> {
        val pts = ArrayList<Pair<Double, String>>()
        for (r in text.replace("\r", "").split("\n")) {
            val m = lrcLine.find(r.trim()) ?: continue
            pts.add(Pair(m.groupValues[1].toInt() * 60 + m.groupValues[2].toDouble(), m.groupValues[3].trim()))
        }
        pts.sortBy { it.first }
        return pts.mapIndexed { i, p ->
            Cue(p.first, if (i + 1 < pts.size) pts[i + 1].first else p.first + 5.0, p.second)
        }
    }

    private fun isMark(r: String) = r.startsWith("[") && r.endsWith("]")

    /** Lyrics without timing: spread the lines over the song by length (approximate). */
    fun untimed(text: String, t0: Double, t1: Double): List<Cue> {
        val rows = text.replace("\r", "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val lyr = rows.filter { !isMark(it) }
        if (lyr.isEmpty()) return emptyList()
        val w = lyr.map { it.length + 8.0 }
        val tot = w.sum()
        val span = max(1.0, t1 - t0)
        val starts = ArrayList<Double>()
        var acc = 0.0
        for (wi in w) {
            starts.add(t0 + span * acc / tot)
            acc += wi
        }
        val ends = starts.drop(1) + listOf(t1)
        val out = ArrayList<Cue>()
        var li = 0
        for (r in rows) {
            if (isMark(r)) {
                val ts = if (li < starts.size) starts[li] else t1
                out.add(Cue(ts, ts, r))
            } else {
                out.add(Cue(starts[li], ends[li], r))
                li++
            }
        }
        return out
    }

    fun textToCues(text: String, t0: Double, t1: Double): Pair<List<Cue>, Boolean> {
        if (text.contains("-->")) {
            val c = parseSrt(text)
            if (c.isNotEmpty()) return Pair(c, true)
        }
        val l = parseLrc(text)
        if (l.isNotEmpty()) return Pair(l, true)
        return Pair(untimed(text, t0, t1), false)
    }

    fun readText(ctx: Context, uri: Uri): String {
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        var s = String(bytes, Charsets.UTF_8)
        if (s.contains('�')) s = String(bytes, Charset.forName("EUC-KR"))
        return s.removePrefix("﻿")
    }

    /** Timed lyrics stored as a text/subtitle track inside the audio file (best effort). */
    fun embedded(ctx: Context, uri: Uri): List<Cue> {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!(mime.startsWith("text/") || mime.contains("subrip") || mime.contains("3gpp-tt"))) continue
                ex.selectTrack(i)
                val times = ArrayList<Long>()
                val texts = ArrayList<String>()
                val buf = ByteBuffer.allocate(1 shl 16)
                while (true) {
                    buf.clear()
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) break
                    val bytes = ByteArray(n)
                    buf.position(0)
                    buf.limit(n)
                    buf.get(bytes)
                    val text = if (mime.contains("subrip") || n < 2) {
                        String(bytes, Charsets.UTF_8)
                    } else {
                        val len = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
                        String(bytes, 2, minOf(len, n - 2), Charsets.UTF_8)
                    }
                    times.add(ex.sampleTime)
                    texts.add(text.trim())
                    ex.advance()
                }
                val cues = ArrayList<Cue>()
                for (k in texts.indices) {
                    if (texts[k].isEmpty()) continue
                    val s = times[k] / 1_000_000.0
                    val e = if (k + 1 < times.size) times[k + 1] / 1_000_000.0 else s + 4.0
                    cues.add(Cue(s, e, texts[k]))
                }
                if (cues.isNotEmpty()) return cues
                ex.unselectTrack(i)
            }
        } catch (e: Exception) {
            // no readable subtitle track
        } finally {
            ex.release()
        }
        return emptyList()
    }

    fun load(ctx: Context, audio: Uri?, mode: Int, file: Uri?, t0: Double, t1raw: Double, dur: Double): Loaded {
        if (mode == 2) return Loaded(emptyList(), "")
        val a = if (t0 > 0) t0 else 0.0
        var b = if (t1raw > 0) t1raw else dur
        if (b <= a) b = dur
        if (mode == 1) {
            if (file == null) return Loaded(emptyList(), "")
            val r = textToCues(readText(ctx, file), a, b)
            val how = if (r.second) T("타이밍 있음", "timed") else T("타이밍 없음: 곡 길이에 맞춰 균등 배분", "no timing: spread evenly over the song")
            return Loaded(r.first, if (r.first.isEmpty()) "" else T("가사 파일 ($how)", "Lyrics file ($how)"))
        }
        if (audio != null) {
            val c = embedded(ctx, audio)
            if (c.isNotEmpty()) return Loaded(c, T("음악 파일 속 자막 트랙 (타이밍 있음)", "Subtitle track in the music file (timed)"))
        }
        return Loaded(emptyList(), "")
    }

    fun split(cues: List<Cue>): Pair<List<Cue>, List<Pair<Double, String>>> {
        val lines = cues.filter { it.t.isNotEmpty() && !isMark(it.t) }
        val marks = cues.filter { isMark(it.t) }.map { Pair(it.s, it.t.trim('[', ']')) }
        return Pair(lines, marks)
    }
}
