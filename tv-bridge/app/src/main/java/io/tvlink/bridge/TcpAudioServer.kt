package io.tvlink.bridge

import android.content.Context
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal interface AudioReceiverSession {
    fun setAudioCapabilities(protocolVersion: Int, supportsSixChannels: Boolean)
    fun outputChannels(captureChannels: Int): Int
    fun sendControl(value: JSONObject)
    fun setAudioEnabled(enabled: Boolean)
    fun sendAudio(timestampNanos: Long, pcm: ByteArray, channels: Int)
}

internal class TcpAudioServer(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onControl: (ClientSession, JSONObject) -> Unit,
    private val onClientDisconnected: (ClientSession, Int) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val acceptExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val clientExecutor: ExecutorService = Executors.newCachedThreadPool()
    private val lock = Any()
    private val advertiser = NsdAdvertiser(context.applicationContext, onStatus)

    @Volatile private var serverSocket: ServerSocket? = null
    private val clients = ConcurrentHashMap.newKeySet<ClientSession>()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        acceptExecutor.execute {
            try {
                val listener = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PORT))
                }
                serverSocket = listener
                advertiser.register(PORT)
                onStatus("Listening for phone browsers on port $PORT")

                while (running.get()) {
                    val socket = listener.accept().apply {
                        tcpNoDelay = true
                        keepAlive = true
                    }
                    val client = ClientSession(socket, clientExecutor, onControl) { closedClient ->
                        handleClientClosed(closedClient)
                    }
                    val count = synchronized(lock) {
                        clients.add(client)
                        clients.size
                    }
                    client.start()
                    onStatus("$count phone receiver${if (count == 1) "" else "s"} connected")
                }
            } catch (exception: IOException) {
                if (running.get()) onStatus("Audio server error: ${exception.message ?: "connection failed"}")
            } catch (exception: SecurityException) {
                onStatus("Audio server permission error: ${exception.message ?: "not allowed"}")
            } finally {
                serverSocket = null
            }
        }
    }

    fun sendAudio(pcm: ByteArray, timestampNanos: Long, channels: Int) {
        clients.forEach { it.sendAudio(timestampNanos, pcm, channels) }
    }

    fun close() {
        if (!running.getAndSet(false)) return
        advertiser.unregister()
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        val existingClients = synchronized(lock) {
            clients.toList().also { clients.clear() }
        }
        existingClients.forEach { it.close() }
        acceptExecutor.shutdownNow()
        clientExecutor.shutdownNow()
    }

    private fun handleClientClosed(client: ClientSession) {
        val remaining = synchronized(lock) {
            if (!clients.remove(client)) return
            clients.size
        }
        onClientDisconnected(client, remaining)
        if (running.get()) {
            onStatus(if (remaining == 0) "No phone receivers connected" else "$remaining phone receiver${if (remaining == 1) "" else "s"} connected")
        }
    }

    internal class ClientSession(
        private val socket: Socket,
        private val executor: ExecutorService,
        private val onControl: (ClientSession, JSONObject) -> Unit,
        private val onClosed: (ClientSession) -> Unit
    ) : AudioReceiverSession {
        private val closed = AtomicBoolean(false)
        private val audioEnabled = AtomicBoolean(false)
        private val sequence = AtomicLong(0)
        private val outputLock = Any()
        private val queueLock = Any()
        private val audioQueue = ArrayBlockingQueue<AudioPacket>(AUDIO_QUEUE_CAPACITY)
        private val input = DataInputStream(socket.getInputStream())
        private val output = DataOutputStream(socket.getOutputStream())
        @Volatile private var supportsSurroundPcm = false

        override fun setAudioCapabilities(protocolVersion: Int, supportsSixChannels: Boolean) {
            supportsSurroundPcm = protocolVersion >= 2 && supportsSixChannels
        }

        override fun outputChannels(captureChannels: Int): Int =
            if (captureChannels == WireProtocol.SURROUND_CHANNELS && supportsSurroundPcm) captureChannels
            else WireProtocol.DEFAULT_CHANNELS

        fun start() {
            try {
                synchronized(outputLock) {
                    WireProtocol.writeHandshake(output)
                    WireProtocol.writeControl(
                        output,
                        JSONObject()
                            .put("type", "hello")
                            .put("protocolVersion", WireProtocol.VERSION)
                            .put("codec", "PCM_S16LE")
                            .put("sampleRate", WireProtocol.SAMPLE_RATE)
                            .put("channels", 0)
                            .put("supportedChannels", org.json.JSONArray().put(2).put(6))
                            .put("bitsPerSample", WireProtocol.BITS_PER_SAMPLE)
                    )
                }
                executor.execute { readLoop() }
                executor.execute { audioWriteLoop() }
            } catch (_: IOException) {
                close()
            }
        }

        override fun sendControl(value: JSONObject) {
            try {
                synchronized(outputLock) {
                    if (!closed.get()) WireProtocol.writeControl(output, value)
                }
            } catch (_: IOException) {
                close()
            }
        }

        override fun setAudioEnabled(enabled: Boolean) {
            synchronized(queueLock) {
                audioEnabled.set(enabled)
                if (!enabled) audioQueue.clear()
            }
        }

        override fun sendAudio(timestampNanos: Long, pcm: ByteArray, channels: Int) {
            synchronized(queueLock) {
                if (closed.get() || !audioEnabled.get()) return
                val outputPcm = if (channels == WireProtocol.SURROUND_CHANNELS && !supportsSurroundPcm) {
                    downmix5Point1ToStereo(pcm)
                } else pcm
                val packet = AudioPacket(sequence.getAndIncrement(), timestampNanos, outputPcm)
                if (!audioQueue.offer(packet)) {
                    audioQueue.poll()
                    audioQueue.offer(packet)
                }
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                socket.close()
            } catch (_: IOException) {
            }
            onClosed(this)
        }

        private fun readLoop() {
            try {
                while (!closed.get()) {
                    val length = input.readInt()
                    if (length !in 1..WireProtocol.MAX_MESSAGE_BYTES) {
                        throw IOException("Invalid message length $length")
                    }
                    val type = input.readUnsignedByte()
                    val payload = ByteArray(length - 1)
                    input.readFully(payload)
                    if (type != WireProtocol.TYPE_CONTROL) {
                        throw IOException("Phone sent unsupported message type $type")
                    }
                    onControl(this, JSONObject(String(payload, Charsets.UTF_8)))
                }
            } catch (_: EOFException) {
                close()
            } catch (_: IOException) {
                close()
            } catch (_: RuntimeException) {
                close()
            }
        }

        private fun audioWriteLoop() {
            try {
                while (!closed.get()) {
                    val packet = audioQueue.poll(AUDIO_QUEUE_POLL_MILLIS, TimeUnit.MILLISECONDS) ?: continue
                    synchronized(outputLock) {
                        if (!closed.get() && audioEnabled.get()) {
                            WireProtocol.writeAudio(output, packet.sequence, packet.timestampNanos, packet.pcm)
                        }
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: IOException) {
                close()
            }
        }

        private data class AudioPacket(
            val sequence: Long,
            val timestampNanos: Long,
            val pcm: ByteArray
        )

        private fun downmix5Point1ToStereo(pcm: ByteArray): ByteArray {
            val inputFrameBytes = WireProtocol.SURROUND_CHANNELS * (WireProtocol.BITS_PER_SAMPLE / 8)
            val frameCount = pcm.size / inputFrameBytes
            val input = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val output = java.nio.ByteBuffer.allocate(frameCount * WireProtocol.frameBytes(WireProtocol.DEFAULT_CHANNELS))
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            repeat(frameCount) {
                val frontLeft = input.short.toDouble()
                val frontRight = input.short.toDouble()
                val center = input.short.toDouble()
                input.short // Leave the LFE channel out of the stereo fold-down.
                val surroundLeft = input.short.toDouble()
                val surroundRight = input.short.toDouble()
                val left = (frontLeft + 0.7071 * center + 0.7071 * surroundLeft).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val right = (frontRight + 0.7071 * center + 0.7071 * surroundRight).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                output.putShort(left.toShort())
                output.putShort(right.toShort())
            }
            return output.array()
        }
    }

    companion object {
        const val PORT = 5004
        private const val AUDIO_QUEUE_CAPACITY = 5
        private const val AUDIO_QUEUE_POLL_MILLIS = 250L
    }
}
