package com.medram.aurelserver.gateway

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit

/** Opened only from an account in Watch links. Never accept a QR payload from an Intent here. */
class ScanPlayerActivity : Activity() {
    private lateinit var camera: BarcodeView
    private lateinit var status: TextView
    private lateinit var scan: View
    private lateinit var approve: View
    private var scanning = false
    private var pending = false
    private fun dp(n: Int) = UiKit.dp(this, n.toFloat())

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(I18n.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val userId = intent.getStringExtra("userId")
        if (userId.isNullOrBlank()) { finish(); return }
        AppTheme.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.statusBarColor = AppTheme.bg()
        window.navigationBarColor = AppTheme.bg()
        val body = UiKit.column(this).apply {
            setPadding(dp(22), dp(24), dp(22), dp(22))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        body.addView(UiKit.overline(this, intent.getStringExtra("name")).apply { setTextColor(AppTheme.accent()) })
        body.addView(UiKit.space(this, 6))
        body.addView(UiKit.display(this, "Quick Connect"))
        body.addView(UiKit.space(this, 16))
        val card = UiKit.card(this)
        body.addView(card)
        card.addView(UiKit.body(this, I18n.tr("Scan the QR on your player to sign it in, or enter its code. Share a watch link only with the account owner.")))
        card.addView(UiKit.space(this, 12))
        camera = BarcodeView(this).apply {
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            visibility = View.GONE
        }
        card.addView(camera, -1, dp(248))
        scan = UiKit.primary(this, I18n.tr("Scan QR")) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
        }
        card.addView(scan, -1, dp(52))
        status = UiKit.body(this, "").apply { gravity = Gravity.CENTER }
        card.addView(status)
        val input = UiKit.input(this, I18n.tr("Code shown by the other app")).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.CENTER
            filters = arrayOf(InputFilter.LengthFilter(6))
            setSingleLine()
            setOnFocusChangeListener { _, focused -> if (focused) stopCamera() }
        }
        card.addView(input, -1, dp(56))
        card.addView(UiKit.space(this, 10))
        approve = UiKit.tonal(this, I18n.tr("APPROVE")) {
            val code = PairingCode.manual(input.text.toString())
            if (code == null) failed() else submit(code)
        }
        card.addView(approve, -1, dp(50))
        body.addView(UiKit.outline(this, I18n.tr("Cancel")) { finish() }, -1, dp(48))
        setContentView(ScrollView(this).apply {
            setBackgroundColor(AppTheme.bg())
            isFillViewport = true
            addView(body, -1, -2)
        })
        body.isFocusableInTouchMode = true
        body.requestFocus()
        if (intent.getBooleanExtra("scan", false) && savedInstanceState == null) scan.performClick()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
        else status.text = I18n.tr("Code shown by the other app")
    }

    private fun startCamera() {
        if (pending || isFinishing) return
        scanning = true
        scan.visibility = View.GONE
        status.text = ""
        camera.visibility = View.VISIBLE
        camera.decodeSingle { result ->
            if (!scanning || pending || isFinishing) return@decodeSingle
            val code = PairingCode.parse(result.text)
            stopCamera()
            if (code == null) failed() else submit(code)
        }
        camera.resume()
    }

    private fun stopCamera() {
        if (!scanning) return
        scanning = false
        camera.pause()
        camera.visibility = View.GONE
        scan.visibility = View.VISIBLE
    }

    override fun onPause() {
        stopCamera()
        super.onPause()
    }

    private fun failed() {
        status.text = I18n.tr("Jellyfin refused this code. Check it, or get a new code in the other app.")
    }

    private fun submit(code: PairingCode) {
        if (pending) return
        val userId = intent.getStringExtra("userId") ?: return
        stopCamera()
        pending = true
        scan.isEnabled = false
        approve.isEnabled = false
        status.text = I18n.tr("Loading…")
        kotlin.concurrent.thread(name = "approve-player") {
            val ok = (code.serverId.isEmpty() || code.matches(GatewayInfo.publicInfo(refresh = true)?.optString("Id").orEmpty())) &&
                GatewayLinks.approveQuickConnect(applicationContext, code.digits, userId)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ok) {
                    Toast.makeText(this, I18n.tr("Approved. The other app signs in now."), Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    pending = false
                    scan.isEnabled = true
                    approve.isEnabled = true
                    failed()
                }
            }
        }
    }
}
