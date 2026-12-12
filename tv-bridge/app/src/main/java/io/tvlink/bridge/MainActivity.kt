package io.tvlink.bridge

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

class MainActivity : Activity() {
    private lateinit var headerPillDot: View
    private lateinit var headerPillText: TextView
    private lateinit var statusDot: View
    private lateinit var statusHeadline: TextView
    private lateinit var statusFormatPill: TextView
    private lateinit var statusView: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var directUrlView: TextView
    private lateinit var directQrView: ImageView
    private lateinit var qrCaptionView: TextView

    private var receiverRegistered = false
    private var networkCallbackRegistered = false
    private var notificationPermissionAsked = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val message = intent.getStringExtra(AudioBridgeService.EXTRA_STATUS)
                ?: getString(R.string.status_ready)
            val active = intent.getBooleanExtra(AudioBridgeService.EXTRA_BRIDGE_ACTIVE, BridgeWebHost.serviceActive)
            val streaming = intent.getIntExtra(AudioBridgeService.EXTRA_STREAMING_COUNT, AudioBridgeService.currentStreamingCount)
            val connected = intent.getIntExtra(AudioBridgeService.EXTRA_CONNECTED_COUNT, AudioBridgeService.currentConnectedCount)
            val channels = intent.getIntExtra(AudioBridgeService.EXTRA_CHANNELS, AudioBridgeService.currentChannels)
            renderBridgeState(message, active, streaming, connected, channels)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = runOnUiThread { updateDirectLink() }
        override fun onLost(network: Network) = runOnUiThread { updateDirectLink() }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            runOnUiThread { updateDirectLink() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        handleBridgeLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleBridgeLink(intent)
    }

    override fun onStart() {
        super.onStart()
        BridgeWebHost.attachUi(this)

        val filter = IntentFilter(AudioBridgeService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(statusReceiver, filter)
        }
        receiverRegistered = true

        val connectivity = getSystemService(ConnectivityManager::class.java)
        if (connectivity != null) {
            runCatching {
                connectivity.registerNetworkCallback(NetworkRequest.Builder().build(), networkCallback)
                networkCallbackRegistered = true
            }
        }

        renderBridgeState(
            AudioBridgeService.currentStatus,
            BridgeWebHost.serviceActive,
            AudioBridgeService.currentStreamingCount,
            AudioBridgeService.currentConnectedCount,
            AudioBridgeService.currentChannels
        )
        updateDirectLink()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        if (networkCallbackRegistered) {
            runCatching {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
            }
            networkCallbackRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            BridgeWebHost.detachUi()
        }
        super.onDestroy()
    }

