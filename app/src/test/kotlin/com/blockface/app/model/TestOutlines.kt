package com.blockface.app.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals

/** 测试用：以脸框中心为原点、半径 r 的正多边形轮廓，36 个点从「脸的右」起每 10° 一个（第 9 个朝下、第 27 个朝上） */
fun polygonOutline(radius: Float): List<Float> =
  List(72) { i ->
    val angle = (i / 2) * 2.0 * PI / 36
    if (i % 2 == 0) radius * cos(angle).toFloat() else radius * sin(angle).toFloat()
  }

/** 测试用：正多边形轮廓，只有第 k 个点伸到 spike 那么远，其余的点在 radius 上 */
fun spikedOutline(k: Int, spike: Float, radius: Float): List<Float> =
  polygonOutline(radius).let { base -> List(72) { i -> if (i / 2 == k) base[i] * (spike / radius) else base[i] } }

/** 逐个比较两个轮廓（浮点运算的结果不能精确比较） */
fun assertOutline(expected: List<Float>, actual: List<Float>, tolerance: Double = 1e-6) {
  assertEquals(expected.size, actual.size)
  for (i in expected.indices) assertEquals("value $i", expected[i].toDouble(), actual[i].toDouble(), tolerance)
}
