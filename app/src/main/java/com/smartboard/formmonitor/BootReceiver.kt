package com.smartboard.formmonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!FormMonitorService.isMonitoringEnabled(context)) return

        val serviceIntent = Intent(context, FormMonitorService::class.java).apply {
            putExtra(FormMonitorService.EXTRA_FORM_URL, FormMonitorService.savedUrl(context))
        }
        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }
}