    private fun buildScreen() {
        window.statusBarColor = Color.rgb(6, 5, 9)
        window.navigationBarColor = Color.rgb(6, 5, 9)

        val containerWidth = (resources.displayMetrics.widthPixels - dp(80)).coerceAtMost(dp(1060))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = ScrollView.OVER_SCROLL_NEVER
            isFocusable = false
            isFocusableInTouchMode = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(22), 0, dp(22))
        }
        scroll.addView(
            content,
            ViewGroup.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )

        val root = FrameLayout(this).apply {
            background = appBackground()
            addView(scroll, FrameLayout.LayoutParams(containerWidth, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        }

        // Top header bar
        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brandRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_audridge)
            contentDescription = getString(R.string.app_name)
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        brandRow.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 21f
            setTextColor(COLOR_CREAM)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -0.02f
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        brandRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        val tvName = runCatching { Settings.Global.getString(contentResolver, "device_name") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL
        val headerPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = pillBackground()
        }
        headerPillDot = View(this).apply {
            background = dotDrawable(COLOR_SCREEN_BLUE)
        }
        headerPill.addView(headerPillDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        headerPillText = TextView(this).apply {
            text = tvName
            textSize = 12f
            setTextColor(COLOR_MUTED_LIGHT)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        headerPill.addView(headerPillText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        brandRow.addView(headerPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        content.addView(brandRow, matchWrap())

        addSpace(content, 20)

        // Two-column TV stage
        val stageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // Left column: headline, status/controls, concise steps
        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        leftCol.addView(TextView(this).apply {
            text = getString(R.string.bridge_title)
            textSize = 40f
            setTextColor(COLOR_CREAM)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -0.03f
        }, matchWrap())
        leftCol.addView(TextView(this).apply {
            text = getString(R.string.bridge_description)
            textSize = 15f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
            maxLines = 2
        }, matchWrap())

        addSpace(leftCol, 18)

        // Live Bridge Status + Actions Card
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(20))
            background = panelBackground()
            clipChildren = false
            clipToPadding = false
        }
        val statusHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply {
            background = dotDrawable(COLOR_SCREEN_BLUE)
        }
        statusHeader.addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(10) })
        statusHeadline = TextView(this).apply {
            text = "Ready"
            textSize = 16f
            setTextColor(COLOR_CREAM)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        statusHeader.addView(statusHeadline, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusFormatPill = TextView(this).apply {
            text = "48 kHz PCM"
            textSize = 11f
            setTextColor(COLOR_SCREEN_BLUE)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = subtleChipBackground()
            visibility = View.GONE
        }
        statusHeader.addView(statusFormatPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        statusCard.addView(statusHeader, matchWrap())

        statusView = TextView(this).apply {
            text = getString(R.string.status_ready)
            textSize = 14f
            setTextColor(COLOR_MUTED_LIGHT)
            setPadding(0, dp(10), 0, dp(18))
            setLineSpacing(dp(2).toFloat(), 1f)
            maxLines = 3
        }
        statusCard.addView(statusView, matchWrap())

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        startButton = Button(this).apply {
            id = View.generateViewId()
            text = getString(R.string.start_bridge)
            isAllCaps = false
            styleActionButton(this, primary = true)
            setOnClickListener { requestRequiredPermissions() }
        }
        buttonRow.addView(startButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        stopButton = Button(this).apply {
            id = View.generateViewId()
            text = getString(R.string.stop_bridge)
            isAllCaps = false
            styleActionButton(this, primary = false)
            setOnClickListener {
                stopService(Intent(this@MainActivity, AudioBridgeService::class.java))
                renderBridgeState(getString(R.string.status_stopped), active = false, streaming = 0, connected = BridgeWebHost.connectedClients(), channels = 0)
            }
        }
        startButton.nextFocusUpId = startButton.id
        startButton.nextFocusDownId = startButton.id
        startButton.nextFocusLeftId = startButton.id
        startButton.nextFocusRightId = stopButton.id
        stopButton.nextFocusUpId = stopButton.id
        stopButton.nextFocusDownId = stopButton.id
        stopButton.nextFocusLeftId = startButton.id
        stopButton.nextFocusRightId = stopButton.id
        buttonRow.addView(stopButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginStart = dp(12)
        })
        statusCard.addView(buttonRow, matchWrap())
        leftCol.addView(statusCard, matchWrap())

        addSpace(leftCol, 14)

        // Quiet 3-step guide
        val stepsRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), 0)
        }
        addStepLine(stepsRow, "1.", getString(R.string.quick_start_one))
        addStepLine(stepsRow, "2.", getString(R.string.quick_start_two))
        addStepLine(stepsRow, "3.", getString(R.string.quick_start_three))
        leftCol.addView(stepsRow, matchWrap())

        stageRow.addView(leftCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.18f))
        stageRow.addView(View(this), LinearLayout.LayoutParams(dp(26), 1))

        // Right column: QR Code Stage
        val qrCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(22))
            background = qrCardBackground()
        }
        val qrWhiteFrame = FrameLayout(this).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.WHITE)
            }
        }
        directQrView = ImageView(this).apply {
            contentDescription = "Scan to open Audridge on your phone"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        qrWhiteFrame.addView(directQrView, FrameLayout.LayoutParams(dp(176), dp(176), Gravity.CENTER))
        qrCard.addView(qrWhiteFrame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        addSpace(qrCard, 16)
        qrCard.addView(TextView(this).apply {
            text = "Scan with your phone"
            textSize = 16f
            setTextColor(COLOR_CREAM)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
        }, matchWrap())

        directUrlView = TextView(this).apply {
            text = "Connect the TV to Wi-Fi"
            textSize = 12.5f
            setTextColor(COLOR_SCREEN_BLUE)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = urlPillBackground()
            maxLines = 2
            isFocusable = false
            isFocusableInTouchMode = false
        }
        qrCard.addView(directUrlView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        qrCaptionView = TextView(this).apply {
            text = "Same Wi-Fi · No phone app needed"
            textSize = 12f
            setTextColor(COLOR_MUTED)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        qrCard.addView(qrCaptionView, matchWrap())

        stageRow.addView(qrCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.82f))
        content.addView(stageRow, matchWrap())

        addSpace(content, 16)

        // Footer capture policy note
        val noteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = noteBackground()
        }
        noteRow.addView(View(this).apply {
            background = dotDrawable(COLOR_LAMP_AMBER)
        }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(10) })
        noteRow.addView(TextView(this).apply {
            text = getString(R.string.capture_note)
            textSize = 12f
            setTextColor(COLOR_MUTED)
            maxLines = 2
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(noteRow, matchWrap())

        setContentView(root)
        startButton.requestFocus()
    }

    private fun renderBridgeState(
        message: String,
        active: Boolean,
        streaming: Int,
        connected: Int,
        channels: Int
    ) {
        statusView.text = message
        val tvName = runCatching { Settings.Global.getString(contentResolver, "device_name") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL

        when {
            streaming > 0 -> {
                statusHeadline.text = "Streaming to $streaming listener${if (streaming == 1) "" else "s"}"
                statusDot.background = dotDrawable(COLOR_LIVE_GREEN)
                headerPillDot.background = dotDrawable(COLOR_LIVE_GREEN)
                headerPillText.text = "Live · $tvName"
                statusFormatPill.text = if (channels == 6) "48 kHz · 5.1" else "48 kHz · Stereo"
                statusFormatPill.visibility = View.VISIBLE
            }
            active -> {
                statusHeadline.text = if (connected > 0) "$connected phone${if (connected == 1) "" else "s"} connected" else "Bridge running"
                statusDot.background = dotDrawable(COLOR_SCREEN_BLUE)
                headerPillDot.background = dotDrawable(COLOR_SCREEN_BLUE)
                headerPillText.text = "Ready · $tvName"
                statusFormatPill.visibility = View.GONE
            }
            else -> {
                statusHeadline.text = if (connected > 0) "Phone connected · Bridge off" else "Waiting to start"
                statusDot.background = dotDrawable(COLOR_LAMP_AMBER)
                headerPillDot.background = dotDrawable(COLOR_SCREEN_BLUE)
                headerPillText.text = tvName
                statusFormatPill.visibility = View.GONE
            }
        }

        startButton.text = getString(if (active) R.string.restart_bridge else R.string.start_bridge)
        stopButton.isEnabled = active
        stopButton.alpha = if (active) 1f else 0.48f
    }

    private fun addStepLine(parent: LinearLayout, number: String, text: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(5), 0, 0)
        }
        row.addView(TextView(this).apply {
            this.text = number
            textSize = 13f
            setTextColor(COLOR_SCREEN_BLUE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, 0, dp(8), 0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(COLOR_MUTED_LIGHT)
            maxLines = 2
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(row, matchWrap())
    }

    private fun updateDirectLink() {
        val address = findWifiAddress()
        if (address == null) {
            directUrlView.text = "Connect the TV to Wi-Fi"
            qrCaptionView.text = "No Wi-Fi or Ethernet IPv4 address found"
            directQrView.setImageBitmap(null)
            return
        }
        val url = "http://$address:${DirectWebServer.PORT}/listen"
        directUrlView.text = url
        qrCaptionView.text = "Same Wi-Fi · No phone app needed"
        try {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0, hints)
            val raw = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565)
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    raw.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            val targetPx = dp(176).coerceAtLeast(256)
            val scale = (targetPx / matrix.width).coerceAtLeast(1)
            val crisp = Bitmap.createScaledBitmap(raw, matrix.width * scale, matrix.height * scale, false)
            raw.recycle()
            directQrView.setImageBitmap(crisp)
        } catch (_: Exception) {
            directQrView.setImageBitmap(null)
        }
    }

    private fun findWifiAddress(): String? {
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return null
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        ) return null
        return connectivity.getLinkProperties(network)?.linkAddresses
            ?.mapNotNull { it.address as? java.net.Inet4Address }
            ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    }

    private fun styleActionButton(button: Button, primary: Boolean) {
        button.textSize = 15f
        button.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        button.setTextColor(if (primary) Color.rgb(11, 22, 42) else COLOR_CREAM)
        button.background = buttonBackground(primary, focused = false)
        button.backgroundTintList = null
        button.foreground = null
        button.stateListAnimator = null
        button.elevation = 0f
        button.translationZ = 0f
        button.setPadding(dp(18), 0, dp(18), 0)
        button.isFocusable = true
        button.isFocusableInTouchMode = true
        button.onFocusChangeListener = View.OnFocusChangeListener { view, focused ->
            button.background = buttonBackground(primary, focused)
            view.animate().cancel()
            view.animate()
                .scaleX(if (focused) 1.03f else 1f)
                .scaleY(if (focused) 1.03f else 1f)
                .setDuration(120L)
                .start()
        }
    }

    private fun buttonBackground(primary: Boolean, focused: Boolean): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        when {
            primary && focused -> intArrayOf(Color.rgb(166, 210, 255), Color.rgb(122, 184, 255))
            primary -> intArrayOf(Color.rgb(142, 197, 255), Color.rgb(104, 168, 245))
            focused -> intArrayOf(Color.rgb(42, 46, 68), Color.rgb(31, 34, 52))
            else -> intArrayOf(Color.rgb(28, 26, 40), Color.rgb(21, 20, 32))
        }
    ).apply {
        cornerRadius = dp(14).toFloat()
        setStroke(
            dp(if (focused) 3 else 1),
            if (focused) Color.WHITE else if (primary) Color.rgb(170, 214, 255) else Color.rgb(55, 52, 76)
        )
    }

    private fun appBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(17, 15, 28), Color.rgb(11, 10, 18), Color.rgb(6, 5, 9))
    )

    private fun panelBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(23, 21, 35), Color.rgb(15, 14, 24))
    ).apply {
        cornerRadius = dp(20).toFloat()
        setStroke(dp(1), Color.rgb(44, 41, 66))
    }

    private fun qrCardBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(26, 24, 41), Color.rgb(15, 14, 24))
    ).apply {
        cornerRadius = dp(24).toFloat()
        setStroke(dp(1), Color.rgb(54, 62, 92))
    }

    private fun pillBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(99).toFloat()
        setColor(Color.rgb(22, 20, 34))
        setStroke(dp(1), Color.rgb(46, 43, 68))
    }

    private fun subtleChipBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(99).toFloat()
        setColor(Color.rgb(22, 37, 62))
        setStroke(dp(1), Color.rgb(53, 88, 138))
    }

    private fun urlPillBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(Color.rgb(10, 9, 16))
        setStroke(dp(1), Color.rgb(40, 44, 66))
    }

    private fun noteBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(Color.rgb(17, 15, 25))
        setStroke(dp(1), Color.rgb(37, 34, 52))
    }

    private fun dotDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun addSpace(parent: LinearLayout, heightDp: Int) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(heightDp)))
    }

    private fun requestRequiredPermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !notificationPermissionAsked
        ) {
            notificationPermissionAsked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            return
        }
        requestProjectionConsent()
    }

    private fun handleBridgeLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW ||
            (intent.data?.scheme != "audridge" && intent.data?.scheme != "tvlink") ||
            intent.data?.host != "bridge"
        ) return

        window.decorView.post { requestRequiredPermissions() }
    }

    @Deprecated("Uses the platform result callback for MediaProjection consent")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // The notification only shows the Stop shortcut; audio capture works without it.
        if (requestCode == REQUEST_NOTIFICATIONS) {
            requestProjectionConsent()
            return
        }
        if (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            statusView.text = getString(R.string.permission_required)
            return
        }
        when (requestCode) {
            REQUEST_AUDIO -> requestRequiredPermissions()
        }
    }

    private fun requestProjectionConsent() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_PROJECTION)
    }

    @Deprecated("Uses the platform result callback for MediaProjection consent")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            statusView.text = getString(R.string.permission_required)
            return
        }

        val serviceIntent = Intent(this, AudioBridgeService::class.java).apply {
            action = AudioBridgeService.ACTION_START
            putExtra(AudioBridgeService.EXTRA_RESULT_CODE, resultCode)
            putExtra(AudioBridgeService.EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        statusView.text = getString(R.string.status_starting)
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_AUDIO = 10
        private const val REQUEST_NOTIFICATIONS = 11
        private const val REQUEST_PROJECTION = 12

        private val COLOR_CREAM = Color.rgb(243, 239, 232)
        private val COLOR_SCREEN_BLUE = Color.rgb(142, 197, 255)
        private val COLOR_LAMP_AMBER = Color.rgb(255, 180, 107)
        private val COLOR_LIVE_GREEN = Color.rgb(110, 231, 183)
        private val COLOR_MUTED = Color.rgb(168, 163, 184)
        private val COLOR_MUTED_LIGHT = Color.rgb(206, 202, 220)
    }
}
