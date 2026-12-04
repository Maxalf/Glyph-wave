package dev.glyphwave

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.audiofx.Visualizer
import android.media.projection.MediaProjection
import android.util.Log
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Fonte di campioni mono (float -1..1) dell'audio in riproduzione. */
interface AudioSource {
    val label: String
    val sampleRate: Int
    /** Avvia la cattura. Restituisce un messaggio d'errore oppure null se tutto ok. */
    fun start(): String?
    /** Copia in [dst] gli ultimi dst.size campioni. false se non disponibili. */
    fun read(dst: FloatArray): Boolean
    fun stop()
}

/**
 * Visualizer di sistema sul mix d'uscita (sessione 0): non richiede consenso
 * a ogni avvio, ma alcuni firmware restituiscono silenzio.
 */
class VisualizerSource : AudioSource {
    override val label = "Visualizer di sistema"
    private var vis: Visualizer? = null
    private var bytes = ByteArray(1024)
    override var sampleRate = 44100
        private set

    override fun start(): String? = try {
        val v = Visualizer(0)
        val size = min(1024, Visualizer.getCaptureSizeRange()[1])
        v.enabled = false
        v.captureSize = size
        v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
        v.enabled = true
        bytes = ByteArray(size)
        sampleRate = max(8000, v.samplingRate / 1000) // il valore è in milliHertz
        vis = v
        null
    } catch (t: Throwable) {
        Log.w(TAG, "Visualizer non disponibile", t)
        "Visualizer non disponibile (${t.javaClass.simpleName})"
    }

    override fun read(dst: FloatArray): Boolean {
        val v = vis ?: return false
        return try {
            if (v.getWaveForm(bytes) != Visualizer.SUCCESS) return false
            val n = min(dst.size, bytes.size)
            val off = bytes.size - n
            for (i in 0 until n) dst[i] = ((bytes[off + i].toInt() and 0xFF) - 128) / 128f
            for (i in n until dst.size) dst[i] = 0f
            true
        } catch (t: Throwable) { false }
    }

    override fun stop() {
        try { vis?.enabled = false; vis?.release() } catch (_: Throwable) {}
        vis = null
    }

    private companion object { const val TAG = "GlyphWave" }
}

/**
 * Cattura della riproduzione (Android 10+) tramite MediaProjection. Più affidabile,
 * ma richiede il consenso a ogni avvio e alcune app vietano la cattura.
 */
class PlaybackCaptureSource(private val projection: MediaProjection) : AudioSource {
    override val label = "Cattura riproduzione"
    override val sampleRate = 44100
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private val ring = FloatArray(4096)
    private var head = 0
    private val lock = Any()

    @SuppressLint("MissingPermission")
    override fun start(): String? = try {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(max(minBuf, 8192))
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
        rec.startRecording()
        record = rec
        running = true
        thread = Thread({
            val buf = ShortArray(512)
            while (running) {
                val r = rec.read(buf, 0, buf.size)
                if (r <= 0) continue
                synchronized(lock) {
                    for (i in 0 until r) {
                        ring[head] = buf[i] / 32768f
                        head = (head + 1) % ring.size
                    }
                }
            }
        }, "glyph-capture").apply { start() }
        null
    } catch (t: Throwable) {
        Log.w("GlyphWave", "Cattura non disponibile", t)
        "Cattura non disponibile (${t.javaClass.simpleName})"
    }

    override fun read(dst: FloatArray): Boolean {
        if (!running) return false
        synchronized(lock) {
            var idx = (head - dst.size + ring.size) % ring.size
            for (i in dst.indices) { dst[i] = ring[idx]; idx = (idx + 1) % ring.size }
        }
        return true
    }

    override fun stop() {
        running = false
        try { thread?.join(300) } catch (_: Throwable) {}
        try { record?.stop(); record?.release() } catch (_: Throwable) {}
        try { projection.stop() } catch (_: Throwable) {}
        record = null
    }
}

/**
 * Trasforma i campioni in caratteristiche 0..1 (volume, bassi, medi, acuti, battito)
 * con FFT, controllo automatico del guadagno e smussatura.
 */
class AudioAnalyzer {
    private val size = 1024
    private val samples = FloatArray(size)
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / (size - 1))).toFloat() }

    private val maxBand = MIN_MAX.copyOf()
    private val smooth = FloatArray(4)
    private var bassAvg = 0f
    private var beat = 0f
    private var lastBeatMs = 0L
    private var silentSince = 0L

    /** Guadagno manuale (impostazione "sensibilità"), 0.5..2. */
    var sensitivity = 1f

    /** true se la sorgente restituisce solo silenzio da più di 3 s. */
    var silent = false
        private set

    fun process(src: AudioSource?, out: AudioFeatures, nowMs: Long, dt: Float) {
        if (src == null || !src.read(samples)) { decay(out, dt); return }

        var sum = 0.0
        for (i in 0 until size) { val s = samples[i]; sum += s * s; re[i] = s * window[i]; im[i] = 0f }
        val rms = sqrt(sum / size).toFloat()
        if (rms < 0.002f) {
            if (silentSince == 0L) silentSince = nowMs
            silent = nowMs - silentSince > 3000
            decay(out, dt); return
        }
        silentSince = 0L; silent = false

        fft(re, im)
        val binHz = src.sampleRate.toFloat() / size
        val bands = floatArrayOf(
            bandEnergy(30f, 250f, binHz),
            bandEnergy(250f, 2000f, binHz),
            bandEnergy(2000f, 10000f, binHz),
            rms,
        )
        // AGC: il massimo recente di ogni banda decade lentamente
        val decay = Math.pow(0.85, dt.toDouble()).toFloat()
        val norm = FloatArray(4)
        for (b in 0 until 4) {
            maxBand[b] = max(bands[b], max(maxBand[b] * decay, MIN_MAX[b]))
            norm[b] = min(1f, bands[b] / maxBand[b] * sensitivity)
            val k = if (norm[b] > smooth[b]) 0.55f else 0.12f
            smooth[b] += (norm[b] - smooth[b]) * k
        }
        // battito: impennata dei bassi rispetto alla loro media
        bassAvg += (norm[0] - bassAvg) * 0.05f
        if (norm[0] - bassAvg > 0.25f && nowMs - lastBeatMs > 220) { beat = 1f; lastBeatMs = nowMs }
        beat = max(0f, beat - dt * 4f)

        out.bass = smooth[0]; out.mid = smooth[1]; out.treble = smooth[2]
        out.level = smooth[3]; out.beat = beat
    }

    private fun decay(out: AudioFeatures, dt: Float) {
        val k = min(1f, dt * 4f)
        out.level -= out.level * k; out.bass -= out.bass * k
        out.mid -= out.mid * k; out.treble -= out.treble * k
        out.beat = 0f
        for (b in 0 until 4) smooth[b] -= smooth[b] * k
    }

    private fun bandEnergy(lo: Float, hi: Float, binHz: Float): Float {
        val a = max(1, (lo / binHz).toInt())
        val b = min(size / 2 - 1, (hi / binHz).toInt())
        var s = 0f
        for (k in a..b) s += sqrt(re[k] * re[k] + im[k] * im[k])
        return s / max(1, b - a + 1) / size * 4f
    }

    /** FFT radix-2 in place. */
    private fun fft(x: FloatArray, y: FloatArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = x[i]; x[i] = x[j]; x[j] = t; t = y[i]; y[i] = y[j]; y[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    private companion object {
        // Pavimento dell'AGC: evita di amplificare il rumore quando il volume è basso
        val MIN_MAX = floatArrayOf(0.004f, 0.0015f, 0.0004f, 0.03f)
    }
}

