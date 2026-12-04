package dev.glyphwave

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Icone dei comandi. */
enum class GlyphIcon { PLAY, PAUSE, NEXT, PREV }

/** Caratteristiche audio normalizzate 0..1, prodotte da [AudioAnalyzer]. */
class AudioFeatures {
    var level = 0f
    var bass = 0f
    var mid = 0f
    var treble = 0f
    var beat = 0f
    fun clear() { level = 0f; bass = 0f; mid = 0f; treble = 0f; beat = 0f }
}

/**
 * Disegna la forma d'onda e le icone sulla Glyph Matrix.
 *
 * L'onda è fatta di "particelle" disposte lungo la curva: quando serve un'icona,
 * ogni particella vola verso un pixel dell'icona (da sinistra a destra, con un leggero
 * vortice), così l'icona "nasce" dall'onda e poi vi si scioglie di nuovo.
 *
 * Classe pura Kotlin, senza dipendenze Android: tutto gira sul thread di rendering.
 */
class GlyphRenderer(val n: Int) {

    /** true dove esiste un LED (cerchio). */
    val mask = BooleanArray(n * n)
    private val room = FloatArray(n)          // spazio verticale disponibile per colonna
    private val c = (n - 1) / 2f

    private val p = if (n <= 13) 112 else 260 // numero di particelle
    private val cx = FloatArray(p); private val cy = FloatArray(p)
    private val cq = FloatArray(p); private val cs = FloatArray(p)
    private val fx = FloatArray(p); private val fy = FloatArray(p)
    private val fq = FloatArray(p); private val fs = FloatArray(p)

    private val iconTargets = HashMap<GlyphIcon, Array<FloatArray>>() // [x, y, peso] per particella

    private var icon: GlyphIcon? = null
    private var prog = 1f
    private var dur = 0.5f
    private val ph = FloatArray(3)
    private val hist = FloatArray(n * 4 + 8)
    private var scroll = 0f
    private var activity = 0f
    private val prev = FloatArray(n * n)
    private val acc = FloatArray(n * n)

    /** 1 = onda da sinistra verso destra, -1 = da destra verso sinistra. */
    var direction = 1
    /** Luminosità globale 0..1. */
    var brightness = 1f
    /** true mentre c'è musica in riproduzione. */
    var playing = false
    /** Visibilità globale (dissolvenza di accensione/spegnimento). */
    var visibility = 0f
        private set
    var targetVisibility = 0f
    private var flash = 0f

    val currentIcon: GlyphIcon? get() = icon
    val isAnimating: Boolean get() = prog < 1f

    init {
        if (n == 13) {
            // Disposizione reale dei 137 LED del Phone (4a) Pro (larghezza di ogni riga)
            val rows = intArrayOf(5, 9, 11, 11, 13, 13, 13, 13, 13, 11, 11, 9, 5)
            for (y in 0 until n) {
                val x0 = (n - rows[y]) / 2
                for (x in x0 until x0 + rows[y]) mask[y * n + x] = true
            }
        } else {
            val r = n / 2f
            for (y in 0 until n) for (x in 0 until n) {
                val dx = x - c; val dy = y - c
                mask[y * n + x] = dx * dx + dy * dy <= r * r
            }
        }
        for (x in 0 until n) {
            var h = 0
            for (y in 0 until n) if (mask[y * n + x]) h++
            room[x] = (h - 1) / 2f
        }
        for (i in 0 until p) {
            cx[i] = i * (n - 1f) / (p - 1); cy[i] = c; cq[i] = 1f; cs[i] = 0.44f
        }
        snapshot()
        for (ic in GlyphIcon.values()) iconTargets[ic] = buildTargets(Icons.pixels(ic, n))
    }

