package com.blockface.app.geometry

import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Test

class AnalysisMappingTest {

  private val bufferWidth = 640
  private val bufferHeight = 480

  // 探针在这台手机上的实际值：分析 640×480，crop 640×288，旋转 90°
  @Test
  fun probeGeometry_mapsFullFrameCenterToViewportCenter() {
    val box =
      AnalysisMapping.toViewport(
        cx = 0.5f,
        cy = 0.5f,
        w = 0.2f,
        h = 0.2f,
        roll = 30f,
        bufferWidth = 640,
        bufferHeight = 480,
        cropLeft = 0,
        cropTop = 96,
        cropWidth = 640,
        cropHeight = 288,
        rotationDegrees = 90,
      )
    // 转正后整张 480×640，crop 在 x=96..384，宽 288、高 640
    assertEquals(0.5f, box.cx, 1e-5f)
    assertEquals(0.5f, box.cy, 1e-5f)
    assertEquals(96f / 288f, box.w, 1e-5f)
    assertEquals(0.2f, box.h, 1e-5f)
    // 这里只平移、等比缩放，不转画面：脸的倾角原样带过去
    assertEquals(30f, box.roll, 0f)
    // 整张画面左侧、落在裁切线外的一张脸
    val outside =
      AnalysisMapping.toViewport(
        cx = 0.25f,
        cy = 0.25f,
        w = 0.2f,
        h = 0.2f,
        roll = 0f,
        bufferWidth = 640,
        bufferHeight = 480,
        cropLeft = 0,
        cropTop = 96,
        cropWidth = 640,
        cropHeight = 288,
        rotationDegrees = 90,
      )
    assertEquals((0.25f * 480 - 96) / 288f, outside.cx, 1e-5f)
    assertEquals(0.25f, outside.cy, 1e-5f)
  }

  @Test
  fun cropRect_mapsToTheWholeViewport_forEveryRotation() {
    val cropLeft = 40
    val cropTop = 20
    val cropWidth = 320
    val cropHeight = 240
    for (rotation in listOf(0, 90, 180, 270)) {
      val (fullWidth, fullHeight) = FrameTransform.uprightSize(bufferWidth, bufferHeight, rotation)
      // 用 FrameTransform 自己的整帧换算找出 cropRect 转正后的范围，确认两边是同一套映射
      val (x1, y1) =
        FrameTransform.toUpright(cropLeft.toFloat(), cropTop.toFloat(), 0, 0, bufferWidth, bufferHeight, rotation)
      val (x2, y2) =
        FrameTransform.toUpright(
          (cropLeft + cropWidth).toFloat(),
          (cropTop + cropHeight).toFloat(),
          0,
          0,
          bufferWidth,
          bufferHeight,
          rotation,
        )
      val minX = min(x1, x2)
      val maxX = max(x1, x2)
      val minY = min(y1, y2)
      val maxY = max(y1, y2)
      val box =
        AnalysisMapping.toViewport(
          cx = (minX + maxX) / 2 / fullWidth,
          cy = (minY + maxY) / 2 / fullHeight,
          w = (maxX - minX) / fullWidth,
          h = (maxY - minY) / fullHeight,
          roll = 0f,
          bufferWidth = bufferWidth,
          bufferHeight = bufferHeight,
          cropLeft = cropLeft,
          cropTop = cropTop,
          cropWidth = cropWidth,
          cropHeight = cropHeight,
          rotationDegrees = rotation,
        )
      assertEquals("rotation=$rotation cx", 0.5f, box.cx, 1e-4f)
      assertEquals("rotation=$rotation cy", 0.5f, box.cy, 1e-4f)
      assertEquals("rotation=$rotation w", 1f, box.w, 1e-4f)
      assertEquals("rotation=$rotation h", 1f, box.h, 1e-4f)
    }
  }

  @Test
  fun withoutRotation_xyCropOffsetsAreSubtracted() {
    val box =
      AnalysisMapping.toViewport(
        cx = 0.5f,
        cy = 0.5f,
        w = 0.5f,
        h = 0.5f,
        roll = 0f,
        bufferWidth = 640,
        bufferHeight = 480,
        cropLeft = 160,
        cropTop = 120,
        cropWidth = 320,
        cropHeight = 240,
        rotationDegrees = 0,
      )
    assertEquals(0.5f, box.cx, 1e-5f)
    assertEquals(0.5f, box.cy, 1e-5f)
    assertEquals(1f, box.w, 1e-5f)
    assertEquals(1f, box.h, 1e-5f)
  }

  @Test
  fun bufferToUpright_matchesTheFrameTransformForEveryRotation() {
    // LiveFaceBitmap 转正位图用的矩阵按同一套映射写；这里核对四个角度下整张缓冲区的映射
    val width = 640
    val height = 480
    for (rotation in listOf(0, 90, 180, 270)) {
      val (outW, outH) = FrameTransform.uprightSize(width, height, rotation)
      val matrix =
        when (rotation) {
          90 -> listOf(0f, -1f, height.toFloat(), 1f, 0f, 0f)
          180 -> listOf(-1f, 0f, width.toFloat(), 0f, -1f, height.toFloat())
          270 -> listOf(0f, 1f, 0f, -1f, 0f, width.toFloat())
          else -> listOf(1f, 0f, 0f, 0f, 1f, 0f)
        }
      for ((u, v) in listOf(0f to 0f, 0f to height.toFloat(), width.toFloat() to 0f, width.toFloat() to height.toFloat(), 100f to 200f)) {
        val x = matrix[0] * u + matrix[1] * v + matrix[2]
        val y = matrix[3] * u + matrix[4] * v + matrix[5]
        val (ex, ey) = FrameTransform.toUpright(u, v, 0, 0, width, height, rotation)
        assertEquals("rotation=$rotation u=$u x", ex, x, 0.01f)
        assertEquals("rotation=$rotation u=$u y", ey, y, 0.01f)
        // 都落在转正后的画面范围内
        assert(x >= -0.01f && x <= outW + 0.01f && y >= -0.01f && y <= outH + 0.01f)
      }
    }
  }

  @Test
  fun invalidCropRect_fallsBackToTheWholeFrame() {
    val box =
      AnalysisMapping.toViewport(
        cx = 0.3f,
        cy = 0.6f,
        w = 0.2f,
        h = 0.1f,
        roll = 0f,
        bufferWidth = 640,
        bufferHeight = 480,
        cropLeft = 0,
        cropTop = 0,
        cropWidth = 0,
        cropHeight = 0,
        rotationDegrees = 0,
      )
    assertEquals(0.3f, box.cx, 1e-5f)
    assertEquals(0.6f, box.cy, 1e-5f)
    assertEquals(0.2f, box.w, 1e-5f)
    assertEquals(0.1f, box.h, 1e-5f)
  }
}
