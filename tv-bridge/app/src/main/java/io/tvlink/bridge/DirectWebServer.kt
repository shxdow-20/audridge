package io.tvlink.bridge

import android.content.Context
import org.json.JSONObject
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal object BridgeWebHost {
    private val lock = Any()
    private var server: DirectWebServer? = null
    private var uiActive = false
    private var accessibilityActive = false
    @Volatile var serviceActive = false
        private set

    fun attachUi(context: Context): DirectWebServer = synchronized(lock) {
        uiActive = true
        ensureServer(context.applicationContext)
    }

    fun detachUi() = synchronized(lock) {
        uiActive = false
        if (!serviceActive && !accessibilityActive) {
            server?.close()
            server = null
        }
    }

    fun attachAccessibility(context: Context): DirectWebServer = synchronized(lock) {
        accessibilityActive = true
        ensureServer(context.applicationContext)
    }

    fun detachAccessibility() = synchronized(lock) {
        accessibilityActive = false
        if (!serviceActive && !uiActive) {
            server?.close()
            server = null
        }
    }

    fun attachService(
        context: Context,
        onStatus: (String) -> Unit,
        onControl: (AudioReceiverSession, JSONObject) -> Unit,
        onClientDisconnected: (AudioReceiverSession, Int) -> Unit
    ): DirectWebServer = synchronized(lock) {
        serviceActive = true
        val activeServer = ensureServer(context.applicationContext)
        activeServer.attachBridge(onStatus, onControl, onClientDisconnected)
        activeServer
    }

    fun detachService() = synchronized(lock) {
        serviceActive = false
        server?.detachBridge()
        if (!uiActive && !accessibilityActive) {
            server?.close()
            server = null
        }
    }

    fun connectedClients(): Int = synchronized(lock) {
        server?.clientCount() ?: 0
    }

    private fun ensureServer(appContext: Context): DirectWebServer {
        val existing = server
        if (existing != null) {
            existing.start()
            return existing
        }
        return DirectWebServer(appContext).also {
            server = it
            it.start()
        }
    }
}

