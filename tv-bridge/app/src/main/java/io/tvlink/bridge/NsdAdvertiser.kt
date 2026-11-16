package io.tvlink.bridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build

internal class NsdAdvertiser(
    context: Context,
    private val onStatus: (String) -> Unit
) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private var listener: NsdManager.RegistrationListener? = null

    fun register(port: Int) {
        if (manager == null || listener != null) return

        val info = NsdServiceInfo().apply {
            serviceName = "Audridge-${Build.MODEL.replace(Regex("[^A-Za-z0-9-]"), "-")}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("proto", WireProtocol.VERSION.toString())
            setAttribute("codec", "PCM_S16LE")
            setAttribute("rate", WireProtocol.SAMPLE_RATE.toString())
            setAttribute("channels", "2,6")
            setAttribute("bits", WireProtocol.BITS_PER_SAMPLE.toString())
        }

        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                onStatus("Discoverable as ${serviceInfo.serviceName} on port $port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                onStatus("Listening on port $port; mDNS error $errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                onStatus("mDNS stopped with error $errorCode")
            }
        }
        listener = registrationListener
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (exception: RuntimeException) {
            listener = null
            onStatus("Listening on port $port; mDNS unavailable: ${exception.message ?: "error"}")
        }
    }

    fun unregister() {
        val current = listener ?: return
        listener = null
        try {
            manager?.unregisterService(current)
        } catch (_: RuntimeException) {
            // Registration can fail asynchronously while the service is stopping.
        }
    }

    companion object {
        const val SERVICE_TYPE = "_tvaudio._tcp."
    }
}
