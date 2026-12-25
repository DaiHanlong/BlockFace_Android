package com.blockface.app.geometry

import android.graphics.Canvas
import kotlin.math.cos
import kotlin.math.sin

/**
 * 相机帧的坐标换算：把帧的 cropRect 区域映射成「竖直画面坐标」。
 * 相机的 OverlayEffect 拿到的帧是传感器方向的，可见范围是 frame.cropRect（cropRect 之外画的用户看不到）。
 * 贴纸在成片里的位置要和预览里一致，就要以 cropRect 转正之后的宽高作为画面尺寸。
 * 除了 applyToCanvas，全部是纯 Kotlin，四个旋转角度都能单测。
 */
object FrameTransform {

  /**
   * 旋转符号：画布要转的角度 = ROTATION_SIGN × frame.rotationDegrees。
   * Frame.getRotationDegrees() 的文档说这是「让这一帧转正需要顺时针转的角度」，按这个推导画布要反过来转，所以是 -1。
   * 这个方向没有在真机上验证过：成片里画面是正的、贴纸却是横的，就把它改成 1。
   */
  const val ROTATION_SIGN = -1

  /** 把任意角度归到 0 / 90 / 180 / 270 */
  fun normalize(rotationDegrees: Int): Int = ((Math.round(rotationDegrees / 90f) * 90) % 360 + 360) % 360

  /** cropRect 转正之后的画面宽高：旋转 90 或 270 时宽高互换 */
  fun uprightSize(cropWidth: Int, cropHeight: Int, rotationDegrees: Int): Pair<Int, Int> {
    val rotation = normalize(rotationDegrees)
    return if (rotation == 90 || rotation == 270) cropHeight to cropWidth else cropWidth to cropHeight
  }

  /**
   * 竖直画面坐标 → 帧缓冲区坐标。cropLeft、cropTop 是 cropRect 在帧里的左上角，
   * cropRect 不在帧原点时也以它为基准（校准点 D）。
   */
  fun toBuffer(
    x: Float,
    y: Float,
    cropLeft: Int,
    cropTop: Int,
    cropWidth: Int,
    cropHeight: Int,
    rotationDegrees: Int,
  ): Pair<Float, Float> {
    val (cropX, cropY) =
      when (normalize(rotationDegrees)) {
        90 -> y to cropHeight - x
        180 -> cropWidth - x to cropHeight - y
        270 -> cropWidth - y to x
        else -> x to y
      }
    return cropLeft + cropX to cropTop + cropY
  }

  /** 帧缓冲区坐标 → 竖直画面坐标（toBuffer 的逆） */
  fun toUpright(
    bufferX: Float,
    bufferY: Float,
    cropLeft: Int,
    cropTop: Int,
    cropWidth: Int,
    cropHeight: Int,
    rotationDegrees: Int,
  ): Pair<Float, Float> {
    val cropX = bufferX - cropLeft
    val cropY = bufferY - cropTop
    return when (normalize(rotationDegrees)) {
      90 -> cropHeight - cropY to cropX
      180 -> cropWidth - cropX to cropHeight - cropY
      270 -> cropY to cropWidth - cropX
      else -> cropX to cropY
    }
  }

  /** 画布变换的三步：translate(cx, cy) → rotate(degrees) → translate(tx, ty)，之后可以直接用竖直画面坐标作画 */
  class CanvasOps(val cx: Float, val cy: Float, val degrees: Float, val tx: Float, val ty: Float)

  fun canvasOps(cropLeft: Int, cropTop: Int, cropWidth: Int, cropHeight: Int, rotationDegrees: Int): CanvasOps {
    val rotation = normalize(rotationDegrees)
    val (uprightWidth, uprightHeight) = uprightSize(cropWidth, cropHeight, rotation)
    return CanvasOps(
      cx = cropLeft + cropWidth / 2f,
      cy = cropTop + cropHeight / 2f,
      degrees = ROTATION_SIGN * rotation.toFloat(),
      tx = -uprightWidth / 2f,
      ty = -uprightHeight / 2f,
    )
  }

  /** 按画布语义把三步变换作用到一个点上。单测用它确认「画布这条路径」和 toBuffer 是同一个映射 */
  fun applyCanvasOps(ops: CanvasOps, x: Float, y: Float): Pair<Float, Float> {
    // 后调用的变换先作用在点上：先 translate(tx, ty)，再 rotate（顺时针，画面 y 轴向下），最后 translate(cx, cy)
    val px = x + ops.tx
    val py = y + ops.ty
    val radians = Math.toRadians(ops.degrees.toDouble())
    val cos = cos(radians)
    val sin = sin(radians)
    return (ops.cx + px * cos - py * sin).toFloat() to (ops.cy + px * sin + py * cos).toFloat()
  }

  /** 把竖直画面坐标系装进画布：之后按竖直画面坐标画的，都会落到帧的 cropRect 里。调用方负责 save / restore */
  fun applyToCanvas(
    canvas: Canvas,
    cropLeft: Int,
    cropTop: Int,
    cropWidth: Int,
    cropHeight: Int,
    rotationDegrees: Int,
  ) {
    val ops = canvasOps(cropLeft, cropTop, cropWidth, cropHeight, rotationDegrees)
    canvas.translate(ops.cx, ops.cy)
    canvas.rotate(ops.degrees)
    canvas.translate(ops.tx, ops.ty)
  }
}