    private fun buildTargets(pix: List<IntArray>): Array<FloatArray> {
        val sorted = pix.sortedWith(compareBy({ it[0] }, { it[1] }))
        val m = sorted.size
        val assign = IntArray(p) { (it.toLong() * m / p).toInt() }
        val cnt = IntArray(m)
        for (a in assign) cnt[a]++
        return Array(p) { i ->
            val px = sorted[assign[i]]
            floatArrayOf(px[0].toFloat(), px[1].toFloat(), 1f / cnt[assign[i]])
        }
    }

    private fun snapshot() {
        cx.copyInto(fx); cy.copyInto(fy); cq.copyInto(fq); cs.copyInto(fs)
    }

    /** Mostra un'icona (o torna all'onda con null), con transizione fluida. */
    fun show(target: GlyphIcon?, durationSec: Float = if (target != null) 0.5f else 0.65f) {
        if (target == icon && prog >= 1f) return
        snapshot()
        icon = target
        prog = 0f
        dur = durationSec
    }

    /** Piccolo "lampo" dell'icona (conferma comando). */
    fun flash() { flash = 1f }

    private fun waveY(xIn: Float, f: AudioFeatures): Float {
        val x = if (direction >= 0) xIn else (n - 1) - xIn
        val k1 = TAU / (n * 1.1f); val k2 = TAU / (n * 0.5f); val k3 = TAU / (n * 0.27f)
        val a1 = 0.65f + 0.35f * f.bass
        val a2 = 0.55f * f.mid
        val a3 = 0.35f * f.treble
        var s = a1 * sin(k1 * x - ph[0]) + a2 * sin(k2 * x - ph[1]) + a3 * sin(k3 * x - ph[2])
        s /= max(1f, a1 + a2 + a3) * 0.85f
        s = s.coerceIn(-1f, 1f)
        // inviluppo: storia del volume che scorre lungo la matrice
        val pos = x * 4 + scroll
        val i0 = pos.toInt().coerceAtMost(hist.size - 1)
        val i1 = (i0 + 1).coerceAtMost(hist.size - 1)
        val fr = pos - floor(pos)
        val e = hist[i0] * (1 - fr) + hist[i1] * fr
        val xl = floor(xIn).toInt().coerceIn(0, n - 1)
        val xr = min(n - 1, xl + 1)
        val t = xIn - xl
        val rm = room[xl] * (1 - t) + room[xr] * t
        return c + s * e * max(0f, rm - 0.35f)
    }

    fun update(dt: Float, f: AudioFeatures) {
        activity += ((if (playing) 1f else 0f) - activity) * min(1f, dt * 3f)
        visibility += (targetVisibility - visibility) * min(1f, dt * 5f)
        if (targetVisibility == 0f && visibility < 0.01f) visibility = 0f
        if (targetVisibility == 1f && visibility > 0.99f) visibility = 1f

        val speed = n * 0.45f * (1 + 0.6f * f.bass)         // colonne al secondo
        val ks = floatArrayOf(TAU / (n * 1.1f), TAU / (n * 0.5f), TAU / (n * 0.27f))
        val mult = floatArrayOf(1f, 1.35f, 1.9f)
        for (i in 0 until 3) ph[i] = (ph[i] + ks[i] * speed * mult[i] * dt) % (TAU * 1000f)
        scroll += speed * 4 * dt
        val lvl = (0.15f + 0.85f * f.level) * activity
        while (scroll >= 1f) {
            scroll -= 1f
            System.arraycopy(hist, 0, hist, 1, hist.size - 1)
            hist[0] = lvl
        }
        prog = min(1f, prog + dt / dur)
        flash = max(0f, flash - dt * 2.5f)

        val waveSig = 0.44f + 0.18f * f.beat
        val stagger = 0.45f
        val tg = icon?.let { iconTargets[it] }
        for (i in 0 until p) {
            val tx: Float; val ty: Float; val tq: Float; val ts: Float
            if (tg == null) {
                tx = i * (n - 1f) / (p - 1); ty = waveY(tx, f); tq = 1f; ts = waveSig
            } else {
                tx = tg[i][0]; ty = tg[i][1]; tq = 13f * tg[i][2]; ts = 0.24f + 0.3f * flash
            }
            val order = i / (p - 1f)
            val e = ease(prog * (1 + stagger) - stagger * order)
            val swirl = sin(PI.toFloat() * e) * 0.9f * (if (i % 2 == 1) 1f else -1f)
            cx[i] = fx[i] + (tx - fx[i]) * e
            cy[i] = fy[i] + (ty - fy[i]) * e + swirl
            cq[i] = fq[i] + (tq - fq[i]) * e
            cs[i] = fs[i] + (ts - fs[i]) * e
        }
    }

