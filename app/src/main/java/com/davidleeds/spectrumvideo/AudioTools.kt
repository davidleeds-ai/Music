package com.davidleeds.spectrumvideo

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

class Pcm(val sampleRate: Int, val channels: Int, val mono: ShortArray, val file: File) {
    val seconds: Double get() = mono.size.toDouble() / sampleRate
}

class Analysis(val lvl: Array<FloatArray>, val peak: Array<FloatArray>, val kick: FloatArray)

class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2)
    private val sinT = FloatArray(n / 2)
    private val rev = IntArray(n)

    init {
        for (i in 0 until n / 2) {
            val a = -2.0 * PI * i / n
            cosT[i] = cos(a).toFloat()
            sinT[i] = kotlin.math.sin(a).toFloat()
        }
        var bits = 0
        while ((1 shl bits) < n) bits++
        for (i in 0 until n) {
            var r = 0
            var x = i
            for (b in 0 until bits) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            rev[i] = r
        }
    }

    fun run(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]
                    val wi = sinT[k]
                    val tr = re[j + half] * wr - im[j + half] * wi
                    val ti = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - tr
                    im[j + half] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                i += size
            }
            size *= 2
        }
    }
}

object AudioTools {

    /** Decode any supported audio file to 16-bit PCM. Raw PCM goes to [out]; a mono copy is kept in memory. */
    fun decode(ctx: Context, uri: Uri, out: File, cancel: () -> Boolean, onProgress: (Float) -> Unit): Pcm {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                track = i
                fmt = f
                break
            }
        }
        if (track < 0 || fmt == null) {
            ex.release()
            throw IllegalStateException(T("음악 트랙을 찾을 수 없습니다.", "No audio track found."))
        }
        ex.selectTrack(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(fmt, null, null, 0)
        dec.start()

        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        var mono = ShortArray(sr * 60)
        var n = 0
        val os = BufferedOutputStream(FileOutputStream(out), 1 shl 16)
        try {
            while (!outDone) {
                if (cancel()) throw InterruptedException()
                if (!inDone) {
                    val ii = dec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val b = dec.getInputBuffer(ii)!!
                        val sz = ex.readSampleData(b, 0)
                        if (sz < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    if (info.size > 0) {
                        val ob = dec.getOutputBuffer(oi)!!
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val cnt = sb.remaining()
                        val arr = ShortArray(cnt)
                        sb.get(arr)
                        val bb = ByteBuffer.allocate(cnt * 2).order(ByteOrder.LITTLE_ENDIAN)
                        bb.asShortBuffer().put(arr)
                        os.write(bb.array())
                        val frames = cnt / ch
                        if (n + frames > mono.size) mono = mono.copyOf(max(mono.size * 2, n + frames))
                        for (k in 0 until frames) {
                            var s = 0
                            for (c in 0 until ch) s += arr[k * ch + c]
                            mono[n++] = (s / ch).toShort()
                        }
                        if (durUs > 0) onProgress((info.presentationTimeUs.toFloat() / durUs).coerceIn(0f, 1f))
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = dec.outputFormat
                    sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        } finally {
            os.close()
            try { dec.stop() } catch (e: Exception) { }
            dec.release()
            ex.release()
        }
        return Pcm(sr, ch, mono.copyOf(n), out)
    }

    fun analyze(pcm: Pcm, fps: Int, nf: Int, bands: Int, cancel: () -> Boolean): Analysis {
        val size = 2048
        val bins = size / 2 + 1
        val fft = Fft(size)
        val win = FloatArray(size) { i ->
            (0.42 - 0.5 * cos(2 * PI * i / (size - 1)) + 0.08 * cos(4 * PI * i / (size - 1))).toFloat()
        }
        val re = FloatArray(size)
        val im = FloatArray(size)
        val prev = FloatArray(bins)
        val byteV = FloatArray(bins)
        val nyq = pcm.sampleRate / 2f
        val ba = IntArray(bands)
        val bb = IntArray(bands)
        for (i in 0 until bands) {
            val f0 = 60.0 * (12000.0 / 60.0).pow(i.toDouble() / bands)
            val f1 = 60.0 * (12000.0 / 60.0).pow((i + 1.0) / bands)
            ba[i] = floor(f0 / nyq * bins).toInt().coerceIn(0, bins - 2)
            bb[i] = max(ba[i] + 1, ceil(f1 / nyq * bins).toInt()).coerceAtMost(bins)
        }
        val raw = Array(nf) { FloatArray(bands) }
        val bass = FloatArray(nf)
        val mono = pcm.mono
        for (f in 0 until nf) {
            if (f % 64 == 0 && cancel()) throw InterruptedException()
            val start = f.toLong() * pcm.sampleRate / fps - size / 2
            for (i in 0 until size) {
                val idx = start + i
                re[i] = if (idx >= 0 && idx < mono.size) mono[idx.toInt()] / 32768f * win[i] else 0f
                im[i] = 0f
            }
            fft.run(re, im)
            for (k in 0 until bins) {
                val m = sqrt(re[k] * re[k] + im[k] * im[k]) / size
                prev[k] = 0.7f * prev[k] + 0.3f * m
                byteV[k] = ((20f * log10(prev[k] + 1e-9f) + 100f) / 70f).coerceIn(0f, 1f)
            }
            for (i in 0 until bands) {
                var s = 0f
                for (k in ba[i] until bb[i]) s += byteV[k]
                val mean = s / (bb[i] - ba[i])
                raw[f][i] = mean.pow(1.45f) * (1f + i * 0.06f * 8f / bands)
            }
            var bs = 0f
            for (k in 1..8) bs += byteV[k]
            bass[f] = bs / 8f
        }
        // per band normalisation so every band can reach the top
        for (i in 0 until bands) {
            val col = FloatArray(nf) { raw[it][i] }
            col.sort()
            val p = col[(0.98f * (nf - 1)).toInt().coerceIn(0, nf - 1)]
            for (f in 0 until nf) raw[f][i] = (raw[f][i] / max(p, 1e-3f) * 0.93f).coerceIn(0f, 1f)
        }
        val lvl = Array(nf) { FloatArray(bands) }
        val peak = Array(nf) { FloatArray(bands) }
        val l = FloatArray(bands)
        val pk = FloatArray(bands)
        val pv = FloatArray(bands)
        for (f in 0 until nf) {
            for (i in 0 until bands) {
                val v = raw[f][i]
                l[i] = if (v > l[i]) v else l[i] * 0.84f + v * 0.16f
                if (l[i] >= pk[i]) {
                    pk[i] = l[i]
                    pv[i] = 0f
                } else {
                    pv[i] += 0.0018f
                    pk[i] = max(0f, pk[i] - pv[i])
                }
                lvl[f][i] = l[i]
                peak[f][i] = pk[i]
            }
        }
        val kick = FloatArray(nf)
        var bavg = 0f
        var last = -9.0
        for (f in 0 until nf) {
            val t = f.toDouble() / fps
            if (bass[f] - bavg > 0.07f && bass[f] > 0.55f && t - last > 0.18) last = t
            kick[f] = max(0.0, 1.0 - (t - last) / 0.24).toFloat()
            bavg = bavg * 0.95f + bass[f] * 0.05f
        }
        return Analysis(lvl, peak, kick)
    }

    /** Needle positions (left = low bands, right = high bands) and speaker push per frame, with spring smoothing.
     *  Needles are auto-gained around the song's median so loud songs still swing; the speaker follows bass onsets. */
    fun fxTracks(an: Analysis, fps: Int = 30): Triple<FloatArray, FloatArray, FloatArray> {
        val nf = an.lvl.size
        val vl = FloatArray(nf)
        val vr = FloatArray(nf)
        val sp = FloatArray(nf)
        val loA = FloatArray(nf)
        val hiA = FloatArray(nf)
        val bassA = FloatArray(nf)
        for (f in 0 until nf) {
            val l = an.lvl[f]
            val bands = l.size
            val half = max(1, bands / 2)
            var lo = 0f
            for (i in 0 until half) lo += l[i]
            lo /= half
            var hi = lo
            if (bands > half) {
                hi = 0f
                for (i in half until bands) hi += l[i]
                hi /= (bands - half)
            }
            loA[f] = lo * 1.35f
            hiA[f] = hi * 1.6f
            bassA[f] = (l[0] + (if (bands > 1) l[1] else l[0])) / 2f
        }
        fun pct(a: FloatArray, q: Double): Float {
            if (a.isEmpty()) return 0f
            val s = a.copyOf(); s.sort()
            return s[min(s.size - 1, (s.size * q).toInt())]
        }
        val both = FloatArray(nf * 2)
        for (i in 0 until nf) { both[i] = loA[i]; both[nf + i] = hiA[i] }
        val med = pct(both, 0.5)
        val span = max(pct(both, 0.95) - pct(both, 0.05), 0.12f)
        val flux = FloatArray(nf)
        for (i in 2 until nf) flux[i] = max(0f, bassA[i] - min(bassA[i - 1], bassA[i - 2]))
        val lof = pct(flux, 0.55)
        val hif = max(pct(flux, 0.95), 0.02f)
        val dec = Math.exp(-1.0 / max(1, fps) / 0.14).toFloat()
        var env = 0f
        var pl = 0f
        var ll = 0f
        var pr = 0f
        var lr = 0f
        var ps = 0f
        var ls = 0f
        for (f in 0 until nf) {
            val tl = (0.55f + 0.9f * (loA[f] - med) / span).coerceIn(0f, 1f)
            val tr = (0.55f + 0.9f * (hiA[f] - med) / span).coerceIn(0f, 1f)
            val hit = ((flux[f] - lof) / (hif - lof + 1e-6f)).coerceIn(0f, 1f)
            env = max(env * dec, hit)
            val ts = (0.18f * (0.55f * bassA[f] + 0.75f * an.kick[f]) + 0.95f * env).coerceIn(0f, 1f)
            ll = ll * 0.62f + (tl - pl) * 0.30f
            pl = (pl + ll).coerceIn(0f, 1.08f)
            lr = lr * 0.62f + (tr - pr) * 0.30f
            pr = (pr + lr).coerceIn(0f, 1.08f)
            ls = ls * 0.5f + (ts - ps) * 0.5f
            ps = (ps + ls).coerceIn(0f, 1f)
            vl[f] = pl
            vr[f] = pr
            sp[f] = ps
        }
        return Triple(vl, vr, sp)
    }

    private fun readFully(input: InputStream, arr: ByteArray, size: Int): Int {
        var got = 0
        while (got < size) {
            val r = input.read(arr, got, size - got)
            if (r <= 0) break
            got += r
        }
        return got
    }

    /** Encode the decoded PCM to an AAC .m4a file. */
    fun encodeAac(pcm: Pcm, out: File, cancel: () -> Boolean, onProgress: (Float) -> Unit) {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.sampleRate, pcm.channels)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val bytesPerFrame = 2 * pcm.channels
        val chunk = (16384 / bytesPerFrame) * bytesPerFrame
        val tmp = ByteArray(chunk)
        val input = FileInputStream(pcm.file)
        val info = MediaCodec.BufferInfo()
        var totalFrames = 0L
        val allFrames = pcm.mono.size.toLong().coerceAtLeast(1L)
        var inDone = false
        var outDone = false
        var track = -1
        var started = false
        try {
            while (!outDone) {
                if (cancel()) throw InterruptedException()
                if (!inDone) {
                    val ii = enc.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val b = enc.getInputBuffer(ii)!!
                        b.clear()
                        val want = minOf(chunk, b.capacity() / bytesPerFrame * bytesPerFrame)
                        val got = readFully(input, tmp, want)
                        val pts = totalFrames * 1_000_000L / pcm.sampleRate
                        if (got <= 0) {
                            enc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            b.put(tmp, 0, got)
                            enc.queueInputBuffer(ii, 0, got, pts, 0)
                            totalFrames += got / bytesPerFrame
                            onProgress((totalFrames.toFloat() / allFrames).coerceIn(0f, 1f))
                        }
                    }
                }
                val oi = enc.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val ob = enc.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        muxer.writeSampleData(track, ob, info)
                    }
                    enc.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(enc.outputFormat)
                    muxer.start()
                    started = true
                }
            }
        } finally {
            input.close()
            try { enc.stop() } catch (e: Exception) { }
            enc.release()
            try { if (started) muxer.stop() } catch (e: Exception) { }
            muxer.release()
        }
    }
}
