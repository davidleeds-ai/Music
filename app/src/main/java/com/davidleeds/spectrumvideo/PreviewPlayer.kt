package com.davidleeds.spectrumvideo

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaPlayer
import android.net.Uri
import java.io.File
import kotlin.math.ceil

/** Plays the music and draws the real moving video (bars, VU, speakers, lyrics) into the preview. */
class PreviewPlayer(private val act: Activity, private val view: PreviewView) {

    @Volatile private var token = 0
    var playing = false
        private set
    private var mp: MediaPlayer? = null
    private var frame: Bitmap? = null

    // cache so that pressing preview again does not re-analyse the same song
    private var cUri: Uri? = null
    private var cBars = -1
    private var cAn: Analysis? = null
    private var cFx: Triple<FloatArray, FloatArray, FloatArray>? = null
    private var cDur = 0.0
    private val fps = 30

    fun stop() {
        token++
        playing = false
        try { mp?.stop() } catch (e: Exception) { }
        try { mp?.release() } catch (e: Exception) { }
        mp = null
        view.showFrame(null)
        frame?.recycle()
        frame = null
    }

    fun start(
        o: Options, audio: Uri, mode: Int, lyr: Uri?, t0: Double, t1: Double,
        onStatus: (String) -> Unit, onEnd: () -> Unit
    ) {
        stop()
        val raw = view.rawImage()
        if (raw == null) {
            onStatus(T("먼저 배경 이미지를 선택하세요.", "Choose a background image first."))
            onEnd()
            return
        }
        playing = true
        val my = token
        val bars = o.bars
        val sz = Cfg.sizes[o.sizeKey]!!
        val k = 0.4f
        val pw = (sz.first * k).toInt() / 2 * 2
        val ph = (sz.second * k).toInt() / 2 * 2
        fun ui(msg: String) = act.runOnUiThread { if (token == my) onStatus(msg) }
        Thread {
            try {
                if (cUri != audio || cBars != bars || cAn == null) {
                    val f = File(act.cacheDir, "pcm_preview.raw")
                    ui(T("미리보기: 음악 읽는 중…", "Preview: reading music…"))
                    val pcm = AudioTools.decode(act, audio, f, { token != my }) { }
                    val dur = pcm.seconds
                    if (dur < 0.5) throw IllegalStateException(T("음악이 너무 짧습니다.", "The music is too short."))
                    ui(T("미리보기: 소리 분석 중…", "Preview: analyzing audio…"))
                    val nf = ceil(dur * fps).toInt()
                    val an = AudioTools.analyze(pcm, fps, nf, bars, { token != my })
                    cFx = AudioTools.fxTracks(an, fps)
                    cAn = an
                    cDur = dur
                    cUri = audio
                    cBars = bars
                    try { f.delete() } catch (e: Exception) { }
                }
                if (token != my) return@Thread
                ui(T("미리보기: 가사 준비 중…", "Preview: preparing lyrics…"))
                val ly = Lyrics.load(act, audio, mode, lyr, t0, t1, cDur)
                val sp = Lyrics.split(ly.cues)
                val photo = ImageTools.cover(raw, pw, ph, o.offset)
                val scene = Scene(o, pw, ph, photo, sp.first, sp.second, ImageTools.displayName(act, audio), cDur)
                photo.recycle()
                val an = cAn!!
                val fx = cFx!!
                act.runOnUiThread {
                    if (token != my) return@runOnUiThread
                    try {
                        val fb = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                        frame = fb
                        val canvas = Canvas(fb)
                        val m = MediaPlayer()
                        mp = m
                        m.setDataSource(act, audio)
                        m.setOnCompletionListener { if (token == my) { stop(); onEnd() } }
                        m.prepare()
                        m.start()
                        onStatus(T("미리보기 재생 중", "Playing preview"))
                        val tick = object : Runnable {
                            override fun run() {
                                if (token != my) return
                                val mm = mp ?: return
                                val t = mm.currentPosition / 1000.0
                                val n = an.lvl.size
                                val f = (t * fps).toInt().coerceIn(0, n - 1)
                                scene.drawFrame(canvas, t, an.lvl[f], an.peak[f], an.kick[f], fx.first[f], fx.second[f], fx.third[f])
                                view.showFrame(fb)
                                view.postOnAnimation(this)
                            }
                        }
                        view.postOnAnimation(tick)
                    } catch (e: Throwable) {
                        stop()
                        onStatus(T("미리보기 실패: ", "Preview failed: ") + (e.message ?: e.javaClass.simpleName))
                        onEnd()
                    }
                }
            } catch (e: Throwable) {
                if (token == my) {
                    act.runOnUiThread {
                        stop()
                        onStatus(T("미리보기 실패: ", "Preview failed: ") + (e.message ?: e.javaClass.simpleName))
                        onEnd()
                    }
                }
            }
        }.start()
    }
}
