package com.ultron.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

/** Restores the floating Ultron overlay bubble after device reboot if previously enabled. */
class UltronBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs.isOverlayBootEnabled(context)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, UltronOverlayService::class.java))
        } catch (e: Exception) {
            Log.w("UltronBoot", "Boot overlay start skipped: ${e.message}")
        }
    }
}
