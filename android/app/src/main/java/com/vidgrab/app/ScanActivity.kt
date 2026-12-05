package com.vidgrab.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/** Scans the pairing QR code of a receiving device with the camera (no extra library: the camera's preview frames go to
 *  the ZXING decoder already in the app). Returns the code's text as "payload" and finishes. */
@Suppress("DEPRECATION")
class ScanActivity : AppCompatActivity(), SurfaceHolder.Callback, Camera.PreviewCallback {

    private var camera: Camera? = null
    private lateinit var surface: SurfaceView
    private var surfaceReady = false
    private var lastDecode = 0L
    private var warned = false
    private var finished = false
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))
        root.addView(TextView(this).apply {
            text = getString(R.string.scan_title); setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(0x99000000.toInt()) }
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (48 * dp).toInt() })
        root.addView(TextView(this).apply {
            text = getString(R.string.scan_close); setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = 24 * dp; setColor(0x55000000); setStroke(dp.toInt().coerceAtLeast(1), 0x66FFFFFF) }
            isClickable = true
            setOnClickListener { finish() }
        }, FrameLayout.LayoutParams((160 * dp).toInt(), (48 * dp).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (40 * dp).toInt() })
        setContentView(root, ViewGroup.LayoutParams(-1, -1))
        surface.holder.addCallback(this)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 71)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) openCamera()
        else { Toast.makeText(this, R.string.scan_no_camera, Toast.LENGTH_LONG).show(); finish() }
    }

    override fun surfaceCreated(holder: SurfaceHolder) { surfaceReady = true; openCamera() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false; closeCamera() }

    private fun openCamera() {
        if (camera != null || !surfaceReady) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            var id = 0
            val info = Camera.CameraInfo()
            for (i in 0 until Camera.getNumberOfCameras()) {
                Camera.getCameraInfo(i, info)
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { id = i; break }
            }
            Camera.getCameraInfo(id, info)
            val cam = Camera.open(id)
            val rotation = windowManager.defaultDisplay.rotation * 90
            cam.setDisplayOrientation((info.orientation - rotation + 360) % 360)
            val params = cam.parameters
            // A preview of about 1280 px on the long side: enough to read a QR code, small enough to decode quickly.
            val best = params.supportedPreviewSizes.filter { it.width <= 1920 }.minByOrNull { Math.abs(it.width - 1280) }
            if (best != null) params.setPreviewSize(best.width, best.height)
            params.previewFormat = ImageFormat.NV21
            if (params.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) == true)
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            cam.parameters = params
            cam.setPreviewDisplay(surface.holder)
            cam.setPreviewCallback(this)
            cam.startPreview()
            camera = cam
        } catch (e: Exception) {
            Toast.makeText(this, R.string.scan_no_camera, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun closeCamera() {
        try { camera?.setPreviewCallback(null); camera?.stopPreview(); camera?.release() } catch (_: Exception) {}
        camera = null
    }

    override fun onPreviewFrame(data: ByteArray?, cam: Camera?) {
        if (data == null || cam == null || finished) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDecode < 250) return
        lastDecode = now
        try {
            val size = cam.parameters.previewSize
            val src = PlanarYUVLuminanceSource(data, size.width, size.height, 0, 0, size.width, size.height, false)
            val text = try { reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text } catch (_: Exception) { null }
            reader.reset()
            if (text == null) return
            if (QrLink.parse(text) == null) {
                if (!warned) { warned = true; runOnUiThread { Toast.makeText(this, R.string.scan_not_wagha, Toast.LENGTH_SHORT).show() } }
                return
            }
            finished = true
            runOnUiThread {
                setResult(RESULT_OK, Intent().putExtra("payload", text))
                finish()
            }
        } catch (_: Exception) {}
    }

    override fun onPause() { super.onPause(); closeCamera() }
    override fun onResume() { super.onResume(); openCamera() }
}
