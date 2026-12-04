package dev.glyphwave

import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.nothing.ketchum.Common
import com.nothing.ketchum.Glyph
import com.nothing.ketchum.GlyphMatrixManager

/** Invia i frame alla Glyph Matrix tramite il Glyph Matrix Developer Kit. */
class GlyphOutput(private val ctx: Context) {

    private var gm: GlyphMatrixManager? = null
    @Volatile var ready = false
        private set
    @Volatile var error: String? = null
        private set
    private var shown = false

    /** Lato della matrice del telefono in uso (13 sul Phone (4a) Pro, 25 sul Phone (3)). */
    val size: Int = when {
        isPhone4aPro() -> 13
        isPhone3() -> 25
        else -> 13 // altri telefoni: anteprima nell'app con la geometria del 4a Pro
    }
    val supported: Boolean get() = isPhone4aPro() || isPhone3()

    private val callback = object : GlyphMatrixManager.Callback {
        override fun onServiceConnected(name: ComponentName?) {
            val m = gm ?: return
            try {
                val ok = m.register(if (isPhone3()) Glyph.DEVICE_23112 else Glyph.DEVICE_25111p)
                try { m.setGlyphMatrixTimeout(false) } catch (_: Throwable) {}
                ready = true
                error = if (ok) null else "registrazione rifiutata: attiva la modalità debug (vedi README)"
            } catch (t: Throwable) {
                error = "Registrazione Glyph fallita: ${t.message}"
                Log.w(TAG, error, t)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) { ready = false }
    }

    fun start() {
        if (!supported) { error = "Telefono senza Glyph Matrix: solo anteprima"; return }
        try {
            gm = GlyphMatrixManager.getInstance(ctx.applicationContext)
            gm?.init(callback)
        } catch (t: Throwable) {
            error = "Servizio Glyph non disponibile: ${t.message}"
            Log.w(TAG, error, t)
        }
    }

    fun push(frame: IntArray) {
        val m = gm ?: return
        if (!ready) return
        try {
            m.setAppMatrixFrame(frame)
            shown = true
        } catch (t: Throwable) {
            error = "Invio frame fallito: ${t.message}"
        }
    }

    /** Spegne la matrice e la restituisce al sistema (Glyph Toys, notifiche...). */
    fun release() {
        if (!shown) return
        shown = false
        try { gm?.closeAppMatrix() } catch (_: Throwable) {}
    }

    fun stop() {
        release()
        try { gm?.unInit() } catch (_: Throwable) {}
        gm = null
        ready = false
    }

    companion object {
        private const val TAG = "GlyphWave"
        fun isPhone4aPro() = try { Common.is25111p() } catch (_: Throwable) { false }
        fun isPhone3() = try { Common.is23112() } catch (_: Throwable) { false }
    }
}
