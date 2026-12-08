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
enum class GlyphIcon { PLAY, PAUSE, NEXT, PREV, MESSAGE }

/** Come si disegna l'onda. */
enum class WaveMode {
    /** L'audio scorre da un lato all'altro: ampiezza = volume reale, densità = timbro. */
    SCROLL,
    /** Oscilloscopio: la vera forma d'onda dell'audio, sincronizzata. */
    SCOPE,
}

/** Caratteristiche audio prodotte da [AudioAnalyzer] (0..1, tranne [scope] che è -1..1). */
class AudioFeatures(scopePoints: Int) {
    var level = 0f
    var bass = 0f
    var mid = 0f
    var treble = 0f
    var beat = 0f
    /** Ampiezza istantanea normalizzata, reattiva (attacco e rilascio rapidi). */
    var peak = 0f
    /** Brillantezza del suono (baricentro spettrale) 0 = cupo, 1 = brillante. */
    var centroid = 0f
    /** Forma d'onda reale ricampionata sulle colonne della matrice. */
    val scope = FloatArray(scopePoints)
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
    // Storia dell'audio che scorre: ampiezza e fase di ogni campione (SPC campioni per colonna)
    private val histMag = FloatArray(n * SPC + 4)
    private val histPh = FloatArray(n * SPC + 4)
    private var scroll = 0f
    private var phase = 0f
    private var activity = 0f
    private val prev = FloatArray(n * n)
    private val acc = FloatArray(n * n)

    /** 1 = onda da sinistra verso destra, -1 = da destra verso sinistra. */
    var direction = 1
    var mode = WaveMode.SCROLL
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
        val xl = floor(xIn).toInt().coerceIn(0, n - 1)
        val xr = min(n - 1, xl + 1)
        val t = xIn - xl
        val rm = max(0f, room[xl] * (1 - t) + room[xr] * t - 0.35f)
        val v = when (mode) {
            WaveMode.SCOPE -> {
                val sx = x.coerceIn(0f, n - 1f)
                val i0 = floor(sx).toInt().coerceIn(0, n - 1)
                val i1 = min(n - 1, i0 + 1)
                val fr = sx - i0
                (f.scope[i0] * (1 - fr) + f.scope[i1] * fr) * activity
            }
            WaveMode.SCROLL -> {
                val pos = (x * SPC + scroll).coerceIn(0f, histMag.size - 1.001f)
                val i0 = pos.toInt()
                val fr = pos - i0
                val m = histMag[i0] * (1 - fr) + histMag[i0 + 1] * fr
                val ph = histPh[i0] * (1 - fr) + histPh[i0 + 1] * fr
                m * sin(ph)
            }
        }
        return c + v.coerceIn(-1f, 1f) * rm
    }

    fun update(dt: Float, f: AudioFeatures) {
        activity += ((if (playing) 1f else 0f) - activity) * min(1f, dt * 3f)
        visibility += (targetVisibility - visibility) * min(1f, dt * 5f)
        if (targetVisibility == 0f && visibility < 0.01f) visibility = 0f
        if (targetVisibility == 1f && visibility > 0.99f) visibility = 1f

        // Ogni nuovo campione entra dal bordo e scorre: ampiezza = volume reale dell'istante,
        // passo di fase = timbro (suoni cupi -> onde larghe, suoni brillanti -> onde fitte).
        // Nessun movimento inventato: in silenzio la linea resta piatta e ferma.
        val speed = n * 0.55f                                // colonne al secondo
        scroll += speed * SPC * dt
        while (scroll >= 1f) {
            scroll -= 1f
            phase = (phase + PI.toFloat() * (0.28f + 0.62f * f.centroid) / SPC) % (TAU * 64f)
            System.arraycopy(histMag, 0, histMag, 1, histMag.size - 1)
            System.arraycopy(histPh, 0, histPh, 1, histPh.size - 1)
            histMag[0] = f.peak * activity
            histPh[0] = phase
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
        private const val SPC = 2 // campioni di storia per colonna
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
    private val MESSAGE = arrayOf(
        ".............",
        ".............",
        "...#######...",
        "..#.......#..",
        "..#.......#..",
        "..#.#.#.#.#..",
        "..#.......#..",
        "..#.......#..",
        "...##.#####..",
        "....#.#......",
        "....##.......",
        ".............",
        ".............",
    )

    /** Pixel accesi dell'icona come coppie [x, y], adattati alla dimensione della matrice. */
    fun pixels(icon: GlyphIcon, n: Int): List<IntArray> {
        val rows = when (icon) {
            GlyphIcon.PLAY -> PLAY
            GlyphIcon.PAUSE -> PAUSE
            GlyphIcon.NEXT -> NEXT
            GlyphIcon.PREV -> PREV
            GlyphIcon.MESSAGE -> MESSAGE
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
