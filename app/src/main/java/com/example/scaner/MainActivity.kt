package com.example.scaner

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.RectF
import android.os.*
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var tvStatus: TextView
    private lateinit var tvLastCode: TextView
    private lateinit var btnResetIp: Button
    private lateinit var btnTorch: Button
    private lateinit var btnZoom: Button
    private lateinit var statusDot: View
    private lateinit var scanFrame: View

    private var camera: Camera? = null
    private var isTorchOn = false
    private var currentZoomIndex = 0
    private val zoomLevels = floatArrayOf(1.0f, 1.5f, 2.0f)

    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private lateinit var cameraExecutor: ExecutorService
    private var isConnected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        cameraExecutor = Executors.newSingleThreadExecutor()

        // Проверяем сохраненный IP
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val savedIp = prefs.getString("server_ip", null)

        if (!savedIp.isNullOrEmpty()) {
            NetworkClient.baseUrl = savedIp
            isConnected = true
            setStatus(getString(R.string.status_connected), R.color.accent_emerald)
        } else {
            setStatus(getString(R.string.status_scan_hint), R.color.accent_amber)
        }

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS)
        }

        setupListeners()
        setupTouchAndZoom()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(this, "Камера недоступна: разрешение отклонено", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::cameraExecutor.isInitialized) {
            cameraExecutor.shutdown()
        }
    }

    private fun initViews() {
        previewView = findViewById(R.id.previewView)
        tvStatus = findViewById(R.id.tvStatus)
        tvLastCode = findViewById(R.id.tvLastCode)
        btnResetIp = findViewById(R.id.btnResetIp)
        btnTorch = findViewById(R.id.btnTorch)
        btnZoom = findViewById(R.id.btnZoom)
        statusDot = findViewById(R.id.statusDot)
        scanFrame = findViewById(R.id.scanFrame)
    }

    private fun setStatus(message: String, dotColorRes: Int) {
        tvStatus.text = message
        statusDot.setBackgroundTintList(ColorStateList.valueOf(getColor(dotColorRes)))
    }

    private fun setupListeners() {
        btnResetIp.setOnClickListener {
            getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit().remove("server_ip").apply()
            isConnected = false
            NetworkClient.baseUrl = ""
            setStatus(getString(R.string.status_scan_hint), R.color.accent_amber)
        }

        btnTorch.setOnClickListener {
            camera?.let { cam ->
                if (cam.cameraInfo.hasFlashUnit()) {
                    isTorchOn = !isTorchOn
                    cam.cameraControl.enableTorch(isTorchOn)
                    btnTorch.text = if (isTorchOn) "🔦 Свет: Вкл" else "🔦 Свет: Выкл"
                } else {
                    Toast.makeText(this, "Вспышка не поддерживается", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnZoom.setOnClickListener {
            camera?.let { cam ->
                currentZoomIndex = (currentZoomIndex + 1) % zoomLevels.size
                val targetZoom = zoomLevels[currentZoomIndex]
                cam.cameraControl.setZoomRatio(targetZoom)
                btnZoom.text = String.format("🔍 Зум: %.1fx", targetZoom)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchAndZoom() {
        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val currentZoomRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                val delta = detector.scaleFactor
                val targetZoom = currentZoomRatio * delta
                camera?.cameraControl?.setZoomRatio(targetZoom)
                btnZoom.text = String.format("🔍 Зум: %.1fx", targetZoom)
                return true
            }
        })

        previewView.setOnTouchListener { view, event ->
            scaleGestureDetector.onTouchEvent(event)

            if (event.action == MotionEvent.ACTION_UP && !scaleGestureDetector.isInProgress) {
                // Фокусировка по нажатию (Tap-to-focus)
                val factory = previewView.meteringPointFactory
                val point = factory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                    .build()
                camera?.cameraControl?.startFocusAndMetering(action)
                view.performClick()
            }
            true
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            // Оптимальное высокое разрешение (Full HD 1080p) для мгновенного считывания 1D и мелких КИЗ
            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1920, 1080),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .setAspectRatioStrategy(
                    AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                )
                .build()

            val preview = Preview.Builder()
                .setResolutionSelector(resolutionSelector)
                .build()
                .also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

            val imageAnalysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor, BarcodeAnalyzer(
                        getScanFrameRect = { getScanFrameRectOnPreview() },
                        getPreviewSize = { Pair(previewView.width, previewView.height) },
                        onBarcodeDetected = { code ->
                            runOnUiThread { handleScannedCode(code) }
                        }
                    ))
                }

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis)

                // Первичная автофокусировка по центру видоискателя
                previewView.post {
                    val factory = previewView.meteringPointFactory
                    val centerPoint = factory.createPoint(previewView.width / 2f, previewView.height / 2f)
                    val action = FocusMeteringAction.Builder(centerPoint).build()
                    camera?.cameraControl?.startFocusAndMetering(action)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun getScanFrameRectOnPreview(): RectF? {
        if (previewView.width == 0 || previewView.height == 0 || scanFrame.width == 0 || scanFrame.height == 0) {
            return null
        }
        val locationView = IntArray(2)
        previewView.getLocationOnScreen(locationView)

        val locationFrame = IntArray(2)
        scanFrame.getLocationOnScreen(locationFrame)

        val frameLeft = (locationFrame[0] - locationView[0]).toFloat()
        val frameTop = (locationFrame[1] - locationView[1]).toFloat()
        val frameRight = frameLeft + scanFrame.width
        val frameBottom = frameTop + scanFrame.height

        return RectF(frameLeft, frameTop, frameRight, frameBottom)
    }

    private fun handleScannedCode(code: String) {
        triggerVibration()

        if (!isConnected) {
            // Режим сопряжения
            var formattedCode = code.trim()
            if (!formattedCode.startsWith("http://") && !formattedCode.startsWith("https://")) {
                formattedCode = "http://$formattedCode"
            }

            NetworkClient.baseUrl = formattedCode
            NetworkClient.post("/connect", "{}") { success, errMessage ->
                runOnUiThread {
                    if (success) {
                        isConnected = true
                        getSharedPreferences("app_prefs", MODE_PRIVATE)
                            .edit().putString("server_ip", formattedCode).apply()
                        setStatus(getString(R.string.status_connected), R.color.accent_emerald)
                    } else {
                        setStatus("Ошибка подключения: ${errMessage ?: "нет ответа"}", R.color.accent_rose)
                    }
                }
            }
        } else {
            // Режим работы: отправка отсканированного кода на ПК
            tvLastCode.text = "Код: $code"
            val json = JSONObject().apply { put("code", code) }
            NetworkClient.post("/send_code", json.toString()) { success, errMessage ->
                runOnUiThread {
                    if (success) {
                        setStatus(getString(R.string.status_sent), R.color.accent_emerald)
                    } else {
                        setStatus("Ошибка отправки: ${errMessage ?: "нет ответа"}", R.color.accent_rose)
                    }
                }
            }
        }
    }

    private fun triggerVibration() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(80)
        }
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 10
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
    }
}
