package dev.glyphwave

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/** Avvia Glyph Wave all'accensione del telefono (e dopo un aggiornamento dell'app). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> Unit
            else -> return
        }
        if (!Prefs(ctx).startOnBoot) return
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        try {
            ctx.startForegroundService(
                Intent(ctx, GlyphWaveService::class.java).setAction(GlyphWaveService.ACTION_BOOT)
            )
        } catch (t: Throwable) {
            Log.w("GlyphWave", "Avvio automatico non riuscito", t)
        }
    }
}
