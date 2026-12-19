package com.hberkez.island

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Redmi Note 11 Pro (Android 13 / HyperOS 1) için optimize edilmiş hafif erişilebilirlik servisi.
 * Yalnızca TYPE_WINDOW_STATE_CHANGED olaylarını izler; pencere içeriği okumaz.
 */
class IslandAccessibility : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        IslandBus.a11y = this
        val svc = IslandBus.service
        if (svc != null) {
            svc.onA11yChanged()
        } else if (Prefs.isServiceEnabled(this)) {
            IslandService.ensureRunning(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val svc = IslandBus.service
        if (svc == null) {
            if (Prefs.isServiceEnabled(this)) {
                IslandService.ensureRunning(this)
            }
            return
        }
        val pkg = e.packageName?.toString() ?: return
        val cls = e.className?.toString() ?: ""
        svc.onActiveWindowChanged(pkg, cls)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        IslandBus.a11y = null
        IslandBus.service?.onA11yChanged()
        return super.onUnbind(intent)
    }
}
