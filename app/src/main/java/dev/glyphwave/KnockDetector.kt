package dev.glyphwave

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Riconosce i colpetti sul telefono (anche appoggiato sul tavolo a faccia in giù,
 * cioè con la Glyph Matrix rivolta verso l'alto) tramite l'accelerometro.
 * Raggruppa i colpi ravvicinati e restituisce quanti sono stati (1, 2, 3...).
 */
class KnockDetector(
    private val sm: SensorManager,
    private val handler: Handler,
    private val onKnocks: (Int) -> Unit,
) : SensorEventListener {

    /** Soglia in m/s² dell'impulso lungo l'asse perpendicolare allo schermo. */
    var threshold = 3.0f
    /** true quando lo schermo è rivolto verso il basso (Glyph verso l'alto). */
    var faceDown = false
        private set

    private val g = FloatArray(3)
    private var init = false
    private var lastPeakNs = 0L
    private var lastKnockNs = 0L
    private var count = 0

    fun start() {
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, handler)
        }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        if (!init) { v.copyInto(g, 0, 0, 3); init = true }
        for (i in 0 until 3) g[i] = 0.92f * g[i] + 0.08f * v[i]   // gravità (passa-basso)
        val hx = v[0] - g[0]; val hy = v[1] - g[1]; val hz = v[2] - g[2]
        faceDown = g[2] < -7.5f && abs(g[0]) < 3.5f && abs(g[1]) < 3.5f

        val t = e.timestamp
        val z = abs(hz)
        if (z > threshold && z > 1.3f * hypot(hx, hy) && t - lastPeakNs > 110_000_000L) {
            lastPeakNs = t
            // Un colpo isolato dopo una pausa lunga ricomincia il conteggio
            if (t - lastKnockNs > GROUP_NS) count = 0
            count++
            lastKnockNs = t
        }
        if (count > 0 && t - lastKnockNs > GROUP_NS) {
            val c = count
            count = 0
            onKnocks(c)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private companion object { const val GROUP_NS = 420_000_000L }
}
