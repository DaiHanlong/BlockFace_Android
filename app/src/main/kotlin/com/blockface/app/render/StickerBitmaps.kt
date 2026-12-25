package com.blockface.app.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 贴纸位图缓存：按 imagePath 解码并缓存，编辑页、相机、导出三个宿主共用。
 * 内置矢量图提前栅格化成固定位图，之后和自定义图片走同一条解码、绘制路径。
 * 解码一律在 IO 线程做，调用方拿到位图后自己决定什么时候重画。
 */
class StickerBitmaps(context: Context) {

  private val context = context.applicationContext

  // 按占用 KB 计量，预算取应用堆的 1/16。缓存只负责复用；正在画面上用的位图由使用方自己持有，
  // 这样缓存淘汰再也不会把画面上的贴纸挤掉
  private val cache =
    object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 16).toInt()) {
      override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

  /** 取贴纸位图：命中缓存直接返回，否则在 IO 线程解码后放进缓存。解码不了返回 null。 */
  suspend fun load(imagePath: String): Bitmap? = withContext(Dispatchers.IO) {
    cache.get(imagePath) ?: decode(imagePath)?.also { cache.put(imagePath, it) }
  }

  /** "res:名字" 是内置矢量图，其余是 filesDir/stickers 下的文件 */
  private fun decode(imagePath: String): Bitmap? =
    if (imagePath.startsWith(RES_PREFIX)) rasterize(imagePath.removePrefix(RES_PREFIX))
    else BitmapFactory.decodeFile(File(context.filesDir, "$DIR_NAME/$imagePath").path)

  /** 把内置矢量图栅格化成位图，长边固定 MAX_LONG_SIDE 像素：放大到比画面还宽时也够清楚 */
  private fun rasterize(name: String): Bitmap? {
    val resId = context.resources.getIdentifier(name, "drawable", context.packageName)
    if (resId == 0) return null
    val drawable = context.getDrawable(resId) ?: return null
    val w = drawable.intrinsicWidth
    val h = drawable.intrinsicHeight
    if (w <= 0 || h <= 0) return null
    val scale = MAX_LONG_SIDE.toFloat() / max(w, h)
    val bitmap = Bitmap.createBitmap((w * scale).roundToInt(), (h * scale).roundToInt(), Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, bitmap.width, bitmap.height)
    drawable.draw(Canvas(bitmap))
    return bitmap
  }

  companion object {
    /** 内置贴纸的 imagePath 前缀，例如 res:sticker_smile */
    const val RES_PREFIX = "res:"
    /** 自定义贴纸的存放目录（filesDir 下），布局里只记文件名 */
    const val DIR_NAME = "stickers"
    /** 位图长边的上限：限制内存占用，也保证导出时叠加层不超过这个尺寸 */
    const val MAX_LONG_SIDE = 1024
  }
}
