package com.hberkez.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val action = i.action ?: return
        val shouldStart = when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON" ->
                Prefs.sp(c).getBoolean(Prefs.BOOT, false) || Prefs.isServiceEnabled(c)
            Intent.ACTION_MY_PACKAGE_REPLACED ->
                Prefs.isServiceEnabled(c)
            else -> false
        }
        if (shouldStart) {
            IslandService.ensureRunning(c)
        }
    }
}
