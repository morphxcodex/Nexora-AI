package com.velox.ai.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The automation "hands" of NEXORA AI. The service itself stays passive: it only registers
 * itself in the shared [AccessibilityBridge] and tracks the foreground package.
 * All node inspection / gestures are driven on demand by [AccessibilityBridge].
 */
@AndroidEntryPoint
class VeloxAccessibilityService : AccessibilityService() {

    @Inject lateinit var bridge: AccessibilityBridge

    override fun onServiceConnected() {
        super.onServiceConnected()
        bridge.service = this
        serviceInfo = serviceInfo?.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { bridge.foregroundPackage = it }
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (bridge.service === this) bridge.service = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (bridge.service === this) bridge.service = null
        super.onDestroy()
    }
}