internal class DirectWebServer(
    context: Context
) {
    private data class AudioPacket(val sequence: Long, val timestampNanos: Long, val pcm: ByteArray)

    private val clients = ConcurrentHashMap.newKeySet<BrowserSession>()
    private val writerExecutor: ExecutorService = Executors.newCachedThreadPool()
    private val pingExecutor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "Audridge-ws-ping").apply { isDaemon = true }
    }
    private val remoteController = TvControlController(context.applicationContext) { state ->
        clients.forEach { it.sendRemoteState(state) }
    }
    private val server = ReceiverServer(context.applicationContext)
    private val started = AtomicBoolean(false)
    @Volatile private var bridgeActive = false
    @Volatile private var onStatusCallback: ((String) -> Unit)? = null
    @Volatile private var onControlCallback: ((AudioReceiverSession, JSONObject) -> Unit)? = null
    @Volatile private var onClientDisconnectedCallback: ((AudioReceiverSession, Int) -> Unit)? = null

    fun attachBridge(
        onStatus: (String) -> Unit,
        onControl: (AudioReceiverSession, JSONObject) -> Unit,
        onClientDisconnected: (AudioReceiverSession, Int) -> Unit
    ) {
        onStatusCallback = onStatus
        onControlCallback = onControl
        onClientDisconnectedCallback = onClientDisconnected
        bridgeActive = true
        clients.forEach { client ->
            client.sendBridgeReady()
        }
    }

    fun detachBridge() {
        bridgeActive = false
        onStatusCallback = null
        onControlCallback = null
        onClientDisconnectedCallback = null
        remoteController.setAudioListening(false)
        clients.forEach { client ->
            client.setAudioEnabled(false)
            client.sendControl(
                JSONObject()
                    .put("type", "status")
                    .put("state", "stopped")
                    .put("bridgeActive", false)
            )
        }
    }

    fun clientCount(): Int = clients.size

    fun start() {
        if (!started.compareAndSet(false, true)) return
        try {
            // A read timeout on the accepted socket is also applied to upgraded WebSockets.
            // The library's 5 s default therefore drops an otherwise healthy idle browser.
            server.start(0, false)
            pingExecutor.scheduleWithFixedDelay(
                { clients.forEach { it.sendKeepalivePing() } },
                15,
                15,
                TimeUnit.SECONDS
            )
            onStatusCallback?.invoke("Browser receiver ready on port $PORT.")
        } catch (exception: IOException) {
            started.set(false)
            onStatusCallback?.invoke("Could not start the direct browser receiver: ${exception.message ?: "port unavailable"}")
        }
    }

    fun close() {
        if (started.getAndSet(false)) server.stop()
        pingExecutor.shutdownNow()
        clients.toList().forEach { it.closeQuietly() }
        remoteController.close()
        writerExecutor.shutdownNow()
    }

    fun sendAudio(pcm: ByteArray, timestampNanos: Long, channels: Int) {
        clients.forEach { it.sendAudio(timestampNanos, pcm, channels) }
    }

    fun setAudioListening(listening: Boolean) = remoteController.setAudioListening(listening)

    private fun removeClient(client: BrowserSession) {
        if (clients.remove(client)) onClientDisconnectedCallback?.invoke(client, clients.size)
    }

    private inner class ReceiverServer(context: Context) : NanoWSD(PORT) {
        private val appContext = context

        override fun serveHttp(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
            val path = session.uri.trim('/').ifEmpty { "landing" }
            if (path == "api/hello") return hello(session, appContext)
            if (path == APK_PATH || path.matches(LEGACY_APK_PATH)) {
                // Serve the APK this TV is running, so the download always matches the
                // installed version and the app does not have to bundle a copy of itself.
                return try {
                    val apk = java.io.File(appContext.applicationInfo.sourceDir)
                    newFixedLengthResponse(NanoHTTPD.Response.Status.OK, mimeType(APK_PATH), java.io.FileInputStream(apk), apk.length()).apply {
                        addHeader("Content-Disposition", "attachment; filename=\"$APK_PATH\"")
                    }
                } catch (_: IOException) {
                    newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "TV installer is unavailable.")
                }
            }
            if (path == "api/discover" || path == "api/discover-remote") {
                return newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, "application/json; charset=utf-8", "{\"error\":\"The TV is already hosting this page.\"}")
            }
            val assetPath = when (path) {
                "index.html", "listen", "listen/" -> "www/index.html"
                "audio", "audio/" -> "www/index.html"
                "landing", "landing/" -> "www/landing.html"
                "guide", "guide/" -> "www/guide.html"
                "remote", "remote/" -> "www/index.html"
                "robots.txt" -> "www/robots.txt"
                "kofi.js" -> "www/kofi.js"
                "jsqr.js" -> "www/jsqr.js"
                else -> return newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Not found")
            }
            return try {
                val text = appContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
                newFixedLengthResponse(NanoHTTPD.Response.Status.OK, mimeType(assetPath), text).apply {
                    addHeader("Cache-Control", "no-store")
                }
            } catch (_: IOException) {
                newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, "text/plain; charset=utf-8", "Could not load the Audridge page.")
            }
        }

        override fun openWebSocket(handshake: NanoHTTPD.IHTTPSession): NanoWSD.WebSocket =
            BrowserSession(handshake, handshake.uri.substringBefore('?') in setOf("/audio", "/remote"))
    }

    private inner class BrowserSession(handshake: NanoHTTPD.IHTTPSession, private val isAudioPath: Boolean) : NanoWSD.WebSocket(handshake), AudioReceiverSession {
        private val closed = AtomicBoolean(false)
        private val audioEnabled = AtomicBoolean(false)
        private val audioQueue = ArrayBlockingQueue<AudioPacket>(AUDIO_QUEUE_CAPACITY)
        private val sequence = AtomicLong(0)
        private val sendLock = Any()
        @Volatile private var supportsSurroundPcm = false

        private fun safeSendText(text: String) {
            if (closed.get()) return
            runCatching {
                writerExecutor.execute {
                    if (closed.get()) return@execute
                    try {
                        synchronized(sendLock) {
                            if (!closed.get()) send(text)
                        }
                    } catch (_: Throwable) {
                        closeQuietly()
                    }
                }
            }
        }

        private fun safeSendBinary(bytes: ByteArray) {
            if (closed.get()) return
            runCatching {
                writerExecutor.execute {
                    if (closed.get()) return@execute
                    try {
                        synchronized(sendLock) {
                            if (!closed.get()) send(bytes)
                        }
                    } catch (_: Throwable) {
                        closeQuietly()
                    }
                }
            }
        }

        fun sendKeepalivePing() {
            if (closed.get()) return
            try {
                synchronized(sendLock) {
                    if (!closed.get()) ping(ByteArray(0))
                }
            } catch (_: Throwable) {
                closeQuietly()
            }
        }

        override fun onOpen() {
            if (!isAudioPath) {
                close(NanoWSD.WebSocketFrame.CloseCode.PolicyViolation, "Unknown WebSocket path", true)
                return
            }
            clients.add(this)
            try {
                synchronized(sendLock) {
                    send(
                        JSONObject()
                            .put("proxy", "tv_connected")
                            .put("address", "")
                            .put("name", "Audridge")
                            .put("bridgeActive", bridgeActive)
                            .toString()
                    )
                    send(remoteController.snapshot().toString())
                    val bytes = ByteArrayOutputStream().apply {
                        write(WireProtocol.encodeHandshake())
                        write(WireProtocol.encodeControl(
                            JSONObject()
                                .put("type", "hello")
                                .put("protocolVersion", WireProtocol.VERSION)
                                .put("codec", "PCM_S16LE")
                                .put("sampleRate", WireProtocol.SAMPLE_RATE)
                                .put("channels", 0)
                                .put("supportedChannels", org.json.JSONArray().put(2).put(6))
                                .put("bitsPerSample", WireProtocol.BITS_PER_SAMPLE)
                                .put("bridgeActive", bridgeActive)
                        ))
                    }.toByteArray()
                    send(bytes)
                }
                writerExecutor.execute(::audioWriteLoop)
                onStatusCallback?.invoke("Direct browser connected.")
            } catch (_: Throwable) {
                closeQuietly()
            }
        }

        fun sendBridgeReady() {
            safeSendText(
                JSONObject()
                    .put("proxy", "tv_connected")
                    .put("address", "")
                    .put("name", "Audridge")
                    .put("bridgeActive", true)
                    .toString()
            )
            sendControl(
                JSONObject()
                    .put("type", "status")
                    .put("state", "ready")
                    .put("codec", "PCM_S16LE")
                    .put("sampleRate", WireProtocol.SAMPLE_RATE)
                    .put("channels", WireProtocol.DEFAULT_CHANNELS)
                    .put("bitsPerSample", WireProtocol.BITS_PER_SAMPLE)
                    .put("bridgeActive", true)
            )
        }

        override fun onMessage(message: NanoWSD.WebSocketFrame) {
            if (message.opCode != NanoWSD.WebSocketFrame.OpCode.Text) {
                closeQuietly()
                return
            }
            try {
                val command = JSONObject(message.textPayload)
                if (command.optString("type").startsWith("remote_")) {
                    remoteController.command(command) { reply -> sendRemoteState(reply) }
                } else {
                    val handler = onControlCallback
                    if (handler != null) {
                        handler(this, command)
                    } else {
                        handleIdleControl(command)
                    }
                }
            } catch (_: Exception) {
                sendControl(JSONObject().put("type", "error").put("code", "invalid_message").put("message", "Could not read the browser command."))
            }
        }

        private fun handleIdleControl(command: JSONObject) {
            when (command.optString("type")) {
                "hello" -> {
                    val supportedChannels = command.optJSONArray("supportedChannels")
                    val supportsSixChannels = supportedChannels?.let { values ->
                        (0 until values.length()).any { values.optInt(it) == WireProtocol.SURROUND_CHANNELS }
                    } ?: (command.optInt("channels") == WireProtocol.SURROUND_CHANNELS)
                    setAudioCapabilities(command.optInt("protocolVersion", 1), supportsSixChannels)
                    sendControl(
                        JSONObject()
                            .put("type", "hello_ack")
                            .put("protocolVersion", WireProtocol.VERSION)
                            .put("supportedChannels", org.json.JSONArray().put(2).put(6))
                            .put("state", "waiting_bridge")
                            .put("bridgeActive", false)
                    )
                    sendControl(
                        JSONObject()
                            .put("type", "status")
                            .put("state", "waiting_bridge")
                            .put("bridgeActive", false)
                    )
                }
                "start" -> sendControl(
                    JSONObject()
                        .put("type", "error")
                        .put("code", "bridge_not_started")
                        .put("message", "Press Start bridge on the TV first, or tap Open Audridge on TV in the remote below.")
                )
                "stop", "status" -> sendControl(
                    JSONObject()
                        .put("type", "status")
                        .put("state", "waiting_bridge")
                        .put("bridgeActive", false)
                )
            }
        }

        override fun onPong(pong: NanoWSD.WebSocketFrame) = Unit

        override fun onException(exception: IOException) {
            closeQuietly()
        }

        override fun onClose(code: NanoWSD.WebSocketFrame.CloseCode, reason: String, initiatedByRemote: Boolean) {
            if (!closed.compareAndSet(false, true)) return
            audioEnabled.set(false)
            audioQueue.clear()
            removeClient(this)
        }

        override fun setAudioCapabilities(protocolVersion: Int, supportsSixChannels: Boolean) {
            supportsSurroundPcm = protocolVersion >= 2 && supportsSixChannels
        }

        override fun outputChannels(captureChannels: Int): Int =
            if (captureChannels == WireProtocol.SURROUND_CHANNELS && supportsSurroundPcm) captureChannels
            else WireProtocol.DEFAULT_CHANNELS

        override fun sendControl(value: JSONObject) {
            safeSendBinary(WireProtocol.encodeControl(value))
        }

        fun sendRemoteState(value: JSONObject) {
            safeSendText(value.toString())
        }

        override fun setAudioEnabled(enabled: Boolean) {
            audioEnabled.set(enabled)
            if (!enabled) audioQueue.clear()
        }

        override fun sendAudio(timestampNanos: Long, pcm: ByteArray, channels: Int) {
            if (closed.get() || !audioEnabled.get()) return
            val output = if (channels == WireProtocol.SURROUND_CHANNELS && !supportsSurroundPcm) WireProtocol.downmix5Point1ToStereo(pcm) else pcm
            val packet = AudioPacket(sequence.getAndIncrement(), timestampNanos, output)
            if (!audioQueue.offer(packet)) {
                audioQueue.poll()
                audioQueue.offer(packet)
            }
        }

        fun closeQuietly() {
            if (!closed.compareAndSet(false, true)) return
            audioEnabled.set(false)
            audioQueue.clear()
            removeClient(this)
            runCatching {
                writerExecutor.execute {
                    try {
                        synchronized(sendLock) {
                            close(NanoWSD.WebSocketFrame.CloseCode.NormalClosure, "Connection closed", false)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        private fun audioWriteLoop() {
            try {
                while (!closed.get()) {
                    val packet = audioQueue.poll(250, TimeUnit.MILLISECONDS) ?: continue
                    if (audioEnabled.get() && !closed.get()) {
                        val encoded = WireProtocol.encodeAudio(packet.sequence, packet.timestampNanos, packet.pcm)
                        synchronized(sendLock) {
                            if (audioEnabled.get() && !closed.get()) send(encoded)
                        }
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Throwable) {
                closeQuietly()
            }
        }
    }

    /**
     * Lets the Audridge website find this TV when a phone searches the Wi-Fi. Any page
     * may read it (CORS *), and it answers Chrome's private-network preflight. It only
     * says that this is an Audridge TV and what it is called.
     */
    private fun hello(session: NanoHTTPD.IHTTPSession, context: Context): NanoHTTPD.Response {
        val response = if (session.method == NanoHTTPD.Method.OPTIONS) {
            NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NO_CONTENT, "text/plain", "")
        } else {
            val name = runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL
            val body = JSONObject()
                .put("app", "audridge")
                .put("name", name)
                .put("port", PORT)
                .put("bridgeActive", bridgeActive)
                .toString()
            NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/json; charset=utf-8", body)
        }
        val requestedHeaders = session.headers["access-control-request-headers"]
        return response.apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Methods", "GET, OPTIONS")
            if (!requestedHeaders.isNullOrBlank()) addHeader("Access-Control-Allow-Headers", requestedHeaders)
            addHeader("Access-Control-Allow-Private-Network", "true")
            addHeader("Cache-Control", "no-store")
        }
    }

    private fun mimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "txt" -> "text/plain; charset=utf-8"
        "js" -> "text/javascript; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "webmanifest" -> "application/manifest+json"
        "apk" -> "application/vnd.android.package-archive"
        else -> "application/octet-stream"
    }

    companion object {
        const val PORT = 8787
        private const val APK_PATH = "Audridge.apk"
        private val LEGACY_APK_PATH = Regex("Audridge-v[0-9.]+\\.apk")
        private const val AUDIO_QUEUE_CAPACITY = 5
    }
}
