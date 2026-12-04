package dev.glyphwave

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.SensorManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.graphics.drawable.Icon
import kotlin.math.min

/**
 * Servizio in primo piano: legge l'audio, anima la Glyph Matrix a ~30 fps e gestisce i comandi.
 *
 * Gesti (telefono appoggiato a faccia in giù, Glyph verso l'alto):
 *  - 2 colpetti        → l'onda si trasforma nell'icona play/pausa (menu aperto)
 *  - 1 colpetto (menu) → passa all'icona successiva: play/pausa → avanti → indietro
 *  - 2 colpetti (menu) → esegue il comando mostrato
 *  - nessun colpetto per 3,5 s → l'icona si scioglie di nuovo nell'onda
 */
class GlyphWaveService : Service(), MediaEvents {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var prefs: Prefs
    private lateinit var glyph: GlyphOutput
    private lateinit var renderer: GlyphRenderer
    private lateinit var media: MediaHub
    private var knocks: KnockDetector? = null
    private var source: AudioSource? = null
    private val analyzer = AudioAnalyzer()
    private val features = AudioFeatures()
    private lateinit var frame: IntArray

    private var initialized = false
    private var lastFrameMs = 0L

    // Stato del menu comandi
    private enum class Sel { PLAY_PAUSE, NEXT, PREV }
    private var menuOpen = false
    private var sel = Sel.PLAY_PAUSE
    private var menuDeadline = 0L
    private var toastUntil = 0L
    private var lastOwnCommandMs = 0L
    private var lingerUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        when (action) {
            ACTION_START -> {
                if (!initialized) begin(intent!!)
            }
            ACTION_STOP -> { shutdown(); return START_NOT_STICKY }
            ACTION_PREFS -> if (initialized) handler.post { applyPrefs() }
            ACTION_TOGGLE, ACTION_NEXT, ACTION_PREV -> {
                if (initialized) handler.post { command(action) }
                else {
                    // Servizio non attivo: esegue solo il comando e si chiude
                    MediaHub(this, Handler(mainLooper), NoEvents).apply {
                        when (action) { ACTION_TOGGLE -> playPause(); ACTION_NEXT -> next(); else -> previous() }
                    }
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        prefs = Prefs(this)
        val projData: Intent? = intent.getParcelableExtra(EXTRA_PROJECTION, Intent::class.java)
        val useCapture = prefs.useCapture && projData != null

        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (useCapture) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        startForeground(NOTIF_ID, buildNotification(), type)

        thread = HandlerThread("glyph-render").apply { start() }
        handler = Handler(thread.looper)
        glyph = GlyphOutput(this)
        renderer = GlyphRenderer(glyph.size)
        frame = IntArray(glyph.size * glyph.size)
        matrixSize = glyph.size
        initialized = true
        running = true

        handler.post {
            glyph.start()
            media = MediaHub(this, handler, this)
            media.start()
            source = if (useCapture) {
                val mpm = getSystemService(MediaProjectionManager::class.java)!!
                val proj: MediaProjection? = mpm.getMediaProjection(intent.getIntExtra(EXTRA_RESULT_CODE, 0), projData!!)
                proj?.registerCallback(object : MediaProjection.Callback() {}, handler)
                proj?.let { PlaybackCaptureSource(it) }
            } else VisualizerSource()
            sourceError = source?.start()
            knocks = KnockDetector(getSystemService(SensorManager::class.java)!!, handler, ::onKnocks)
            applyPrefs()
            lastFrameMs = SystemClock.uptimeMillis()
            handler.post(loop)
        }
    }

    private fun applyPrefs() {
        renderer.brightness = prefs.brightness
        renderer.direction = if (prefs.reverse) -1 else 1
        analyzer.sensitivity = prefs.sensitivity
        knocks?.threshold = prefs.knockThreshold
        knocks?.stop()
        // Il sensore serve anche per sapere se il telefono è a faccia in giù
        if (prefs.knocksEnabled || prefs.faceDownOnly) knocks?.start()
    }

    private val loop = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val dt = min(0.1f, (now - lastFrameMs) / 1000f)
            lastFrameMs = now
            tick(now, dt)
            handler.postDelayed(this, FRAME_MS)
        }
    }

    private fun tick(now: Long, dt: Float) {
        media.poll(now)
        analyzer.process(if (media.playing) source else null, features, now, dt)
        renderer.playing = media.playing

        // Scadenze del menu e delle icone temporanee
        if (menuOpen && now > menuDeadline) { menuOpen = false; renderer.show(null) }
        if (!menuOpen && toastUntil != 0L && now > toastUntil) { toastUntil = 0L; renderer.show(null) }

        val orientationOk = !prefs.faceDownOnly || (knocks?.faceDown ?: true)
        val busy = menuOpen || toastUntil != 0L || renderer.currentIcon != null || renderer.isAnimating
        if (media.playing || busy) lingerUntil = now + LINGER_MS
        renderer.targetVisibility = if (orientationOk && now < lingerUntil) 1f else 0f

        renderer.update(dt, features)
        renderer.render(frame)
        lastFrame = frame.copyOf()

        if (renderer.visibility > 0f) glyph.push(frame) else glyph.release()
        if (++statusCounter % 10 == 0) status = buildStatus()
    }
    private var statusCounter = 0

    // ---------- Gesti ----------

