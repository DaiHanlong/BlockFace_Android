package com.blockface.app.model

import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceOutlineTest {
  // 菱形：四个顶点在 0.3 个框上（右、下、左、上）
  private val diamond = floatArrayOf(0.3f, 0f, 0f, 0.3f, -0.3f, 0f, 0f, -0.3f).toList()

  /** 多边形的面积（鞋带公式） */
  private fun area(outline: List<Float>): Float {
    var sum = 0f
    for (i in 0 until outline.size / 2) {
      val j = (i + 1) % (outline.size / 2)
      sum += outline[2 * i] * outline[2 * j + 1] - outline[2 * j] * outline[2 * i + 1]
    }
    return kotlin.math.abs(sum) / 2
  }

  @Test
  fun uncertain_isTheSameRoundedRectAs145() {
    val uncertain = FaceOutline.uncertain
    assertEquals(72, uncertain.size)
    // 四个正方向上离中心 0.57（脸框 × 1.14）
    assertEquals(0.57f, uncertain[0], 1e-4f)
    assertEquals(0f, uncertain[1], 1e-4f) // 第 0 个点朝右
    assertEquals(0.57f, uncertain[19], 1e-4f) // 第 9 个点朝下
    assertEquals(-0.57f, uncertain[36], 1e-4f) // 第 18 个点朝左
    assertEquals(-0.57f, uncertain[55], 1e-4f) // 第 27 个点朝上
    // 角上：离中心 0.57 × √2 × (1 − 0.45 + 0.45 × √2 / 2) ≈ 0.70，比方框的对角短
    val corner = hypot(uncertain[8], uncertain[9])
    assertEquals(0.695f, corner, 0.002f)
    assertTrue(corner < 0.57f * sqrt(2f))
    // 上下对称：倾角偶尔标颠倒 180° 时盖住的范围一样
    for (k in 0 until 36) {
      assertEquals(-uncertain[2 * k], uncertain[2 * ((k + 18) % 36)], 1e-6f)
      assertEquals(-uncertain[2 * k + 1], uncertain[2 * ((k + 18) % 36) + 1], 1e-6f)
    }
    // 围出来的面积就是圆角矩形的面积：1.14² − (4 − π) × (0.45 × 0.57)²
    val radius = 0.45f * 0.57f
    assertEquals(1.14f * 1.14f - (4.0 - PI).toFloat() * radius * radius, area(uncertain), 0.01f)
  }

  @Test
  fun lerp_goesPointByPoint_andNeedsBothOutlines() {
    val low = polygonOutline(0.3f)
    val high = polygonOutline(0.5f)
    assertOutline(polygonOutline(0.4f), FaceOutline.lerp(low, high, 0.5f))
    assertTrue(FaceOutline.lerp(low, emptyList(), 0.5f).isEmpty())
    assertTrue(FaceOutline.lerp(emptyList(), high, 0.5f).isEmpty())
    assertTrue(FaceOutline.lerp(low, diamond, 0.5f).isEmpty())
  }

  @Test
  fun alignRoll_turnsTheOutlineWithACorrectedRoll() {
    // 轮廓是按「哪边是额头」记的：第 27 个点（朝上）伸得远的是额头。倾角被翻过来时轮廓转 180°，额头换到第 9 个点（朝下）
    val forehead = spikedOutline(27, 0.6f, 0.3f)
    val aligned = FaceOutline.alignRoll(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.2f, roll = -10f, outline = spikedOutline(9, 0.6f, 0.3f)), 170f)
    assertEquals(170f, aligned.roll, 1e-4f)
    assertOutline(forehead, aligned.outline)
    assertOutline(forehead, FaceOutline.flipped(FaceOutline.flipped(forehead)))
    // 倾角接得上：原样
    val fine = FaceSample(0, 0.5f, 0.5f, 0.2f, 0.2f, roll = 20f, outline = forehead)
    assertSame(fine, FaceOutline.alignRoll(fine, 10f))
    // 本来就没有轮廓：还是空的（画的时候按「不确定」的形状，见 FollowResolver）
    assertTrue(FaceOutline.alignRoll(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.2f, roll = -10f), 170f).outline.isEmpty())
    assertTrue(FaceOutline.flipped(emptyList()).isEmpty())
  }

  @Test
  fun towardUncertain_movesEachPointTowardTheRoundedRectAlongItsOwnDirection() {
    assertSame(diamond, FaceOutline.towardUncertain(diamond, 0f))
    assertEquals(FaceOutline.uncertain, FaceOutline.towardUncertain(diamond, 1f))
    assertEquals(FaceOutline.uncertain, FaceOutline.towardUncertain(diamond, 2f))
    assertEquals(FaceOutline.uncertain, FaceOutline.towardUncertain(emptyList(), 0f))
    assertEquals(FaceOutline.uncertain, FaceOutline.towardUncertain(listOf(0.3f, 0f, -0.3f, 0f), 0f))
    // 走一半：右边的顶点 (0.3, 0) 朝圆角矩形右边 (0.57, 0) 走一半，下面的顶点朝下边走一半
    val half = FaceOutline.towardUncertain(diamond, 0.5f)
    assertEquals(0.435f, half[0], 1e-5f)
    assertEquals(0f, half[1], 1e-6f)
    assertEquals(0f, half[2], 1e-6f)
    assertEquals(0.435f, half[3], 1e-5f)
    // 和「不确定」的形状同一圈方向上的点：正好是两个轮廓逐点的中点
    val round = polygonOutline(0.4f)
    val uncertain = FaceOutline.uncertain
    val leaned = FaceOutline.towardUncertain(round, 0.5f)
    assertOutline(List(72) { round[it] + (uncertain[it] - round[it]) / 2 }, leaned)
    // 伸到圆角矩形外面的点往里走，回到矩形边上
    assertEquals(0.57f, FaceOutline.towardUncertain(spikedOutline(0, 0.9f, 0.3f), 1f)[0], 1e-5f)
  }

  @Test
  fun contains_testsAPointInTheFaceCoordinates() {
    assertTrue(FaceOutline.contains(diamond, 0.2f, 0f))
    assertTrue(FaceOutline.contains(diamond, 0.1f, 0.1f))
    assertTrue(FaceOutline.contains(diamond, 0f, 0f))
    assertFalse(FaceOutline.contains(diamond, 0.35f, 0f))
    assertFalse(FaceOutline.contains(diamond, 0.2f, 0.2f))
    assertFalse(FaceOutline.contains(diamond, 0f, -0.4f))
    // 只有一个点伸出去的轮廓：那个方向上远，旁边的方向上近（凹多边形也算得对）
    val spike = spikedOutline(0, 0.9f, 0.3f)
    assertTrue(FaceOutline.contains(spike, 0.8f, 0f))
    assertTrue(FaceOutline.contains(spike, -0.2f, 0f))
    assertFalse(FaceOutline.contains(spike, 0.4f, 0.2f))
    assertFalse(FaceOutline.contains(spike, 0.89f, 0.05f))
    // 凹多边形：L 形
    val ell = listOf(0f, 0f, 0.4f, 0f, 0.4f, 0.4f, 0.25f, 0.4f, 0.25f, 0.15f, 0f, 0.15f)
    assertTrue(FaceOutline.contains(ell, 0.3f, 0.3f))
    assertFalse(FaceOutline.contains(ell, 0.1f, 0.3f))
    // 不知道脸的形状：什么都点不中
    assertFalse(FaceOutline.contains(emptyList(), 0f, 0f))
  }
}
