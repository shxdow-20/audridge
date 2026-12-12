package io.tvlink.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Controls TV volume, mute, auto-mute, media playback, app launches, and optional
 * Accessibility-backed Back/Home/Power actions directly on the TV without port 6466.
 */
internal class TvControlController(
    context: Context,
    private val broadcast: (JSONObject) -> Unit
) : Closeable {
    private val app = context.applicationContext
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val closed = AtomicBoolean(false)
    private val tvName = runCatching {
        Settings.Global.getString(app.contentResolver, "device_name")
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL

    @Volatile private var audioListening = false
    @Volatile private var autoMute = true
    @Volatile private var mutedByAudridge = false
    @Volatile private var status = "Connected to TV controls."

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (closed.get()) return
            if (intent.action == ACTION_VOLUME_CHANGED || intent.action == ACTION_STREAM_MUTE_CHANGED) {
                broadcast(snapshot())
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(ACTION_VOLUME_CHANGED)
            addAction(ACTION_STREAM_MUTE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            app.registerReceiver(volumeReceiver, filter)
        }
        AudridgeAccessibilityService.onAvailabilityChanged = {
            if (!closed.get()) broadcast(snapshot())
        }
    }

    fun command(value: JSONObject, reply: (JSONObject) -> Unit = {}) {
        if (closed.get()) return
        when (value.optString("type")) {
            "remote_connect" -> {
                status = connectedStatus()
                broadcast(snapshot())
            }
            "remote_disconnect" -> {
                status = "Remote paused."
                broadcast(snapshot())
            }
            "remote_auto_mute" -> {
                autoMute = value.optBoolean("enabled", true)
                syncMute()
                broadcast(snapshot())
            }
            "remote_key" -> {
                val key = value.optInt("key", -1)
                val direction = value.optInt("direction", 3)
                if (direction == 2) return
                handleKey(key)
            }
            "remote_launch" -> launchLink(value.optString("link"), reply)
        }
    }

    fun snapshot(): JSONObject = JSONObject()
        .put("type", "remote_state")
        .put("name", tvName)
        .put("status", connectedStatus())
        .put("connected", true)
        .put("pairingNeeded", false)
        .put("accessibilityEnabled", AudridgeAccessibilityService.isEnabled)
        .put("dpadEnabled", AudridgeAccessibilityService.supportsDpad)
        .put("volume", currentVolume())

    fun setAudioListening(listening: Boolean) {
        audioListening = listening
        syncMute()
        if (!closed.get()) broadcast(snapshot())
    }

    private fun connectedStatus(): String =
        if (AudridgeAccessibilityService.supportsDpad) {
            "Connected directly to $tvName (D-pad, Back, Home, volume & apps ready)."
        } else if (AudridgeAccessibilityService.isEnabled) {
            "Connected directly to $tvName."
        } else {
            "Volume, playback & apps ready. Enable Audridge in TV Accessibility for D-pad, Back & Home."
        }

    private fun handleKey(key: Int) {
        when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> performAccessibility("Up") { it.performDpadUp() }
            KeyEvent.KEYCODE_DPAD_DOWN -> performAccessibility("Down") { it.performDpadDown() }
            KeyEvent.KEYCODE_DPAD_LEFT -> performAccessibility("Left") { it.performDpadLeft() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> performAccessibility("Right") { it.performDpadRight() }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> performAccessibility("OK") { it.performDpadCenter() }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                broadcast(snapshot())
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                broadcast(snapshot())
            }
            KeyEvent.KEYCODE_VOLUME_MUTE -> {
                mutedByAudridge = false
                audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                broadcast(snapshot())
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> dispatchMediaKey(key)
            KeyEvent.KEYCODE_BACK -> performAccessibility("Back") { it.performBack() }
            KeyEvent.KEYCODE_HOME -> performAccessibility("Home") { it.performHome() }
            KeyEvent.KEYCODE_POWER -> performAccessibility("Power menu") { it.performPowerMenu() }
        }
    }

    private inline fun performAccessibility(label: String, action: (AudridgeAccessibilityService) -> Boolean) {
        val service = AudridgeAccessibilityService.instance
        if (service == null || !action(service)) {
            status = "Enable Audridge in TV Settings > Accessibility to use $label."
            broadcast(snapshot())
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val manager = audioManager ?: return
        val now = SystemClock.uptimeMillis()
        manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun launchLink(rawLink: String, reply: (JSONObject) -> Unit) {
        val link = rawLink.trim().take(512)
        if (link.isEmpty()) return

        if (link == "audridge://accessibility") {
            val ok = runCatching {
                app.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.isSuccess
            reply(
                JSONObject()
                    .put("type", "app_launch_result")
                    .put("ok", ok)
                    .put(
                        "message",
                        if (ok) "Opened Accessibility settings on your TV. Enable Audridge there."
                        else "Open TV Settings > Accessibility and enable Audridge."
                    )
            )
            return
        }

        if (link.startsWith("audridge://bridge") || link.startsWith("tvlink://bridge")) {
            val ok = runCatching {
                app.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(link))
                        .setPackage(app.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }.isSuccess
            reply(
                JSONObject()
                    .put("type", "app_launch_result")
                    .put("ok", ok)
                    .put("message", if (ok) "Opened Audridge on your TV." else "Could not open Audridge on TV.")
            )
            return
        }

        val uriLaunched = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
        }.isSuccess
        if (uriLaunched) {
            reply(JSONObject().put("type", "app_launch_result").put("ok", true).put("message", "Opened on your TV."))
            return
        }

        val fallbackPackage = PACKAGE_FALLBACKS.entries.firstOrNull { (prefix, _) ->
            link.contains(prefix, ignoreCase = true)
        }?.value
        if (fallbackPackage != null) {
            val pm = app.packageManager
            val launchIntent = pm.getLeanbackLaunchIntentForPackage(fallbackPackage)
                ?: pm.getLaunchIntentForPackage(fallbackPackage)
            if (launchIntent != null) {
                val ok = runCatching {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    app.startActivity(launchIntent)
                }.isSuccess
                if (ok) {
                    reply(JSONObject().put("type", "app_launch_result").put("ok", true).put("message", "Opened on your TV."))
                    return
                }
            }
        }

        reply(
            JSONObject()
                .put("type", "app_launch_result")
                .put("ok", false)
                .put("message", "Could not open that app on your TV.")
        )
    }

    private fun currentVolume(): JSONObject {
        val manager = audioManager ?: return JSONObject().put("level", 0).put("maximum", 0).put("muted", false)
        val level = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val muted = manager.isStreamMute(AudioManager.STREAM_MUSIC)
        return JSONObject()
            .put("level", level)
            .put("maximum", max)
            .put("muted", muted)
    }

    private fun syncMute() {
        val manager = audioManager ?: return
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val currentlyMuted = manager.isStreamMute(AudioManager.STREAM_MUSIC)
        if (audioListening && autoMute && !currentlyMuted && !mutedByAudridge) {
            mutedByAudridge = true
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        } else if ((!audioListening || !autoMute) && mutedByAudridge) {
            mutedByAudridge = false
            if (currentlyMuted) {
                manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        AudridgeAccessibilityService.onAvailabilityChanged = null
        if (mutedByAudridge) {
            mutedByAudridge = false
            runCatching {
                val manager = audioManager
                if (manager != null && manager.isStreamMute(AudioManager.STREAM_MUSIC)) {
                    manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                }
            }
        }
        runCatching { app.unregisterReceiver(volumeReceiver) }
    }

    companion object {
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"

        private val PACKAGE_FALLBACKS = mapOf(
            "hotstar" to "in.startv.hotstar",
            "sonyliv" to "com.sonyliv",
            "netflix" to "com.netflix.ninja",
            "youtube.com" to "com.google.android.youtube.tv",
            "spotify" to "com.spotify.tv.android",
            "primevideo" to "com.amazon.amazonvideo.livingroom"
        )
    }
}
