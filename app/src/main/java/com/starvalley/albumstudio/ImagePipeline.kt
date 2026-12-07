package com.starvalley.albumstudio

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * 生成游戏相册需要的三张 RGBA 载荷（尺寸与游戏 Vulkan 回读一致，并做上下翻转）。
 */
object ImagePipeline {

    enum class FitMode { BLUR_EDGE, COVER_FILL }

    data class Size(val w: Int, val h: Int)

    val CACHE = Size(1639, 703)
    val UP = Size(1636, 700)
    val TN = Size(256, 108)

    fun decode(resolver: ContentResolver, uri: Uri, maxSide: Int = 4096): Bitmap? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (maxOf(opts.outWidth, opts.outHeight) / sample > maxSide) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        }.getOrNull()
    }

    /** 渲染到目标尺寸：blur=完整保留+模糊补边；cover=居中裁满。 */
    fun render(src: Bitmap, target: Size, mode: FitMode): Bitmap {
        val out = Bitmap.createBitmap(target.w, target.h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (mode == FitMode.COVER_FILL) {
            drawCover(canvas, src, target)
        } else {
            drawBlurBackground(canvas, src, target)
            drawContain(canvas, src, target)
        }
        return out
    }

    private fun drawBlurBackground(canvas: Canvas, src: Bitmap, target: Size) {
        // 先画模糊覆盖背景：缩小再放大，快速模拟高斯模糊
        val smallW = (target.w / 16).coerceAtLeast(8)
        val smallH = (target.h / 16).coerceAtLeast(8)
        val small = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888)
        drawCover(Canvas(small), src, Size(smallW, smallH))
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 255 }
        val dst = Rect(0, 0, target.w, target.h)
        canvas.drawBitmap(small, Rect(0, 0, small.width, small.height), dst, paint)
        // 再叠一层半透明白/黑，让前景更突出
        canvas.drawColor(0x33000000)
        small.recycle()
    }

    private fun drawContain(canvas: Canvas, src: Bitmap, target: Size) {
        val scale = minOf(target.w.toFloat() / src.width, target.h.toFloat() / src.height)
        val w = (src.width * scale).toInt()
        val h = (src.height * scale).toInt()
        val left = (target.w - w) / 2f
        val top = (target.h - h) / 2f
        val dst = RectF(left, top, left + w, top + h)
        canvas.drawBitmap(src, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
    }

    private fun drawCover(canvas: Canvas, src: Bitmap, target: Size) {
        val scale = maxOf(target.w.toFloat() / src.width, target.h.toFloat() / src.height)
        val w = (src.width * scale).toInt()
        val h = (src.height * scale).toInt()
        val left = (target.w - w) / 2f
        val top = (target.h - h) / 2f
        canvas.drawBitmap(src, null, RectF(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    /** 输出"上下翻转"的 RGBA，抵消 Vulkan 回读的方向。 */
    fun toFlippedRgba(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        val out = ByteArray(w * h * 4)
        var p = 0
        for (y in h - 1 downTo 0) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val c = row[x]
                out[p++] = (c shr 16).toByte() // R
                out[p++] = (c shr 8).toByte()  // G
                out[p++] = c.toByte()          // B
                out[p++] = (c ushr 24).toByte() // A
            }
        }
        return out
    }

    /** 生成三张载荷，返回 名称 -> 文件。 */
    fun buildPayloads(src: Bitmap, mode: FitMode, dir: File): Map<String, File> {
        dir.mkdirs()
        val jobs = listOf(
            "img_cache" to CACHE,
            "img_up" to UP,
            "img_tn" to TN,
        )
        val result = mutableMapOf<String, File>()
        for ((name, size) in jobs) {
            val rendered = render(src, size, mode)
            val bytes = toFlippedRgba(rendered)
            val f = File(dir, "$name.rgba")
            FileOutputStream(f).use { it.write(bytes) }
            result[name] = f
            rendered.recycle()
        }
        return result
    }



    /**
     * 生成运行时缩放的母图（RGBA，未翻转，最长边 <=1280）。
     * 不同机型的 Vulkan 回读尺寸不同，注入脚本会用这张母图按实际尺寸缩放。
     * 返回 "宽 高 模式" 元信息。
     */
    fun buildMaster(src: Bitmap, mode: FitMode, dir: File): String {
        dir.mkdirs()
        val maxSide = 1280
        val scale = minOf(1f, maxSide.toFloat() / maxOf(src.width, src.height))
        val w = (src.width * scale).toInt().coerceAtLeast(2)
        val h = (src.height * scale).toInt().coerceAtLeast(2)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        val out = ByteArray(w * h * 4)
        val row = IntArray(w)
        var p = 0
        for (y in 0 until h) {
            scaled.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val c = row[x]
                out[p++] = (c shr 16).toByte() // R
                out[p++] = (c shr 8).toByte()  // G
                out[p++] = c.toByte()          // B
                out[p++] = (c ushr 24).toByte() // A
            }
        }
        File(dir, "master.rgba").writeBytes(out)
        if (scaled !== src) scaled.recycle()
        return "$w $h ${if (mode == FitMode.COVER_FILL) "cover" else "blur"}"
    }

    fun previewBitmap(src: Bitmap, mode: FitMode): Bitmap = render(src, CACHE, mode)

    fun encodePng(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { bos ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bos)
        bos.toByteArray()
    }
}
