package com.blockface.app.geometry

import org.junit.Assert.assertEquals
import org.junit.Test

class LayerMappingTest {
  private val width = 1080
  private val points = listOf(0f, 1.5f, 300f, 540f, 779.5f, 1080f)

  /** 按画布语义把 canvas.scale(scale, 1f, width / 2f) 作用到一个布局坐标上，得到它在画布上的位置 */
  private fun toCanvas(frameX: Float, mapping: LayerMapping): Float =
    width / 2f + mapping.canvasScaleX * (frameX - width / 2f)

  @Test
  fun withoutMirrorCoordinatesAreUnchanged() {
    val mapping = LayerMapping()
    for (x in points) assertEquals(x, mapping.toFrameX(x, width), 0f)
    assertEquals(1f, mapping.canvasScaleX, 0f)
  }

  @Test
  fun mirrorFlipsLeftAndRight() {
    val mapping = LayerMapping(mirrorX = true)
    assertEquals(1080f, mapping.toFrameX(0f, width), 0f)
    assertEquals(0f, mapping.toFrameX(1080f, width), 0f)
    assertEquals(780f, mapping.toFrameX(300f, width), 0f)
    assertEquals(300f, mapping.toFrameX(780f, width), 0f)
    assertEquals(-1f, mapping.canvasScaleX, 0f)
  }

  @Test
  fun roundTrip_drawThenTouchLandsOnTheSameSticker() {
    // 画的时候按布局坐标画、画布翻转；点的时候把触摸坐标换回布局坐标：两者必须是同一个点
    for (mirror in listOf(false, true)) {
      val mapping = LayerMapping(mirror)
      for (x in points) {
        val drawnAtOnCanvas = toCanvas(x, mapping)
        assertEquals("mirror=$mirror", x, mapping.toFrameX(drawnAtOnCanvas, width), 0.001f)
      }
    }
  }

  @Test
  fun mirrorCanBeSwitchedOnTheSameMapping() {
    val mapping = LayerMapping()
    mapping.mirrorX = true
    assertEquals(780f, mapping.toFrameX(300f, width), 0f)
    mapping.mirrorX = false
    assertEquals(300f, mapping.toFrameX(300f, width), 0f)
  }
}
