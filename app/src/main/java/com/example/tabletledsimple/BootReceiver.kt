package com.example.tabletledsimple

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Starts the MQTT service after the tablet boots and after the app is
 * updated, so the LED keeps working without anyone opening the app.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            Log.d("BootReceiver", "$action -> starting MqttService")
            try {
                ContextCompat.startForegroundService(context, Intent(context, MqttService::class.java))
            } catch (t: Throwable) {
                Log.e("BootReceiver", "Couldn't start MqttService", t)
            }
        }
    }
}
