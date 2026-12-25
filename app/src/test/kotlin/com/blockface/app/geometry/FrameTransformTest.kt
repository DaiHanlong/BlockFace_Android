package com.blockface.app.geometry

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameTransformTest {
  // cropRect 不在帧的原点上：左边和上面都留了边，用来确认换算是以 cropRect 为基准，而不是整帧
  private val left = 160
  private val top = 120
  private val cropWidth = 1920
  private val cropHeight = 1080
  private val rotations = listOf(0, 90, 180, 270)

  private fun buffer(x: Float, y: Float, rotation: Int) =
    FrameTransform.toBuffer(x, y, left, top, cropWidth, cropHeight, rotation).toList()

  private fun assertPoint(expected: List<Float>, actual: List<Float>) {
    assertEquals(expected[0], actual[0], 0.001f)
    assertEquals(expected[1], actual[1], 0.001f)
  }

  @Test
  fun uprightSize_swapsForQuarterTurns() {
    assertEquals(1920 to 1080, FrameTransform.uprightSize(cropWidth, cropHeight, 0))
    assertEquals(1920 to 1080, FrameTransform.uprightSize(cropWidth, cropHeight, 180))
    assertEquals(1080 to 1920, FrameTransform.uprightSize(cropWidth, cropHeight, 90))
    assertEquals(1080 to 1920, FrameTransform.uprightSize(cropWidth, cropHeight, 270))
  }

  @Test
  fun toBuffer_withoutRotationIsOffsetByCropOrigin() {
    assertPoint(listOf(260f, 320f), buffer(100f, 200f, 0))
  }

  @Test
  fun toBuffer_mapsUprightCornersOntoCropRectCorners() {
    // 四个角度下，竖直画面的四个角映射回帧里，都正好落在 cropRect 的四个角上
    val cropCorners = setOf(160f to 120f, 2080f to 120f, 160f to 1200f, 2080f to 1200f)
    for (rotation in rotations) {
      val (width, height) = FrameTransform.uprightSize(cropWidth, cropHeight, rotation)
      val corners =
        listOf(0f to 0f, width.toFloat() to 0f, 0f to height.toFloat(), width.toFloat() to height.toFloat())
          .map { (x, y) -> buffer(x, y, rotation)[0] to buffer(x, y, rotation)[1] }
          .toSet()
      assertEquals("rotation=$rotation", cropCorners, corners)
    }
  }

  @Test
  fun toBuffer_rotation90_putsUprightTopLeftAtBufferBottomLeft() {
    // 顺时针转 90° 才转正的帧：帧的左下角转完之后到了左上角
    assertPoint(listOf(160f, 1200f), buffer(0f, 0f, 90))
    assertPoint(listOf(160f, 120f), buffer(1080f, 0f, 90))
  }

  @Test
  fun toBuffer_rotation270_putsUprightTopLeftAtBufferTopRight() {
    // 逆时针转 90° 才转正的帧：帧的右上角转完之后到了左上角，右下角转到了右上角
    assertPoint(listOf(2080f, 120f), buffer(0f, 0f, 270))
    assertPoint(listOf(2080f, 1200f), buffer(1080f, 0f, 270))
  }

  @Test
  fun toUpright_undoesToBuffer() {
    val points = listOf(0f to 0f, 100f to 200f, 540f to 960f, 1080f to 1920f, 1920f to 1080f)
    for (rotation in rotations) {
      val (width, height) = FrameTransform.uprightSize(cropWidth, cropHeight, rotation)
      for ((x, y) in points) {
        val inRange = x <= width && y <= height
        if (!inRange) continue
        val (bufferX, bufferY) = FrameTransform.toBuffer(x, y, left, top, cropWidth, cropHeight, rotation)
        val (backX, backY) = FrameTransform.toUpright(bufferX, bufferY, left, top, cropWidth, cropHeight, rotation)
        assertEquals("rotation=$rotation x", x, backX, 0.01f)
        assertEquals("rotation=$rotation y", y, backY, 0.01f)
      }
    }
  }

  @Test
  fun canvasTransform_matchesToBuffer() {
    // applyToCanvas 用的三步变换，和 toBuffer 必须是同一个映射，否则画出来的和测的对不上
    val points = listOf(0f to 0f, 100f to 200f, 540f to 960f, 1080f to 1920f, 1920f to 1080f)
    for (rotation in rotations) {
      val (width, height) = FrameTransform.uprightSize(cropWidth, cropHeight, rotation)
      val ops = FrameTransform.canvasOps(left, top, cropWidth, cropHeight, rotation)
      for ((x, y) in points) {
        if (x > width || y > height) continue
        val viaCanvas = FrameTransform.applyCanvasOps(ops, x, y).toList()
        val expected = buffer(x, y, rotation)
        assertEquals("rotation=$rotation x", expected[0], viaCanvas[0], 0.01f)
        assertEquals("rotation=$rotation y", expected[1], viaCanvas[1], 0.01f)
      }
    }
  }

  @Test
  fun canvasRotation_isCounterToFrameRotation() {
    // 画布转的角度和帧的 rotationDegrees 符号相反（除非 ROTATION_SIGN 被真机校准改成 1）
    for (rotation in rotations) {
      val expected = FrameTransform.ROTATION_SIGN * rotation.toFloat()
      assertEquals(expected, FrameTransform.canvasOps(left, top, cropWidth, cropHeight, rotation).degrees, 0f)
    }
  }

  @Test
  fun normalize_handlesNegativeAndLargeAngles() {
    assertEquals(0, FrameTransform.normalize(0))
    assertEquals(90, FrameTransform.normalize(90))
    assertEquals(270, FrameTransform.normalize(-90))
    assertEquals(180, FrameTransform.normalize(540))
    assertEquals(0, FrameTransform.normalize(359))
    assertEquals(0, FrameTransform.normalize(719))
    assertEquals(90, FrameTransform.normalize(800))
  }
}
