package com.sonymobile.xperiatransfermobile2.throwid

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

class ThrowRemoteControlService : AccessibilityService() {

    private var activePath: Path? = null
    private var lastX = 0f
    private var lastY = 0f
    private var strokeStartTimeMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun performRemoteTouch(action: Int, normalizedX: Float, normalizedY: Float) {
        val metrics = DisplayMetrics()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val px = (normalizedX.coerceIn(0f, 1f) * metrics.widthPixels).coerceIn(1f, (metrics.widthPixels - 1).toFloat())
        val py = (normalizedY.coerceIn(0f, 1f) * metrics.heightPixels).coerceIn(1f, (metrics.heightPixels - 1).toFloat())

        when (action) {
            ThrowProtocol.TOUCH_DOWN -> {
                activePath = Path().apply { moveTo(px, py) }
                lastX = px
                lastY = py
                strokeStartTimeMs = System.currentTimeMillis()
            }
            ThrowProtocol.TOUCH_MOVE -> {
                activePath?.lineTo(px, py)
                lastX = px
                lastY = py
            }
            ThrowProtocol.TOUCH_UP, ThrowProtocol.TOUCH_CANCEL -> {
                val path = activePath ?: Path().apply { moveTo(px, py) }
                path.lineTo(px, py)
                val elapsed = (System.currentTimeMillis() - strokeStartTimeMs).coerceIn(30L, 1200L)
                val stroke = GestureDescription.StrokeDescription(path, 0L, elapsed)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                dispatchGesture(gesture, null, null)
                activePath = null
            }
        }
    }

    fun performNavAction(navAction: Int) {
        when (navAction) {
            ThrowProtocol.NAV_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            ThrowProtocol.NAV_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            ThrowProtocol.NAV_RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        }
    }

    companion object {
        @Volatile
        var instance: ThrowRemoteControlService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val target = "${context.packageName}/${ThrowRemoteControlService::class.java.name}"
            return enabledServices.split(':').any { it.equals(target, ignoreCase = true) }
        }
    }
}
