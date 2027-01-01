package com.bridgenotibank.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Đợt 5: quét QR ghép đôi bằng camera sau + ZXing core.
 *
 * Tự viết preview bằng android.hardware.Camera (deprecated nhưng chạy
 * minSdk 24..targetSdk 34, không kéo thêm CameraX). Chỉ giải mã QR,
 * throttle theo frame đang xử lý. Kết quả trả qua EXTRA_QR_TEXT;
 * MainActivity kiểm tra payload/hạn dùng và vẫn còn đường mã 8 ký tự
 * nếu camera/quyền không dùng được.
 */
@Suppress("DEPRECATION")
class QrScanActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {

    private var camera: Camera? = null
    private var previewSize: Camera.Size? = null
    private val decoding = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val decodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "QrDecode").apply { isDaemon = true }
    }
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val surfaceView = SurfaceView(this)
        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val hint = TextView(this).apply {
            text = "Đưa camera vào mã QR trên máy chính (Sender)\n" +
                "Không quét được thì quay lại nhập mã 8 ký tự."
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xAA000000.toInt())
            gravity = Gravity.CENTER
            textSize = 15f
            setPadding(32, 24, 32, 24)
        }
        root.addView(
            hint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )
        val btnCancel = Button(this).apply {
            text = "Hủy quét — nhập mã 8 ký tự"
            setOnClickListener { finishCanceled() }
        }
        root.addView(
            btnCancel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        setContentView(root)
        surfaceView.holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        openCamera(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // Preview đã chạy từ surfaceCreated; đổi kích thước không cần mở lại.
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        releaseCamera()
    }

    override fun onPause() {
        super.onPause()
        releaseCamera()
    }

    override fun onDestroy() {
        releaseCamera()
        decodeExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun openCamera(holder: SurfaceHolder) {
        if (camera != null || finished.get()) return
        if (checkSelfPermission(android.Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            finishWithError("Chưa được cấp quyền camera. Hãy cấp quyền hoặc nhập mã 8 ký tự.")
            return
        }
        try {
            val cam = Camera.open() ?: run {
                finishWithError("Không mở được camera. Hãy nhập mã 8 ký tự để ghép đôi.")
                return
            }
            camera = cam
            val params = cam.parameters
            val sizes = params.supportedPreviewSizes.orEmpty()
            val chosen = sizes
                .filter { it.width in 640..1920 }
                .minByOrNull { kotlin.math.abs(it.width - 1280) }
                ?: params.previewSize
            if (chosen != null) {
                params.setPreviewSize(chosen.width, chosen.height)
                previewSize = chosen
            } else {
                previewSize = params.previewSize
            }
            params.previewFormat = ImageFormat.NV21
            if (params.supportedFocusModes?.contains(
                    Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                ) == true
            ) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            cam.parameters = params
            cam.setDisplayOrientation(displayRotationDegrees())
            cam.setPreviewDisplay(holder)
            cam.setPreviewCallback(this)
            cam.startPreview()
        } catch (e: Exception) {
            finishWithError("Không mở được camera (${e.message}). Hãy nhập mã 8 ký tự để ghép đôi.")
        }
    }

    private fun displayRotationDegrees(): Int {
        val rotation = windowManager.defaultDisplay.rotation
        val degrees = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val info = Camera.CameraInfo()
        val cameraId = (0 until Camera.getNumberOfCameras()).firstOrNull { id ->
            Camera.getCameraInfo(id, info)
            info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
        } ?: 0
        Camera.getCameraInfo(cameraId, info)
        return (info.orientation - degrees + 360) % 360
    }

    override fun onPreviewFrame(data: ByteArray?, camera: Camera?) {
        if (data == null || finished.get()) return
        if (!decoding.compareAndSet(false, true)) return
        val size = previewSize
        if (size == null) {
            decoding.set(false)
            return
        }
        val width = size.width
        val height = size.height
        // Đợt 16: onDestroy shutdownNow có thể chạy giữa lúc frame tới
        // và execute -> RejectedExecutionException crash thay vì bỏ
        // frame. Bọc runCatching, lỗi thì nhả cờ decoding.
        val submitted = runCatching {
            decodeExecutor.execute {
            try {
                val source = PlanarYUVLuminanceSource(
                    data, width, height, 0, 0, width, height, false
                )
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                val result = runCatching { reader.decodeWithState(bitmap) }.getOrNull()
                reader.reset()
                val text = result?.text?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    runOnUiThread { finishWithResult(text) }
                }
            } catch (_: Exception) {
                // Frame không đọc được: bỏ qua, frame sau thử tiếp.
            } finally {
                decoding.set(false)
            }
            }
        }
        if (submitted.isFailure) decoding.set(false)
    }

    private fun finishWithResult(text: String) {
        if (!finished.compareAndSet(false, true)) return
        releaseCamera()
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(EXTRA_QR_TEXT, text)
        )
        finish()
    }

    private fun finishWithError(message: String) {
        if (!finished.compareAndSet(false, true)) return
        releaseCamera()
        setResult(
            Activity.RESULT_CANCELED,
            Intent().putExtra(EXTRA_QR_ERROR, message)
        )
        finish()
    }

    private fun finishCanceled() {
        if (!finished.compareAndSet(false, true)) return
        releaseCamera()
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    private fun releaseCamera() {
        val cam = camera ?: return
        camera = null
        runCatching {
            cam.setPreviewCallback(null)
            cam.stopPreview()
        }
        runCatching { cam.release() }
    }

    companion object {
        const val EXTRA_QR_TEXT = "extra_qr_text"
        const val EXTRA_QR_ERROR = "extra_qr_error"
    }
}
