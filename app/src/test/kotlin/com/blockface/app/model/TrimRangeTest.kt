package com.blockface.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimRangeTest {
  // 一段 60 秒的视频，区间默认是整段
  private val whole = TrimRange.whole(sourceDurationMs = 60_000L)!!

  // ---------- 建区间 ----------

  @Test
  fun whole_coversTheEntireVideo() {
    assertEquals(TrimRange(0L, 60_000L, 60_000L), whole)
    assertTrue(whole.isWhole)
  }

  @Test
  fun whole_isNullWhileTheDurationIsUnknown() {
    assertNull(TrimRange.whole(0L))
    assertNull(TrimRange.whole(-1L))
  }

  @Test
  fun isWhole_onlyWhenNothingIsCut() {
    assertFalse(whole.moveStart(1_000L).isWhole)
    assertFalse(whole.moveEnd(59_000L).isWhole)
    // 左把手拖出去又拖回开头：又是整段
    assertTrue(whole.moveStart(9_000L).moveStart(0L).isWhole)
  }

  // ---------- 播放位置和原视频时间互转 ----------

  @Test
  fun sourceTime_roundTripsInsideTheRange() {
    val range = whole.moveStart(10_000L).moveEnd(25_000L)
    for (position in listOf(0L, 1L, 7_500L, 14_998L, 15_000L)) {
      assertEquals("position=$position", position, range.toPosition(range.toSourceTime(position)))
    }
  }

  @Test
  fun sourceTime_isOffsetByTheStart() {
    val range = whole.moveStart(10_000L).moveEnd(25_000L)
    assertEquals(10_000L, range.toSourceTime(0L))
    assertEquals(25_000L, range.toSourceTime(15_000L))
    assertEquals(15_000L, range.durationMs)
  }

  @Test
  fun sourceTime_isClampedOutsideTheRange() {
    val range = whole.moveStart(10_000L).moveEnd(25_000L)
    // 区间内的位置越界：夹到区间两端
    assertEquals(10_000L, range.toSourceTime(-5_000L))
    assertEquals(25_000L, range.toSourceTime(99_000L))
    // 原视频时间落在区间外：夹到区间两端
    assertEquals(0L, range.toPosition(3_000L))
    assertEquals(15_000L, range.toPosition(40_000L))
  }

  // ---------- 最短时长 ----------

  @Test
  fun moveStart_leavesAtLeastOneSecondBeforeTheEnd() {
    val range = whole.moveEnd(5_000L)
    val moved = range.moveStart(30_000L)
    assertEquals(4_000L, moved.startMs)
    assertEquals(1_000L, moved.durationMs)
  }

  @Test
  fun moveEnd_leavesAtLeastOneSecondAfterTheStart() {
    val moved = whole.moveStart(20_000L).moveEnd(3_000L)
    assertEquals(21_000L, moved.endMs)
    assertEquals(1_000L, moved.durationMs)
  }

  @Test
  fun handles_neverCross() {
    // 左把手先拖到很靠后，再把右把手往前拖：右把手停在左把手后面 1 秒
    val range = whole.moveStart(30_000L).moveEnd(20_000L)
    assertEquals(30_000L, range.startMs)
    assertEquals(31_000L, range.endMs)
    // 反过来也一样
    val other = whole.moveEnd(2_000L).moveStart(50_000L)
    assertEquals(1_000L, other.startMs)
    assertEquals(2_000L, other.endMs)
  }

  @Test
  fun videoShorterThanOneSecond_cannotBeCut() {
    val short = TrimRange.whole(sourceDurationMs = 400L)!!
    assertEquals(400L, short.minDurationMs)
    assertEquals(short, short.moveStart(200L))
    assertEquals(short, short.moveEnd(100L))
  }

  // ---------- 超出原视频 ----------

  @Test
  fun moveStart_neverGoesBelowZero() {
    assertEquals(0L, whole.moveStart(-3_000L).startMs)
  }

  @Test
  fun moveEnd_neverPassesTheEndOfTheVideo() {
    assertEquals(60_000L, whole.moveEnd(999_999L).endMs)
    assertEquals(60_000L, whole.moveEnd(60_000L).endMs)
  }

  @Test
  fun movingTheStartHandle_keepsTheEndInsideTheVideo() {
    // 没动过的右把手停在原视频结尾上，不会跟着跑出去
    val moved = whole.moveStart(12_000L)
    assertEquals(60_000L, moved.endMs)
    assertEquals(60_000L, moved.sourceDurationMs)
  }
}
