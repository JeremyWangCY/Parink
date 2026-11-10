package dev.gorp.app.data.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream

/** 要解码图片的处理（只在设备上跑；画布尺寸怎么选在 [ImageFormats.characterCanvas]，可单测）。 */
object ImagePad {
    /** 角色参考图：等比缩进 [width]×[height] 的画布，居中，四周垫黑边，输出 PNG。 */
    fun pad(bytes: ByteArray, width: Int, height: Int): ByteArray {
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw ImageException("参考图解不开")
        val scale = minOf(width.toFloat() / source.width, height.toFloat() / source.height)
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        val canvas = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(canvas).apply {
            drawColor(Color.BLACK)
            val left = (width - w) / 2
            val top = (height - h) / 2
            drawBitmap(source, null, Rect(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        source.recycle()
        return ByteArrayOutputStream().use { stream ->
            canvas.compress(Bitmap.CompressFormat.PNG, 100, stream)
            canvas.recycle()
            stream.toByteArray()
        }
    }
}
