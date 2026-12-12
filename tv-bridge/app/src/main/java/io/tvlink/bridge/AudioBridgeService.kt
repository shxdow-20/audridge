package io.tvlink.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class AudioBridgeService : Service() {
    @Volatile private var projection: MediaProjection? = null
    @Volatile private var server: TcpAudioServer? = null
    @Volatile private var directServer: DirectWebServer? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var captureThread: Thread? = null
    @Volatile private var captureChannels = WireProtocol.DEFAULT_CHANNELS
    // Each capture run gets its own flag, so a reader thread from a stopped run can never
    // keep reading a stopped AudioRecord after a new run has started.
    @Volatile private var captureRun: AtomicBoolean? = null
    private val captureActive: Boolean get() = captureRun?.get() == true
    private val streamingClients = ConcurrentHashMap.newKeySet<AudioReceiverSession>()
    private var projectionCallback: MediaProjection.Callback? = null
    private var foregroundStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startBridge(intent)
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseResources()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        publishStatus(getString(R.string.status_stopped))
        super.onDestroy()
    }

    private fun startBridge(intent: Intent) {
        releaseResources()
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode == 0 || resultData == null) {
            publishStatus("Audio-capture approval was not received.")
            stopSelf()
            return
        }

        createNotificationChannel()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
            foregroundStarted = true
        } catch (exception: RuntimeException) {
            publishStatus("Could not start foreground service: ${exception.message ?: "not allowed"}")
            stopSelf()
            return
        }

        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val mediaProjection = manager.getMediaProjection(resultCode, resultData)
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    publishStatus("Android audio-capture permission ended.")
                    stopSelf()
                }
            }
            mediaProjection.registerCallback(callback, Handler(Looper.getMainLooper()))
            projection = mediaProjection
            projectionCallback = callback

            val tcpServer = TcpAudioServer(
                context = applicationContext,
                onStatus = ::publishStatus,
                onControl = ::handleControl,
                onClientDisconnected = { client, receiverCount ->
                    handleClientDisconnected(client, receiverCount)
                }
            )
            server = tcpServer
            tcpServer.start()
            val webServer = BridgeWebHost.attachService(
                context = applicationContext,
                onStatus = ::publishStatus,
                onControl = ::handleControl,
                onClientDisconnected = { client, receiverCount -> handleClientDisconnected(client, receiverCount) }
            )
            directServer = webServer
            publishStatus("Bridge running. Scan the QR code or tap Start listening on your phone.")
        } catch (exception: RuntimeException) {
            publishStatus("Could not start audio capture: ${exception.message ?: "initialization failed"}")
            stopSelf()
        }
    }

    @Synchronized
    private fun handleControl(client: AudioReceiverSession, message: JSONObject) {
        when (message.optString("type")) {
            "hello" -> {
                val supportedChannels = message.optJSONArray("supportedChannels")
                val supportsSixChannels = supportedChannels?.let { values ->
                    (0 until values.length()).any { values.optInt(it) == WireProtocol.SURROUND_CHANNELS }
                } ?: (message.optInt("channels") == WireProtocol.SURROUND_CHANNELS)
                client.setAudioCapabilities(message.optInt("protocolVersion", 1), supportsSixChannels)
                client.sendControl(
                    JSONObject()
                        .put("type", "hello_ack")
                        .put("protocolVersion", WireProtocol.VERSION)
                        .put("supportedChannels", org.json.JSONArray().put(2).put(6))
                        .put("state", if (streamingClients.contains(client)) "streaming" else "ready")
                        .put("surroundOutput", surroundOutputMode())
                )
            }

            "start" -> {
                streamingClients.add(client)
                if (startAudioCapture()) {
                    client.sendControl(statusMessage("streaming", client))
                    client.setAudioEnabled(true)
                    directServer?.setAudioListening(streamingClients.isNotEmpty())
                    publishStreamingStatus()
                } else {
                    streamingClients.remove(client)
                    client.setAudioEnabled(false)
                    directServer?.setAudioListening(streamingClients.isNotEmpty())
                    client.sendControl(
                        JSONObject()
                            .put("type", "error")
                            .put("code", "capture_unavailable")
                            .put("message", currentStatus)
                    )
                }
            }

            "stop" -> {
                client.setAudioEnabled(false)
                streamingClients.remove(client)
                directServer?.setAudioListening(streamingClients.isNotEmpty())
                if (streamingClients.isEmpty()) stopAudioCapture()
                client.sendControl(statusMessage("ready", client))
                publishStreamingStatus()
            }

            "status" -> client.sendControl(
                statusMessage(if (streamingClients.contains(client)) "streaming" else "ready", client)
            )

            "set_codec" -> {
                if (message.optString("codec") == "PCM_S16LE") {
                    client.sendControl(
                        statusMessage(if (streamingClients.contains(client)) "streaming" else "ready", client)
                    )
                } else {
                    client.sendControl(
                        JSONObject()
                            .put("type", "error")
                            .put("code", "unsupported_codec")
                            .put("supported", org.json.JSONArray().put("PCM_S16LE"))
                    )
                }
            }

            else -> client.sendControl(
                JSONObject()
                    .put("type", "error")
                    .put("code", "unknown_command")
                    .put("message", "Supported commands are hello, start, stop, status, and set_codec.")
            )
        }
    }

    @Synchronized
    private fun handleClientDisconnected(client: AudioReceiverSession, receiverCount: Int) {
        client.setAudioEnabled(false)
        streamingClients.remove(client)
        directServer?.setAudioListening(streamingClients.isNotEmpty())
        if (streamingClients.isEmpty()) stopAudioCapture()
        publishStatus(
            if (receiverCount == 0) "No phone receivers connected."
            else "$receiverCount phone receiver${if (receiverCount == 1) "" else "s"} connected."
        )
    }

    private fun publishStreamingStatus() {
        val count = streamingClients.size
        publishStatus(
            if (count == 0) "Connected; waiting for a phone to start audio."
            else "Streaming 48 kHz ${if (captureChannels == WireProtocol.SURROUND_CHANNELS) "6-channel" else "stereo"} PCM to $count receiver${if (count == 1) "" else "s"}."
        )
    }

    @Synchronized
    private fun startAudioCapture(): Boolean {
        if (captureActive) return true
        val mediaProjection = projection ?: return false

        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val configuration = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        var record = createCaptureRecord(configuration, WireProtocol.SURROUND_CHANNELS, encoding)
            ?: createCaptureRecord(configuration, WireProtocol.DEFAULT_CHANNELS, encoding)
        if (record == null) {
            publishStatus("Could not create a 48 kHz audio input.")
            return false
        }
        var channels = record.channelCount
        if (channels !in listOf(WireProtocol.DEFAULT_CHANNELS, WireProtocol.SURROUND_CHANNELS)) {
            try { record.release() } catch (_: RuntimeException) { }
            publishStatus("Android returned an unsupported number of audio channels ($channels).")
            return false
        }

        return try {
            try {
                record.startRecording()
            } catch (surroundStartError: RuntimeException) {
                if (channels != WireProtocol.SURROUND_CHANNELS) throw surroundStartError
                try { record.release() } catch (_: RuntimeException) { }
                record = createCaptureRecord(configuration, WireProtocol.DEFAULT_CHANNELS, encoding)
                    ?: throw surroundStartError
                channels = record.channelCount
                record.startRecording()
            }
            audioRecord = record
            val startedRecord = record
            val startedChannels = channels
            captureChannels = startedChannels
            val run = AtomicBoolean(true)
            captureRun = run
            captureThread = Thread({ readAudioFrames(startedRecord, startedChannels, run) }, "Audridge-AudioCapture").apply {
                isDaemon = true
                start()
            }
            true
        } catch (exception: RuntimeException) {
            captureRun = null
            captureChannels = WireProtocol.DEFAULT_CHANNELS
            try { record.release() } catch (_: RuntimeException) { }
            publishStatus("Could not start audio capture: ${exception.message ?: "recording failed"}")
            false
        }
    }

    private fun createCaptureRecord(
        configuration: AudioPlaybackCaptureConfiguration,
        channels: Int,
        encoding: Int
    ): AudioRecord? {
        val stereoMinimum = AudioRecord.getMinBufferSize(
            WireProtocol.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            encoding
        )
        if (stereoMinimum <= 0) return null
        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(WireProtocol.SAMPLE_RATE)
            .apply {
                if (channels == WireProtocol.SURROUND_CHANNELS) setChannelIndexMask((1 shl channels) - 1)
                else setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            }
            .build()
        val bufferSize = maxOf(
            stereoMinimum * channels / WireProtocol.DEFAULT_CHANNELS,
            WireProtocol.frameBytes(channels) * 4
        )
        val record = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(configuration)
                .build()
        } catch (_: RuntimeException) {
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED || record.channelCount != channels) {
            try { record.release() } catch (_: RuntimeException) { }
            return null
        }
        return record
    }

    private fun readAudioFrames(record: AudioRecord, channels: Int, run: AtomicBoolean) {
        val frame = ByteArray(WireProtocol.frameBytes(channels))
        val audioManager = getSystemService(AudioManager::class.java)
        var silentSinceNanos = 0L
        var silenceReported = false
        try {
            while (run.get()) {
                var filled = 0
                while (filled < frame.size && run.get()) {
                    val count = record.read(frame, filled, frame.size - filled, AudioRecord.READ_BLOCKING)
                    if (count < 0) {
                        if (run.get()) {
                            publishStatus("Audio capture stopped with error $count.")
                            notifyStreamingClients(
                                JSONObject()
                                    .put("type", "error")
                                    .put("code", "capture_interrupted")
                                    .put("message", "The TV stopped capturing audio. Tap Start listening to retry.")
                            )
                        }
                        return
                    }
                    filled += count
                }
                if (filled == frame.size && run.get()) {
                    val timestamp = System.nanoTime()
                    val pcm = frame.copyOf()
                    server?.sendAudio(pcm, timestamp, channels)
                    directServer?.sendAudio(pcm, timestamp, channels)

                    // Apps such as Netflix opt out of playback capture, and Dolby passthrough
                    // skips the mixer: either way Android hands us digital silence while
                    // something is audibly playing. Tell the listener instead of staying mute.
                    if (WireProtocol.isSilent(pcm)) {
                        if (silentSinceNanos == 0L) silentSinceNanos = timestamp
                        if (!silenceReported &&
                            timestamp - silentSinceNanos >= SILENT_CAPTURE_REPORT_NANOS &&
                            audioManager?.isMusicActive == true
                        ) {
                            silenceReported = true
                            reportSilentCapture()
                        }
                    } else {
                        silentSinceNanos = 0L
                        if (silenceReported) {
                            silenceReported = false
                            notifyStreamingClients(JSONObject().put("type", "notice").put("code", "capture_resumed"))
                            publishStreamingStatus()
                        }
                    }
                }
            }
        } finally {
            synchronized(this) {
                if (audioRecord === record) audioRecord = null
                if (captureThread === Thread.currentThread()) captureThread = null
                if (captureRun === run) captureRun = null
            }
            try {
                record.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun reportSilentCapture() {
        val passthroughForced = surroundOutputMode() == "always" || surroundOutputMode() == "manual"
        val message = if (passthroughForced) {
            "The TV is playing audio, but Audridge hears silence. Surround sound is set to send Dolby " +
                "audio straight to HDMI, which skips Android's mixer. Set TV Settings > Sound > Surround " +
                "sound to Auto or Never (PCM). Netflix and some DRM apps also block capture."
        } else {
            "The TV is playing audio, but Audridge hears silence. The playing app blocks audio " +
                "capture: Netflix and some DRM apps do this, and Android does not allow other apps to bypass it."
        }
        publishStatus(message)
        notifyStreamingClients(
            JSONObject()
                .put("type", "notice")
                .put("code", "capture_silent")
                .put("surroundOutput", surroundOutputMode())
                .put("message", message)
        )
    }

    private fun notifyStreamingClients(message: JSONObject) {
        streamingClients.forEach { it.sendControl(message) }
    }

    /** Reports the TV's encoded-surround (Dolby passthrough) setting where Android exposes it. */
    private fun surroundOutputMode(): String {
        if (Build.VERSION.SDK_INT < 31) return "unknown"
        return when (getSystemService(AudioManager::class.java)?.encodedSurroundMode) {
            AudioManager.ENCODED_SURROUND_OUTPUT_AUTO -> "auto"
            AudioManager.ENCODED_SURROUND_OUTPUT_NEVER -> "never"
            AudioManager.ENCODED_SURROUND_OUTPUT_ALWAYS -> "always"
            AudioManager.ENCODED_SURROUND_OUTPUT_MANUAL -> "manual"
            else -> "unknown"
        }
    }

    @Synchronized
    private fun stopAudioCapture() {
        val run = captureRun ?: return
        if (!run.getAndSet(false)) return
        captureRun = null
        captureChannels = WireProtocol.DEFAULT_CHANNELS
        try {
            audioRecord?.stop()
        } catch (_: RuntimeException) {
        }
    }

    private fun statusMessage(state: String, client: AudioReceiverSession? = null): JSONObject = JSONObject()
        .put("type", "status")
        .put("state", state)
        .put("codec", "PCM_S16LE")
        .put("sampleRate", WireProtocol.SAMPLE_RATE)
        .put("channels", client?.outputChannels(captureChannels) ?: captureChannels)
        .put("bitsPerSample", WireProtocol.BITS_PER_SAMPLE)

    private fun releaseResources() {
        streamingClients.forEach { it.setAudioEnabled(false) }
        streamingClients.clear()
        stopAudioCapture()
        if (directServer != null) {
            BridgeWebHost.detachService()
            directServer = null
        }
        server?.close()
        server = null
        val oldProjection = projection
        val oldCallback = projectionCallback
        projection = null
        projectionCallback = null
        if (oldProjection != null) {
            if (oldCallback != null) {
                try {
                    oldProjection.unregisterCallback(oldCallback)
                } catch (_: RuntimeException) {
                }
            }
            try {
                oldProjection.stop()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_title),
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, AudioBridgeService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_PENDING_INTENT,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_stop), stopPendingIntent)
            .build()
    }

    private fun publishStatus(message: String) {
        currentStatus = message
        val active = BridgeWebHost.serviceActive
        val listeners = streamingClients.size
        val connected = BridgeWebHost.connectedClients()
        val channels = if (captureActive) captureChannels else 0
        currentStreamingCount = listeners
        currentConnectedCount = connected
        currentChannels = channels
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATUS, message)
                .putExtra(EXTRA_BRIDGE_ACTIVE, active)
                .putExtra(EXTRA_STREAMING_COUNT, listeners)
                .putExtra(EXTRA_CONNECTED_COUNT, connected)
                .putExtra(EXTRA_CHANNELS, channels)
        )
    }

    companion object {
        const val ACTION_START = "io.tvlink.bridge.action.START"
        const val ACTION_STOP = "io.tvlink.bridge.action.STOP"
        const val ACTION_STATUS = "io.tvlink.bridge.action.STATUS"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_STATUS = "status"
        const val EXTRA_BRIDGE_ACTIVE = "bridge_active"
        const val EXTRA_STREAMING_COUNT = "streaming_count"
        const val EXTRA_CONNECTED_COUNT = "connected_count"
        const val EXTRA_CHANNELS = "channels"

        @Volatile
        var currentStatus: String = "Ready. Open the link on your phone or press Start bridge."
            private set

        @Volatile
        var currentStreamingCount: Int = 0
            private set

        @Volatile
        var currentConnectedCount: Int = 0
            private set

        @Volatile
        var currentChannels: Int = 0
            private set

        private const val CHANNEL_ID = "tvlink_audio_bridge"
        private const val NOTIFICATION_ID = 5004
        private const val STOP_PENDING_INTENT = 5010
        private const val SILENT_CAPTURE_REPORT_NANOS = 4_000_000_000L
    }
}
