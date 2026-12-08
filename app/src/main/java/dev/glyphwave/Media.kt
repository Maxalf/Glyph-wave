package dev.glyphwave

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.KeyEvent

/**
 * Con l'accesso alle notifiche concesso permette di leggere e comandare le sessioni
 * multimediali delle altre app, e segnala al visualizzatore le notifiche "vere"
 * (messaggi, email, chiamate...) perché abbiano la precedenza sull'animazione.
 */
class MediaListenerService : NotificationListenerService() {

    private val alertedKeys = LinkedHashSet<String>()

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        if (!isRealAlert(sbn, rankingMap)) return
        GlyphWaveService.onNotificationAlert(sbn.packageName)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        alertedKeys.remove(sbn.key)
    }

    private fun isRealAlert(sbn: StatusBarNotification, rankingMap: RankingMap?): Boolean {
        if (sbn.packageName == packageName) return false
        val n = sbn.notification
        if (sbn.isOngoing) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) return false
        if (n.category in IGNORED_CATEGORIES) return false
        if (rankingMap != null) {
            val r = Ranking()
            if (rankingMap.getRanking(sbn.key, r)) {
                // Rispetta "Non disturbare" e ignora le notifiche silenziose
                if (!r.matchesInterruptionFilter()) return false
                if (r.importance < NotificationManager.IMPORTANCE_DEFAULT) return false
            }
        }
        // Aggiornamenti della stessa notifica che non devono riavvisare
        val alertOnce = n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        if (alertOnce && sbn.key in alertedKeys) return false
        alertedKeys += sbn.key
        if (alertedKeys.size > 200) alertedKeys.remove(alertedKeys.first())
        return true
    }

    private companion object {
        val IGNORED_CATEGORIES = setOf(
            Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_SYSTEM,
            Notification.CATEGORY_STATUS,
            Notification.CATEGORY_NAVIGATION,
        )
    }
}

/** Eventi di riproduzione osservati. */
interface MediaEvents {
    fun onPlayingChanged(playing: Boolean)
    fun onTrackChanged()
}

/**
 * Collegamento con il player attivo (Spotify, YouTube Music, ecc.).
 * Senza accesso alle notifiche ripiega sui tasti multimediali "virtuali".
 */
class MediaHub(private val ctx: Context, private val handler: Handler, private val events: MediaEvents) {

    private val audio = ctx.getSystemService(AudioManager::class.java)!!
    private val msm = ctx.getSystemService(MediaSessionManager::class.java)!!
    private val listener = ComponentName(ctx, MediaListenerService::class.java)
    private var controller: MediaController? = null
    private var lastTrackKey: String? = null
    private var lastPollMs = 0L

    var playing = false
        private set
    val hasSessionAccess: Boolean get() = hasNotificationAccess(ctx)
    val playerName: String?
        get() = controller?.packageName

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pickController(list ?: emptyList())
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = setPlaying(state?.state == PlaybackState.STATE_PLAYING)
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            val key = metadata?.let {
                (it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "") + "|" +
                    (it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            }
            if (key != null && lastTrackKey != null && key != lastTrackKey) events.onTrackChanged()
            if (key != null) lastTrackKey = key
        }
        override fun onSessionDestroyed() { handler.post { refresh() } }
    }

    fun start() {
        if (!hasSessionAccess) return
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, listener, handler)
            refresh()
        } catch (_: SecurityException) { }
    }

    fun stop() {
        try { msm.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Throwable) {}
        controller?.unregisterCallback(callback)
        controller = null
    }

    /** Da chiamare spesso: senza sessioni usa AudioManager.isMusicActive (con poca frequenza). */
    fun poll(nowMs: Long) {
        if (controller != null) return
        if (nowMs - lastPollMs < 400) return
        lastPollMs = nowMs
        if (hasSessionAccess && nowMs - lastRefreshMs > 3000) { lastRefreshMs = nowMs; refresh() }
        if (controller == null) setPlaying(audio.isMusicActive)
    }
    private var lastRefreshMs = 0L

    private fun refresh() {
        try { pickController(msm.getActiveSessions(listener)) } catch (_: SecurityException) { }
    }

    private fun pickController(list: List<MediaController>) {
        val best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (best?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(callback)
        controller = best
        lastTrackKey = null
        best?.let {
            it.registerCallback(callback, handler)
            callback.onMetadataChanged(it.metadata)
            setPlaying(it.playbackState?.state == PlaybackState.STATE_PLAYING)
        }
    }

    private fun setPlaying(p: Boolean) {
        if (p == playing) return
        playing = p
        events.onPlayingChanged(p)
    }

    fun playPause() {
        val c = controller
        if (c != null) { if (playing) c.transportControls.pause() else c.transportControls.play() }
        else key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

    fun next() { controller?.transportControls?.skipToNext() ?: key(KeyEvent.KEYCODE_MEDIA_NEXT) }
    fun previous() { controller?.transportControls?.skipToPrevious() ?: key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }

    private fun key(code: Int) {
        val t = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    companion object {
        fun hasNotificationAccess(ctx: Context): Boolean =
            ctx.getSystemService(NotificationManager::class.java)!!
                .isNotificationListenerAccessGranted(ComponentName(ctx, MediaListenerService::class.java))
    }
}
