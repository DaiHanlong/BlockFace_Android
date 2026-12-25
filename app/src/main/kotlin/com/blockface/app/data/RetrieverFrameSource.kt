package com.blockface.app.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.blockface.app.model.FaceTrack
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 用 MediaMetadataRetriever 取帧。有两种取法：
 * - 按帧序号（API 28 起）：一小批一小批地顺序取，一批里只定位一次关键帧。取出来的是整帧的大图，缩小交给检测器；
 * - 按时间点：每隔一个检测间隔取一帧，取的时候就缩到不超过 maxWidthPx 宽。
 *
 * 先试按帧序号取。它一帧都给不出来（系统太早、读不到总帧数、画面太大一批放不下、第一批就是空的）时，
 * 整个换成按时间点取。两种取法哪个在这台手机上更快没有实测过，真机上要量：
 * [byIndex] 传 false 就只用按时间点取，这样两种取法可以各量一遍。
 *
 * @param byIndex 先试不试按帧序号取
 */
class RetrieverFrameSource(private val context: Context, private val byIndex: Boolean = true) : FrameSource {

  override suspend fun forEachFrame(
    uri: Uri,
    durationMs: Long,
    aspectRatio: Float,
    maxWidthPx: Int,
    onFrame: suspend (VideoFrame) -> Unit,
  ) {
    require(durationMs > 0) { "durationMs must be positive: $durationMs" }
    withContext(Dispatchers.IO) {
      val retriever = MediaMetadataRetriever()
      try {
        try {
          retriever.setDataSource(context, uri)
        } catch (e: RuntimeException) {
          throw FrameSourceException("open video failed", e)
        }
        val indexed =
          byIndex &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            framesByIndex(retriever, durationMs, onFrame) > 0
        if (!indexed && framesAtTimes(retriever, durationMs, aspectRatio, maxWidthPx, onFrame) == 0) {
          throw FrameSourceException("no frame decoded")
        }
      } finally {
        retriever.release()
      }
    }
  }

  /**
   * 按帧序号取：每隔 stride 帧取一帧，一小批一小批地取。返回取到了多少帧，0 表示这种方式用不了。
   * 一批取几个检测间隔是有取舍的：批大一点，定位关键帧和解到批首的功夫就摊得薄一点；
   * 但一批里的帧是一起解出来的，1080p 一张就有 8.3 MB，所以要守住 [MAX_BATCH_BYTES]。
   */
  @RequiresApi(Build.VERSION_CODES.P)
  private suspend fun framesByIndex(
    retriever: MediaMetadataRetriever,
    durationMs: Long,
    onFrame: suspend (VideoFrame) -> Unit,
  ): Int {
    val count = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT) ?: 0
    // 每个检测间隔是多少帧
    val stride = max(1, (count * FaceTrack.SAMPLE_INTERVAL_MS.toDouble() / durationMs).roundToInt())
    val width = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: 0
    val height = retriever.intMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: 0
    // 不知道画面多大就当它放不下：这种情况交给按时间点取，那条路取的是小图
    val frameBytes = if (width > 0 && height > 0) width.toLong() * height * 4 else Long.MAX_VALUE
    val batch = (MAX_BATCH_BYTES / frameBytes / stride).toInt() * stride
    if (count <= 0 || batch <= 0) return 0

    var index = 0
    var delivered = 0
    var emptyBatches = 0
    while (index < count && emptyBatches < MAX_EMPTY_BATCHES) {
      currentCoroutineContext().ensureActive()
      val size = minOf(batch, count - index)
      // 这个 API 取帧失败时不抛异常，只是给回来的帧比要的少，甚至一个都不给；个别机型会直接抛异常，也当成没取到
      val bitmaps =
        try {
          retriever.getFramesAtIndex(index, size)
        } catch (e: RuntimeException) {
          Log.w(TAG, "getFramesAtIndex($index, $size) failed", e)
          emptyList()
        }
      emptyBatches = if (bitmaps.isEmpty()) emptyBatches + 1 else 0
      try {
        for (i in bitmaps.indices) {
          if ((index + i) % stride == 0) {
            onFrame(VideoFrame((index + i) * durationMs / count, bitmaps[i]))
            delivered++
          }
        }
      } finally {
        bitmaps.forEach { it.recycle() }
      }
      index += size
    }
    Log.i(TAG, "frames by index: delivered=$delivered, stride=$stride, batch=$batch, stoppedAt=$index of $count")
    return delivered
  }

  /** 按时间点取：每个检测间隔取一帧，取的时候就缩好。返回取到了多少帧 */
  private suspend fun framesAtTimes(
    retriever: MediaMetadataRetriever,
    durationMs: Long,
    aspectRatio: Float,
    maxWidthPx: Int,
    onFrame: suspend (VideoFrame) -> Unit,
  ): Int {
    // 比 maxWidthPx 还窄的画面不放大。竖直画面的宽度不知道（可能带旋转），拿编码尺寸的短边当它的上限
    val shortSide =
      listOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        .mapNotNull { retriever.intMetadata(it) }
        .minOrNull() ?: maxWidthPx
    val width = minOf(maxWidthPx, shortSide)
    val height = (width / aspectRatio.coerceAtLeast(0.01f)).roundToInt().coerceAtLeast(1)
    var delivered = 0
    var timeMs = 0L
    while (timeMs < durationMs) {
      currentCoroutineContext().ensureActive()
      // 用 OPTION_CLOSEST 取正好这个时刻的帧（从关键帧往后解），不用 OPTION_CLOSEST_SYNC：关键帧隔得太远，跟不上脸的移动
      val bitmap = retriever.scaledFrame(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
      if (bitmap != null) {
        try {
          onFrame(VideoFrame(timeMs, bitmap))
          delivered++
        } finally {
          bitmap.recycle()
        }
      }
      timeMs += FaceTrack.SAMPLE_INTERVAL_MS
    }
    Log.i(TAG, "frames by time: delivered=$delivered, size=${width}x$height")
    return delivered
  }

  private companion object {
    /** 按帧序号取时一批最多占多少内存 */
    const val MAX_BATCH_BYTES = 64L shl 20

    /** 连续这么多批一帧都取不到，就不再往下取 */
    const val MAX_EMPTY_BATCHES = 3

    fun MediaMetadataRetriever.intMetadata(key: Int): Int? = extractMetadata(key)?.toIntOrNull()
  }
}

/**
 * 取 timeUs 附近的一帧（怎么找由 option 决定），缩到 width × height；取不到返回 null。
 * API 27 起让系统在取帧的时候就缩好；API 26 只能先解整帧再自己缩，宽度按帧自己的宽高比算，免得被拉扁。
 */
internal fun MediaMetadataRetriever.scaledFrame(timeUs: Long, option: Int, width: Int, height: Int): Bitmap? {
  return try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      getScaledFrameAtTime(timeUs, option, width, height)
    } else {
      val frame = getFrameAtTime(timeUs, option) ?: return null
      val scaledWidth = (frame.width.toLong() * height / frame.height).toInt().coerceAtLeast(1)
      val scaled = Bitmap.createScaledBitmap(frame, scaledWidth, height, true)
      if (scaled !== frame) frame.recycle()
      scaled
    }
  } catch (e: RuntimeException) {
    Log.w(TAG, "read frame failed", e)
    null
  }
}
