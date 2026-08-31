package com.example.scaner

import android.graphics.RectF
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlin.math.hypot

class BarcodeAnalyzer(
    private val getScanFrameRect: () -> RectF?,
    private val getPreviewSize: () -> Pair<Int, Int>,
    private val onBarcodeDetected: (String) -> Unit
) : ImageAnalysis.Analyzer {

    // Включаем все форматы: 1D (EAN, Code128 и др.), QR и DataMatrix (КИЗ Честный Знак)
    private val options = BarcodeScannerOptions.Builder()
        .setBarcodeFormats(
            Barcode.FORMAT_ALL_FORMATS
        )
        .build()

    private val scanner = BarcodeScanning.getClient(options)

    @Volatile
    private var isProcessing = false

    private var lastScannedCode: String? = null
    private var lastScannedTimestamp: Long = 0L

    companion object {
        private const val SAME_CODE_COOLDOWN_MS = 1200L
        private const val DIFFERENT_CODE_COOLDOWN_MS = 600L
    }

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image
        if (mediaImage == null || isProcessing) {
            imageProxy.close()
            return
        }

        isProcessing = true
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
        val image = InputImage.fromMediaImage(mediaImage, rotationDegrees)

        scanner.process(image)
            .addOnSuccessListener { barcodes ->
                if (barcodes.isNotEmpty()) {
                    val candidate = selectBestBarcode(barcodes, imageProxy.width, imageProxy.height, rotationDegrees)
                    val rawValue = candidate?.rawValue ?: candidate?.displayValue

                    if (!rawValue.isNullOrBlank()) {
                        val now = SystemClock.uptimeMillis()
                        val isSameCode = rawValue == lastScannedCode
                        val cooldown = if (isSameCode) SAME_CODE_COOLDOWN_MS else DIFFERENT_CODE_COOLDOWN_MS

                        if (now - lastScannedTimestamp > cooldown) {
                            lastScannedCode = rawValue
                            lastScannedTimestamp = now
                            onBarcodeDetected(rawValue)
                        }
                    }
                }
            }
            .addOnFailureListener {
                // Игнорируем единичные ошибки декодирования кадров
            }
            .addOnCompleteListener {
                imageProxy.close()
                // Сразу освобождаем для обработки следующего кадра с максимальной частотой FPS
                isProcessing = false
            }
    }

    private fun selectBestBarcode(
        barcodes: List<Barcode>,
        imageWidth: Int,
        imageHeight: Int,
        rotationDegrees: Int
    ): Barcode? {
        if (barcodes.isEmpty()) return null

        val (previewWidth, previewHeight) = getPreviewSize()
        val scanFrameRect = getScanFrameRect()

        if (previewWidth <= 0 || previewHeight <= 0 || scanFrameRect == null) {
            return null
        }

        val isRotated = rotationDegrees == 90 || rotationDegrees == 270
        val rotatedWidth = if (isRotated) imageHeight else imageWidth
        val rotatedHeight = if (isRotated) imageWidth else imageHeight

        val scale = maxOf(
            previewWidth.toFloat() / rotatedWidth,
            previewHeight.toFloat() / rotatedHeight
        )
        val scaledWidth = rotatedWidth * scale
        val scaledHeight = rotatedHeight * scale
        val offsetX = (previewWidth - scaledWidth) / 2f
        val offsetY = (previewHeight - scaledHeight) / 2f

        // Строгое ограничение зеленой областью сканирования:
        // Исключает случайный захват соседних штрихкодов/QR/КИЗ на коробке или наклейках ПВЗ
        val validBarcodes = barcodes.filter { barcode ->
            val box = barcode.boundingBox ?: return@filter false
            val screenCenterX = box.centerX() * scale + offsetX
            val screenCenterY = box.centerY() * scale + offsetY

            // Проверяем, находится ли центр кода строго в пределах видимой рамки
            scanFrameRect.contains(screenCenterX, screenCenterY)
        }

        if (validBarcodes.isEmpty()) {
            return null
        }

        if (validBarcodes.size == 1) {
            return validBarcodes[0]
        }

        val frameCenterX = scanFrameRect.centerX()
        val frameCenterY = scanFrameRect.centerY()

        // Если внутри рамки оказалось несколько кодов, выбираем ближайший к центру прицела
        return validBarcodes.minByOrNull { barcode ->
            val box = barcode.boundingBox ?: return@minByOrNull Float.MAX_VALUE
            val screenCenterX = box.centerX() * scale + offsetX
            val screenCenterY = box.centerY() * scale + offsetY
            hypot(screenCenterX - frameCenterX, screenCenterY - frameCenterY)
        }
    }
}
