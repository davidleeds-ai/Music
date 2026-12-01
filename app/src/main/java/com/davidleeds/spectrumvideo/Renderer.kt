package com.davidleeds.spectrumvideo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.provider.OpenableColumns
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

object ImageTools {

    fun displayName(ctx: Context, uri: Uri?): String {
        if (uri == null) return ""
        var name = ""
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: ""
            }
        } catch (e: Exception) {
            // ignore
        }
        if (name.isEmpty()) name = uri.lastPathSegment ?: ""
        val dot = name.lastIndexOf('.')
        if (dot > 0) name = name.substring(0, dot)
        return name.replace('_', ' ').trim()
    }

    private fun orientation(ctx: Context, uri: Uri): Int {
        return try {
            ctx.contentResolver.openInputStream(uri)!!.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    /** Decode an image (EXIF rotation applied) no larger than needed to cover tw x th. */
    fun load(ctx: Context, uri: Uri, tw: Int, th: Int): Bitmap {
        val ori = orientation(ctx, uri)
        val b = BitmapFactory.Options()
        b.inJustDecodeBounds = true
        ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, b) }
        val swap = ori == ExifInterface.ORIENTATION_ROTATE_90 || ori == ExifInterface.ORIENTATION_ROTATE_270 ||
            ori == ExifInterface.ORIENTATION_TRANSPOSE || ori == ExifInterface.ORIENTATION_TRANSVERSE
        val bw = if (swap) b.outHeight else b.outWidth
        val bh = if (swap) b.outWidth else b.outHeight
        var s = 1
        while (bw / (s * 2) >= tw && bh / (s * 2) >= th) s *= 2
        val o = BitmapFactory.Options()
        o.inSampleSize = s
        val bmp = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
            ?: throw IllegalStateException(T("이미지를 열 수 없습니다.", "Cannot open the image."))
        val m = Matrix()
        when (ori) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(-90f); m.postScale(-1f, 1f) }
            else -> return bmp
        }
        val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (r !== bmp) bmp.recycle()
        return r
    }

    /** Scale to cover w x h, cropping; [offset] 0..1 picks which part of the cropped axis stays. */
    fun cover(src: Bitmap, w: Int, h: Int, offset: Float): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val sc = max(w / src.width.toFloat(), h / src.height.toFloat())
        val ox = (src.width * sc - w) * offset.coerceIn(0f, 1f)
        val oy = (src.height * sc - h) * offset.coerceIn(0f, 1f)
        val m = Matrix()
        m.postScale(sc, sc)
        m.postTranslate(-ox, -oy)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        Canvas(out).drawBitmap(src, m, p)
        return out
    }
}

/** EGL context that renders into the encoder's input surface. */
class Egl(target: Surface) {
    private val dpy: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val ctx: EGLContext
    private val surf: EGLSurface

    init {
        val v = IntArray(2)
        if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) throw IllegalStateException(T("EGL 초기화 실패", "EGL initialization failed"))
        val attr = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        EGL14.eglChooseConfig(dpy, attr, 0, cfgs, 0, 1, num, 0)
        if (num[0] <= 0 || cfgs[0] == null) throw IllegalStateException(T("EGL 설정을 찾을 수 없습니다.", "No EGL config found."))
        val cattr = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, cattr, 0)
        surf = EGL14.eglCreateWindowSurface(dpy, cfgs[0], target, intArrayOf(EGL14.EGL_NONE), 0)
    }

    fun makeCurrent() {
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
    }

    fun setPresentationTime(nanos: Long) {
        EGLExt.eglPresentationTimeANDROID(dpy, surf, nanos)
    }

    fun swap() {
        EGL14.eglSwapBuffers(dpy, surf)
    }

    fun release() {
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf)
        EGL14.eglDestroyContext(dpy, ctx)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(dpy)
    }
}

/** Draws a full-screen textured quad from a Bitmap. */
class TexRender(private val w: Int, private val h: Int) {
    private val prog: Int
    private val tex: Int
    private val aPos: Int
    private val aTex: Int
    private val uTex: Int
    private val buf: FloatBuffer
    private var uploaded = false

