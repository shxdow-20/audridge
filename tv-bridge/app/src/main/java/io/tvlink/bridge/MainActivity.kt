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
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var directUrlView: TextView
    private lateinit var directQrView: ImageView
    private var receiverRegistered = false
    private var notificationPermissionAsked = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            statusView.text = intent.getStringExtra(AudioBridgeService.EXTRA_STATUS)
                ?: getString(R.string.status_ready)
        }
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
        val filter = IntentFilter(AudioBridgeService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(statusReceiver, filter)
        }
        receiverRegistered = true
        statusView.text = AudioBridgeService.currentStatus
        updateDirectLink()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun buildScreen() {
        window.statusBarColor = Color.rgb(5, 7, 12)
        window.navigationBarColor = Color.rgb(5, 7, 12)

        val width = (resources.displayMetrics.widthPixels - dp(96)).coerceAtMost(dp(1040))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = ScrollView.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(20), 0, dp(20))
        }
        scroll.addView(content, ViewGroup.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        ))

        val root = FrameLayout(this).apply {
            background = appBackground()
            addView(scroll, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brandRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_audridge)
            contentDescription = getString(R.string.app_name)
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        brandRow.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        brandRow.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f))
        brandRow.addView(TextView(this).apply {
            text = "DIRECT · SAME WI-FI"
            textSize = 11f
            letterSpacing = 0.04f
            setTextColor(Color.rgb(177, 202, 239))
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = badgeBackground()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        content.addView(brandRow)

        addSpace(content, 24)
        content.addView(TextView(this).apply {
            text = "YOUR TV · YOUR HEADPHONES"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(142, 184, 255))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, matchWrap())
        content.addView(TextView(this).apply {
            text = getString(R.string.bridge_title)
            textSize = 38f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            letterSpacing = -0.025f
            setPadding(0, dp(3), 0, 0)
        }, matchWrap())
        content.addView(TextView(this).apply {
            text = getString(R.string.bridge_description)
            textSize = 15f
            setTextColor(Color.rgb(178, 190, 208))
            setPadding(0, dp(6), 0, 0)
            maxLines = 2
        }, matchWrap())

        val directLinkCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = panelBackground()
        }
        directQrView = ImageView(this).apply {
            setBackgroundColor(Color.WHITE)
            contentDescription = "Scan to open Audridge on your phone"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        directLinkCard.addView(directQrView, LinearLayout.LayoutParams(dp(128), dp(128)))
        val directCopy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), 0, 0, 0)
        }
        directCopy.addView(TextView(this).apply {
            text = "OPEN ON YOUR PHONE"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(142, 184, 255))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, matchWrap())
        directCopy.addView(TextView(this).apply {
            text = "Scan to open Audridge with audio and remote controls. Use the page menu for audio-only or remote-only. Keep both devices on the same Wi-Fi."
            textSize = 14f
            setTextColor(Color.rgb(178, 190, 208))
            setPadding(0, dp(6), 0, dp(8))
            maxLines = 2
        }, matchWrap())
        directUrlView = TextView(this).apply {
            text = "Connect the TV to Wi-Fi to get its address."
            textSize = 16f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextIsSelectable(true)
        }
        directCopy.addView(directUrlView, matchWrap())
        directLinkCard.addView(directCopy, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(directLinkCard, matchWrap())

        addSpace(content, 20)
        val cardRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            clipChildren = false
            clipToPadding = false
        }
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            background = panelBackground()
        }
        val statusHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusHeader.addView(TextView(this).apply {
            text = getString(R.string.bridge_status_label)
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(147, 165, 192))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusHeader.addView(TextView(this).apply {
            text = "DIRECT AUDIO"
            textSize = 10f
            letterSpacing = 0.04f
            setTextColor(Color.rgb(177, 202, 239))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = badgeBackground()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        statusCard.addView(statusHeader, matchWrap())
        statusView = TextView(this).apply {
            text = getString(R.string.status_ready)
            textSize = 15f
            setTextColor(Color.rgb(199, 216, 241))
            setPadding(0, dp(14), 0, dp(18))
            maxLines = 4
        }
        statusCard.addView(statusView, matchWrap())

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        startButton = Button(this).apply {
            text = getString(R.string.start_bridge)
            isAllCaps = false
            styleActionButton(this, primary = true)
            setOnClickListener { requestRequiredPermissions() }
        }
        buttonRow.addView(startButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        stopButton = Button(this).apply {
            text = getString(R.string.stop_bridge)
            isAllCaps = false
            styleActionButton(this, primary = false)
            setOnClickListener {
                stopService(Intent(this@MainActivity, AudioBridgeService::class.java))
                statusView.text = getString(R.string.status_stopped)
            }
        }
        buttonRow.addView(stopButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginStart = dp(10)
        })
        statusCard.addView(buttonRow, matchWrap())
        cardRow.addView(statusCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f))

        val instructions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(19))
            background = panelBackground()
        }
        instructions.addView(TextView(this).apply {
            text = getString(R.string.quick_start_label)
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(147, 165, 192))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, matchWrap())
        addInstruction(instructions, "01", getString(R.string.quick_start_one))
        addInstruction(instructions, "02", getString(R.string.quick_start_two))
        addInstruction(instructions, "03", getString(R.string.quick_start_three))
        cardRow.addView(android.view.View(this), LinearLayout.LayoutParams(dp(14), 1))
        cardRow.addView(instructions, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
        content.addView(cardRow, matchWrap())

        content.addView(TextView(this).apply {
            text = getString(R.string.capture_note)
            textSize = 12f
            setTextColor(Color.rgb(147, 165, 192))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxLines = 2
            background = noteBackground()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        setContentView(root)
        startButton.requestFocus()
    }

    private fun addInstruction(parent: LinearLayout, number: String, text: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, 0)
        }
        row.addView(TextView(this).apply {
            this.text = number
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(180, 207, 250))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = stepBackground()
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(12) })
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.rgb(218, 226, 239))
            maxLines = 2
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(row, matchWrap())
    }

    private fun updateDirectLink() {
        val address = findWifiAddress()
        if (address == null) {
            directUrlView.text = "Connect the TV to Wi-Fi to get its address."
            directQrView.setImageBitmap(null)
            return
        }
        // The QR code opens the listener directly; the bare address shows the landing page.
        val url = "http://$address:${DirectWebServer.PORT}/listen"
        directUrlView.text = url
        try {
            val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 256, 256)
            val pixels = IntArray(matrix.width * matrix.height) { index ->
                val x = index % matrix.width
                val y = index / matrix.width
                if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
            directQrView.setImageBitmap(Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.RGB_565))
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
        button.textSize = 16f
        button.setTextColor(Color.WHITE)
        button.background = buttonBackground(primary, focused = false)
        button.backgroundTintList = null
        button.foreground = null
        button.stateListAnimator = null
        button.elevation = 0f
        button.translationZ = 0f
        button.setPadding(dp(18), 0, dp(18), 0)
        button.isFocusable = true
        button.isFocusableInTouchMode = true
        button.onFocusChangeListener = android.view.View.OnFocusChangeListener { view, focused ->
            button.background = buttonBackground(primary, focused)
            view.animate().cancel()
        }
    }

    private fun buttonBackground(primary: Boolean, focused: Boolean): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        when {
            primary && focused -> intArrayOf(Color.rgb(69, 139, 255), Color.rgb(42, 105, 218))
            primary -> intArrayOf(Color.rgb(55, 124, 235), Color.rgb(43, 101, 205))
            focused -> intArrayOf(Color.rgb(24, 39, 61), Color.rgb(17, 27, 43))
            else -> intArrayOf(Color.rgb(20, 27, 38), Color.rgb(14, 19, 28))
        }
    ).apply {
        cornerRadius = dp(12).toFloat()
        setStroke(dp(if (focused) 2 else 1), if (focused) Color.rgb(161, 198, 255) else Color.rgb(47, 63, 85))
    }

    private fun appBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(12, 18, 29), Color.rgb(7, 9, 14), Color.rgb(5, 7, 11))
    )

    private fun panelBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(18, 25, 37), Color.rgb(10, 13, 19))
    ).apply {
        cornerRadius = dp(18).toFloat()
        setStroke(dp(1), Color.rgb(41, 53, 72))
    }

    private fun badgeBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(99).toFloat()
        setColor(Color.rgb(19, 37, 62))
        setStroke(dp(1), Color.rgb(41, 67, 103))
    }

    private fun stepBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(9).toFloat()
        setColor(Color.rgb(20, 43, 73))
        setStroke(dp(1), Color.rgb(39, 67, 105))
    }

    private fun noteBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(Color.rgb(12, 18, 28))
        setStroke(dp(1), Color.rgb(31, 44, 63))
    }

    private fun addSpace(parent: LinearLayout, heightDp: Int) {
        parent.addView(android.view.View(this), LinearLayout.LayoutParams(1, dp(heightDp)))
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
    }
}
