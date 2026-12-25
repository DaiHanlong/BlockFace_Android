package com.blockface.app.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.blockface.app.geometry.FrameTransform

/**
 * 相机分析帧的位图换算：把 ImageProxy 解出来的传感器方向整帧，按 rotationDegrees 顺时针转正成
 * 一张完整画面（不裁切；裁切交给 AnalysisMapping.toViewport）。
 *
 * 矩阵和 FrameTransform.toUpright 对整张缓冲区的映射是同一个（单测在 AnalysisMappingTest 里核对过四个角度）。
 * 实时跟脸统一喂 Bitmap 给 ML Kit，不走 InputImage.fromMediaImage（见 MlKitFaceDetector.detectBlocking 的说明）。
 */
object LiveFaceBitmap {

  /** 转正整帧；[source] 不会被回收，调用方自己回收。 */
  fun upright(source: Bitmap, rotationDegrees: Int): Bitmap {
    val width = source.width
    val height = source.height
    val rotation = FrameTransform.normalize(rotationDegrees)
    val (outWidth, outHeight) = FrameTransform.uprightSize(width, height, rotation)
    val out = createBitmap(outWidth, outHeight)
    val matrix = Matrix()
    when (rotation) {
      // Android Matrix 的九个数按行是 [scaleX, skewX, transX, skewY, scaleY, transY, 0, 0, 1]
      90 ->
        matrix.setValues(
          floatArrayOf(0f, -1f, height.toFloat(), 1f, 0f, 0f, 0f, 0f, 1f)
        )
      180 ->
        matrix.setValues(
          floatArrayOf(-1f, 0f, width.toFloat(), 0f, -1f, height.toFloat(), 0f, 0f, 1f)
        )
      270 ->
        matrix.setValues(
          floatArrayOf(0f, 1f, 0f, -1f, 0f, width.toFloat(), 0f, 0f, 1f)
        )
      else -> matrix.setValues(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
    }
    val canvas = Canvas(out)
    canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
    return out
  }
}
