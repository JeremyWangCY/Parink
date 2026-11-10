package dev.gorp.app.data.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream

/** 要解码图片的处理（只在设备上跑，纯函数部分在 [ImageFormats]）：角色参考垫边、OpenAI 蒙版换成透明通道。 */
object ImagePad {
    /** 等比缩进 [width]×[height] 的画布，居中，四周垫黑边，输出 PNG。 */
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
        return png(canvas)
    }

    /** GoRP 的蒙版是「白色重画」；OpenAI 的编辑接口要「透明处重画」，按亮度换成透明通道，尺寸对齐原图。 */
    fun openAiMask(mask: ByteArray, width: Int, height: Int): ByteArray {
        val source = BitmapFactory.decodeByteArray(mask, 0, mask.size) ?: throw ImageException("蒙版解不开")
        val scaled = if (source.width == width && source.height == height) source else Bitmap.createScaledBitmap(source, width, height, true)
        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        for (i in pixels.indices) {
            val c = pixels[i]
            val light = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            pixels[i] = if (light > 127) Color.TRANSPARENT else Color.BLACK
        }
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, width, 0, 0, width, height)
        if (scaled !== source) scaled.recycle()
        source.recycle()
        return png(out)
    }

    private fun png(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { stream ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        stream.toByteArray()
    }
}
