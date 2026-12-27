package com.evan.listapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.provider.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val enabled = context.getSharedPreferences("list_settings", Context.MODE_PRIVATE)
            .getBoolean("autostart_overlay", false)
        if (enabled && Settings.canDrawOverlays(context)) {
            try {
                context.startForegroundService(Intent(context, OverlayService::class.java))
            } catch (error: IllegalStateException) {
                Log.w("List", "Android refused to restore the overlay after boot.", error)
            } catch (error: SecurityException) {
                Log.w("List", "Overlay startup permission was denied after boot.", error)
            }
        }
    }
}
