package com.blockface.app.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * 视频缩略图：按时间均分取固定张数的小图，给编辑页的裁剪时间轴铺底。
 * 取帧要解码关键帧，一张几十毫秒，所以放在 IO 线程里一张一张取、一张一张往外发，调用方收到一张就能刷一张；
 * 调用方停止收集（离开页面）之后剩下的不再取。
 * 取不到缩略图不算错误：编辑和导出都不依赖它，时间轴上留灰块。
 */
class ThumbnailLoader(private val context: Context) {

  /**
   * 逐张吐出缩略图：index 是第几张，按时间先后排；取不到的那张是 null。
   * aspectRatio 是画面转正后的宽 / 高，决定每张缩略图多宽。
   */
  fun load(uri: Uri, durationMs: Long, aspectRatio: Float): Flow<IndexedValue<Bitmap?>> = flow {
    val height = (THUMBNAIL_HEIGHT_DP * context.resources.displayMetrics.density).roundToInt()
    val width = (height * aspectRatio).roundToInt().coerceAtLeast(1)
    val retriever = MediaMetadataRetriever()
    try {
      try {
        retriever.setDataSource(context, uri)
      } catch (e: RuntimeException) {
        Log.w(TAG, "open video for thumbnails failed", e)
        return@flow
      }
      for (i in 0 until COUNT) {
        // 每张取它那一段的正中间，离哪个关键帧最近就要哪一帧
        val timeUs = ((i + 0.5) / COUNT * durationMs * 1000).toLong()
        emit(IndexedValue(i, retriever.scaledFrame(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height)))
      }
    } finally {
      retriever.release()
    }
  }.flowOn(Dispatchers.IO)

  companion object {
    /**
     * 取多少张。时间轴上的格子数由屏幕宽度决定，格子比缩略图多时相邻格子会重复用同一张，
     * 所以取得比常见屏幕宽度的格子数略多一些。
     */
    const val COUNT = 24

    /** 缩略图的高度。比时间轴的格子高一些，高密度屏上也不会糊 */
    private const val THUMBNAIL_HEIGHT_DP = 48
  }
}
