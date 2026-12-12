package io.tvlink.bridge

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent

/**
 * Optional Android AccessibilityService that provides Back, Home, Power-menu,
 * and (on Android 13+) D-pad Up/Down/Left/Right/OK navigation actions for the
 * browser remote without requiring Android TV Remote port 6466.
 */
class AudridgeAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        BridgeWebHost.attachAccessibility(applicationContext)
        onAvailabilityChanged?.invoke(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        BridgeWebHost.detachAccessibility()
        onAvailabilityChanged?.invoke(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        BridgeWebHost.detachAccessibility()
        onAvailabilityChanged?.invoke(false)
        super.onDestroy()
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun performPowerMenu(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    fun performDpadUp(): Boolean =
        Build.VERSION.SDK_INT >= 33 && performGlobalAction(GLOBAL_ACTION_DPAD_UP)

    fun performDpadDown(): Boolean =
        Build.VERSION.SDK_INT >= 33 && performGlobalAction(GLOBAL_ACTION_DPAD_DOWN)

    fun performDpadLeft(): Boolean =
        Build.VERSION.SDK_INT >= 33 && performGlobalAction(GLOBAL_ACTION_DPAD_LEFT)

    fun performDpadRight(): Boolean =
        Build.VERSION.SDK_INT >= 33 && performGlobalAction(GLOBAL_ACTION_DPAD_RIGHT)

    fun performDpadCenter(): Boolean =
        Build.VERSION.SDK_INT >= 33 && performGlobalAction(GLOBAL_ACTION_DPAD_CENTER)

    companion object {
        @Volatile
        var instance: AudridgeAccessibilityService? = null
            private set

        @Volatile
        var onAvailabilityChanged: ((Boolean) -> Unit)? = null

        val isEnabled: Boolean
            get() = instance != null

        val supportsDpad: Boolean
            get() = Build.VERSION.SDK_INT >= 33 && instance != null
    }
}