    private fun onKnocks(count: Int) {
        if (!prefs.knocksEnabled) return
        if (prefs.faceDownOnly && knocks?.faceDown != true) return
        val now = SystemClock.uptimeMillis()
        if (!menuOpen) {
            if (count >= 2) {
                menuOpen = true
                sel = Sel.PLAY_PAUSE
                toastUntil = 0L
                lingerUntil = now + LINGER_MS
                renderer.show(iconFor(sel))
                menuDeadline = now + MENU_TIMEOUT_MS
            }
            return
        }
        if (count == 1) {
            sel = Sel.values()[(sel.ordinal + 1) % Sel.values().size]
            renderer.show(iconFor(sel), 0.4f)
            menuDeadline = now + MENU_TIMEOUT_MS
        } else {
            execute(sel)
            renderer.flash()
            menuOpen = false
            toastUntil = now + 650
        }
    }

    private fun iconFor(s: Sel) = when (s) {
        Sel.PLAY_PAUSE -> if (media.playing) GlyphIcon.PAUSE else GlyphIcon.PLAY
        Sel.NEXT -> GlyphIcon.NEXT
        Sel.PREV -> GlyphIcon.PREV
    }

    private fun execute(s: Sel) {
        lastOwnCommandMs = SystemClock.uptimeMillis()
        when (s) {
            Sel.PLAY_PAUSE -> media.playPause()
            Sel.NEXT -> media.next()
            Sel.PREV -> media.previous()
        }
    }

    /** Comandi dall'app o dalla notifica: esegue e mostra l'icona. */
    private fun command(action: String) {
        val s = when (action) { ACTION_NEXT -> Sel.NEXT; ACTION_PREV -> Sel.PREV; else -> Sel.PLAY_PAUSE }
        val icon = iconFor(s)
        execute(s)
        menuOpen = false
        toast(icon, force = true)
        renderer.flash()
    }

    private fun toast(icon: GlyphIcon, force: Boolean = false) {
        if (menuOpen) return
        if (!force && !prefs.showExternal) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastOwnCommandMs < 1500) return // l'abbiamo già mostrato noi
        renderer.show(icon)
        toastUntil = now + TOAST_MS
        lingerUntil = now + LINGER_MS
    }

    // ---------- Eventi del player ----------

    override fun onPlayingChanged(playing: Boolean) = toast(if (playing) GlyphIcon.PLAY else GlyphIcon.PAUSE)
    override fun onTrackChanged() = toast(GlyphIcon.NEXT)

    // ---------- Notifica e stato ----------

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Glyph Wave", NotificationManager.IMPORTANCE_LOW)
        )
        fun pi(action: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, GlyphWaveService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        fun act(title: String, action: String, req: Int) =
            Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat_wave), title, pi(action, req)).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_wave)
            .setContentTitle("Glyph Wave attivo")
            .setContentText("Due colpetti sul retro per i comandi")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(act("⏮", ACTION_PREV, 1))
            .addAction(act("⏯", ACTION_TOGGLE, 2))
            .addAction(act("⏭", ACTION_NEXT, 3))
            .addAction(act("Ferma", ACTION_STOP, 4))
            .build()
    }

    private fun buildStatus(): String = buildString {
        append(if (glyph.supported) (if (glyph.ready) "Glyph: collegata" else "Glyph: in attesa…") else "Glyph: non presente (solo anteprima)")
        glyph.error?.let { append(" — ").append(it) }
        append("\nAudio: ").append(source?.label ?: "—")
        sourceError?.let { append(" — ").append(it) }
        if (media.playing && analyzer.silent) append(" — ricevo solo silenzio: prova la cattura riproduzione")
        append("\nPlayer: ")
        append(if (media.hasSessionAccess) (media.playerName ?: "nessuno") else "accesso notifiche non concesso (comandi base)")
        append(if (media.playing) " ▶" else " ⏸")
        if (prefs.faceDownOnly) append("\nTelefono: ").append(if (knocks?.faceDown == true) "a faccia in giù" else "non a faccia in giù")
    }

    private fun shutdown() {
        if (initialized) {
            initialized = false
            handler.removeCallbacksAndMessages(null)
            handler.post {
                knocks?.stop()
                source?.stop()
                media.stop()
                glyph.stop()
                thread.quitSafely()
            }
        }
        running = false
        lastFrame = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (initialized) shutdown()
        super.onDestroy()
    }

    private object NoEvents : MediaEvents {
        override fun onPlayingChanged(playing: Boolean) {}
        override fun onTrackChanged() {}
    }

    companion object {
        const val ACTION_START = "dev.glyphwave.START"
        const val ACTION_STOP = "dev.glyphwave.STOP"
        const val ACTION_PREFS = "dev.glyphwave.PREFS"
        const val ACTION_TOGGLE = "dev.glyphwave.TOGGLE"
        const val ACTION_NEXT = "dev.glyphwave.NEXT"
        const val ACTION_PREV = "dev.glyphwave.PREV"
        const val EXTRA_PROJECTION = "projection"
        const val EXTRA_RESULT_CODE = "resultCode"

        private const val CHANNEL = "glyphwave"
        private const val NOTIF_ID = 7
        private const val FRAME_MS = 33L
        private const val MENU_TIMEOUT_MS = 3500L
        private const val TOAST_MS = 1100L
        private const val LINGER_MS = 2500L

        @Volatile var running = false
        @Volatile var lastFrame: IntArray? = null
        @Volatile var matrixSize = 13
        @Volatile var status: String = ""
        @Volatile private var sourceError: String? = null

        fun send(ctx: Context, action: String) =
            ctx.startService(Intent(ctx, GlyphWaveService::class.java).setAction(action))
    }
}
