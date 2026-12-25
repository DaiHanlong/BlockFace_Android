package com.blockface.app.vision

import android.graphics.Bitmap
import com.blockface.app.model.FaceSample

/** vision 包里打日志用的 tag。同包的文件都用它，不要再各自声明顶层常量 */
internal const val TAG = "BLOCK_FACE"

/**
 * 一帧里检测到的一张脸：外接框的中心和宽高，都是竖直画面的归一化坐标；trackingId 是检测器给的跟踪 id，检测器没给时是 null。
 * 框跟着脸转：宽高是脸自己的左右、上下两条轴上的尺寸，[roll] 是脸的倾角（顺时针度数，见 [FaceSample]）。
 * [outline] 是脸的可见轮廓（见 [FaceOutline]）：ML Kit 的轮廓点在这个框的坐标里的位置；空的表示不知道脸的形状。
 */
data class DetectedFace(
  val trackingId: Int?,
  val cx: Float,
  val cy: Float,
  val w: Float,
  val h: Float,
  val roll: Float = 0f,
  val outline: List<Float> = emptyList(),
) {
  /** 这张脸在 timeMs 这一时刻的样本，也就是轨迹上的一个点 */
  fun at(timeMs: Long) = FaceSample(timeMs, cx, cy, w, h, roll, outline = outline)
}

/**
 * 人脸检测器。输入是竖直的画面（整帧），输出这张画面里的脸。
 * 检测要等模型算完，所以是挂起函数；用完必须 [close]，不然模型一直占着内存。
 */
interface FaceDetector : AutoCloseable {
  /** 检测一帧。bitmap 可以是缩小的整帧，只要还是整个画面、没有裁过 */
  suspend fun detect(bitmap: Bitmap): List<DetectedFace>

  /** 释放模型。之后不能再调用 [detect] */
  override fun close()

  companion object {
    /**
     * 送给检测器的画面宽度上限。ML Kit 要求画面里的脸至少有 100×100 像素才检测得到，720 像素宽
     * 远处的脸也够用；取帧的一方可以按这个宽度缩小，省掉传一张大图。
     */
    const val FRAME_WIDTH_PX = 720

    /**
     * 离线扫描时，连着几回把所有角度都查了也没有脸之后，每查全一次接着只查一个角度的帧数（见 [RollSearch]）。
     * 正面检不到就要把画面转 7 个角度再检，画面里没有脸的视频每帧都要白查八遍：真机上没有脸的 3.7 秒录像，
     * 每帧都（隔一帧）查全时扫描用了 17 秒，每四个采样点查全一次就够了。脸换个角度再回来，最多晚 300ms 找到，
     * 轨迹会按缺口补上。相机实时跟脸不这样省（它一直是查全、简查交替）：那边要的是脸一回来马上接上。
     */
    const val LOST_SHALLOW_RUN = 3
  }
}