    init {
        val vs = "attribute vec4 aPos;attribute vec2 aTex;varying vec2 vTex;" +
            "void main(){gl_Position=aPos;vTex=aTex;}"
        val fs = "precision mediump float;varying vec2 vTex;uniform sampler2D uTex;" +
            "void main(){gl_FragColor=texture2D(uTex,vTex);}"
        prog = link(compile(GLES20.GL_VERTEX_SHADER, vs), compile(GLES20.GL_FRAGMENT_SHADER, fs))
        aPos = GLES20.glGetAttribLocation(prog, "aPos")
        aTex = GLES20.glGetAttribLocation(prog, "aTex")
        uTex = GLES20.glGetUniformLocation(prog, "uTex")
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        tex = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val data = floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f
        )
        buf = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(data)
        buf.position(0)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException(T("셰이더 컴파일 실패: ", "Shader compile failed: ") + GLES20.glGetShaderInfoLog(s))
        return s
    }

    private fun link(v: Int, f: Int): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException(T("셰이더 링크 실패", "Shader link failed"))
        return p
    }

    fun draw(bmp: Bitmap) {
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        if (!uploaded) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            uploaded = true
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
        }
        GLES20.glUniform1i(uTex, 0)
        buf.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glEnableVertexAttribArray(aPos)
        buf.position(2)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}

/** H.264 encoder fed through an input Surface. Writes a video-only MP4. */
class VideoEnc(w: Int, h: Int, fps: Int, bitrate: Int, out: File) {
    private val codec: MediaCodec
    val surface: Surface
    private val muxer: MediaMuxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var started = false
    private val info = MediaCodec.BufferInfo()

    init {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
    }

    fun drain(eos: Boolean) {
        if (eos) codec.signalEndOfInputStream()
        var idle = 0
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, if (eos) 10_000L else 0L)
            if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos) return
                idle++
                if (idle > 1000) throw IllegalStateException(T("인코더가 응답하지 않습니다.", "The encoder is not responding."))
            } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
                started = true
            } else if (oi >= 0) {
                idle = 0
                val ob = codec.getOutputBuffer(oi)!!
                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                if (info.size > 0 && started) {
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    muxer.writeSampleData(track, ob, info)
                }
                codec.releaseOutputBuffer(oi, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
            }
        }
    }

    fun release() {
        try { codec.stop() } catch (e: Exception) { }
        codec.release()
        surface.release()
        try { if (started) muxer.stop() } catch (e: Exception) { }
        muxer.release()
    }
}

object Renderer {

    private fun even(x: Float): Int = max(2, ((x / 2f).roundToInt()) * 2)

