package io.tvlink.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Runs the Android TV Remote v2 client in the TV app, keeping remote use off the Mac relay. */
internal class AtvRemoteController(context: Context, private val broadcast: (JSONObject) -> Unit) : Closeable {
    private val app = context.applicationContext
    private val ended = AtomicBoolean(false)
    private val connecting = AtomicBoolean(false)
    private val writeLock = Any()
    private val remoteWriter = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Audridge-remote-writer").apply { isDaemon = true }
    }
    @Volatile private var pairing: SSLSocket? = null
    @Volatile private var remote: SSLSocket? = null
    @Volatile private var tvCertificate: ByteArray? = null
    @Volatile private var connected = false
    @Volatile private var pairingNeeded = false
    @Volatile private var status = "Remote is ready. Tap Connect remote."
    @Volatile private var volume = JSONObject().put("level", 0).put("maximum", 0).put("muted", false)
    @Volatile private var imeCounter = 0L
    @Volatile private var imeFieldCounter = 0L
    @Volatile private var audioListening = false
    @Volatile private var autoMute = true
    @Volatile private var mutedByAudridge = false

    fun command(value: JSONObject) {
        when (value.optString("type")) {
            "remote_connect" -> Thread({ connect() }, "Audridge-remote").apply { isDaemon = true; start() }
            "remote_disconnect" -> disconnect("Remote disconnected.")
            "remote_pair_code" -> Thread({ submitCode(value.optString("code")) }, "Audridge-pair").apply { isDaemon = true; start() }
            "remote_auto_mute" -> { autoMute = value.optBoolean("enabled", true); syncMute() }
            "remote_key" -> {
                val key = value.optInt("key", -1); val direction = value.optInt("direction", 3)
                if (key in 0..300 && direction in 1..3) send(10, Proto().v(1,key).v(2,direction).data())
            }
            "remote_text" -> sendText(value.optString("text"))
            "remote_launch" -> send(90, Proto().s(1,value.optString("link").trim().take(512)).data())
        }
    }

    fun snapshot() = JSONObject().put("type", "remote_state").put("name", "Audridge")
        .put("status", status).put("connected", connected).put("pairingNeeded", pairingNeeded).put("volume", volume)

    fun setAudioListening(listening: Boolean) { audioListening = listening; syncMute() }

    private fun connect() {
        if (ended.get()) return
        if (connected && remote?.isClosed == false) {
            broadcast(snapshot())
            return
        }
        if (pairingNeeded && pairing?.isClosed == false) {
            broadcast(snapshot())
            return
        }
        if (!connecting.compareAndSet(false, true)) return
        try {
            val host = findTvAddress() ?: return update("Could not find the TV's Wi-Fi address.")
            val saved = app.getSharedPreferences(PREFS,0).getString("tv:$host",null)
                ?.let { runCatching { android.util.Base64.decode(it,0) }.getOrNull() }
            if (saved == null) pair(host) else connectRemote(host, saved)
        } finally {
            connecting.set(false)
        }
    }

    private fun findTvAddress(): String? {
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val network = connectivity?.activeNetwork
        val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
        if (capabilities != null &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) {
            val activeIp = connectivity.getLinkProperties(network)?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
            if (activeIp != null) return activeIp
        }
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }?.hostAddress
        }.getOrNull()
    }

    private fun pair(host: String) {
        update("Approve the remote pairing on your TV.")
        var socket: SSLSocket? = null
        try {
            socket = tls(host, 6467)
            pairing = socket
            tvCertificate = socket.session.peerCertificates.first().encoded
            frame(socket,pairMessage(10,Proto().s(1,"atvremote").s(2,"Audridge").data()))
            while (!ended.get() && pairing===socket) {
                val msg=parse(read(socket.inputStream))
                msg.n(2)?.let { if(it!=200L) error("TV rejected pairing ($it).") }
                when {
                    msg.has(11)->frame(socket,pairMessage(20,Proto().m(1){v(1,3).v(2,6)}.v(3,1).data()))
                    msg.has(20)->frame(socket,pairMessage(30,Proto().m(1){v(1,3).v(2,6)}.v(2,1).data()))
                    msg.has(31)->{pairingNeeded=true;update("Enter the six-character code shown on the TV.")}
                    msg.has(41)->{
                        val cert=tvCertificate?:error("TV certificate missing.")
                        app.getSharedPreferences(PREFS,0).edit().putString("tv:$host",android.util.Base64.encodeToString(cert,2)).apply()
                        pairing=null;socket.close();pairingNeeded=false
                        update("Paired. Connecting remote…")
                        Thread.sleep(300)
                        connectRemote(host, cert, allowRepair = false);return
                    }
                }
            }
        } catch(e:Throwable) {
            if (socket == null || pairing === socket) disconnect(e.message ?: "Pairing failed.")
        }
    }

    private fun submitCode(raw: String) {
        val socket=pairing?:return
        val code=raw.trim().uppercase()
        if(code.length!=6||code.any{it !in "0123456789ABCDEF"})return update("Enter the six-character code shown on the TV.")
        try {
            val cert=(java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(tvCertificate!!.inputStream()) as X509Certificate).publicKey as RSAPublicKey
            val client=identity().second.publicKey as RSAPublicKey
            val digest=MessageDigest.getInstance("SHA-256").apply {
                update(client.modulus.unsigned());update(client.publicExponent.unsigned())
                update(cert.modulus.unsigned());update(cert.publicExponent.unsigned())
                update(code.substring(2).chunked(2).map{it.toInt(16).toByte()}.toByteArray())
            }.digest()
            if((digest[0].toInt()and 255)!=code.substring(0,2).toInt(16))return update("That code does not match the TV.")
            pairingNeeded=false;update("Checking the pairing code…")
            synchronized(writeLock){frame(socket,pairMessage(40,Proto().b(1,digest).data()))}
        } catch(e:Throwable){update(e.message?:"Could not verify the pairing code.")}
    }

    private fun connectRemote(host:String, expected:ByteArray, allowRepair: Boolean = true) {
        update("Connecting to the TV remote…")
        var socket: SSLSocket? = null
        var receivedRemoteMessage = false
        try {
            socket = tls(host, 6466)
            remote = socket
            if(!socket.session.peerCertificates.first().encoded.contentEquals(expected))error("TV remote identity changed. Pair it again.")
            while(!ended.get()&&remote===socket) {
                val msg=parse(read(socket.inputStream))
                receivedRemoteMessage = true
                when {
                    msg.has(1)->{
                        val features=(msg.bytes(1)?.let(::parse)?.n(1)?:FEATURES.toLong())and FEATURES.toLong()
                        val info=Proto().v(1,1).s(4,"1").s(5,"io.tvlink.bridge").s(6,"0.7.0").data()
                        writeRemote(socket,1,Proto().v(1,features).b(2,info).data())
                    }
                    msg.has(2)->writeRemote(socket,2,Proto().v(1,FEATURES).data())
                    msg.has(8)->writeRemote(socket,9,Proto().v(1,msg.bytes(8)?.let(::parse)?.n(1)?:0L).data())
                    msg.has(40)->{connected=true;update("Connected to the TV.");syncMute()}
                    msg.has(50)->{
                        val v=msg.bytes(50)?.let(::parse);volume=JSONObject().put("level",v?.n(7)?:0L).put("maximum",v?.n(6)?:0L).put("muted",(v?.n(8)?:0L)!=0L);update(status);syncMute()
                    }
                    msg.has(21)->{val v=msg.bytes(21)?.let(::parse);imeCounter=v?.n(1)?:imeCounter;imeFieldCounter=v?.n(2)?:imeFieldCounter}
                }
            }
        } catch(e:Throwable) {
            android.util.Log.w("AudridgeRemote", "connectRemote failed (received=$receivedRemoteMessage)", e)
            if (allowRepair && !receivedRemoteMessage && (e is javax.net.ssl.SSLHandshakeException || e is EOFException) && !ended.get()) {
                app.getSharedPreferences(PREFS, 0).edit().remove("tv:$host").apply()
                runCatching { socket?.close() }
                if (remote === socket) remote = null
                pair(host)
                return
            }
            if (socket == null || remote === socket) disconnect(e.message ?: "Remote disconnected.")
        }
    }

    private fun sendText(text:String) {
        val value=text.take(500);if(value.isEmpty())return
        val end=value.codePointCount(0,value.length).toLong()
        val edit=Proto().v(1,1).b(2,Proto().v(1,end).v(2,end).s(3,value).data()).data()
        send(21,Proto().v(1,imeCounter).v(2,imeFieldCounter).b(3,edit).data())
    }
    private fun send(field:Int,payload:ByteArray) {
        val socket=remote?:return;if(!connected)return
        runCatching {
            remoteWriter.execute {
                runCatching { writeRemote(socket, field, payload) }
                    .onFailure { disconnect(it.message ?: "Remote command failed.") }
            }
        }
    }
    private fun writeRemote(s:SSLSocket,n:Int,p:ByteArray)=synchronized(writeLock){frame(s,Proto().b(n,p).data())}
    private fun pairMessage(n:Int,p:ByteArray)=Proto().v(1,2).v(2,200).b(n,p).data()

    private fun tls(host:String,port:Int):SSLSocket {
        val id = identity()
        val managers=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(id.first,PASSWORD)}
        val trust=arrayOf(object:X509TrustManager{
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain:Array<X509Certificate>,authType:String){}
            override fun checkServerTrusted(chain:Array<X509Certificate>,authType:String){}
        })
        val context=SSLContext.getInstance("TLS").apply{init(managers.keyManagers,trust,SecureRandom())}
        return(context.socketFactory.createSocket(host,port) as SSLSocket).apply {
            enabledProtocols=supportedProtocols.filter{it=="TLSv1.2"||it=="TLSv1.3"}.toTypedArray();tcpNoDelay=true
            startHandshake()
        }
    }

    private fun identity():Pair<java.security.KeyStore,X509Certificate> = synchronized(IDENTITY_LOCK) {
        cachedIdentity?.let { return@synchronized it }
        val prefs = app.getSharedPreferences(PREFS, 0)
        val savedKey = prefs.getString("identity_key", null)
        val savedCert = prefs.getString("identity_cert", null)
        if (savedKey != null && savedCert != null) {
            runCatching {
                val keyBytes = android.util.Base64.decode(savedKey, 0)
                val certBytes = android.util.Base64.decode(savedCert, 0)
                val privateKey = java.security.KeyFactory.getInstance("RSA")
                    .generatePrivate(java.security.spec.PKCS8EncodedKeySpec(keyBytes))
                val cert = java.security.cert.CertificateFactory.getInstance("X.509")
                    .generateCertificate(certBytes.inputStream()) as X509Certificate
                val store = java.security.KeyStore.getInstance("PKCS12").apply {
                    load(null, PASSWORD)
                    setKeyEntry("audridge", privateKey, PASSWORD, arrayOf(cert))
                }
                return@synchronized (store to cert).also { cachedIdentity = it }
            }.onFailure { android.util.Log.w("AudridgeRemote", "Failed to load identity_key/cert", it) }
        }
        prefs.getString("identity", null)?.let { saved ->
            runCatching {
                val store = java.security.KeyStore.getInstance("PKCS12")
                android.util.Base64.decode(saved, 0).inputStream().use { store.load(it, PASSWORD) }
                val alias = store.aliases().toList().firstOrNull { store.isKeyEntry(it) } ?: "audridge"
                val cert = store.getCertificate(alias) as X509Certificate
                val key = store.getKey(alias, PASSWORD) as java.security.PrivateKey
                prefs.edit()
                    .putString("identity_key", android.util.Base64.encodeToString(key.encoded, 2))
                    .putString("identity_cert", android.util.Base64.encodeToString(cert.encoded, 2))
                    .apply()
                return@synchronized (store to cert).also { cachedIdentity = it }
            }.onFailure { android.util.Log.w("AudridgeRemote", "Failed to load legacy PKCS12 identity", it) }
        }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val name = X500Name("CN=Audridge")
        val cert = JcaX509CertificateConverter().getCertificate(
            JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 20L * 365 * 86_400_000L), name, pair.public
            ).addExtension(Extension.basicConstraints, false, BasicConstraints(false))
                .build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
        )
        val store = java.security.KeyStore.getInstance("PKCS12").apply {
            load(null, PASSWORD)
            setKeyEntry("audridge", pair.private, PASSWORD, arrayOf(cert))
        }
        prefs.edit()
            .putString("identity_key", android.util.Base64.encodeToString(pair.private.encoded, 2))
            .putString("identity_cert", android.util.Base64.encodeToString(cert.encoded, 2))
            .apply()
        (store to cert).also { cachedIdentity = it }
    }

    private fun update(text:String){status=text;broadcast(JSONObject().put("type","remote_state").put("name","Audridge")
        .put("status",status).put("connected",connected).put("pairingNeeded",pairingNeeded).put("volume",volume))}
    private fun syncMute() {
        if (!connected || volume.optInt("maximum", 0) <= 0) return
        val currentlyMuted = volume.optBoolean("muted", false)
        if (audioListening && autoMute && !currentlyMuted && !mutedByAudridge) {
            mutedByAudridge = true
            send(10, Proto().v(1, 164).v(2, 3).data())
        } else if ((!audioListening || !autoMute) && mutedByAudridge) {
            mutedByAudridge = false
            if (currentlyMuted) send(10, Proto().v(1, 164).v(2, 3).data())
        }
    }
    private fun disconnect(reason:String){connected=false;pairingNeeded=false;runCatching{pairing?.close()};runCatching{remote?.close()};pairing=null;remote=null;update(reason)}
    override fun close(){if(ended.compareAndSet(false,true)){disconnect("Remote stopped.");remoteWriter.shutdownNow()}}

    private class Proto {
        private val out=ByteArrayOutputStream()
        fun v(f:Int,n:Int)=v(f,n.toLong())
        fun v(f:Int,n:Long)=apply{varint(out,(f shl 3).toLong());varint(out,n)}
        fun s(f:Int,t:String)=b(f,t.toByteArray(Charsets.UTF_8))
        fun b(f:Int,x:ByteArray)=apply{varint(out,((f shl 3)or 2).toLong());varint(out,x.size.toLong());out.write(x)}
        fun m(f:Int,build:Proto.()->Unit)=b(f,Proto().apply(build).data())
        fun data()=out.toByteArray()
    }
    private sealed interface V{data class N(val x:Long):V;data class B(val x:ByteArray):V}
    private data class F(val values:Map<Int,List<V>>){
        fun has(n:Int)=values.containsKey(n)
        fun n(n:Int)=(values[n]?.firstOrNull() as? V.N)?.x
        fun bytes(n:Int)=((values[n]?.firstOrNull() as? V.B)?.x)
    }
    private fun parse(data:ByteArray):F {
        var i=0;val all=mutableMapOf<Int,MutableList<V>>()
        fun vi():Long{var v=0L;var sh=0;while(i<data.size&&sh<=63){val b=data[i++].toInt()and 255;v=v or ((b and 127).toLong() shl sh);if(b and 128==0)return v;sh+=7};throw EOFException("Invalid remote message.")}
        while(i<data.size){val tag=vi();val field=(tag ushr 3).toInt();when((tag and 7).toInt()){
            0->all.getOrPut(field){mutableListOf()}.add(V.N(vi()))
            1->i+=8
            2->{val n=vi().toInt();require(n>=0&&i+n<=data.size);all.getOrPut(field){mutableListOf()}.add(V.B(data.copyOfRange(i,i+n)));i+=n}
            5->i+=4
            else->error("Unsupported remote message.")
        };require(i<=data.size)}
        return F(all)
    }
    private fun read(input:InputStream):ByteArray{
        var n=0L;var sh=0
        while(true){val b=input.read();if(b<0)throw EOFException("TV remote disconnected.");n=n or ((b and 127).toLong() shl sh);if(b and 128==0)break;sh+=7;require(sh<=28)}
        require(n in 0..65_536);val bytes=ByteArray(n.toInt());var i=0
        while(i<bytes.size){val r=input.read(bytes,i,bytes.size-i);if(r<0)throw EOFException("TV remote disconnected.");i+=r};return bytes
    }
    private fun frame(s:SSLSocket,b:ByteArray)=frame(s.outputStream,b)
    private fun frame(out:OutputStream,b:ByteArray){varint(out,b.size.toLong());out.write(b);out.flush()}
    companion object{
        private const val PREFS="audridge_remote"
        private val PASSWORD="audridge-device-key".toCharArray()
        private val IDENTITY_LOCK=Any()
        @Volatile private var cachedIdentity: Pair<java.security.KeyStore, X509Certificate>? = null
        private const val FEATURES=1 or 2 or 32 or 64 or 512
    }
}
private fun BigInteger.unsigned():ByteArray{val b=toByteArray();return if(b.size>1&&b[0]==0.toByte())b.copyOfRange(1,b.size)else b}
private fun varint(out:OutputStream,input:Long){var n=input;while(n and -128L!=0L){out.write(((n and 127)or 128).toInt());n=n ushr 7};out.write((n and 127).toInt())}
