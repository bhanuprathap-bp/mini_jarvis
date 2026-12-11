package com.jarvis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.jarvis.assistant.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val settings = Settings(context)
        // The always-listening toggle must survive a reboot like Naomi's wake toggle.
        // Keep startOnBoot as a separate opt-in for users who want Jarvis running at boot
        // without enabling the always-listening setting.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED ||
            (!settings.alwaysListening && !settings.startOnBoot)
        ) return
        // Newer Android versions may refuse to start a microphone service at boot; the
        // accessibility service retries once it connects.
        runCatching { JarvisService.startIfSwitchedOn(context) }.onFailure { Log.w("Jarvis", "boot start refused", it) }
    }
}
