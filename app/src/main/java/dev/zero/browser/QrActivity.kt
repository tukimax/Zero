package dev.zero.browser

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

class QrActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {
    private lateinit var surface: SurfaceView
    private var camera: Camera? = null
    private var previewWidth = 640
    private var previewHeight = 480
    private var lastDecode = 0L
    private var handled = false
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE, BarcodeFormat.CODE_128, BarcodeFormat.EAN_13)))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = FrameLayout(this).apply { setBackgroundColor(-16777216) }
        surface = SurfaceView(this)
        surface.holder.addCallback(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))
        val hint = TextView(this).apply {
            text = "Scan QR code"; setTextColor(-1); textSize = 16f
            gravity = Gravity.CENTER
            setBackgroundColor(0x66000000)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { finish() }
        }
        root.addView(hint, FrameLayout.LayoutParams(-1, dp(56), Gravity.TOP))
        setContentView(root)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (surface.holder.surface != null && surface.holder.surface.isValid) openCamera(surface.holder)
        } else {
            Toast.makeText(this, "Camera permission is required to scan QR codes", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun openCamera(holder: SurfaceHolder) {
        if (camera != null) return
        try {
            val info = Camera.CameraInfo()
            var camId = -1
            for (i in 0 until Camera.getNumberOfCameras()) {
                Camera.getCameraInfo(i, info)
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { camId = i; break }
                if (camId < 0) camId = i
            }
            if (camId < 0) { finish(); return }
            val cam = Camera.open(camId) ?: run { finish(); return }
            camera = cam
            val params = cam.parameters
            val sizes = params.supportedPreviewSizes
            val target = sizes.minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) } ?: sizes.first()
            previewWidth = target.width; previewHeight = target.height
            params.setPreviewSize(previewWidth, previewHeight)
            val focusModes = params.supportedFocusModes
            if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            } else if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
            }
            cam.parameters = params
            val rotation = windowManager.defaultDisplay.rotation
            val degrees = when (rotation) {
                android.view.Surface.ROTATION_90 -> 90
                android.view.Surface.ROTATION_180 -> 180
                android.view.Surface.ROTATION_270 -> 270
                else -> 0
            }
            val result = if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) (360 - (info.orientation + degrees) % 360) % 360
            else (info.orientation - degrees + 360) % 360
            cam.setDisplayOrientation(result)
            cam.setPreviewDisplay(holder)
            cam.setPreviewCallback(this)
            cam.startPreview()
        } catch (e: Exception) {
            Toast.makeText(this, "Unable to open camera", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        camera?.let {
            try { it.setPreviewCallback(null); it.stopPreview(); it.release() } catch (err: Exception) { ZLog.w("QrActivity", "Error in surfaceDestroyed", err) }
        }
        camera = null
    }

    override fun onPreviewFrame(data: ByteArray?, cam: Camera?) {
        if (data == null || handled) return
        val now = System.currentTimeMillis()
        if (now - lastDecode < 250) return
        lastDecode = now
        try {
            val w = previewWidth; val h = previewHeight
            if (data.size < w * h) return
            val source = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = reader.decodeWithState(bitmap)
            val text = result.text
            if (!text.isNullOrBlank()) {
                handled = true
                runOnUiThread {
                    setResult(RESULT_OK, Intent().putExtra("text", text))
                    finish()
                }
            }
        } catch (err: Exception) { ZLog.w("QrActivity", "Error in onPreviewFrame", err) } finally {
            try { reader.reset() } catch (err: Exception) { ZLog.w("QrActivity", "Error in onPreviewFrame", err) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (camera == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            val h = surface.holder
            if (h.surface != null && h.surface.isValid) openCamera(h)
        }
    }

    override fun onPause() {
        super.onPause()
        camera?.let { try { it.setPreviewCallback(null); it.stopPreview(); it.release() } catch (err: Exception) { ZLog.w("QrActivity", "Error in onPause", err) } }
        camera = null
    }
}
