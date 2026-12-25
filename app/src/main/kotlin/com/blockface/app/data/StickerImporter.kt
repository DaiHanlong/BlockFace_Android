package com.blockface.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.blockface.app.render.StickerBitmaps
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 把相册里选中的图片变成自定义贴纸文件：长边缩到 1024 以内、按 EXIF 转正、存成 PNG 放进私有目录。
 * 复制进私有目录后，布局只记文件名，不再依赖相册那边的 URI 授权。
 * 解码和写文件都耗时，调用方放在 IO 线程调用。
 */
class StickerImporter(private val context: Context) {

  /** 导入成功返回图片在贴纸目录里的文件名；图片解不开或写入失败返回 null */
  fun import(uri: Uri): String? {
    val bitmap =
      try {
        decodeUpright(uri)
      } catch (e: IOException) {
        Log.w(TAG, "decode sticker failed", e)
        null
      }
        ?: return null
    val name = "${UUID.randomUUID()}.png"
    val file = File(File(context.filesDir, StickerBitmaps.DIR_NAME), name)
    val written =
      try {
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
      } catch (e: IOException) {
        Log.w(TAG, "write sticker failed", e)
        false
      }
    bitmap.recycle()
    // 没写完整就不留半截文件
    if (!written) file.delete()
    return if (written) name else null
  }

  /**
   * 解码并按 EXIF 方向转正。先用 inJustDecodeBounds 读尺寸算出采样率，
   * 几千万像素的照片也不会整个解进内存。
   */
  private fun decodeUpright(uri: Uri): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    // 这一步只读文件头，返回值恒为 null，所以不能拿返回值判断成败
    openStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= StickerBitmaps.MAX_LONG_SIDE) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    // 采样率只能是 2 的整数次方，解出来的长边在 1024 到 2048 之间，还要再精确缩一次
    val decoded = openStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    val upright = applyExif(decoded, readOrientation(uri))
    val longSide = max(upright.width, upright.height)
    if (longSide <= StickerBitmaps.MAX_LONG_SIDE) return upright
    val scale = StickerBitmaps.MAX_LONG_SIDE.toFloat() / longSide
    val scaled =
      Bitmap.createScaledBitmap(
        upright,
        (upright.width * scale).roundToInt(),
        (upright.height * scale).roundToInt(),
        true,
      )
    if (scaled !== upright) upright.recycle()
    return scaled
  }

  /** 读 EXIF 方向。读不到（没有 EXIF、格式不支持、文件损坏）就当不用转 */
  private fun readOrientation(uri: Uri): Int =
    try {
      openStream(uri)?.use {
        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
      }
    } catch (e: IOException) {
      null
    }
      ?: ExifInterface.ORIENTATION_NORMAL

  /** 按 EXIF 方向把图片转正；不需要转时返回原图 */
  private fun applyExif(source: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
      ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
      ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
      ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
      // 5、7 是「旋转 + 镜像」的组合
      ExifInterface.ORIENTATION_TRANSPOSE -> {
        matrix.postRotate(90f)
        matrix.postScale(-1f, 1f)
      }
      ExifInterface.ORIENTATION_TRANSVERSE -> {
        matrix.postRotate(270f)
        matrix.postScale(-1f, 1f)
      }
      else -> return source
    }
    val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    if (rotated !== source) source.recycle()
    return rotated
  }

  private fun openStream(uri: Uri) = context.contentResolver.openInputStream(uri)
}