    fun render(
        ctx: Context,
        o: Options,
        audioUri: Uri,
        imageUri: Uri,
        lyrMode: Int,
        lyrUri: Uri?,
        t0: Double,
        t1: Double,
        cancel: () -> Boolean,
        progress: (Float, String) -> Unit
    ): File {
        val cache = ctx.cacheDir
        val stamp = System.currentTimeMillis()
        val pcmFile = File(cache, "pcm_$stamp.raw")
        val vTmp = File(cache, "v_$stamp.mp4")
        val aTmp = File(cache, "a_$stamp.m4a")
        val outFile = File(cache, "out_$stamp.mp4")
        var ok = false
        try {
            progress(0f, T("음악 읽는 중", "Reading music"))
            val pcm = AudioTools.decode(ctx, audioUri, pcmFile, cancel) { p -> progress(p * 0.10f, T("음악 읽는 중", "Reading music")) }
            val dur = pcm.seconds
            if (dur < 0.5) throw IllegalStateException(T("음악이 너무 짧습니다.", "The music is too short."))

            val fps = if (o.fast) 24 else 30
            val nf = ceil(dur * fps).toInt()
            val (lw, lh) = Cfg.sizes[o.sizeKey]!!
            val k = if (o.fast) 2f / 3f else 1f
            val pw = even(lw * k)
            val ph = even(lh * k)

            progress(0.10f, T("소리 분석 중", "Analyzing audio"))
            val an = AudioTools.analyze(pcm, fps, nf, o.bars, cancel)
            val fxT = AudioTools.fxTracks(an, fps)

            progress(0.14f, T("가사/이미지 준비 중", "Preparing lyrics/image"))
            val lyr = Lyrics.load(ctx, audioUri, lyrMode, lyrUri, t0, t1, dur)
            val sp = Lyrics.split(lyr.cues)
            val raw = ImageTools.load(ctx, imageUri, pw, ph)
            val photo = ImageTools.cover(raw, pw, ph, o.offset)
            raw.recycle()
            val scene = Scene(o, pw, ph, photo, sp.first, sp.second, ImageTools.displayName(ctx, audioUri), dur)
            photo.recycle()

            val frame = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frame)
            val enc = VideoEnc(pw, ph, fps, if (o.fast) 4_000_000 else 8_000_000, vTmp)
            var egl: Egl? = null
            try {
                egl = Egl(enc.surface)
                egl.makeCurrent()
                val tr = TexRender(pw, ph)
                for (f in 0 until nf) {
                    if (cancel()) throw InterruptedException()
                    val t = f.toDouble() / fps
                    scene.drawFrame(canvas, t, an.lvl[f], an.peak[f], an.kick[f], fxT.first[f], fxT.second[f], fxT.third[f])
                    tr.draw(frame)
                    egl.setPresentationTime(f * 1_000_000_000L / fps)
                    egl.swap()
                    enc.drain(false)
                    if (f % 6 == 0) progress(0.15f + 0.75f * f / nf, T("영상 만드는 중", "Rendering video"))
                }
                enc.drain(true)
            } finally {
                try { egl?.release() } catch (e: Exception) { }
                enc.release()
                frame.recycle()
            }

            progress(0.90f, T("소리 인코딩 중", "Encoding audio"))
            AudioTools.encodeAac(pcm, aTmp, cancel) { p -> progress(0.90f + p * 0.06f, T("소리 인코딩 중", "Encoding audio")) }

            progress(0.97f, T("영상과 소리 합치는 중", "Muxing video and audio"))
            mux(vTmp, aTmp, outFile, cancel)
            progress(1f, T("완료", "Done"))
            ok = true
            return outFile
        } finally {
            pcmFile.delete()
            vTmp.delete()
            aTmp.delete()
            if (!ok) outFile.delete()
        }
    }

    private fun firstTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith(prefix)) return i
        }
        return -1
    }

    private fun mux(video: File, audio: File, out: File, cancel: () -> Boolean) {
        val ve = MediaExtractor()
        val ae = MediaExtractor()
        val mx = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            ve.setDataSource(video.path)
            ae.setDataSource(audio.path)
            val vi = firstTrack(ve, "video/")
            val ai = firstTrack(ae, "audio/")
            if (vi < 0 || ai < 0) throw IllegalStateException(T("합치기 실패: 트랙 없음", "Mux failed: track missing"))
            ve.selectTrack(vi)
            ae.selectTrack(ai)
            val vt = mx.addTrack(ve.getTrackFormat(vi))
            val at = mx.addTrack(ae.getTrackFormat(ai))
            mx.start()
            started = true
            val buf = ByteBuffer.allocate(2 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (cancel()) throw InterruptedException()
                val vtime = ve.sampleTime
                val atime = ae.sampleTime
                if (vtime < 0 && atime < 0) break
                val useVideo = vtime >= 0 && (atime < 0 || vtime <= atime)
                val ex = if (useVideo) ve else ae
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) {
                    ex.advance()
                    continue
                }
                info.set(0, n, ex.sampleTime, ex.sampleFlags)
                mx.writeSampleData(if (useVideo) vt else at, buf, info)
                ex.advance()
            }
        } finally {
            ve.release()
            ae.release()
            try { if (started) mx.stop() } catch (e: Exception) { }
            mx.release()
        }
    }
}
