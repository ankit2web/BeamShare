package com.example.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object QrCodeGenerator {

    /**
     * Generates a razor-sharp QR Code ImageBitmap using ErrorCorrectionLevel.L and a 2-module
     * quiet zone. Renders exact integer pixel blocks with no scaling artifacts so phone cameras
     * lock onto the QR instantly.
     */
    suspend fun generateQrBitmap(
        content: String,
        targetSizePx: Int = 900
    ): ImageBitmap = withContext(Dispatchers.Default) {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 2
        )
        // Encode at 1px per module first so ZXing outputs the raw module matrix cleanly
        val bitMatrix = QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            0,
            0,
            hints
        )
        val matrixW = bitMatrix.width
        val matrixH = bitMatrix.height
        val scale = (targetSizePx / maxOf(matrixW, matrixH)).coerceAtLeast(1)
        val outW = matrixW * scale
        val outH = matrixH * scale

        val pixels = IntArray(outW * outH)
        for (my in 0 until matrixH) {
            for (mx in 0 until matrixW) {
                val color = if (bitMatrix[mx, my]) Color.BLACK else Color.WHITE
                val startY = my * scale
                val startX = mx * scale
                for (dy in 0 until scale) {
                    val rowOffset = (startY + dy) * outW + startX
                    for (dx in 0 until scale) {
                        pixels[rowOffset + dx] = color
                    }
                }
            }
        }
        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        bitmap.asImageBitmap()
    }
}
