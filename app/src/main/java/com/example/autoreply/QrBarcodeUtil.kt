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
import android.provider.MediaStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.OutputStream

object QrBarcodeUtil {

    // Kiểu gọi cũ: generateQrBitmap(url, 512)
    fun generateQrBitmap(content: String, size: Int = 512): Bitmap {
        return taoQrCoLogo(null, content, size)
    }

    // Kiểu gọi mới có truyền Context để nhét logo vào giữa: generateQrBitmap(this, url, 512)
    fun generateQrBitmap(context: Context, content: String, size: Int = 512): Bitmap {
        return taoQrCoLogo(context, content, size)
    }

    private fun taoQrCoLogo(context: Context?, content: String, size: Int): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H // Chịu lỗi 30% để nhét logo giữa
        )
        val matrix = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        val qrBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        qrBitmap.setPixels(pixels, 0, width, 0, 0, width, height)

        if (context == null) return qrBitmap

        return try {
            val logo = BitmapFactory.decodeResource(context.resources, R.mipmap.logo) ?: return qrBitmap
            val ketQua = qrBitmap.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(ketQua)
            val canh = ketQua.width.toFloat()

            // Khung trắng bo góc ở giữa giống Cốc Cốc
            val coKhung = canh * 0.24f
            val coLogo = canh * 0.19f
            val tamX = canh / 2f
            val tamY = canh / 2f

            val paintNen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val khung = RectF(
                tamX - coKhung / 2f,
                tamY - coKhung / 2f,
                tamX + coKhung / 2f,
                tamY + coKhung / 2f
            )
            val boGoc = coKhung * 0.22f
            canvas.drawRoundRect(khung, boGoc, boGoc, paintNen)

            val logoThuNho = Bitmap.createScaledBitmap(logo, coLogo.toInt(), coLogo.toInt(), true)
            val dich = Rect(
                (tamX - coLogo / 2f).toInt(),
                (tamY - coLogo / 2f).toInt(),
                (tamX + coLogo / 2f).toInt(),
                (tamY + coLogo / 2f).toInt()
            )
            val paintLogo = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(logoThuNho, null, dich, paintLogo)

            ketQua
        } catch (e: Exception) {
            qrBitmap
        }
    }

    fun generateBarcodeBitmap(content: String, width: Int = 800, height: Int = 260): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2
        )
        val matrix = MultiFormatWriter().encode(content, BarcodeFormat.CODE_128, width, height, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        return bitmap
    }

    fun saveBitmapToGallery(context: Context, bitmap: Bitmap, title: String): Uri? {
        val filename = "${title}_${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AutoReply")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null

        try {
            val outStream: OutputStream? = resolver.openOutputStream(uri)
            if (outStream != null) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, outStream)
                outStream.close()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            return null
        }
    }
}