package dev.glyphwave

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var startBtn: Button
    private lateinit var accessBtn: Button
    private lateinit var batteryBtn: Button
    private val ui = Handler(Looper.getMainLooper())

    private val red = Color.parseColor("#D71921")
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
            setBackgroundColor(Color.BLACK)
        }

        col += TextView(this).apply {
            text = "GLYPH WAVE"
            typeface = Typeface.MONOSPACE
            textSize = 26f
            letterSpacing = 0.15f
            setTextColor(Color.WHITE)
        }
        col += TextView(this).apply {
            text = "Visualizzatore audio per la Glyph Matrix"
            setTextColor(Color.GRAY)
            setPadding(0, 0, 0, dp(16))
        }
        col += MatrixPreviewView(this)

        status = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(12), 0, dp(12))
        }
        col += status

        startBtn = button("") { toggleService() }
        col += startBtn

        col += LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            addView(button("⏮", small = true) { GlyphWaveService.send(this@MainActivity, GlyphWaveService.ACTION_PREV) }, weightLp())
            addView(button("⏯", small = true) { GlyphWaveService.send(this@MainActivity, GlyphWaveService.ACTION_TOGGLE) }, weightLp())
            addView(button("⏭", small = true) { GlyphWaveService.send(this@MainActivity, GlyphWaveService.ACTION_NEXT) }, weightLp())
        }

        accessBtn = button("Concedi accesso alle notifiche") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        col += accessBtn
        col += note("Serve per sapere cosa sta suonando, cambiare brano con precisione e mostrare le icone quando usi le cuffie o il player. Senza, i comandi funzionano lo stesso tramite i tasti multimediali.")

        col += header("Aspetto")
        col += slider("Luminosità", 10, 100, (prefs.brightness * 100).toInt()) { prefs.brightness = it / 100f }
        col += slider("Sensibilità audio", 50, 200, (prefs.sensitivity * 100).toInt()) { prefs.sensitivity = it / 100f }
        col += radio(
            listOf("Onda che scorre (segue volume e timbro)", "Oscilloscopio (forma d'onda reale)"),
            if (prefs.waveMode == WaveMode.SCOPE) 1 else 0,
        ) { prefs.waveMode = if (it == 1) WaveMode.SCOPE else WaveMode.SCROLL }
        col += switch("Onda da destra a sinistra", prefs.reverse) { prefs.reverse = it }

        col += header("Notifiche durante la musica")
        col += radio(
            listOf(
                "Lascia la Glyph al sistema per 8 s",
                "Mostra un'icona messaggio",
                "Ignora (l'animazione continua)",
            ),
            when (prefs.notifMode) { Prefs.NOTIF_ICON -> 1; Prefs.NOTIF_OFF -> 2; else -> 0 },
        ) { prefs.notifMode = when (it) { 1 -> Prefs.NOTIF_ICON; 2 -> Prefs.NOTIF_OFF; else -> Prefs.NOTIF_SYSTEM } }
        col += note("Vale per messaggi, email, chiamate e simili (rispetta \"Non disturbare\"). Richiede l'accesso alle notifiche.")

        col += header("Avvio")
        col += switch("Avvia all'accensione del telefono", prefs.startOnBoot) { prefs.startOnBoot = it }
        batteryBtn = button("Escludi dall'ottimizzazione batteria") {
            @Suppress("BatteryLife")
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }
        col += batteryBtn
        col += note("Dopo il riavvio Android lascia attivare l'analisi audio solo dopo un tuo gesto: basta aprire l'app una volta o toccare la notifica \"tocca per attivare l'audio\". Il resto (Glyph, comandi) parte da solo.")

        col += header("Comandi con i colpetti")
        col += switch("Attivi", prefs.knocksEnabled) { prefs.knocksEnabled = it }
        // Slider: più a destra = più sensibile (soglia più bassa)
        col += slider("Sensibilità ai colpetti", 0, 100, ((6f - prefs.knockThreshold) / 5f * 100).toInt()) {
            prefs.knockThreshold = 6f - it / 100f * 5f
        }
        col += switch("Solo con il telefono a faccia in giù", prefs.faceDownOnly) { prefs.faceDownOnly = it }
        col += switch("Mostra l'icona anche per comandi esterni", prefs.showExternal) { prefs.showExternal = it }
        col += note(
            "• 2 colpetti: l'onda diventa ▶/⏸\n" +
                "• poi 1 colpetto: passa a ⏭ e ⏮\n" +
                "• 2 colpetti: esegue il comando mostrato\n" +
                "• aspetta 3 s: l'icona torna onda"
        )

        col += header("Sorgente audio")
        col += switch("Cattura riproduzione (se il Visualizer resta piatto)", prefs.useCapture) {
            prefs.useCapture = it
            if (GlyphWaveService.running) Toast.makeText(this, "Riavvia Glyph Wave per applicare", Toast.LENGTH_SHORT).show()
        }
        col += note("La cattura chiede il consenso a ogni avvio e alcune app la bloccano. Il Visualizer non chiede nulla ma su alcuni firmware restituisce silenzio.")

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(col)
            // Android 15 disegna sotto le barre di sistema: lascia spazio
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, b.top, 0, b.bottom)
                insets
            }
        })
    }

    override fun onResume() {
        super.onResume()
        // Servizio partito all'accensione: ora che l'app è in primo piano si può attivare l'audio
        if (GlyphWaveService.running && !GlyphWaveService.micActive) {
            try {
                startForegroundService(
                    Intent(this, GlyphWaveService::class.java).setAction(GlyphWaveService.ACTION_ENABLE_AUDIO)
                )
            } catch (_: Throwable) {}
        }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacksAndMessages(null)
    }

    private fun refresh() {
        startBtn.text = if (GlyphWaveService.running) "Ferma" else "Avvia"
        accessBtn.visibility = if (MediaHub.hasNotificationAccess(this)) View.GONE else View.VISIBLE
        batteryBtn.visibility =
            if (getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(packageName)) View.GONE
            else View.VISIBLE
        status.text = if (GlyphWaveService.running) GlyphWaveService.status.ifEmpty { "Avvio…" }
        else if (GlyphOutput.isPhone4aPro() || GlyphOutput.isPhone3()) "Pronto." else "Questo telefono non ha la Glyph Matrix: vedrai solo l'anteprima."
        ui.postDelayed(::refresh, 300)
    }

    // ---------- Avvio / arresto ----------

    private fun toggleService() {
        if (GlyphWaveService.running) {
            GlyphWaveService.send(this, GlyphWaveService.ACTION_STOP)
            return
        }
        val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERMS)
            return
        }
        if (prefs.useCapture) {
            val mpm = getSystemService(MediaProjectionManager::class.java)!!
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
        } else {
            launch(null, 0)
        }
    }

    private fun launch(projection: Intent?, resultCode: Int) {
        val i = Intent(this, GlyphWaveService::class.java).setAction(GlyphWaveService.ACTION_START)
        if (projection != null) {
            i.putExtra(GlyphWaveService.EXTRA_PROJECTION, projection)
            i.putExtra(GlyphWaveService.EXTRA_RESULT_CODE, resultCode)
        }
        startForegroundService(i)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) toggleService()
        else Toast.makeText(this, "Senza il permesso audio non posso analizzare la musica", Toast.LENGTH_LONG).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode == RESULT_OK && data != null) launch(data, resultCode)
        else {
            Toast.makeText(this, "Cattura negata: uso il Visualizer", Toast.LENGTH_SHORT).show()
            launch(null, 0)
        }
    }

    // ---------- Piccoli costruttori di UI ----------

    private operator fun LinearLayout.plusAssign(v: View) = addView(v)

    private fun weightLp() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        setMargins(dp(4), 0, dp(4), 0)
    }

    private fun button(label: String, small: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = if (small) 22f else 16f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(if (small) Color.parseColor("#1C1C1C") else red)
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply {
            topMargin = dp(8)
        }
    }

    private fun header(t: String) = TextView(this).apply {
        text = t.uppercase()
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.1f
        setTextColor(red)
        setPadding(0, dp(24), 0, dp(6))
    }

    private fun note(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(Color.GRAY)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        isChecked = value
        setTextColor(Color.WHITE)
        setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, c -> onChange(c); pushPrefs() }
    }

    private fun radio(options: List<String>, selected: Int, onChange: (Int) -> Unit): View =
        RadioGroup(this).apply {
            setPadding(0, dp(4), 0, dp(4))
            options.forEachIndexed { i, label ->
                addView(RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    text = label
                    setTextColor(Color.WHITE)
                    buttonTintList = android.content.res.ColorStateList.valueOf(red)
                    isChecked = i == selected
                    setOnCheckedChangeListener { _, c -> if (c) { onChange(i); pushPrefs() } }
                })
            }
        }

    private fun slider(label: String, min: Int, max: Int, value: Int, onChange: (Int) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        box += TextView(this).apply { text = label; setTextColor(Color.WHITE) }
        box += SeekBar(this).apply {
            this.min = min
            this.max = max
            progress = value.coerceIn(min, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) { onChange(p); pushPrefs() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        return box
    }

    private fun pushPrefs() {
        if (GlyphWaveService.running) GlyphWaveService.send(this, GlyphWaveService.ACTION_PREFS)
    }

    private companion object {
        const val REQ_PERMS = 1
        const val REQ_PROJECTION = 2
    }
}
