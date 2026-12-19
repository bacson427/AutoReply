package com.example.autoreply

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.oned.Code128Writer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.OutputStream

object QrBarcodeUtil {

    /**
     * Giữ lại hàm cũ để không vỡ chỗ gọi nào khác (không có logo)
     */
    fun generateQrBitmap(content: String, size: Int): Bitmap {
        return generateQrBitmap(null, content, size)
    }

    /**
     * Tạo QR có nhét logo ở giữa (nếu context != null)
     */
    fun generateQrBitmap(context: Context?, content: String, size: Int = 512): Bitmap {
        val hints = hashMapOf<EncodeHintType, Any>().apply {
            put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H) // Chịu lỗi 30% cho logo giữa
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
            put(EncodeHintType.MARGIN, 1)
        }

        val bitMatrix: BitMatrix = QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            size,
            size,
            hints
        )

        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val offset = y * size
            for (x in 0 until size) {
                pixels[offset + x] = if (bitMatrix[x, y]) Color.BLACK else Color.WHITE
            }
        }

        var qrBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        qrBitmap.setPixels(pixels, 0, size, 0, 0, size, size)

        // Nhét logo vào giữa nếu có context
        if (context != null) {
            qrBitmap = addCenterLogo(context, qrBitmap, R.mipmap.logo)
        }

        return qrBitmap
    }

    /**
     * Vẽ logo ở giữa QR kèm nền trắng bo tròn giống Cốc Cốc
     */
    private fun addCenterLogo(context: Context, qrBitmap: Bitmap, logoResId: Int): Bitmap {
        return try {
            val logoRaw = BitmapFactory.decodeResource(context.resources, logoResId) ?: return qrBitmap
            val result = qrBitmap.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(result)
            val qrSize = result.width.toFloat()

            // Kích thước badge trắng + logo (~22% cạnh QR)
            val badgeSize = qrSize * 0.24f
            val logoSize = qrSize * 0.19f
            val centerX = qrSize / 2f
            val centerY = qrSize / 2f

            // 1. Vẽ nền trắng bo tròn phía sau logo để tách các ô QR
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(4f, 0f, 0f, 0x33000000)
            }
            val badgeRect = RectF(
                centerX - badgeSize / 2f,
                centerY - badgeSize / 2f,
                centerX + badgeSize / 2f,
                centerY + badgeSize / 2f
            )
            val radius = badgeSize * 0.22f
            canvas.drawRoundRect(badgeRect, radius, radius, bgPaint)

            // 2. Scale logo vừa khít giữa badge
            val logoBitmap = Bitmap.createScaledBitmap(
                logoRaw,
                logoSize.toInt(),
                logoSize.toInt(),
                true
            )

            val destRect = Rect(
                (centerX - logoSize / 2f).toInt(),
                (centerY - logoSize / 2f).toInt(),
                (centerX + logoSize / 2f).toInt(),
                (centerY + logoSize / 2f).toInt()
            )

            val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(logoBitmap, null, destRect, logoPaint)

            result
        } catch (e: Exception) {
            qrBitmap
        }
    }

    /**
     * Tạo mã vạch Code 128
     */
    fun generateBarcodeBitmap(content: String, width: Int = 800, height: Int = 260): Bitmap {
        val writer = Code128Writer()
        val bitMatrix = writer.encode(content, BarcodeFormat.CODE_128, width, height)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (x in 0 until width) {
            for (y in 0 until height) {
                bmp.setPixel(x, y, if (bitMatrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }

    /**
     * Lưu bitmap vào Thư viện ảnh (tương thích Android 10+ / API 29+)
     */
    fun saveBitmapToGallery(context: Context, bitmap: Bitmap, fileName: String): Uri? {
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$fileName.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AutoReply")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out: OutputStream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}