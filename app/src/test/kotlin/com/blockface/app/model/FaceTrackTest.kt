package com.blockface.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTrackTest {
  // 脸从左往右走：每 100ms 向右、向下各挪 0.1，同时变大
  private val track =
    FaceTrack(
      3,
      listOf(
        FaceSample(0, 0.2f, 0.4f, 0.2f, 0.25f),
        FaceSample(100, 0.3f, 0.5f, 0.3f, 0.3f),
        FaceSample(200, 0.4f, 0.6f, 0.4f, 0.35f),
      ),
    )

  @Test
  fun sampleAt_onASample_returnsThatSample() {
    assertEquals(track.samples[1], track.sampleAt(100))
  }

  @Test
  fun sampleAt_betweenSamples_interpolatesLinearly() {
    // 正中间：两头各占一半
    assertSample(FaceSample(150, 0.35f, 0.55f, 0.35f, 0.325f), track.sampleAt(150)!!)
    // 靠近后一个点：九成像后一个
    assertSample(FaceSample(190, 0.39f, 0.59f, 0.39f, 0.345f), track.sampleAt(190)!!)
  }

  @Test
  fun sampleAt_atTheEnds_returnsTheEndSamples() {
    assertEquals(track.samples.first(), track.sampleAt(track.startMs))
    assertEquals(track.samples.last(), track.sampleAt(track.endMs))
  }

  @Test
  fun sampleAt_outsideTheTrack_isNull() {
    assertNull(track.sampleAt(-1))
    assertNull(track.sampleAt(201))
    assertNull(FaceTrack(1, emptyList()).sampleAt(0))
  }

  @Test
  fun sampleAt_interpolatesRollAndSlack() {
    // 倾角从 10° 转到 30°，余量从 0 到 0.4：中间那一刻各取一半
    val turning =
      FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.25f, roll = 10f), FaceSample(100, 0.5f, 0.5f, 0.2f, 0.25f, roll = 30f, slack = 0.4f)))
    assertEquals(20f, turning.sampleAt(50)!!.roll, 1e-5f)
    assertEquals(0.2f, turning.sampleAt(50)!!.slack, 1e-6f)
    // 170° 和 -170° 只差 20°：中间是 180°（头朝下），不从 0° 那边绕一大圈
    val edge =
      FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.25f, roll = 170f), FaceSample(100, 0.5f, 0.5f, 0.2f, 0.25f, roll = -170f)))
    assertEquals(-180f, edge.sampleAt(50)!!.roll, 1e-4f)
    assertEquals(-174f, edge.sampleAt(80)!!.roll, 1e-4f)
  }

  @Test
  fun sampleAt_interpolatesTheOutline_andNeedsItOnBothSamples() {
    // 轮廓逐个半径插值；有一头没有轮廓（不知道脸的形状），中间也当不知道
    val low = polygonOutline(0.3f)
    val high = polygonOutline(0.5f)
    val shaped = FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.25f, outline = low), FaceSample(100, 0.5f, 0.5f, 0.2f, 0.25f, outline = high)))
    assertOutline(polygonOutline(0.4f), shaped.sampleAt(50)!!.outline)
    val halfKnown = shaped.copy(samples = listOf(shaped.samples[0], shaped.samples[1].copy(outline = emptyList())))
    assertTrue(halfKnown.sampleAt(50)!!.outline.isEmpty())
  }

  @Test
  fun coverAt_keepsTheOutlineWhileHoldingAfterTheEnd() {
    val outline = polygonOutline(0.42f)
    val track = FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.25f, outline = outline), FaceSample(100, 0.5f, 0.5f, 0.2f, 0.25f, outline = outline)))
    assertEquals(outline, track.coverAt(600)!!.outline)
  }

  @Test
  fun wrapRoll_keepsAnglesInMinusHundredEightyToHundredEighty() {
    // 倾角是整一圈：头朝右（90°）和头朝左（-90°）不一样，贴纸的图案有上下
    assertEquals(0f, wrapRoll(0f), 0f)
    assertEquals(90f, wrapRoll(90f), 0f)
    assertEquals(-90f, wrapRoll(-90f), 0f)
    assertEquals(-90f, wrapRoll(270f), 0f)
    assertEquals(91f, wrapRoll(91f), 0f)
    assertEquals(-180f, wrapRoll(180f), 0f)
    assertEquals(-170f, wrapRoll(-170f), 0f)
    assertEquals(-45f, wrapRoll(315f), 1e-4f)
    assertEquals(-170f, wrapRoll(190f), 1e-4f)
  }

  @Test
  fun lerpRoll_takesTheShortWayRound() {
    // 80° 到 -80° 相差 160°（不到半圈），经过头朝上的 0°
    assertEquals(0f, lerpRoll(80f, -80f, 0.5f), 1e-4f)
    assertEquals(-80f, lerpRoll(80f, -80f, 1f), 1e-4f)
    assertEquals(5f, lerpRoll(-10f, 20f, 0.5f), 1e-4f)
    // 170° 到 -170°：走近路，经过头朝下的 180°
    assertEquals(180f, Math.abs(lerpRoll(170f, -170f, 0.5f)), 1e-3f)
  }

  @Test
  fun rollAfter_flipsARollThatCannotFollowThePreviousOne() {
    // 脸是正的（5°），下一帧检出来是 -175°：ML Kit 把倒着的脸当成正脸标了。和上一帧差了 180°，翻过来是 5°
    assertEquals(5f, (-175f).rollAfter(5f), 1e-4f)
    // 真的转了一点（20°）：接着上一帧，不动
    assertEquals(20f, 20f.rollAfter(5f), 0f)
    // 手倒着拿（170°），之后检出 -10°：差了 180°，翻过来是 170°
    assertEquals(170f, (-10f).rollAfter(170f), 1e-4f)
    // 侧着的脸：90° 和 -90° 差 180°，也算标颠倒
    assertEquals(90f, (-90f).rollAfter(80f), 1e-4f)
    // 差 90° 整不算（框还是对得上的），差 91° 才翻
    assertEquals(-45f, (-45f).rollAfter(45f), 0f)
  }

  @Test
  fun coverAt_followsTheTrack_thenHoldsAndGrowsForOneAndAHalfSeconds() {
    // 轨迹进行中就是 sampleAt
    assertSample(FaceSample(150, 0.35f, 0.55f, 0.35f, 0.325f), track.coverAt(150)!!)
    // 结束之后停在最后一个点上，一直停满 1.5 秒；停留期间加余量（每秒 35%，封顶 25%），框本身的大小不变
    val last = track.samples.last()
    val justAfter = track.coverAt(201)!!
    assertEquals(last.cx, justAfter.cx, 0f)
    assertEquals(last.cy, justAfter.cy, 0f)
    assertEquals(last.w, justAfter.w, 0f)
    assertEquals(FaceTrack.HOLD_GROW_PER_SECOND * 0.001f, justAfter.slack, 1e-6f)
    val midHold = track.coverAt(200 + 1_000)!!
    assertEquals(last.w, midHold.w, 0f)
    assertEquals(last.h, midHold.h, 0f)
    assertEquals(FaceTrack.HOLD_GROW_MAX - 1f, midHold.slack, 1e-6f)
    val endHold = track.coverAt(200 + FaceTrack.HOLD_AFTER_END_MS)!!
    assertEquals(1f + FaceTrack.HOLD_GROW_MAX - 1f, 1f + endHold.slack, 1e-6f)
    // 停够了才消失
    assertNull(track.coverAt(201 + FaceTrack.HOLD_AFTER_END_MS))
    assertNull(FaceTrack(1, emptyList()).coverAt(0))
  }

  @Test
  fun coverAt_holdSlackStacksOnTheSlackOfTheLastSample() {
    // 最后一个点自己带着余量（比如紧挨着一个缺口）：停留的放大叠在它上面，不是把它换掉
    val withSlack = FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.5f, 0.2f, 0.25f), FaceSample(1000, 0.5f, 0.5f, 0.2f, 0.25f, slack = 0.3f)))
    // 结束后 300ms：停留加 0.35 × 0.3 = 0.105，叠在 0.3 上
    assertEquals((1.3f * (1f + FaceTrack.HOLD_GROW_PER_SECOND * 0.3f)) - 1f, withSlack.coverAt(1300)!!.slack, 1e-5f)
    // 停够久了，停留那一部分到顶（0.25）
    assertEquals(1.3f * FaceTrack.HOLD_GROW_MAX - 1f, withSlack.coverAt(2000)!!.slack, 1e-5f)
  }

  @Test
  fun coverAt_coversHalfASecondBeforeTheTrackStarts_thenStaysHidden() {
    // 起点前 0.5 秒内提前盖住，按第一个点的位置和大小；再往前不出现
    assertEquals(track.samples.first(), track.coverAt(0))
    assertEquals(
      FaceSample(500, 0.5f, 0.5f, 0.2f, 0.25f),
      FaceTrack(1, listOf(FaceSample(500, 0.5f, 0.5f, 0.2f, 0.25f))).coverAt(0),
    )
    // 再往前（超过 0.5 秒）不出现
    assertNull(track.coverAt(-FaceTrack.COVER_BEFORE_START_MS - 1))
    // 正好是距离起点 0.5 秒的那一帧也算，再多 1ms 就不算了
    val later = FaceTrack(1, listOf(FaceSample(5000, 0.5f, 0.5f, 0.2f, 0.25f)))
    assertEquals(0.5f, later.coverAt(5000 - FaceTrack.COVER_BEFORE_START_MS)!!.cx, 1e-6f)
    assertNull(later.coverAt(5000 - FaceTrack.COVER_BEFORE_START_MS - 1))
    // 轨迹从第 0 帧就开始时，第 0 帧就是第一个点
    val fromZero = FaceTrack(2, listOf(FaceSample(0, 0.3f, 0.4f, 0.1f, 0.12f), FaceSample(100, 0.4f, 0.4f, 0.1f, 0.12f)))
    assertEquals(fromZero.samples.first(), fromZero.coverAt(0))
  }

  @Test
  fun coverAt_holdAfterEndGrowsUpToTheCapThenDisappears() {
    // 结束后停 1.5 秒；没到顶之前每秒加 35% 余量，到 25% 封顶，停够了才消失
    val holdAt = { ms: Long -> track.coverAt(ms)!! }
    // 结束后 300ms：余量 0.35 × 0.3 = 0.105
    assertEquals(FaceTrack.HOLD_GROW_PER_SECOND * 0.3f, holdAt(200 + 300).slack, 1e-6f)
    assertEquals(FaceTrack.HOLD_GROW_MAX - 1f, holdAt(200 + FaceTrack.HOLD_AFTER_END_MS).slack, 1e-6f)
    assertEquals(track.samples.last().cy, holdAt(200 + FaceTrack.HOLD_AFTER_END_MS).cy, 0f)
    assertNull(track.coverAt(200 + FaceTrack.HOLD_AFTER_END_MS + 1))
  }

  /** 插值出来的是浮点运算的结果，不能精确比较 */
  private fun assertSample(expected: FaceSample, actual: FaceSample) {
    assertEquals(expected.timeMs, actual.timeMs)
    assertEquals(expected.cx, actual.cx, 1e-6f)
    assertEquals(expected.cy, actual.cy, 1e-6f)
    assertEquals(expected.w, actual.w, 1e-6f)
    assertEquals(expected.h, actual.h, 1e-6f)
    assertEquals(expected.roll, actual.roll, 1e-5f)
    assertEquals(expected.slack, actual.slack, 1e-6f)
  }
}