    /** Scrive il frame in [out] (n*n valori 0..4095, riga per riga). */
    fun render(out: IntArray) {
        acc.fill(0f)
        for (i in 0 until p) {
            val x = cx[i]; val y = cy[i]; val q = cq[i]; val s = cs[i]
            val r = ceil(3 * s).toInt()
            val inv = 1f / (2 * s * s)
            val yi = floor(y).toInt(); val xi = floor(x).toInt()
            for (py in max(0, yi - r)..min(n - 1, yi + r + 1)) {
                val dy = py - y
                for (px in max(0, xi - r)..min(n - 1, xi + r + 1)) {
                    val dx = px - x
                    acc[py * n + px] += q * exp(-(dx * dx + dy * dy) * inv)
                }
            }
        }
        val e = ease(prog)
        val iconness = if (icon != null) e else 1f - e
        val persist = 0.5f * (1 - iconness)
        val lineGain = 0.35f + 0.65f * max(activity, iconness)
        val scale = visibility * brightness * 4095f
        for (idx in 0 until n * n) {
            var b = (1f - exp(-acc[idx] * 0.32f)) * lineGain
            b = max(b, prev[idx] * persist)
            prev[idx] = b
            out[idx] = if (mask[idx]) (b * b * scale).toInt().coerceIn(0, 4095) else 0
        }
    }

    private fun ease(tIn: Float): Float {
        val t = tIn.coerceIn(0f, 1f)
        return if (t < 0.5f) 4 * t * t * t else 1 - (-2 * t + 2).pow(3) / 2
    }

    companion object {
        private val TAU = (2 * PI).toFloat()
    }
}

/** Icone disegnate a mano per la matrice 13x13. */
object Icons {
    private val PLAY = arrayOf(
        ".............",
        ".............",
        "....#........",
        "....##.......",
        "....###......",
        "....####.....",
        "....#####....",
        "....####.....",
        "....###......",
        "....##.......",
        "....#........",
        ".............",
        ".............",
    )
    private val PAUSE = arrayOf(
        ".............",
        ".............",
        ".............",
        "...##...##...",
        "...##...##...",
        "...##...##...",
        "...##...##...",
        "...##...##...",
        "...##...##...",
        "...##...##...",
        ".............",
        ".............",
        ".............",
    )
    private val NEXT = arrayOf(
        ".............",
        ".............",
        ".............",
        "...#....##...",
        "...##...##...",
        "...###..##...",
        "...####.##...",
        "...###..##...",
        "...##...##...",
        "...#....##...",
        ".............",
        ".............",
        ".............",
    )
    private val PREV = NEXT.map { it.reversed() }.toTypedArray()

    /** Pixel accesi dell'icona come coppie [x, y], adattati alla dimensione della matrice. */
    fun pixels(icon: GlyphIcon, n: Int): List<IntArray> {
        val rows = when (icon) {
            GlyphIcon.PLAY -> PLAY
            GlyphIcon.PAUSE -> PAUSE
            GlyphIcon.NEXT -> NEXT
            GlyphIcon.PREV -> PREV
        }
        val out = ArrayList<IntArray>()
        val k = max(1, n / 13)
        val off = (n - 13 * k) / 2
        for (y in 0 until 13) for (x in 0 until 13) if (rows[y][x] == '#') {
            for (sy in 0 until k) for (sx in 0 until k) out += intArrayOf(off + x * k + sx, off + y * k + sy)
        }
        return out
    }
}
