package dev.glyphwave

import android.content.Context

/** Impostazioni persistenti. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("glyphwave", Context.MODE_PRIVATE)

    /** Luminosità 0.1..1 */
    var brightness: Float
        get() = sp.getFloat("brightness", 0.8f)
        set(v) = sp.edit().putFloat("brightness", v).apply()

    /** Sensibilità audio 0.5..2 */
    var sensitivity: Float
        get() = sp.getFloat("sensitivity", 1f)
        set(v) = sp.edit().putFloat("sensitivity", v).apply()

    /** Soglia dei colpetti in m/s² (più bassa = più sensibile) */
    var knockThreshold: Float
        get() = sp.getFloat("knock", 3.0f)
        set(v) = sp.edit().putFloat("knock", v).apply()

    var knocksEnabled: Boolean
        get() = sp.getBoolean("knocks", true)
        set(v) = sp.edit().putBoolean("knocks", v).apply()

    /** Accende la matrice solo con il telefono a faccia in giù */
    var faceDownOnly: Boolean
        get() = sp.getBoolean("facedown", true)
        set(v) = sp.edit().putBoolean("facedown", v).apply()

    /** Mostra l'icona anche quando il comando arriva da fuori (cuffie, notifica del player...) */
    var showExternal: Boolean
        get() = sp.getBoolean("external", true)
        set(v) = sp.edit().putBoolean("external", v).apply()

    /** true = cattura della riproduzione (MediaProjection) invece del Visualizer */
    var useCapture: Boolean
        get() = sp.getBoolean("capture", false)
        set(v) = sp.edit().putBoolean("capture", v).apply()

    /** true = l'onda viaggia da destra a sinistra */
    var reverse: Boolean
        get() = sp.getBoolean("reverse", false)
        set(v) = sp.edit().putBoolean("reverse", v).apply()
}
