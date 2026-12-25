package com.blockface.app.data

import android.graphics.Bitmap
import android.net.Uri

/** 取不到帧：视频打不开，或者这台设备上解不出它的画面 */
class FrameSourceException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 取出来的一帧画面。bitmap 是转正后的竖直画面，只在交给 onFrame 的那段时间里有效 */
class VideoFrame(val timeMs: Long, val bitmap: Bitmap)

/**
 * 给扫描人脸用的视频取帧：按时间先后，每隔一个检测间隔取一帧（每秒 10 帧）。
 * 实现要能被取消：取帧是阻塞的，取消在两帧之间生效。
 */
interface FrameSource {
  /**
   * 按时间先后逐帧调用 onFrame。onFrame 返回之前不会取下一帧，返回之后这一帧的位图就被回收。
   *
   * @param durationMs 原视频的时长，必须大于 0
   * @param aspectRatio 竖直画面的宽 / 高，用来算缩小后的尺寸
   * @param maxWidthPx 希望的画面宽度上限。帧太宽时是在取帧的这一步缩小，还是留给检测器去缩，由实现决定
   * @throws FrameSourceException 视频打不开，或者一帧都取不到
   */
  suspend fun forEachFrame(
    uri: Uri,
    durationMs: Long,
    aspectRatio: Float,
    maxWidthPx: Int,
    onFrame: suspend (VideoFrame) -> Unit,
  )
}
