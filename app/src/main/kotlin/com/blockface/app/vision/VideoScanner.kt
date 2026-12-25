package com.blockface.app.vision

import android.content.Context
import android.net.Uri
import android.util.Log
import com.blockface.app.data.FrameSource
import com.blockface.app.data.FrameSourceException
import com.blockface.app.data.RetrieverFrameSource
import com.blockface.app.data.VideoFrame
import com.blockface.app.model.FaceTrack
import kotlin.math.max
import kotlinx.coroutines.CancellationException

/** 扫描失败的原因，调用方据此提示用户 */
enum class ScanFailure {
  /** 取不到视频的画面：视频打不开，或者这台设备上解不出它 */
  FRAMES_UNAVAILABLE,

  /** 人脸检测器出错，比如这台设备上 ML Kit 用不了 */
  DETECTOR_FAILED,
}

/** 扫描视频里的脸失败。[failure] 是原因 */
class ScanFailedException(val failure: ScanFailure, cause: Throwable) : Exception("face scan failed: $failure", cause)

/**
 * 扫描一遍视频，找出里面每张脸的轨迹：取帧 → 人脸检测 → 归轨迹 → 后处理。
 * 取帧和检测都在后台线程。协程被取消就停下来；检测器在 [FaceDetector.close] 之前一定被关掉，正常结束、出错、取消都一样。
 *
 * @param byIndex 取帧先不先试按帧序号取（见 [RetrieverFrameSource]）。传 false 就只用按时间点取，真机上量两种取法各要多久时用
 */
class VideoScanner(context: Context, byIndex: Boolean = true) {

  private val frameSource: FrameSource = RetrieverFrameSource(context, byIndex)

  /**
   * 扫描。返回人脸轨迹，按出现的先后从 1 开始编号；视频里没有检测到脸时是空列表。
   *
   * @param durationMs 原视频的时长，必须大于 0
   * @param aspectRatio 竖直画面的宽 / 高
   * @param onProgress 进度 0 到 100，在后台线程回调，里面要自己切回主线程才能动界面
   * @throws ScanFailedException 取不到帧，或者人脸检测器出错
   */
  suspend fun scan(
    uri: Uri,
    durationMs: Long,
    aspectRatio: Float,
    onProgress: (Int) -> Unit,
  ): List<FaceTrack> {
    val tracker = FaceTracker()
    var frames = 0
    var framesWithFaces = 0
    val startedMs = System.currentTimeMillis()
    val detector = newDetector()
    val detectorInitMs = System.currentTimeMillis() - startedMs
    var firstDetectMs = 0L
    // 最近一次检测到脸是哪一刻，-1 表示还没检测到过。用来量「中间最长连续多少毫秒一帧脸都没有」
    var lastFaceMs = -1L
    var maxNoFaceMs = 0L
    val rawTracks =
      try {
        frameSource.forEachFrame(uri, durationMs, aspectRatio, FaceDetector.FRAME_WIDTH_PX) { frame ->
          val detectStartedMs = System.currentTimeMillis()
          val faces = detect(detector, frame)
          if (frames == 0) firstDetectMs = System.currentTimeMillis() - detectStartedMs
          frames++
          if (faces.isEmpty()) {
            // 只算「检测到过之后」的空档：片头的空镜不算漏
            if (lastFaceMs >= 0) maxNoFaceMs = max(maxNoFaceMs, frame.timeMs - lastFaceMs)
          } else {
            framesWithFaces++
            lastFaceMs = frame.timeMs
          }
          tracker.update(frame.timeMs, faces)
          onProgress((frame.timeMs * 100 / durationMs).toInt())
        }
        tracker.finish()
      } catch (e: FrameSourceException) {
        throw ScanFailedException(ScanFailure.FRAMES_UNAVAILABLE, e)
      } finally {
        detector.close()
      }
    var stats: TrackPolisher.Stats? = null
    val tracks = TrackPolisher.polish(rawTracks) { stats = it }
    // 真机上量扫描速度看 elapsed ÷ frames：每个检测间隔「取帧 + 检测」花的时间。firstDetectMs 是第一帧光检测就花了多久：
    // 后面的帧是稳态，第一帧可能还带着检测器初始化（推断）。
    // 漏帧的时候看后面几项，能看出是哪一种：
    // - framesWithFaces 比 frames 小得多、bridged 又多又长：检测器漏检得多。缺口里的位置是按两头估的，框已经放大过；
    // - maxNoFaceMs 大：中间有一长段一帧脸都没检测到；
    // - droppedShort 大：去误检的时候丢了东西（只丢又短又挨不着别的脸的）；
    // - maxUncoveredMs 大：有一段时间里一条轨迹都没有，要么前后两段隔了 5 秒以上，要么整段都没检测到。
    val s = stats!!
    Log.i(
      TAG,
      "face scan done: tracks=${tracks.size}, frames=$frames, framesWithFaces=$framesWithFaces, " +
        "detectorInitMs=$detectorInitMs, firstDetectMs=$firstDetectMs, bridged=${s.bridgedGaps}, bridgedMs=${s.bridgedMs}, " +
        "maxBridgedMs=${s.maxBridgedMs}, droppedShort=${s.droppedShort}, maxNoFaceMs=$maxNoFaceMs, " +
        "maxUncoveredMs=${s.maxUncoveredMs}, elapsed=${System.currentTimeMillis() - startedMs}ms",
    )
    return tracks
  }

  /** 检测器起不来也算检测失败，不让原始异常直接甩给调用方 */
  private fun newDetector(): FaceDetector =
    try {
      MlKitFaceDetector()
    } catch (e: Exception) {
      Log.w(TAG, "create face detector failed", e)
      throw ScanFailedException(ScanFailure.DETECTOR_FAILED, e)
    }

  /** 检测一帧。检测器出错换成带原因的异常；协程被取消照常往上抛 */
  private suspend fun detect(detector: FaceDetector, frame: VideoFrame): List<DetectedFace> =
    try {
      detector.detect(frame.bitmap)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "detect faces failed", e)
      throw ScanFailedException(ScanFailure.DETECTOR_FAILED, e)
    }
}
