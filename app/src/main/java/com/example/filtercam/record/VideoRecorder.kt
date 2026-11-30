package com.example.filtercam.record

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.util.Log
import android.view.Surface
import com.example.filtercam.gl.FilterPreset
import com.example.filtercam.gl.FilterProgram
import com.example.filtercam.gl.GlUtil
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Records the filtered frames: renders the same camera texture into the MediaCodec input surface
 * using a second GL context that shares textures with the preview context.
 * start()/drawFrame()/stop() must be called on the GL thread.
 */
class VideoRecorder(
    private val file: File,
    private val w: Int = 1080,
    private val h: Int = 1920
) {
    private lateinit var videoEnc: MediaCodec
    private lateinit var inputSurface: Surface
    private var audioEnc: MediaCodec? = null
    private var audioRec: AudioRecord? = null
    private lateinit var mux: Mux

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private lateinit var program: FilterProgram

    @Volatile private var stopping = false
    private var startNs = 0L
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(sharedContext: EGLContext) {
        // ---- video encoder ----
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        videoEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        videoEnc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = videoEnc.createInputSurface()
        videoEnc.start()

        // ---- audio encoder (optional: if mic permission/hardware fails we record video only) ----
        var hasAudio = false
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                val ae = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                ae.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                ae.start()
                audioRec = rec
                audioEnc = ae
                hasAudio = true
            } else {
                rec.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "audio disabled", e)
        }

        mux = Mux(file.absolutePath, if (hasAudio) 2 else 1)

        // ---- EGL: second context sharing textures with the preview context ----
        eglDisplay = EGL14.eglGetCurrentDisplay()
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0)
        eglContext = EGL14.eglCreateContext(
            eglDisplay, configs[0], sharedContext,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        eglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, configs[0], inputSurface, intArrayOf(EGL14.EGL_NONE), 0
        )
        withEncoderContext { program = FilterProgram() }

        startNs = System.nanoTime()
        videoThread = thread(name = "video-drain") {
            val track = intArrayOf(-1)
            while (!drain(videoEnc, track, 10_000)) { /* keep draining */ }
            mux.finishTrack()
        }
        if (hasAudio) audioThread = thread(name = "audio-loop") { audioLoop() }
    }

    fun drawFrame(
        oesTex: Int, lutTex: Int, texMatrix: FloatArray,
        bufW: Int, bufH: Int, rotation: Int, mirror: Boolean, preset: FilterPreset
    ) {
        withEncoderContext {
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val mvp = GlUtil.computeMvp(bufW, bufH, rotation, w, h, mirror)
            program.draw(oesTex, lutTex, mvp, texMatrix, bufW, bufH, preset)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, System.nanoTime() - startNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }
    }

    fun stop(onFinished: (File) -> Unit) {
        stopping = true
        try { videoEnc.signalEndOfInputStream() } catch (_: Exception) {}
        EGL14.eglDestroySurface(eglDisplay, eglSurface)
        EGL14.eglDestroyContext(eglDisplay, eglContext)
        inputSurface.release()
        thread(name = "recorder-finish") {
            videoThread?.join(3000)
            audioThread?.join(3000)
            try { videoEnc.stop() } catch (_: Exception) {}
            try { videoEnc.release() } catch (_: Exception) {}
            try { audioEnc?.stop() } catch (_: Exception) {}
            try { audioEnc?.release() } catch (_: Exception) {}
            onFinished(file)
        }
    }

    private inline fun withEncoderContext(block: () -> Unit) {
        val d = EGL14.eglGetCurrentDisplay()
        val ds = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val rs = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        val c = EGL14.eglGetCurrentContext()
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        try { block() } finally { EGL14.eglMakeCurrent(d, ds, rs, c) }
    }

    /** Returns true when end-of-stream was reached. */
    private fun drain(enc: MediaCodec, track: IntArray, timeoutUs: Long): Boolean {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val idx = enc.dequeueOutputBuffer(info, timeoutUs)
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track[0] = mux.addTrack(enc.outputFormat)
                continue
            }
            if (idx < 0) continue
            val buf = enc.getOutputBuffer(idx)!!
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
            if (info.size > 0 && track[0] >= 0) {
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                mux.write(track[0], buf, info)
            }
            enc.releaseOutputBuffer(idx, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    private fun audioLoop() {
        val rec = audioRec!!
        val enc = audioEnc!!
        val track = intArrayOf(-1)
        var total = 0L
        var baseUs = -1L
        var eos = false
        rec.startRecording()
        while (true) {
            if (!eos) {
                val ii = enc.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val ib = enc.getInputBuffer(ii)!!
                    ib.clear()
                    if (baseUs < 0) baseUs = (System.nanoTime() - startNs) / 1000
                    val pts = baseUs + total * 1_000_000L / SAMPLE_RATE
                    val n = if (stopping) 0 else rec.read(ib, minOf(ib.capacity(), 4096))
                    if (stopping || n < 0) {
                        enc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eos = true
                    } else {
                        total += n / 2
                        enc.queueInputBuffer(ii, 0, n, pts, 0)
                    }
                }
            }
            if (drain(enc, track, 0)) break
            if (eos) Thread.sleep(5)
        }
        try { rec.stop() } catch (_: Exception) {}
        rec.release()
        mux.finishTrack()
    }

    /** Thread-safe muxer: starts when all tracks are added; writers wait until then. */
    private class Mux(path: String, private val expected: Int) {
        private val muxer = MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val started = CountDownLatch(1)
        private var added = 0
        private var finished = 0

        @Synchronized
        fun addTrack(format: MediaFormat): Int {
            val i = muxer.addTrack(format)
            added++
            if (added == expected) {
                muxer.start()
                started.countDown()
            }
            return i
        }

        fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
            started.await()
            synchronized(this) { muxer.writeSampleData(track, buf, info) }
        }

        @Synchronized
        fun finishTrack() {
            finished++
            if (finished == expected) {
                try { if (started.count == 0L) muxer.stop() } catch (_: Exception) {}
                try { muxer.release() } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val TAG = "VideoRecorder"
        private const val SAMPLE_RATE = 44100
        private const val EGL_RECORDABLE_ANDROID = 0x3142
    }
}
